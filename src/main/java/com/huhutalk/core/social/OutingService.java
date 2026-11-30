package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Server-thread admission and delivery of one owner-private request per observed home stay. */
public final class OutingService {
    private static final int MAX_PENDING = 2;
    private static final int MAX_TRACED = 256;
    private static final int MAX_BODY = 280;
    private static final long TRACE_INTERVAL = Duration.ofMinutes(5).toMillis();
    private static final long GAME_DAY = 24_000L;
    private static final Gson JSON = new Gson();
    private static final String PROMPT = """
            Write a short private phone message from the maid to her owner, in the specified language.
            In character, gently ask the owner about going out together after spending a long time near home.
            Use the supplied traits for tone. Context is observation data, with -1 meaning unknown.
            Do not quote scores, disclose internal observations or invent past events, places, promises or replies.
            Return only the message, plain text, up to 280 characters.
            """;

    private final SocialPolicyStore policy;
    private final Set<String> active = new HashSet<>();
    private final LinkedHashMap<Scope, Trace> traces = new LinkedHashMap<>(16, 0.75f, true);

    public OutingService(SocialPolicyStore policy) {
        this.policy = policy;
    }

    public enum Why {
        DISABLED, NO_HOME_OUTING, ALREADY_ATTEMPTED, AWAITING_REPLY, NO_LIVE_PROFILE, BUSY, NO_PERSONA,
        LOW_INITIATIVE, PREFERS_HOME, OBSERVING, PHONE_UNAVAILABLE, BUDGET, COOLDOWN, MODEL_UNAVAILABLE,
        CAPACITY, CHOSEN, REVOKED, STALE, EMPTY_OR_INVALID, MODEL_FAILED, ARCHIVE_ONLY, DELIVERED, IO_ERROR
    }

    public record DecisionInput(SocialPolicyStore.Effective policy, MaidLifeProfile profile, HomeOuting outing,
                                SocialPersona persona, boolean awaitingReply, boolean attempted) {}

    public static Why decide(DecisionInput input) {
        if (!input.policy().privateChat()) return Why.DISABLED;
        if (input.awaitingReply()) return Why.AWAITING_REPLY;
        if (input.outing() == null || !input.outing().available()) return Why.NO_HOME_OUTING;
        if (input.attempted()) return Why.ALREADY_ATTEMPTED;
        if (input.profile() == null || input.profile().current() == null) return Why.NO_LIVE_PROFILE;
        var sample = input.profile().current().sample();
        if (!input.outing().homeKey().equals(sample.observedHome())) return Why.NO_LIVE_PROFILE;
        if (sample.followingOwner() || sample.agentActive() || sample.workScheduled()) return Why.BUSY;
        var persona = input.persona();
        if (persona == null) return Why.NO_PERSONA;
        double initiativeThreshold = switch (input.policy().activity()) {
            case QUIET -> 0.65;
            case DAILY -> 0.50;
            case ACTIVE -> 0.40;
            case OFF -> 1;
        };
        if (persona.contactInitiative() < initiativeThreshold) return Why.LOW_INITIATIVE;
        if (persona.adventureInclination() <= persona.homeInclination()) return Why.PREFERS_HOME;
        long required = input.policy().activity() == SocialPolicyStore.Activity.QUIET ? 5 * GAME_DAY : 3 * GAME_DAY;
        return input.outing().observedTicks() < required ? Why.OBSERVING : Why.CHOSEN;
    }

    @FunctionalInterface
    public interface Delivery {
        Why send(UUID request, String body) throws IOException;
    }

