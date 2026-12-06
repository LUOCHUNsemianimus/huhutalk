package com.huhutalk.debug;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.ReplyTarget;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Request;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

final class GroupPhoneSpaceSmartTimingScenario {
    static final String CHECK = "d01-space-smart-reply-timing";
    static final List<String> SHOTS = List.of("d01-smart-retry", "d01-auto-reply");
    private static final int FIRST = 5;
    private static final int INTERVAL = 3;

    private enum Phase { SETTINGS, PUBLISH, SMART, THREAD, SEND, REPLY, RESTORE, DONE }
    private record Queue(long at, long due, Set<?> candidates) {}
    private record ReplyGate(boolean commentAllowed, boolean replyAllowed, boolean coolingDown, boolean busy) {}
    private record Observation(GroupPhoneSpaceParticipationFixtureServer.Receipt disk,
                               List<Request> requests, Map<UUID, Long> callbacks, Queue queue, ReplyGate replyGate) {}

    private final GroupPhoneSpaceParticipationFixtureServer fixture;
    private final String body = "D01 SMART " + UUID.randomUUID();
    private final Map<UUID, Long> callbacks = new HashMap<>();
    private Phase phase = Phase.SETTINGS;
    private SpaceParticipationPayloads.Result originalMode;
    private SpaceInteractionTimingPayloads.Result originalTiming;
    private SpaceInteractionTimingPayloads.Result timing;
    private SpaceLikeSettingsPayloads.Result originalLikes;
    private CompletableFuture<?> settings;
    private CompletableFuture<S2CSpacePacket.Result> packet;
    private CompletableFuture<Observation> observation;
    private Post post;
    private Comment parent;
    private Comment incoming;
    private Queue queue;
    private Queue retryQueue;
    private ReplyGate initialReplyGate;
    private BiConsumer<Request, Reply> responseTrace;

    GroupPhoneSpaceSmartTimingScenario(GroupPhoneSpaceParticipationFixtureServer fixture) {
        this.fixture = fixture;
    }

