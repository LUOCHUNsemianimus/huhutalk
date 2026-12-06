package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.AutonomySource;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueCreateGreetingScenario {
    static final String CHECK = "group-create-ordered-greeting-runtime";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureCreateElm", "FixtureCreateIris");
    private static final List<String> LINES = List.of("Hello, I brought a violet lantern.",
            "Hello, let us hang your violet lantern by the door.");
    private static final int LIMIT = 8;

    private enum Phase { CANDIDATES, ON, OFF, SETTINGS, EARLY_REPLAY, QUIET, READ_OFF, ENABLE_OFF,
        READ_ON, ENABLE_ON, GREETINGS, LATE_REPLAY, OBSERVE }
    record Snapshot(JsonObject document, List<Message> posts, List<Entry> ledger,
                    GroupPaymentService.SponsorStatus sponsor) {}
    record Pair(Snapshot on, Snapshot off) {}
    record Model(String account, String instruction, JsonObject body, JsonObject prompt, int status,
                 JsonObject answer, long receivedNanos, Snapshot bound) {}
    private record Trace(String action, long nanos, int tick, Object payload) {}

    final UUID group;
    private final UUID offGroup;
    private final UUID host;
    private final UUID peer;
    private final UUID onId = UUID.randomUUID();
    private final UUID offId = UUID.randomUUID();
    private final UUID wave;
    private final List<Trace> trace = new ArrayList<>();
    private final List<Model> model = new CopyOnWriteArrayList<>();
    private final Map<UUID, GroupAutonomyPayloads.Result> settings = new ConcurrentHashMap<>();
    private final Map<UUID, GroupDialoguePaymentPayloads.Receipt> payments = new ConcurrentHashMap<>();
    private final GroupChatPayloads.Request candidates = new GroupChatPayloads.Request(UUID.randomUUID(),
            GroupChatPayloads.Action.CANDIDATES, null, 0, "", List.of());
    private List<Actor> maids;
    private List<String> names;
    private GroupChatPayloads.Request onRequest;
    private GroupChatPayloads.Request offRequest;
    private GroupChatPayloads.Response onAck;
    private GroupChatPayloads.Response offAck;
    private GroupAutonomyPayloads.Request onSettings;
    private GroupAutonomyPayloads.Request offSettings;
    private GroupDialoguePaymentPayloads.Request payment;
    private long counter;
    private Phase phase = Phase.CANDIDATES;
    private long sentAt;
    private int sentTick;
    private long quietUntil;
    private CompletableFuture<Pair> sample;
    private Pair initial;
    private Pair beforeSponsor;
    private Pair settled;
    private Pair finalState;
    private Snapshot offSponsored;
    private volatile Snapshot beforeRestart;
    private volatile Snapshot afterRestart;
    private volatile RuntimeException restartFailure;
    private volatile long restartNanos;
    private List<Message> hostPosts;
    private List<Message> peerPosts;

    GroupDialogueCreateGreetingScenario(UUID host, UUID peer) {
        this.host = host;
        this.peer = peer;
        group = GroupDialogueGreetingScenario.id("huhutalk:group:" + host + ":" + onId);
        offGroup = GroupDialogueGreetingScenario.id("huhutalk:group:" + host + ":" + offId);
        wave = GroupDialogueGreetingScenario.id("huhutalk:create-greeting:" + group + ":" + host + ":" + onId);
    }

    void prepare(MinecraftServer server) {
        var owner = server.getPlayerList().getPlayer(host);
        var actors = new ArrayList<Actor>();
        for (String name : NAMES) {
            var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                    owner.blockPosition().east(4).south(actors.size()), name);
            actors.add(Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
        }
        maids = List.copyOf(actors);
    }

    void start(MinecraftServer server) {
        send(server, candidates);
    }

    void receive(CustomPacketPayload payload) {
        if (payload instanceof GroupAutonomyPayloads.Result result) settings.put(result.id(), result);
        if (payload instanceof GroupDialoguePaymentPayloads.BudgetReceipt packet) {
            var receipt = packet.receipt();
            payments.put(receipt.exchange(), receipt);
        }
    }

    private void send(MinecraftServer server, CustomPacketPayload payload) {
        sentAt = System.nanoTime();
        sentTick = server.getTickCount();
        trace.add(new Trace("C2S", sentAt, sentTick, payload));
        PacketDistributor.sendToServer(payload);
    }

    private void received(MinecraftServer server, Object payload) {
        trace.add(new Trace("S2C", System.nanoTime(), server.getTickCount(), payload));
    }

    private boolean spaced(MinecraftServer server) {
        return System.nanoTime() - sentAt >= 150_000_000L && server.getTickCount() != sentTick;
    }

    private void sendOn(MinecraftServer server) {
        send(server, new GroupAutonomyPayloads.CreateGreetingRequest(onRequest));
    }

    private void verifyAck(GroupChatPayloads.Response ack, UUID expectedGroup) {
        var selected = new ArrayList<>(List.of(Actor.player(host), Actor.player(peer)));
        selected.addAll(maids);
        require(ack.status() == GroupChatPayloads.Status.OK && ack.groups().size() == 1
                        && ack.groups().getFirst().id().equals(expectedGroup)
                        && ack.groups().getFirst().members().stream().map(member -> member.actor()).toList().equals(selected),
                "Unexpected CREATE acknowledgment");
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe owner, NightGroupVideoMediaProbe follower, int http) {
        if (restartFailure != null) throw restartFailure;
        require(http <= 2 && model.stream().allMatch(row -> row.status() == 200), "Unexpected model traffic");
        if (phase.ordinal() < Phase.ENABLE_ON.ordinal()) require(http == 0, "HTTP before on-group sponsorship");
        switch (phase) {
            case CANDIDATES -> {
                var ack = owner.takeResponse(candidates.id());
                if (ack == null) return false;
                received(server, ack);
                require(ack.status() == GroupChatPayloads.Status.OK
                        && ack.candidates().stream().anyMatch(member -> member.actor().equals(Actor.player(peer))),
                        "Live peer missing from CREATE candidates");
                var owned = ack.candidates().stream().filter(member -> maids.contains(member.actor())).toList();
                require(owned.size() == 2 && owned.stream().allMatch(member -> host.equals(member.owner())),
                        "Expected two interactable owner maids in live CREATE candidates");
                maids = owned.stream().map(member -> member.actor()).toList();
                names = owned.stream().map(member -> member.name()).toList();
                var selected = new ArrayList<>(List.of(Actor.player(peer)));
                selected.addAll(maids);
                onRequest = new GroupChatPayloads.Request(onId, GroupChatPayloads.Action.CREATE,
                        null, 0, "Create greeting enabled", List.copyOf(selected));
                offRequest = new GroupChatPayloads.Request(offId, GroupChatPayloads.Action.CREATE,
                        null, 0, "Create greeting legacy", List.copyOf(selected));
                sendOn(server);
                phase = Phase.ON;
            }
            case ON -> {
                if (!spaced(server)) return false;
                onAck = owner.takeResponse(onId);
                if (onAck == null) return false;
                received(server, onAck);
                verifyAck(onAck, group);
                send(server, offRequest);
                phase = Phase.OFF;
            }
            case OFF -> {
                offAck = owner.takeResponse(offId);
                if (offAck == null) return false;
                received(server, offAck);
                verifyAck(offAck, offGroup);
                onSettings = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, null, null);
                offSettings = new GroupAutonomyPayloads.Request(UUID.randomUUID(), offGroup, null, null);
                send(server, onSettings);
                send(server, offSettings);
                phase = Phase.SETTINGS;
            }
            case SETTINGS -> {
                var on = settings.get(onSettings.id());
                var off = settings.get(offSettings.id());
                if (on == null || off == null || !spaced(server)) return false;
                initial = sample(server);
                if (initial == null) return false;
                received(server, on);
                received(server, off);
                require(on.status() == GroupChatPayloads.Status.OK && off.status() == GroupChatPayloads.Status.OK
                        && on.snapshot().profile().greeting() && !off.snapshot().profile().greeting()
                        && on.snapshot().source() != AutonomySource.GROUP_OVERRIDE, "Unexpected inherited CREATE settings");
                pristine(initial);
                sendOn(server);
                phase = Phase.EARLY_REPLAY;
            }
            case EARLY_REPLAY -> {
                var ack = owner.takeResponse(onId);
                if (ack == null) return false;
                received(server, ack);
                verifyAck(ack, group);
                quietUntil = System.nanoTime() + 3_000_000_000L;
                phase = Phase.QUIET;
            }
            case QUIET -> {
                if (System.nanoTime() < quietUntil) return false;
                beforeSponsor = sample(server);
                if (beforeSponsor == null) return false;
                pristine(beforeSponsor);
                require(initial.equals(beforeSponsor), "Unsponsored CREATE replay changed durable state");
                readSponsor(server, offGroup);
                phase = Phase.READ_OFF;
            }
            case READ_OFF, READ_ON -> {
                if (!spaced(server)) return false;
                var receipt = takePayment(server);
                if (receipt == null) return false;
                require(!receipt.sponsor().enabled(), "Group sponsor was already enabled");
                payment = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), receipt.token(), ++counter,
                        payment.group(), GroupDialoguePaymentPayloads.Action.ENABLE, receipt.sponsor().version(), LIMIT, null);
                sendPayment(server);
                phase = phase == Phase.READ_OFF ? Phase.ENABLE_OFF : Phase.ENABLE_ON;
            }
            case ENABLE_OFF -> {
                if (!spaced(server)) return false;
                var receipt = payments.get(payment.exchange());
                if (receipt == null) return false;
                var state = sample(server);
                if (state == null) return false;
                verifySponsor(takePayment(server).sponsor());
                offSponsored = state.off();
                verifyOff(offSponsored);
                require(state.on().equals(beforeSponsor.on()), "Off-group sponsor altered the on group");
                readSponsor(server, group);
                phase = Phase.READ_ON;
            }
            case ENABLE_ON -> {
                var receipt = takePayment(server);
                if (receipt == null) return false;
                verifySponsor(receipt.sponsor());
                phase = Phase.GREETINGS;
            }
            case GREETINGS -> {
                if (model.size() < 2 || owner.groupMessages().size() < 2 || follower.groupMessages().size() < 2) return false;
                settled = sample(server);
                if (settled == null) return false;
                hostPosts = owner.groupMessages();
                peerPosts = follower.groupMessages();
                verifySettled(settled);
                sendOn(server);
                phase = Phase.LATE_REPLAY;
            }
            case LATE_REPLAY -> {
                var ack = owner.takeResponse(onId);
                if (ack == null) return false;
                received(server, ack);
                verifyAck(ack, group);
                quietUntil = System.nanoTime() + 5_000_000_000L;
                phase = Phase.OBSERVE;
            }
            case OBSERVE -> {
                if (System.nanoTime() < quietUntil) return false;
                finalState = sample(server);
                if (finalState == null) return false;
                require(http == 2 && finalState.equals(settled) && owner.groupMessages().equals(hostPosts)
                        && follower.groupMessages().equals(peerPosts), "Late replay produced additional activity");
                return true;
            }
        }
        return false;
    }

    private void readSponsor(MinecraftServer server, UUID room) {
        payment = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), null, 0, room,
                GroupDialoguePaymentPayloads.Action.READ, 0, 0, null);
        sendPayment(server);
    }

    private void sendPayment(MinecraftServer server) {
        sentAt = System.nanoTime();
        sentTick = server.getTickCount();
        trace.add(new Trace("C2S budget", sentAt, sentTick, Map.of("exchange", payment.exchange(),
                "group", payment.group(), "action", payment.action(), "version", payment.version(),
                "limit", payment.dailyLimit(), "counter", payment.counter())));
        PacketDistributor.sendToServer(new GroupDialoguePaymentPayloads.BudgetRequest(payment));
    }

    private GroupDialoguePaymentPayloads.Receipt takePayment(MinecraftServer server) {
        var receipt = payments.remove(payment.exchange());
        if (receipt == null) return null;
        // Retain public receipt status without persisting the management session token.
        received(server, Map.of("exchange", receipt.exchange(), "result", receipt.result(),
                "group", payment.group()));
        require(receipt.result() == GroupDialoguePaymentPayloads.Result.OK && receipt.sponsor() != null,
                "Sponsor request failed: " + receipt.result());
        received(server, receipt.sponsor());
        return receipt;
    }

    private static void verifySponsor(GroupPaymentService.SponsorStatus sponsor) {
        require(sponsor.enabled() && sponsor.own() && sponsor.used() == 0 && sponsor.dailyLimit() == LIMIT,
                "Expected fresh explicit owner sponsorship");
    }

    Model reply(MinecraftServer server, String account, String instruction, JsonObject body, JsonObject prompt, long now) {
        int index = model.size();
        boolean valid = names != null && index < 2 && "host".equals(account)
                && prompt.has("character") && names.get(index).equals(prompt.get("character").getAsString())
                && instruction.startsWith("You have just joined");
        var answer = new JsonObject();
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
        }
        var bound = server.submit(() -> snapshot(server, group)).join();
        var receipt = new Model(account, instruction, body, prompt, valid ? 200 : 400, answer, now, bound);
        model.add(receipt);
        return receipt;
    }

    void captureRestart(MinecraftServer server, GroupPayerSmokePayments fixture) {
        if (model.size() != 1 || afterRestart != null || restartFailure != null) return;
        try {
            var current = snapshot(server, group);
            if (current.posts().size() != 1 || current.ledger().size() != 1
                    || current.ledger().getFirst().status() != GroupPaymentService.Status.SUCCEEDED) return;
            var cycle = current.document().getAsJsonObject("cycle");
            require("CONTINUING".equals(cycle.get("state").getAsString())
                    && GroupDialogueGreetingScenario.unbound(cycle, "pendingActor")
                    && GroupDialogueGreetingScenario.unbound(cycle, "paymentOperation")
                    && current.sponsor().confirmed() == 1 && current.sponsor().reserved() == 0,
                    "Unsafe CREATE greeting restart window");
            beforeRestart = current;
            GroupChatScheduler.stop(server);
            GroupPayerSmokeAccess.install(server, fixture);
            restartNanos = System.nanoTime();
            afterRestart = snapshot(server, group);
            require(beforeRestart.equals(afterRestart), "Scheduler restart changed persisted CREATE greeting state");
        } catch (IOException failure) {
            restartFailure = new UncheckedIOException(failure);
        } catch (RuntimeException failure) {
            restartFailure = failure;
        }
    }

    private Pair sample(MinecraftServer server) {
        if (sample == null) sample = server.submit(() -> new Pair(snapshot(server, group), snapshot(server, offGroup)));
        if (!sample.isDone()) return null;
        var result = sample.join();
        sample = null;
        return result;
    }

    private Snapshot snapshot(MinecraftServer server, UUID room) {
        try {
            var document = GroupDialogueGreetingScenario.read(GroupDialogueGreetingScenario.document(server, room));
            var posts = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> JSON.fromJson(row.getAsJsonObject().get("message"), Message.class)).toList();
            var service = GroupChatScheduler.payments(server);
            return new Snapshot(document, posts, service.ledger().stream().filter(row -> room.equals(row.group())).toList(),
                    service.sponsorStatus(server.getPlayerList().getPlayer(host), room, true));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void pristine(Pair pair) {
        var on = pair.on();
        verifyWave(on);
        require(on.posts().isEmpty() && on.ledger().isEmpty() && !on.sponsor().enabled()
                && !pair.off().sponsor().enabled() && GroupDialogueGreetingScenario.unbound(on.document(), "cycle"),
                "Unsponsored groups did not start idle");
        verifyOff(pair.off());
    }

    private static void verifyOff(Snapshot off) {
        var waves = off.document().getAsJsonArray("greetingWaves");
        require((waves == null || waves.isEmpty()) && off.posts().isEmpty() && off.ledger().isEmpty()
                && GroupDialogueGreetingScenario.unbound(off.document(), "cycle"), "Legacy CREATE produced activity");
    }

    private void verifyWave(Snapshot on) {
        var waves = on.document().getAsJsonArray("greetingWaves");
        require(waves != null && waves.size() == 1, "Expected one creation wave");
        var row = waves.get(0).getAsJsonObject();
        require(row.get("creationOrigin").getAsBoolean() && onId.toString().equals(row.get("request").getAsString())
                && row.get("joinedAfter").getAsLong() == 0
                && row.getAsJsonArray("newcomers").asList().stream().map(member ->
                        JSON.fromJson(member.getAsJsonObject().get("actor"), Actor.class)).toList().equals(maids),
                "Creation wave has wrong origin or order");
    }

    private void verifySettled(Pair pair) {
        var on = pair.on();
        verifyWave(on);
        verifyOff(pair.off());
        require(pair.off().equals(offSponsored) && afterRestart != null && model.get(1).receivedNanos() > restartNanos,
                "Off-group state changed or second HTTP preceded scheduler restart");
        require(on.posts().size() == 2 && on.posts().equals(hostPosts) && hostPosts.equals(peerPosts)
                && on.ledger().size() == 2 && on.ledger().stream().map(Entry::operationId).distinct().count() == 2
                && on.sponsor().confirmed() == 2 && on.sponsor().used() == 2 && on.sponsor().reserved() == 0,
                "Expected two persisted broadcasts and two settled sponsor charges");
        var first = afterRestart.ledger().getFirst();
        for (int i = 0; i < 2; i++) {
            var row = model.get(i);
            var post = on.posts().get(i);
            var maid = maids.get(i);
            var request = GroupDialogueGreetingScenario.id(wave + ":greeting-step:" + maid.id());
            var order = on.ledger().stream().filter(entry -> request.equals(entry.requestId())).findFirst().orElseThrow();
            var inFlight = row.bound().ledger().stream().filter(entry -> request.equals(entry.requestId())).findFirst().orElseThrow();
            var cycle = row.bound().document().getAsJsonObject("cycle");
            var stored = on.document().getAsJsonArray("entries").get(i).getAsJsonObject();
            var history = row.prompt().getAsJsonArray("messages").asList().stream()
                    .map(message -> JSON.fromJson(message, Message.class)).toList();
            require(history.equals(on.posts().subList(0, i))
                    && row.prompt().getAsJsonArray("newMembers").equals(JSON.toJsonTree(names))
                    && post.sender().equals(maid) && post.text().equals(LINES.get(i)) && post.sequence() == i + 1
                    && request.toString().equals(stored.get("request").getAsString())
                    && wave.toString().equals(cycle.get("id").getAsString())
                    && request.toString().equals(cycle.get("replyRequest").getAsString())
                    && order.operationId().toString().equals(cycle.get("paymentOperation").getAsString())
                    && cycle.get("committedThrough").getAsLong() == i
                    && order.operationId().equals(inFlight.operationId()) && order.submittedAt().equals(inFlight.submittedAt())
                    && inFlight.status() == GroupPaymentService.Status.UNKNOWN && inFlight.settledAt() == null
                    && order.status() == GroupPaymentService.Status.SUCCEEDED && order.settledAt() != null
                    && order.stage() == GroupPaymentService.Stage.REPLY && order.maid().equals(maid.id())
                    && order.trigger() == Trigger.IDLE && order.event().source() == Source.IDLE_EPOCH
                    && order.payerType() == GroupPaymentService.PayerType.SPONSOR && host.equals(order.payer())
                    && host.equals(order.requester()) && order.authorizationVersion() == on.sponsor().version()
                    && order.llmVersion() == first.llmVersion() && order.ttsVersion() == first.ttsVersion()
                    && "dashscope-llm".equals(order.provider()), "Incorrect greeting history or payer binding");
            require(i != 0 || order.equals(first), "First ledger row changed after restart");
        }
        var cycle = on.document().getAsJsonObject("cycle");
        require(wave.toString().equals(cycle.get("id").getAsString()) && "ENDED".equals(cycle.get("state").getAsString())
                && cycle.get("successfulTurns").getAsInt() == 2 && cycle.get("committedThrough").getAsLong() == 2,
                "Unexpected final CREATE greeting cycle");
    }

    Map<String, Object> evidence() {
        var details = new LinkedHashMap<String, Object>();
        details.put("phase", phase);
        details.put("owner", host);
        details.put("peer", peer);
        details.put("maids", maids);
        details.put("enabledGroup", group);
        details.put("legacyGroup", offGroup);
        details.put("wave", wave);
        details.put("trace", trace);
        details.put("initial", initial);
        details.put("beforeSponsor", beforeSponsor);
        details.put("legacySponsored", offSponsored);
        details.put("modelTransport", "IPv4 LOOPBACK");
        details.put("model", List.copyOf(model));
        details.put("beforeSchedulerStop", beforeRestart);
        details.put("afterSchedulerReopen", afterRestart);
        details.put("schedulerRestartNanos", restartNanos);
        details.put("settled", settled);
        details.put("afterReplay", finalState);
        details.put("ownerBroadcast", hostPosts);
        details.put("peerBroadcast", peerPosts);
        return details;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