    public void consider(Scope scope, long now, DecisionInput input, Supplier<Optional<OutingMemory.Context>> context,
                         Supplier<Optional<SocialModel>> model, String language, Executor server,
                         BooleanSupplier worldActive, Supplier<Why> deliveryGate, Delivery delivery) throws IOException {
        Why why = decide(input);
        if (why == Why.CHOSEN) why = deliveryGate.get();
        if (why == Why.CHOSEN && policy.world().dailyLimit() == 0) why = Why.DISABLED;
        if (why == Why.CHOSEN && policy.usedToday(now) >= policy.world().dailyLimit()) why = Why.BUDGET;
        if (why == Why.CHOSEN && (active.size() >= MAX_PENDING || active.contains(scope.maidId()))) why = Why.CAPACITY;
        if (why != Why.CHOSEN) {
            trace(scope, now, input, why, null, null);
            return;
        }

        var authorized = context.get();
        if (authorized.isEmpty()) {
            trace(scope, now, input, Why.NO_LIVE_PROFILE, null, null);
            return;
        }
        var available = model.get();
        if (available.isEmpty()) {
            trace(scope, now, input, Why.MODEL_UNAVAILABLE, null, null);
            return;
        }

        var permission = policy.outingPermission(scope);
        var reservation = policy.reserveOuting(scope, input.outing().id(), now);
        if (reservation.request() == null) {
            Why suppressed = switch (reservation.admission()) {
                case DISABLED -> Why.DISABLED;
                case LIMIT -> Why.BUDGET;
                case DUPLICATE -> Why.ALREADY_ATTEMPTED;
                case COOLDOWN -> Why.COOLDOWN;
                case RESERVED -> throw new IllegalStateException("Expected suppression");
            };
            trace(scope, now, input, suppressed, null, null);
            return;
        }

        UUID id = reservation.request().id();
        active.add(scope.maidId());
        trace(scope, now, input, Why.CHOSEN, id, null);
        CompletableFuture<SocialModel.Reply> future;
        try {
            future = available.get().request(PROMPT, JSON.toJson(new PromptInput(language, authorized.get())));
        } catch (RuntimeException failure) {
            future = CompletableFuture.completedFuture(new SocialModel.Reply(Status.UNKNOWN, null, "dispatch_error", null));
        }
        future.whenCompleteAsync((reply, failure) -> {
            if (!worldActive.getAsBoolean()) return;
            Why outcome = Why.MODEL_FAILED;
            try {
                if (failure != null) {
                    policy.settle(id, Status.UNKNOWN, "no_callback", null, null);
                } else if (reply.status() != Status.SUCCEEDED) {
                    policy.settle(id, reply.status(), reply.result(), reply.usage(), null);
                } else {
                    outcome = policy.canDeliver(scope, permission) ? deliveryGate.get() : Why.REVOKED;
                    String body = reply.text() == null ? "" : reply.text().strip();
                    if (outcome == Why.CHOSEN && (body.isBlank() || body.length() > MAX_BODY
                            || body.chars().anyMatch(Character::isISOControl))) outcome = Why.EMPTY_OR_INVALID;
                    if (outcome != Why.CHOSEN) {
                        policy.settle(id, Status.FAILED, outcome.name(), reply.usage(), null);
                    } else if (policy.settle(id, Status.SUCCEEDED, "body_generated", reply.usage(), null)) {
                        outcome = delivery.send(id, body);
                    } else {
                        outcome = Why.REVOKED;
                    }
                }
            } catch (IOException | RuntimeException error) {
                outcome = Why.IO_ERROR;
                HuhuTalk.LOGGER.warn("Autonomous outing failed request={} error={}", id, error.getClass().getSimpleName());
            } finally {
                active.remove(scope.maidId());
                trace(scope, System.currentTimeMillis(), input, outcome, id, policy.receipt(id).orElseThrow().status());
            }
        }, server);
    }

    private void trace(Scope scope, long now, DecisionInput input, Why why, UUID request, Status status) {
        UUID episode = input.outing() == null ? null : input.outing().id();
        Trace previous = traces.get(scope);
        if (request == null && previous != null
                && (now - previous.at() < TRACE_INTERVAL
                || (previous.why() == why && Objects.equals(previous.episode(), episode)))) return;
        if (request == null && episode == null && !input.awaitingReply()) return;
        traces.put(scope, new Trace(now, why, episode));
        if (traces.size() > MAX_TRACED) traces.pollFirstEntry();
        HuhuTalk.LOGGER.info(
                "Autonomous outing action={} why={} maid={} owner={} episode={} observedTicks={} persona={} awaitingReply={} receipt={} result={}",
                request == null ? "suppressed" : status == null ? "chosen" : "result",
                why, scope.maidId(), scope.owner(), episode, input.outing() == null ? 0 : input.outing().observedTicks(),
                input.persona(), input.awaitingReply(), request, status);
    }

    private record PromptInput(String language, OutingMemory.Context observations) {}
    private record Trace(long at, Why why, UUID episode) {}
}