    boolean tick(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        UUID owner = mc.player.getUUID();
        switch (phase) {
            case SETTINGS -> {
                if (settings == null) {
                    settings = configure(owner).thenCompose(ignored -> server.submit(() -> {
                        setTrace(server, true);
                        fixture.armSmart(body);
                        return true;
                    }));
                    return false;
                }
                if (!settings.isDone()) return false;
                settings.join();
                packet = SpaceClient.publish(SpaceClient.newDraft(), body, null);
                phase = Phase.PUBLISH;
            }
            case PUBLISH -> {
                if (!packet.isDone()) return false;
                if (!(packet.join() instanceof S2CSpacePacket.Published published)) {
                    throw new IllegalStateException("D01 SMART publish rejected: " + packet.join());
                }
                post = published.post();
                require(post.text().equals(body) && post.author().id().equals(owner.toString()), "D01 SMART publication mismatch");
                phase = Phase.SMART;
            }
            case SMART, REPLY -> {
                boolean reply = phase == Phase.REPLY;
                UUID reference = reply ? incoming.id() : post.id();
                if (observation == null) {
                    observation = server.submit(() -> observe(server, reference));
                    return false;
                }
                if (!observation.isDone()) return false;
                var seen = observation.join();
                observation = null;
                var calls = fixture.calls().stream().filter(call -> call.body().equals(body)).toList();
                int offset = reply ? 2 : 0;
                int expected = reply ? 1 : 2;
                var settled = seen.requests();
                if (queue == null) {
                    queue = seen.queue();
                    if (reply) {
                        initialReplyGate = seen.replyGate();
                        require(initialReplyGate.commentAllowed() && initialReplyGate.replyAllowed(),
                                "D01 target lacks comment or reply permission");
                    }
                    require(queue != null && settled.isEmpty() && calls.size() == offset,
                            "D01 initial queue was not observed before reservation: " + seen);
                    long created = reply ? incoming.createdAtMillis() : post.createdAtMillis();
                    require(queue.at() >= created && queue.due() == queue.at() + timing.firstSeconds() * 1000L,
                            "D01 server deadline differs from saved timing: " + queue);
                    require(reply ? queue.candidates().equals(Set.of(parent.author().id()))
                                    : queue.candidates().size() >= 2 && fixture.ids().containsAll(queue.candidates()),
                            "D01 unexpected queued candidates: " + queue);
                }
                require(calls.size() <= offset + expected && settled.size() <= expected
                                && seen.disk().plan().isEmpty() && seen.disk().likePlan().isEmpty(),
                        "D01 unexpected calls, reservations or engagement plan: " + seen);
                for (var request : settled) {
                    require(request.stage() == (reply ? Stage.SPACE_REPLY : Stage.SPACE_COMMENT)
                                    && request.scope().owner().equals(owner) && request.startedAt() >= queue.due()
                                    && queue.candidates().contains(request.scope().maidId()),
                            "D01 early or mismatched reservation: " + request);
                }
                for (int i = offset; i < calls.size(); i++) {
                    var call = calls.get(i);
                    require(call.receivedAt() >= queue.due() && queue.candidates().contains(call.maid())
                                    && call.model().equals("d02-" + call.maid()), "D01 early or mismatched HTTP request: " + call);
                }
                if (!reply && settled.size() == 1 && "silent".equals(settled.getFirst().result())
                        && seen.queue() != null) {
                    retryQueue = seen.queue();
                }
                if (!reply && settled.size() == 2) {
                    var skipped = seen.callbacks().get(settled.getFirst().id());
                    require(skipped != null && retryQueue != null
                                    && retryQueue.due() >= skipped + timing.intervalSeconds() * 1000L
                                    && settled.getLast().startedAt() >= retryQueue.due(),
                            "D01 retry reserved before the interval after SKIP handling");
                }
                var comments = seen.disk().comments();
                if (seen.disk().observedAt() < queue.due()) {
                    require(comments.size() == (reply ? 2 : 0) && seen.disk().likes().equals(
                            reply ? Set.of(parent.author().id()) : Set.of()), "D01 engagement written before due time");
                }
                if (settled.size() != expected || settled.stream().anyMatch(r -> r.status() == Status.RESERVED)) {
                    if (!reply) require(comments.isEmpty() && seen.disk().likes().isEmpty(), "D01 SKIP published engagement");
                    return false;
                }
                require(calls.size() == offset + expected, "D01 settlement has no matching HTTP request");
                for (int i = 0; i < expected; i++) {
                    var call = calls.get(offset + i);
                    var request = settled.get(i);
                    String result = reply ? "space_reply" : i == 0 ? "silent" : "space_comment";
                    require(request.status() == Status.SUCCEEDED && result.equals(request.result())
                                    && request.scope().maidId().equals(call.maid())
                                    && new SocialPolicyStore.Usage(15).equals(request.usage())
                                    && call.receivedAt() >= request.startedAt()
                                    && seen.callbacks().getOrDefault(request.id(), 0L) >= call.receivedAt(),
                            "D01 model and budget record mismatch: " + request);
                }
                var writer = calls.getLast();
                if (!reply) {
                    require(!writer.maid().equals(calls.getFirst().maid()) && comments.size() == 1,
                            "D01 SMART retry did not produce exactly one comment from a different maid");
                    parent = comments.getFirst();
                    verifyComment(parent, writer, body + " comment", null);
                } else {
                    require(comments.size() == 3 && comments.containsAll(List.of(parent, incoming))
                                    && writer.maid().equals(parent.author().id()),
                            "D01 unexpected reply thread: " + comments);
                    var child = comments.stream().filter(c -> !c.equals(parent) && !c.equals(incoming)).findFirst().orElseThrow();
                    verifyComment(child, writer, body + " reply", new ReplyTarget(incoming.id(), incoming.author()));
                    var context = fixture.replyContext();
                    require(context != null && incoming.id().toString().equals(
                                    context.getAsJsonObject("commentToAnswer").get("id").getAsString())
                                    && parent.id().toString().equals(
                                    context.getAsJsonObject("parentComment").get("id").getAsString()),
                            "D01 HTTP reply context did not contain the exact request and parent");
                }
                require(seen.disk().likes().equals(Set.of(parent.author().id())), "D01 duplicate or unexpected likes");
                var evidence = new java.util.LinkedHashMap<String, Object>();
                evidence.put("timing", timing);
                evidence.put("queue", queue);
                evidence.put("retryQueue", retryQueue);
                evidence.put("observation", seen);
                evidence.put("calls", calls);
                if (reply) evidence.put("initialReplyGate", initialReplyGate);
                capture(PhoneOverlay.getCurrentPage(), SHOTS.get(reply ? 1 : 0), evidence);
                queue = null;
                if (reply) {
                    settings = restore(owner).thenCompose(ignored -> server.submit(() -> {
                        setTrace(server, false);
                        return true;
                    }));
                    phase = Phase.RESTORE;
                } else {
                    packet = SpaceClient.comments(post.id(), 0, 16);
                    phase = Phase.THREAD;
                }
            }
            case THREAD -> {
                if (!packet.isDone()) return false;
                require(packet.join() instanceof S2CSpacePacket.Comments thread && thread.page().entries().contains(parent),
                        "D01 phone comment packet does not contain the SMART comment");
                packet = SpaceClient.comment(post.id(), SpaceClient.newDraft(), body + " question", parent.id());
                phase = Phase.SEND;
            }
            case SEND -> {
                if (!packet.isDone()) return false;
                if (!(packet.join() instanceof S2CSpacePacket.Commented accepted)) {
                    throw new IllegalStateException("D01 owner reply rejected: " + packet.join());
                }
                incoming = accepted.comment();
                require(incoming.replyTo().equals(new ReplyTarget(parent.id(), parent.author()))
                                && incoming.author().id().equals(owner.toString()) && incoming.text().equals(body + " question"),
                        "D01 owner reply receipt mismatch");
                phase = Phase.REPLY;
            }
            case RESTORE -> {
                if (!settings.isDone()) return false;
                settings.join();
                require(fixture.calls().stream().filter(call -> call.body().equals(body)).count() == 3,
                        "D01 extra model call during settings restoration");
                phase = Phase.DONE;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private Observation observe(MinecraftServer server, UUID reference) {
        try {
            return readObservation(server, reference);
        } catch (java.io.IOException | ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not read D01 server evidence", failure);
        }
    }

    private Observation readObservation(MinecraftServer server, UUID reference)
            throws java.io.IOException, ReflectiveOperationException {
        var disk = fixture.read(post);
        var requests = fixture.requests().stream().filter(r -> r.reference().equals(reference.toString()))
                .sorted(Comparator.comparingLong(Request::startedAt)).toList();
        Object state = state(server);
        var queued = field(state, "autoComments", Map.class);
        Queue queue = null;
        for (Object key : queued.keySet()) {
            var referenceMethod = method(key.getClass(), "reference");
            if (!reference.equals(referenceMethod.invoke(key))) continue;
            Object value = queued.get(key);
            queue = new Queue(field(value, "queuedAt", Long.class), field(value, "dueAt", Long.class),
                    Set.copyOf(field(value, "permissions", Map.class).keySet()));
        }
        ReplyGate gate = null;
        if (incoming != null) {
            var policy = SpaceService.socialPolicy(server);
            var scope = new SocialPolicyStore.Scope(UUID.fromString(incoming.author().id()), parent.author().id());
            var permissions = policy.effective(scope);
            gate = new ReplyGate(permissions.spaceComment(), permissions.spaceReply(),
                    policy.spaceReplyCoolingDown(scope, disk.observedAt()), fixture.replyBusy(server, scope.maidId()));
        }
        return new Observation(disk, requests, Map.copyOf(callbacks), queue, gate);
    }

    private static Object state(MinecraftServer server) throws ReflectiveOperationException {
        return method(SpaceService.class, "state", MinecraftServer.class).invoke(null, server);
    }

    private void setTrace(MinecraftServer server, boolean install) {
        try {
            updateTrace(server, install);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not update D01 response trace", failure);
        }
    }

    private void updateTrace(MinecraftServer server, boolean install) throws ReflectiveOperationException {
        Object state = state(server);
        var trace = state.getClass().getDeclaredField("spaceResponseTrace");
        trace.setAccessible(true);
        if (install) {
            require(trace.get(state) == null, "D01 response trace is already in use");
            responseTrace = (request, reply) -> callbacks.put(request.id(), System.currentTimeMillis());
            trace.set(state, responseTrace);
        } else {
            require(trace.get(state) == responseTrace, "D01 response trace changed");
            trace.set(state, null);
        }
    }

    private static void verifyComment(Comment comment, GroupPhoneSpaceParticipationFixtureServer.Call call,
                                      String text, ReplyTarget target) {
        require(comment.author().id().equals(call.maid()) && comment.text().equals(text)
                        && comment.createdAtMillis() >= call.receivedAt() && java.util.Objects.equals(comment.replyTo(), target),
                "D01 persisted model comment mismatch: " + comment);
    }

    private CompletableFuture<?> configure(UUID owner) {
        return mode(owner, SpaceParticipationPayloads.Action.READ, ParticipationMode.OFF, List.of())
                .thenCompose(result -> {
                    originalMode = result;
                    return timing(owner, false, 0, 0);
                }).thenCompose(result -> {
                    originalTiming = result;
                    return likes(owner, false, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
                }).thenCompose(result -> {
                    originalLikes = result;
                    return result.enabled() ? likes(owner, true, false, result.probability(), result.delaySeconds(), result.scope())
                            : CompletableFuture.completedFuture(result);
                }).thenCompose(result -> {
                    require(!result.enabled(), "D01 random likes still enabled");
                    return timing(owner, true, FIRST, INTERVAL);
                }).thenCompose(result -> timing(owner, false, 0, 0))
                .thenCompose(result -> {
                    timing = result;
                    require(result.firstSeconds() == FIRST && result.intervalSeconds() == INTERVAL, "D01 timing readback mismatch");
                    return mode(owner, SpaceParticipationPayloads.Action.SAVE, ParticipationMode.SMART, List.of());
                }).thenAccept(result -> require(result.settings().mode() == ParticipationMode.SMART, "D01 SMART save failed"));
    }

    private CompletableFuture<?> restore(UUID owner) {
        var previous = originalMode.settings();
        return mode(owner, SpaceParticipationPayloads.Action.SAVE, previous.mode(), previous.selected())
                .thenCompose(result -> {
                    require(result.settings().equals(previous), "D01 participation restoration failed");
                    return timing(owner, true, originalTiming.firstSeconds(), originalTiming.intervalSeconds());
                }).thenCompose(result -> {
                    require(result.firstSeconds() == originalTiming.firstSeconds()
                                    && result.intervalSeconds() == originalTiming.intervalSeconds(), "D01 timing restoration failed");
                    return likes(owner, originalLikes.enabled(), originalLikes.enabled(), originalLikes.probability(),
                            originalLikes.delaySeconds(), originalLikes.scope());
                }).thenAccept(result -> require(result.enabled() == originalLikes.enabled()
                        && result.probability() == originalLikes.probability() && result.scope() == originalLikes.scope()
                        && result.delaySeconds() == originalLikes.delaySeconds(), "D01 random like restoration failed"));
    }

    private static CompletableFuture<SpaceParticipationPayloads.Result> mode(UUID owner,
            SpaceParticipationPayloads.Action action, ParticipationMode mode, List<String> ids) {
        return SpaceClient.participation(action, mode, ids).thenApply(result -> {
            require(result.owner().equals(owner) && result.status() == SpaceParticipationPayloads.Status.OK,
                    "D01 participation request failed: " + result);
            return result;
        });
    }

    private static CompletableFuture<SpaceInteractionTimingPayloads.Result> timing(UUID owner, boolean save, int first, int interval) {
        return SpaceClient.interactionTiming(save, first, interval).thenApply(result -> {
            require(result.owner().equals(owner) && result.status() == SpaceInteractionTimingPayloads.Status.OK,
                    "D01 timing request failed: " + result);
            return result;
        });
    }

    private static CompletableFuture<SpaceLikeSettingsPayloads.Result> likes(UUID owner, boolean save, boolean enabled,
                                                                            int probability, int delay, int scope) {
        return SpaceClient.randomLikeSettings(save, enabled, probability, delay, scope).thenApply(result -> {
            require(result.owner().equals(owner) && result.status() == SpaceLikeSettingsPayloads.Status.OK,
                    "D01 likes request failed: " + result);
            return result;
        });
    }
}
