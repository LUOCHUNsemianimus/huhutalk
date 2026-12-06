package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupAutonomyPayloads.*;
import com.huhutalk.network.GroupChatPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueWaitPolicyScenario {
    static final String SAME = "group-high-wait-same-sponsor-runtime";
    static final String NEXT = "group-high-wait-explicit-successor-runtime";
    static final String LATE = "group-high-wait-late-receipt-runtime";
    static final String FORMAT = "group-high-wait-requester-feedback-runtime";
    static final String WORLD = "s02-group-text-world-actual";
    static final String WORLD_FAILURE = "s02-group-text-world-non-200";
    static final String LATE_WORLD = "s02-group-text-late-original-id";
    static final String FORMAT_NOTICE = "huhutalk.group.dialogue.high_format";
    private static final Usage FIXTURE_USAGE = new Usage(3L, 2L, 5L, null, null, null, null);
    private static final Gson JSON = new Gson();

    private record Post(UUID request, Message message) {}
    private record Snapshot(List<Post> posts, JsonObject cycle, List<Entry> ledger, SponsorStatus sponsor, boolean initialEligible,
                            SocialPolicyStore.WorldPolicy budget, int used,
                            Map<UUID, SocialPolicyStore.Request> worldRows) {}
    private enum Step { OPENING, POLICY, ANSWER, HOLD, SUCCESSOR_POLICY, SUCCESSOR, DONE }

    final UUID group;
    final String check;
    private final UUID create = UUID.randomUUID();
    private final UUID owner;
    private final UUID peer;
    private Actor maid;
    private UUID pausedMaidOwner;
    private final String marker;
    private final boolean successor;
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private final Map<String, Snapshot> worldEvidence = new LinkedHashMap<>();
    private SocialPolicyStore.WorldPolicy originalBudget;
    private Snapshot baseline;
    private int worldPhase;
    private int totalBaseline;
    private long quietSince;
    private Snapshot inFlight;
    private Snapshot beforeLateRelease;
    private Entry oldSettlement;
    private long peerChangedStart;
    private long peerChangedNotices;
    private long hostNoticeStart;
    private long peerNoticeStart;
    private long hostNotices;
    private long peerNotices;
    private final List<GroupDialogueHighContextScenario.Observation> http = new CopyOnWriteArrayList<>();
    private final List<Long> responseWrites = new CopyOnWriteArrayList<>();
    private final List<WaitPolicyResult> policies = new ArrayList<>();
    private final Map<UUID, GroupChatPayloads.Response> receipts = new LinkedHashMap<>();
    private final List<UUID> requests = new ArrayList<>();
    private CompletableFuture<Snapshot> sample;
    private CompletableFuture<Void> operation;
    private Snapshot waiting;
    private Snapshot latest;
    private Snapshot held;
    private SponsorStatus grant;
    private HighResult high;
    private long holdSince;
    private long heldNanos;
    private int holdHttp;
    private boolean hostPersonal;
    private boolean peerPersonal;
    private List<Message> hostBroadcast = List.of();
    private List<Message> peerBroadcast = List.of();
    private Step step = Step.OPENING;

    GroupDialogueWaitPolicyScenario(UUID owner, UUID peer, Actor maid, String check) {
        this.owner = owner;
        this.peer = peer;
        this.maid = maid;
        this.check = check;
        successor = NEXT.equals(check);
        marker = switch (check) {
            case SAME -> "FixtureWaitSponsor";
            case NEXT -> "FixtureWaitSuccessor";
            case LATE -> "FixtureWaitLate";
            case WORLD -> "FixtureS02World";
            case WORLD_FAILURE -> "FixtureS02Failure";
            case FORMAT -> "FixtureWaitFormat";
            default -> throw new IllegalArgumentException(check);
        };
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner + ":" + create).getBytes(StandardCharsets.UTF_8));
    }

    CompletableFuture<Void> start(MinecraftServer server) {
        return server.submit(() -> {
            try {
                var host = server.getPlayerList().getPlayer(owner);
                var sender = server.getPlayerList().getPlayer(peer);
                if (!SAME.equals(check)) {
                    var spawned = NightGroupVideoAcceptanceDriver.spawnMaid(host, host.blockPosition().west(2),
                            marker + "Maid");
                    var independent = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(spawned)));
                    require(!independent.equals(maid), "Successor maid must have a distinct stable ID");
                    maid = independent;
                }
                GroupChatService.handle(host, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                        null, 0, marker, List.of(Actor.player(peer), maid)));
                var original = GroupChatService.highBudget(host, new HighRequest(UUID.randomUUID(), group, null, null));
                high = GroupChatService.highBudget(host, new HighRequest(UUID.randomUUID(), group, original.snapshot(), true));
                require(high.canEdit() && high.snapshot().effective(), "High budget did not take effect");
                var path = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json");
                var config = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                var overrides = config.getAsJsonObject("groupOverrides");
                if (overrides == null) {
                    overrides = new JsonObject();
                    config.add("groupOverrides", overrides);
                }
                overrides.add(group.toString(), JSON.toJsonTree(new Scheduling(false, 0, 1)));
                Files.writeString(path, config.toString());
                var store = SpaceService.socialPolicy(server);
                originalBudget = store.world();
                long now = System.currentTimeMillis();
                store.setWorld(WORLD.equals(check) ? originalBudget.withBudget(0, false, true)
                        : WORLD_FAILURE.equals(check) ? originalBudget.withBudget(store.usedToday(now) + 1, false, false)
                        : originalBudget.withBudget(originalBudget.dailyLimit(), true, false));
                var payments = GroupChatScheduler.payments(server);
                hostPersonal = payments.hasPersonalDialoguePath(host, owner);
                peerPersonal = payments.hasPersonalDialoguePath(sender, peer);
                require(hostPersonal && peerPersonal, "Both players need a personal path");
                var before = payments.sponsorStatus(host, group, true);
                require(!before.enabled() && payments.configureSponsor(host, group, true, before.version(), 12),
                        "Could not enable original host sponsor");
                grant = payments.sponsorStatus(host, group, true);
                require(grant.enabled() && grant.own() && grant.dailyLimit() == 12 && grant.used() == 0,
                        "Unexpected initial sponsor grant");
                baseline = snapshot(server);
                worldEvidence.put("initial", baseline);
                return null;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    void open(DiamondCoopLocalPlayer client, NightGroupVideoMediaProbe hostMedia, NightGroupVideoMediaProbe peerMedia, int totalHttp) {
        totalBaseline = totalHttp;
        peerChangedStart = peerMedia.highChangedNotices();
        hostNoticeStart = hostMedia.highFormatNotices();
        peerNoticeStart = peerMedia.highFormatNotices();
        send(client, false, "Can we plan the garden path?");
        if (WORLD_FAILURE.equals(check)) worldPhase = 2;
    }

    private void send(DiamondCoopLocalPlayer client, boolean fromHost, String text) {
        UUID id = UUID.randomUUID();
        requests.add(id);
        var request = new GroupChatPayloads.Request(id, GroupChatPayloads.Action.SEND, group, 0,
                marker + " " + text, List.of());
        if (fromHost) PacketDistributor.sendToServer(request.payload());
        else client.sendPayload(request.payload());
    }

    private void sendExplicit(DiamondCoopLocalPlayer client) {
        UUID id = UUID.randomUUID();
        requests.add(id);
        client.sendPayload(new GroupChatPayloads.Request(id, GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, "@" + marker + "Maid Can you explain the garden path?", List.of(), null, null,
                List.of(new Mention(maid, 0))).payload());
    }

    private boolean worldScenario() {
        return WORLD.equals(check) || WORLD_FAILURE.equals(check);
    }

    boolean handles(JsonObject prompt) {
        return prompt.toString().contains(marker);
    }

    synchronized GroupDialogueHighContextScenario.Observation reply(String account, JsonObject prompt, long nanos) {
        int index = http.size();
        if (worldScenario()) {
            boolean judgment = WORLD_FAILURE.equals(check) || index == 1;
            boolean valid = (judgment ? "host" : "peer").equals(account)
                    && (judgment ? prompt.has("characters") : prompt.has("character"));
            var answer = new JsonObject();
            if (judgment) {
                var messages = prompt.getAsJsonArray("messages");
                if (valid) {
                    answer.addProperty("kind", "followup");
                    answer.addProperty("candidate", 0);
                    answer.addProperty("quote", messages.get(messages.size() - 1).getAsJsonObject().get("sequence").getAsLong());
                }
            } else {
                answer.addProperty("mode", "public");
                answer.addProperty("text", marker + " The path begins at the gate.");
                answer.addProperty("dialogueDecision", "end_v1");
            }
            var row = new GroupDialogueHighContextScenario.Observation(account, prompt, nanos,
                    !valid ? 400 : WORLD_FAILURE.equals(check) ? 503 : 200, answer);
            http.add(row);
            return row;
        }
        boolean judgment = index == 0 || (successor || LATE.equals(check)) && index == 2;
        boolean valid = "host".equals(account) && index < (successor || LATE.equals(check) ? 4 : FORMAT.equals(check) ? 2 : 3)
                && (judgment ? prompt.has("characters") : prompt.has("character"));
        var answer = new JsonObject();
        if (valid && judgment) {
            var messages = prompt.getAsJsonArray("messages");
            answer.addProperty("kind", successor && index == 2 ? "interject" : "followup");
            answer.addProperty("candidate", 0);
            answer.addProperty("quote", messages.get(messages.size() - 1).getAsJsonObject().get("sequence").getAsLong());
        } else if (valid) {
            answer.addProperty("mode", FORMAT.equals(check) ? "invalid" : "public");
            answer.addProperty("text", marker + (LATE.equals(check) ? (index == 1 ? " Use the old stone path." : " Use the updated wooden path.")
                    : index == 1 ? " Where should the path begin?"
                    : successor ? " Let's begin at the gate and follow the garden wall." : " Let's begin at the gate."));
            answer.addProperty("dialogueDecision", index == 1 ? "wait_for_player_v1" : "end_v1");
        }
        var observation = new GroupDialogueHighContextScenario.Observation(account, prompt, nanos, valid ? 200 : 400, answer);
        http.add(observation);
        return observation;
    }

    void awaitResponseRelease(GroupDialogueHighContextScenario.Observation observation) throws IOException {
        int index = successor ? 3 : LATE.equals(check) || WORLD.equals(check) ? 1 : WORLD_FAILURE.equals(check) ? 0 : -1;
        if (index < 0 || http.size() <= index || http.get(index) != observation || (!worldScenario() && observation.status() != 200)) return;
        try {
            release.get(12, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted WAIT response gate", failure);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new IOException("WAIT scenario did not release the observed REPLY", failure);
        }
    }

    void responseWritten() {
        responseWrites.add(System.nanoTime());
    }

    boolean tick(MinecraftServer server, DiamondCoopLocalPlayer client, NightGroupVideoMediaProbe hostMedia,
                 NightGroupVideoMediaProbe peerMedia, int totalHttp) {
        for (UUID id : requests) {
            var host = hostMedia.takeResponse(id);
            var remote = peerMedia.takeResponse(id);
            var receipt = host == null ? remote : host;
            if (receipt != null) {
                require((host == null || remote == null) && receipts.putIfAbsent(id, receipt) == null,
                        "Duplicate SEND receipt");
                if (WORLD.equals(check) && requests.size() >= 2 && id.equals(requests.get(1))) {
                    require(remote != null, "Paused explicit SEND receipt did not reach peer");
                }
            }
        }
        if (!worldScenario()) require(http.size() <= (successor || LATE.equals(check) ? 4 : FORMAT.equals(check) ? 2 : 3) && http.stream().allMatch(row -> row.status() == 200),
                "Unexpected WAIT supplier traffic");
        if (operation != null) {
            if (!operation.isDone()) return false;
            operation.join();
            operation = null;
        }
        if (sample == null) {
            sample = server.submit(() -> {
                try {
                    return snapshot(server);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
        }
        if (!sample.isDone()) return false;
        latest = sample.join();
        sample = null;
        hostBroadcast = broadcasts(hostMedia);
        peerBroadcast = broadcasts(peerMedia);
        if (worldScenario()) return tickWorld(server, client, totalHttp);
        if (LATE.equals(check) || FORMAT.equals(check)) return tickExtra(client, hostMedia, peerMedia);
        switch (step) {
            case OPENING -> {
                if (latest.posts().size() < 2 || !state("WAITING_FOR_PLAYER") || !received()) return false;
                verify(2, 2, 0);
                waiting = latest;
                policy(server, WaitPolicy.RESUME_SAME_SPONSOR, true);
                step = Step.POLICY;
            }
            case POLICY -> {
                holdHttp = totalHttp;
                send(client, successor, "At the gate.");
                step = successor ? Step.HOLD : Step.ANSWER;
            }
            case HOLD -> {
                require(http.size() == 2 && totalHttp == holdHttp && latest.cycle().equals(waiting.cycle())
                                && latest.ledger().equals(waiting.ledger()) && latest.sponsor().equals(waiting.sponsor())
                                && latest.posts().size() <= 3,
                        "Wrong player disturbed the paid WAIT");
                if (latest.posts().size() < 3 || !received()) return false;
                verify(3, 2, 0);
                held = latest;
                if (holdSince == 0) holdSince = System.nanoTime();
                heldNanos = System.nanoTime() - holdSince;
                if (heldNanos < 16_000_000_000L || !latest.initialEligible()) return false;
                policy(server, WaitPolicy.START_NEW_TOPIC, false);
                step = Step.SUCCESSOR_POLICY;
            }
            case SUCCESSOR_POLICY -> {
                require(totalHttp == holdHttp && latest.cycle().equals(waiting.cycle()),
                        "Policy edit alone disturbed WAIT");
                require(latest.initialEligible(), "Successor maid lost initial eligibility before SEND");
                send(client, false, "Can we plan a new path to the gate?");
                step = Step.SUCCESSOR;
            }
            case ANSWER, SUCCESSOR -> {
                if (successor && inFlight == null && http.size() == 4 && latest.posts().size() == 4 && received()) {
                    if (!captureInFlight(3, 4)) return false;
                    require(latest.ledger().containsAll(waiting.ledger()) && state("CONTINUING")
                                    && !latest.cycle().get("id").equals(waiting.cycle().get("id")),
                            "Successor did not bind its first REPLY while retaining the WAIT settlements");
                    release.complete(null);
                    return false;
                }
                int count = successor ? 5 : 4;
                if (responseWrites.size() < (successor ? 4 : 3) || latest.posts().size() < count || !state("ENDED") || !received()) return false;
                verify(count, successor ? 4 : 3, successor ? 3 : 0);
                require(latest.ledger().containsAll(waiting.ledger())
                                && latest.cycle().get("id").equals(waiting.cycle().get("id")) != successor,
                        "Cycle identity or original settlements changed unexpectedly");
                if (!successor) {
                    require(latest.ledger().stream().filter(entry -> !waiting.ledger().contains(entry))
                                    .allMatch(entry -> entry.stage() == Stage.REPLY && entry.event().sequence() == message(2).sequence()),
                            "Continuation added an unexpected payment");
                    var prompt = http.get(2).prompt();
                    require(prompt.get("waitingQuestionSequence").getAsLong() == message(1).sequence()
                                    && List.of(message(0), message(1), message(2)).stream().allMatch(row -> includes(prompt, row)),
                            "Continuation prompt lost the WAIT history");
                } else {
                    require(includes(http.get(2).prompt(), message(3)), "Judgment lost the successor input");
                    var full = http.get(3).answer().get("text").getAsString();
                    require(full.codePointCount(0, full.length()) > 18 && full.equals(message(4).text())
                                    && latest.cycle().get("id").equals(inFlight.cycle().get("id"))
                                    && latest.posts().get(4).request().equals(settled(boundReply(inFlight)).requestId()),
                            "Successor did not publish the full bound reply");
                }
                step = Step.DONE;
                return true;
            }
            case DONE -> { return true; }
        }
        return false;
    }

    private boolean captureInFlight(int anchor, int paid) {
        if (!state("CONTINUING") || latest.ledger().size() != paid) return false;
        var source = message(anchor);
        var reply = boundReply(latest);
        if (reply.submittedAt() == null) return false;
        var event = UUID.nameUUIDFromBytes((group + ":public-mentions:" + source.sequence()).getBytes(StandardCharsets.UTF_8));
        require(reply.status() == Status.UNKNOWN && reply.failure() == Failure.OUTCOME_UNKNOWN
                        && reply.settledAt() == null
                        && reply.event().source() == Source.GROUP_MESSAGE && reply.event().sequence() == source.sequence()
                        && latest.cycle().get("triggerSequence").getAsLong() == source.sequence()
                        && event.toString().equals(latest.cycle().getAsJsonObject("trigger").get("id").getAsString())
                        && reply.requestId().toString().equals(latest.cycle().get("replyRequest").getAsString())
                        && peer.equals(reply.requester()) && owner.equals(reply.payer())
                        && reply.payerType() == PayerType.SPONSOR && reply.trigger() == Trigger.CONTEXT
                        && maid.id().equals(reply.maid()) && reply.authorizationVersion() == grant.version()
                        && latest.ledger().stream().anyMatch(row -> row.stage() == Stage.JUDGMENT
                                && row.event().equals(reply.event()) && row.status() == Status.SUCCEEDED),
                "In-flight REPLY did not match the cycle, source, judgment and sponsor");
        if (LATE.equals(check)) {
            var row = latest.worldRows().get(reply.operationId());
            require(row != null && row.dispatch().state() == SocialPolicyStore.DispatchState.UNKNOWN,
                    "Old REPLY has no original dispatched world receipt");
        }
        inFlight = latest;
        return true;
    }

    private Entry boundReply(Snapshot snapshot) {
        var operationId = snapshot.cycle().get("paymentOperation").getAsString();
        return snapshot.ledger().stream().filter(row -> row.stage() == Stage.REPLY
                && operationId.equals(row.operationId().toString())).findFirst().orElseThrow();
    }

    private Entry settled(Entry original) {
        var entry = latest.ledger().stream().filter(row -> row.operationId().equals(original.operationId()))
                .findFirst().orElseThrow();
        require(entry.requestId().equals(original.requestId()) && entry.stage() == original.stage()
                        && entry.payer().equals(original.payer()) && entry.event().equals(original.event())
                        && entry.requester().equals(original.requester()) && entry.payerType() == original.payerType()
                        && entry.submittedAt().equals(original.submittedAt()) && entry.settledAt() != null
                        && entry.status() == Status.SUCCEEDED && FIXTURE_USAGE.equals(entry.usage()),
                "Observed REPLY receipt did not settle the original operation with measured usage");
        return entry;
    }

    private boolean tickExtra(DiamondCoopLocalPlayer client, NightGroupVideoMediaProbe hostMedia,
                              NightGroupVideoMediaProbe peerMedia) {
        if (FORMAT.equals(check)) {
            hostNotices = hostMedia.highFormatNotices() - hostNoticeStart;
            peerNotices = peerMedia.highFormatNotices() - peerNoticeStart;
            require(hostNotices == 0 && peerNotices <= 1 && latest.posts().size() == 1,
                    "Format feedback leaked, repeated, or produced a persisted reply");
            if (responseWrites.size() != 2 || peerNotices != 1 || !received() || state("CONTINUING") || latest.sponsor().reserved() != 0) return false;
            verifyExtraPayments(2);
            require(latest.ledger().stream().allMatch(row -> row.event().sequence() == message(0).sequence()
                            && peer.equals(row.requester()))
                            && latest.ledger().stream().map(Entry::stage).distinct().count() == 2,
                    "Format charges do not match the requester and original stages");
            step = Step.DONE;
            return true;
        }
        if (inFlight == null) {
            if (http.size() != 2 || latest.posts().size() != 1 || !received() || !captureInFlight(0, 2)) return false;
            send(client, true, "Please use wood for the new garden path.");
            return false;
        }
        if (beforeLateRelease == null) {
            if (latest.posts().size() != 2 || !received()) return false;
            require(http.size() == 2 && latest.ledger().equals(inFlight.ledger())
                            && message(1).sender().equals(Actor.player(owner)),
                    "Updated client SEND was not stored with the old HTTP still pending");
            beforeLateRelease = latest;
            release.complete(null);
            return false;
        }
        if (oldSettlement == null) {
            var original = boundReply(inFlight);
            var world = latest.worldRows().get(original.operationId());
            if (world == null || world.status() == SocialPolicyStore.Status.RESERVED
                    || latest.ledger().stream().noneMatch(row ->
                            row.operationId().equals(original.operationId()) && row.settledAt() != null)) return false;
            oldSettlement = settled(original);
            verifyWorldReceipt(oldSettlement, 200);
            worldEvidence.put("oldSettled", latest);
        }
        peerChangedNotices = peerMedia.highChangedNotices() - peerChangedStart;
        if (requests.size() == 2) {
            if (oldSettlement == null || peerChangedNotices == 0) return false;
            require(peerChangedNotices == 1 && http.size() == 2 && latest.posts().equals(beforeLateRelease.posts()),
                    "Old reply was not discarded before the next CONTEXT submission");
            if (!latest.initialEligible()) return false;
            worldEvidence.put("lateCandidateEligible", latest);
            send(client, true, "Please confirm the updated wooden path.");
            return false;
        }
        if (responseWrites.size() != 4 || latest.posts().size() < 4 || !state("ENDED") || !received()) return false;
        verifyExtraPayments(4);
        require(latest.worldRows().get(oldSettlement.operationId())
                        .equals(worldEvidence.get("oldSettled").worldRows().get(oldSettlement.operationId())),
                "Later input changed the settled old world receipt");
        var updated = latest.ledger().stream().filter(row -> row.event().sequence() == message(2).sequence()).toList();
        require(latest.posts().size() == 4 && latest.posts().subList(0, 2).equals(beforeLateRelease.posts())
                        && latest.ledger().contains(oldSettlement) && updated.size() == 2
                        && updated.stream().allMatch(row -> owner.equals(row.requester())
                                && !oldSettlement.requestId().equals(row.requestId()))
                        && updated.stream().anyMatch(row -> row.stage() == Stage.JUDGMENT)
                        && updated.stream().anyMatch(row -> row.stage() == Stage.REPLY
                                && latest.posts().get(3).request().equals(row.requestId()))
                        && message(3).sender().equals(maid)
                        && includes(http.get(2).prompt(), message(1)) && includes(http.get(3).prompt(), message(1))
                        && includes(http.get(2).prompt(), message(2)) && includes(http.get(3).prompt(), message(2))
                        && message(3).text().equals(http.get(3).answer().get("text").getAsString())
                        && !message(3).text().equals(http.get(1).answer().get("text").getAsString())
                        && !latest.cycle().get("id").equals(inFlight.cycle().get("id")),
                "New input did not complete with its own task, receipt and body");
        updated.forEach(entry -> verifyWorldReceipt(entry, 200));
        step = Step.DONE;
        return true;
    }

    private void verifyWorldReceipt(Entry payment, int status) {
        var row = latest.worldRows().get(payment.operationId());
        boolean success = status == 200;
        require(row != null && row.id().equals(payment.operationId())
                        && row.stage() == (payment.stage() == Stage.JUDGMENT ? SocialPolicyStore.Stage.GROUP_JUDGMENT
                                : SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY)
                        && row.reference().startsWith(group + "/")
                        && row.dispatch().state() == SocialPolicyStore.DispatchState.RESPONDED
                        && Integer.valueOf(status).equals(row.dispatch().httpStatus())
                        && row.status() == (success ? SocialPolicyStore.Status.SUCCEEDED : SocialPolicyStore.Status.FAILED)
                        && row.usageStatus() == (success ? SocialPolicyStore.UsageStatus.REPORTED : SocialPolicyStore.UsageStatus.UNKNOWN)
                        && (success ? new SocialPolicyStore.Usage(5).equals(row.usage()) : row.usage() == null),
                "World receipt does not match the original operation, HTTP status and usage");
    }

    private boolean tickWorld(MinecraftServer server, DiamondCoopLocalPlayer client, int totalHttp) {
        int expectedHttp = worldPhase + (WORLD_FAILURE.equals(check) ? -1 : 0);
        require(totalHttp - totalBaseline <= expectedHttp && http.size() <= expectedHttp,
                "Unexpected extra HTTP in world accounting scenario");
        if (worldPhase < 2) {
            require(latest.budget().budgetPaused() && latest.used() == baseline.used() && latest.worldRows().isEmpty()
                            && latest.ledger().size() <= worldPhase,
                    "Paused world generated a world charge or unexpected payment");
            if (latest.posts().size() != (worldPhase == 0 ? 1 : 3) || !received()) return false;
            if (worldPhase == 1) {
                if (responseWrites.size() != 1 || latest.ledger().size() != 1) return false;
                var payment = latest.ledger().getFirst();
                if (payment.settledAt() == null) return false;
                require(payment.stage() == Stage.REPLY && payment.trigger() == Trigger.EXPLICIT
                                && payment.payerType() == PayerType.PERSONAL && peer.equals(payment.payer())
                                && peer.equals(payment.requester()) && message(1).sender().equals(Actor.player(peer))
                                && payment.event().sequence() == message(1).sequence() && payment.submittedAt() != null
                                && payment.status() == Status.SUCCEEDED && FIXTURE_USAGE.equals(payment.usage())
                                && "peer".equals(http.getFirst().account()) && http.getFirst().status() == 200
                                && latest.posts().get(2).request().equals(payment.requestId())
                                && message(2).sender().equals(maid)
                                && message(2).text().equals(http.getFirst().answer().get("text").getAsString()),
                        "Explicit personal reply did not succeed and bill under pause");
            }
            if (!quiet()) return false;
            worldEvidence.put(worldPhase == 0 ? "pausedContext" : "pausedPersonal", latest);
            if (worldPhase++ == 0) {
                sendExplicit(client);
            } else {
                operation = server.submit(() -> {
                    try {
                        var store = SpaceService.socialPolicy(server);
                        var before = store.world();
                        store.setWorld(before.withBudget(store.usedToday(System.currentTimeMillis()) + 1, false, false));
                        baseline = snapshot(server);
                        worldEvidence.put("beforeLastSlot", baseline);
                        return null;
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
            }
            return false;
        }
        if (WORLD.equals(check) && requests.size() == 2) {
            if (!latest.initialEligible()) return false;
            worldEvidence.put("lastSlotCandidateEligible", latest);
            send(client, false, "Can we plan another garden path?");
            return false;
        }
        int posts = WORLD.equals(check) ? 4 : 1;
        int status = WORLD.equals(check) ? 200 : 503;
        require(latest.posts().size() <= posts && latest.ledger().size() <= expectedHttp,
                "Last world slot allowed an extra reply or payment");
        if (latest.posts().size() != posts || !received() || http.size() != expectedHttp
                || latest.ledger().size() != expectedHttp) return false;
        var payment = latest.ledger().stream().filter(row -> row.stage() == Stage.JUDGMENT).findFirst().orElseThrow();
        var world = latest.worldRows().get(payment.operationId());
        if (!release.isDone()) {
            if (payment.submittedAt() == null || world == null || world.dispatch().state() != SocialPolicyStore.DispatchState.UNKNOWN) return false;
            require(payment.status() == Status.UNKNOWN && payment.settledAt() == null
                            && world.status() == SocialPolicyStore.Status.RESERVED && baseline.used() + 1 == latest.used()
                            && latest.used() == latest.budget().dailyLimit() && latest.worldRows().size() == 1,
                    "Final world slot was not held by the observed HTTP judgment");
            worldEvidence.put("lastSlotInFlight", latest);
            release.complete(null);
            return false;
        }
        if (responseWrites.size() != expectedHttp || payment.settledAt() == null || world == null
                || world.status() == SocialPolicyStore.Status.RESERVED) return false;
        require(payment.trigger() == Trigger.CONTEXT && payment.payerType() == PayerType.SPONSOR
                        && owner.equals(payment.payer()) && peer.equals(payment.requester())
                        && payment.event().sequence() == message(posts - 1).sequence()
                        && payment.submittedAt() != null && http.getLast().status() == status
                        && (status == 200 ? payment.status() == Status.SUCCEEDED && FIXTURE_USAGE.equals(payment.usage())
                                : payment.status() == Status.FAILED && payment.failure() == Failure.PROVIDER_FAILURE
                                        && (payment.usage() == null || payment.usage().totalTokens() == null))
                        && latest.worldRows().size() == 1 && !latest.budget().unlimited() && !latest.budget().budgetPaused()
                        && baseline.used() + 1 == latest.used() && latest.used() == latest.budget().dailyLimit(),
                "Automatic judgment did not consume and settle the final world slot");
        verifyWorldReceipt(payment, status);
        if (!quiet()) return false;
        worldEvidence.put("lastSlot", latest);
        step = Step.DONE;
        return true;
    }

    private boolean quiet() {
        long now = System.nanoTime();
        if (quietSince == 0) quietSince = now;
        if (now - quietSince < 4_000_000_000L) return false;
        quietSince = 0;
        return true;
    }

    private void verifyExtraPayments(int count) {
        require(http.size() == count && latest.ledger().size() == count
                        && latest.ledger().stream().map(Entry::operationId).distinct().count() == count
                        && latest.ledger().stream().allMatch(row -> owner.equals(row.payer())
                                && row.trigger() == Trigger.CONTEXT && row.event().source() == Source.GROUP_MESSAGE
                                && row.payerType() == PayerType.SPONSOR && row.authorizationVersion() == grant.version()
                                && row.status() == Status.SUCCEEDED && row.submittedAt() != null
                                && row.settledAt() != null && FIXTURE_USAGE.equals(row.usage()))
                        && latest.sponsor().reserved() == 0
                        && latest.sponsor().used() == latest.ledger().stream().mapToInt(Entry::units).sum(),
                "Unexpected supplier calls or paid stages");
    }

    private void policy(MinecraftServer server, WaitPolicy target, boolean checkPeer) {
        operation = server.submit(() -> {
            var host = server.getPlayerList().getPlayer(owner);
            var other = server.getPlayerList().getPlayer(peer);
            var before = GroupChatService.waitPolicy(host, new WaitPolicyRequest(UUID.randomUUID(), group, null, null));
            policies.add(before);
            long version = before.snapshot().version();
            if (checkPeer) {
                var reject = GroupChatService.waitPolicy(other,
                        new WaitPolicyRequest(UUID.randomUUID(), group, version, target));
                policies.add(reject);
                require(!reject.canEdit() && reject.status() != GroupChatPayloads.Status.OK,
                        "Peer was allowed to write the WAIT policy");
            }
            var changed = GroupChatService.waitPolicy(host, new WaitPolicyRequest(UUID.randomUUID(), group, version, target));
            policies.add(changed);
            require(changed.canEdit() && changed.snapshot().policy() == target
                            && changed.snapshot().version() == version + 1, "Owner WAIT CAS failed");
            return null;
        });
    }

    private Snapshot snapshot(MinecraftServer server) throws IOException {
        var root = server.getWorldPath(LevelResource.ROOT);
        var doc = JsonParser.parseString(Files.readString(root.resolve("huhutalk_group_chat").resolve(group + ".json")))
                .getAsJsonObject();
        var payments = GroupChatScheduler.payments(server);
        if (WORLD.equals(check) && pausedMaidOwner == null) {
            var persisted = JSON.fromJson(doc.getAsJsonObject("group"), Group.class);
            var member = persisted.member(maid);
            require(member != null && owner.equals(member.owner()) && !peer.equals(member.owner())
                            && persisted.member(Actor.player(peer)) != null,
                    "Paused explicit sender must be a group member distinct from the maid owner");
            pausedMaidOwner = member.owner();
        }
        var posts = doc.getAsJsonArray("entries").asList().stream().map(row -> JSON.fromJson(row, Post.class)).toList();
        var host = server.getPlayerList().getPlayer(owner);
        boolean initialEligible = successor && (step == Step.HOLD || step == Step.SUCCESSOR_POLICY)
                && GroupChatService.idleParticipation(host, group, null).eligible().contains(maid.id());
        boolean waitingForLateCandidate = LATE.equals(check) && oldSettlement != null && requests.size() == 2;
        if (waitingForLateCandidate || (WORLD.equals(check) && worldPhase == 2 && requests.size() == 2)) {
            // The first CONTEXT judgment uses GROUP_AUTONOMOUS_REPLY with the full maid cooldown.
            initialEligible = GroupChatService.readOrdinaryParticipation(host, group).eligible().contains(maid.id());
        }
        var ledger = payments.ledger().stream().filter(row -> group.equals(row.group())).toList();
        var store = SpaceService.socialPolicy(server);
        var worldRows = new LinkedHashMap<UUID, SocialPolicyStore.Request>();
        var policy = JsonParser.parseString(Files.readString(root.resolve("huhutalk_social/policy.json"))).getAsJsonObject();
        for (var value : policy.getAsJsonObject("requests").asMap().values()) {
            var row = value.getAsJsonObject();
            if (row.get("reference").getAsString().startsWith(group + "/")
                    || (row.has("groupScope") && group.toString().equals(
                            row.getAsJsonObject("groupScope").get("groupId").getAsString()))) {
                var receipt = JSON.fromJson(row, SocialPolicyStore.Request.class);
                worldRows.put(receipt.id(), receipt);
            }
        }
        return new Snapshot(posts, doc.getAsJsonObject("cycle"), ledger,
                payments.sponsorStatus(host, group, true), initialEligible,
                store.world(), store.usedToday(System.currentTimeMillis()), Map.copyOf(worldRows));
    }

    private List<Message> broadcasts(NightGroupVideoMediaProbe media) {
        return media.groupMessages().stream().filter(message -> message.text().startsWith(marker) || message.text().startsWith("@" + marker + "Maid ")).toList();
    }

    private boolean received() {
        var messages = latest.posts().stream().map(Post::message).toList();
        return hostBroadcast.equals(messages.stream().filter(row -> !row.sender().equals(Actor.player(owner))).toList())
                && peerBroadcast.equals(messages.stream().filter(row -> !row.sender().equals(Actor.player(peer))).toList())
                && requests.stream().allMatch(id -> receipts.containsKey(id) && latest.posts().stream()
                        .anyMatch(post -> post.request().equals(id) && receipts.get(id).messages().equals(List.of(post.message()))));
    }

    private boolean state(String state) {
        return latest.cycle() != null && state.equals(latest.cycle().get("state").getAsString());
    }

    private Message message(int index) {
        return latest.posts().get(index).message();
    }

    private static boolean includes(JsonObject prompt, Message row) {
        return prompt.getAsJsonArray("messages").asList().stream().map(item -> item.getAsJsonObject())
                .anyMatch(item -> item.get("sequence").getAsLong() == row.sequence()
                        && item.get("text").getAsString().equals(row.text()));
    }

    private void verify(int posts, int paid, int anchor) {
        require(latest.posts().size() == posts && latest.ledger().size() == paid && http.size() == paid
                        && latest.sponsor().version() == grant.version() && latest.sponsor().used() == latest.ledger().stream().mapToInt(Entry::units).sum()
                        && latest.sponsor().reserved() == 0, "Unexpected rows or sponsor usage");
        long through = posts == 3 ? message(1).sequence() : message(posts - 1).sequence();
        require("high-profile".equals(latest.cycle().get("profile").getAsString())
                        && latest.cycle().get("triggerSequence").getAsLong() == message(paid == 3 ? 2 : anchor).sequence()
                        && latest.cycle().get("committedThrough").getAsLong() == through,
                "Cycle anchor or committed waterline is incorrect");
        for (int index = 0; index < posts; index++) {
            var row = message(index);
            if (row.sender().equals(maid)) continue;
            require(row.sender().equals(Actor.player(successor && index == 2 ? owner : peer))
                            && row.quote() == null, "Unexpected SEND sender or player quote");
        }
        var original = latest.ledger().getFirst();
        require(latest.ledger().stream().map(Entry::operationId).distinct().count() == paid, "Duplicate payment operation");
        for (var entry : latest.ledger()) {
            long sequence = entry.event().sequence();
            require(entry.trigger() == Trigger.CONTEXT && entry.event().source() == Source.GROUP_MESSAGE
                            && (sequence == message(0).sequence() || paid > 2 && sequence == message(paid == 3 ? 2 : anchor).sequence())
                            && entry.call() == null && peer.equals(entry.requester())
                            && owner.equals(entry.payer()) && entry.payerType() == PayerType.SPONSOR
                            && entry.authorizationVersion() == grant.version() && entry.llmVersion() == original.llmVersion()
                            && entry.provider().equals(original.provider()) && entry.status() == Status.SUCCEEDED
                            && entry.submittedAt() != null && entry.settledAt() != null
                            && new Usage(3L, 2L, 5L, null, null, null, null).equals(entry.usage()),
                    "Operation was not submitted and settled on the expected grant");
            if (entry.stage() == Stage.REPLY) {
                require(maid.id().equals(entry.maid()) && latest.posts().stream()
                                .anyMatch(post -> post.request().equals(entry.requestId()) && post.message().sender().equals(maid)),
                        "Paid reply did not match a persisted maid post");
            }
        }
        for (int index : anchor == 0 ? List.of(0) : List.of(0, anchor)) {
            var entries = latest.ledger().stream().filter(entry -> entry.event().sequence() == message(index).sequence()).toList();
            require(entries.stream().filter(entry -> entry.stage() == Stage.JUDGMENT).count() == 1
                            && entries.stream().filter(entry -> entry.stage() == Stage.REPLY).count()
                                    == 1, "Incorrect paid stages for anchor");
        }
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("maid", maid);
        if (WORLD.equals(check)) {
            result.put("pausedMaidOwner", pausedMaidOwner);
            result.put("pausedExplicitSender", peer);
        }
        result.put("step", step);
        result.put("originalBudget", originalBudget);
        result.put("baseline", baseline);
        result.put("worldPhases", Map.copyOf(worldEvidence));
        result.put("totalHttpAtOpen", totalBaseline);
        result.put("hostPersonal", hostPersonal);
        result.put("peerPersonal", peerPersonal);
        result.put("highBudget", high);
        result.put("grant", grant);
        result.put("policies", List.copyOf(policies));
        result.put("http", List.copyOf(http));
        result.put("responseWriteNanos", List.copyOf(responseWrites));
        result.put("waiting", waiting);
        result.put("held", held);
        result.put("heldNanos", heldNanos);
        result.put("latest", latest);
        result.put("inFlight", inFlight);
        result.put("beforeLateRelease", beforeLateRelease);
        result.put("oldSettlement", oldSettlement);
        result.put("hostFormatNoticeDelta", hostNotices);
        result.put("peerFormatNoticeDelta", peerNotices);
        result.put("peerChangedNoticeDelta", peerChangedNotices);
        result.put("receipts", Map.copyOf(receipts));
        result.put("hostBroadcast", hostBroadcast);
        result.put("peerBroadcast", peerBroadcast);
        return result;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
