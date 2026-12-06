package com.huhutalk.core.social;

import com.google.gson.JsonParseException;
import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Called on the owning server thread from the existing loaded-maid observation loop. */
public final class SocialPersonaService {
    private static final int MAX_PENDING = 2;
    private static final int MAX_SETTING_LENGTH = 32_767;
    private final SocialPolicyStore policy;
    private final Set<String> active = new HashSet<>();
    private final Map<Scope, ModelBackoff> unavailable = new HashMap<>();

    public SocialPersonaService(SocialPolicyStore policy) {
        this.policy = policy;
    }

    public void consider(Scope scope, String template, long now, Supplier<Optional<SocialModel>> model,
                         Executor server, BooleanSupplier worldActive, BooleanSupplier stillCurrent) throws IOException {
        consider(scope, template, now, model, server, worldActive, stillCurrent, null);
    }

    public void consider(Scope scope, String template, long now, Supplier<Optional<SocialModel>> model,
                         Executor server, BooleanSupplier worldActive, BooleanSupplier stillCurrent,
                         LongSupplier clock) throws IOException {
        if (template == null || template.isBlank() || template.length() > MAX_SETTING_LENGTH
                || !policy.effective(scope).social() || !policy.hasBudgetForNewRequest(now)
                || active.size() >= MAX_PENDING || active.contains(scope.maidId())) return;

        String fingerprint = SocialPersona.fingerprint(template);
        if (!policy.personaDue(scope, fingerprint, now)) return;
        ModelBackoff previous = unavailable.get(scope);
        if (previous != null && previous.fingerprint().equals(fingerprint) && now < previous.until()) return;
        var available = model.get();
        if (available.isEmpty()) {
            unavailable.put(scope, new ModelBackoff(fingerprint, now + SocialPolicyStore.RETRY_DELAY));
            return;
        }
        unavailable.remove(scope);
        var selected = available.get();
        var reservation = policy.reservePersona(scope, fingerprint, now,
                clock != null && selected instanceof SocialModel.Tracked);
        if (reservation.admission() != Admission.RESERVED) return;
        var id = reservation.request().id();
        active.add(scope.maidId());
        CompletableFuture<Reply> future;
        try {
            future = reservation.request().dispatch() != null && selected instanceof SocialModel.Tracked tracked
                    ? tracked.request(SocialPersona.PROMPT, template,
                            observer(reservation.request(), server, worldActive, stillCurrent, clock))
                    : selected.request(SocialPersona.PROMPT, template);
        } catch (RuntimeException dispatchFailure) {
            active.remove(scope.maidId());
            policy.settle(id, Status.UNKNOWN, "dispatch_error", null, null);
            return;
        }
        future.whenCompleteAsync((reply, failure) -> {
            try {
                if (!worldActive.getAsBoolean()) return;
                if (failure != null) {
                    policy.settle(id, Status.UNKNOWN, "no_callback", null, null);
                } else if (reply.status() != Status.SUCCEEDED) {
                    policy.settle(id, reply.status(), reply.result(), reply.usage(), null);
                } else if (!stillCurrent.getAsBoolean() || (clock != null
                        && !canDeliver(reservation.request(), clock.getAsLong()))) {
                    policy.settle(id, Status.FAILED, "scope_or_setting_changed", reply.usage(), null);
                } else {
                    SocialPersona persona;
                    try {
                        persona = SocialPersona.parse(reply.text());
                    } catch (JsonParseException | IllegalArgumentException malformed) {
                        policy.settle(id, Status.FAILED, "invalid_persona", reply.usage(), null);
                        return;
                    }
                    policy.settle(id, Status.SUCCEEDED, reply.result(), reply.usage(), persona);
                }
            } catch (IOException | RuntimeException error) {
                HuhuTalk.LOGGER.warn("Could not settle autonomous persona request {}", id, error);
            } finally {
                active.remove(scope.maidId());
            }
        }, server);
    }

    private boolean canDeliver(SocialPolicyStore.Request request, long now) {
        return now - request.startedAt() < SocialPolicyStore.RETRY_DELAY
                && policy.canDeliverLifeDispatch(request, now);
    }

    private SocialModel.DispatchObserver observer(SocialPolicyStore.Request request, Executor server,
                                                  BooleanSupplier worldActive, BooleanSupplier stillCurrent,
                                                  LongSupplier clock) {
        return new SocialModel.DispatchObserver() {
            @Override
            public boolean beforeSend(String provider, String model) throws IOException {
                if (!worldActive.getAsBoolean() || !stillCurrent.getAsBoolean()) return false;
                long now = clock.getAsLong();
                return now - request.startedAt() < SocialPolicyStore.RETRY_DELAY
                        && policy.beginLifeDispatch(request, now, provider, model);
            }

            @Override
            public void response(int status, SocialPolicyStore.Usage usage) {
                server.execute(() -> {
                    if (!worldActive.getAsBoolean()) return;
                    try {
                        policy.observeLifeResponse(request, status, usage);
                    } catch (IOException error) {
                        HuhuTalk.LOGGER.warn("Could not save persona HTTP evidence {}", request.id());
                    }
                });
            }
        };
    }

    public void forget(String maidId) {
        unavailable.keySet().removeIf(scope -> scope.maidId().equals(maidId));
    }

    private record ModelBackoff(String fingerprint, long until) {}
}
