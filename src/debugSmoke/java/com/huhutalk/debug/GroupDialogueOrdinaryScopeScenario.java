package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OrdinaryMode;
import com.huhutalk.core.social.GroupChatService.OrdinaryParticipation;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueOrdinaryScopeScenario {
    static final String CHECK = "group-ordinary-participation-scope";
    private static final String DAILY_LIMIT = "huhutalk.group.dialogue.source.daily_limit";
    private static final long QUIET = 5_000_000_000L;

    private enum Case {
        SILENT(OrdinaryMode.SMART, 0, 1), SMART(OrdinaryMode.SMART, 1, 2),
        SELECTED(OrdinaryMode.SELECTED, 2, 3), ALL(OrdinaryMode.ALL, 5, 6),
        LIMIT(OrdinaryMode.SMART, 0, 1), MENTION(OrdinaryMode.ALL, 1, 1);

        final OrdinaryMode mode;
        final int replies;
        final int roster;

        Case(OrdinaryMode mode, int replies, int roster) {
            this.mode = mode;
            this.replies = replies;
            this.roster = roster;
        }
    }

    record Exchange(String account, JsonObject prompt, JsonObject answer, int status) {}
    private record Sample(List<Message> persisted, List<GroupPaymentService.Entry> ledger,
                          GroupPaymentService.SponsorStatus sponsor, String cycleState, int turns) {}

    private static final class Run {
        final Case kind;
        final UUID creation = UUID.randomUUID();
        final UUID request = UUID.randomUUID();
        final UUID read = UUID.randomUUID();
        final UUID denied = UUID.randomUUID();
        final UUID group;
        final String text;
        final List<Actor> maids = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<Exchange> http = new CopyOnWriteArrayList<>();
        OrdinaryParticipation saved;
        GroupOrdinaryParticipationPayloads.Result peerRead;
        GroupOrdinaryParticipationPayloads.Result peerDenied;
        Message trigger;
        List<Message> hostPosts;
        List<Message> peerPosts;
        Sample sample;

        Run(Case kind, UUID host) {
            this.kind = kind;
            this.group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + creation)
                    .getBytes(StandardCharsets.UTF_8));
            this.text = (kind == Case.MENTION ? "@ScopeMaidMENTION0 " : "") + "G01Fixture" + kind
                    + (kind == Case.SILENT ? " The lantern is lit." : " What color is the lantern?");
        }

        List<Actor> eligible() {
            return kind == Case.SELECTED ? maids.subList(0, 2) : maids;
        }

        int maidIndex(int reply) {
            return kind == Case.SMART ? 1 : reply;
        }

        int judgments() {
            return kind == Case.MENTION ? 0 : 1;
        }
    }

    private final UUID host;
    private final UUID peer;
    private final List<Run> runs = new ArrayList<>();
    private final Map<UUID, GroupOrdinaryParticipationPayloads.Result> results = new ConcurrentHashMap<>();
    private final List<String> hostNotices = new CopyOnWriteArrayList<>();
    private volatile Run active;
    private CompletableFuture<?> created;
    private CompletableFuture<OrdinaryParticipation> configured;
    private CompletableFuture<Sample> sampled;
    private long createdAt;
    private long quietSince;
    private boolean readSent;
    private boolean sent;
    private boolean complete;

    GroupDialogueOrdinaryScopeScenario(UUID host, UUID peer) {
        this.host = host;
        this.peer = peer;
        this.active = new Run(Case.SILENT, host);
        runs.add(active);
    }

    UUID group() {
        return active.group;
    }

    void receivePeer(Object payload) {
        if (payload instanceof GroupOrdinaryParticipationPayloads.Result result) results.put(result.id(), result);
    }

    void receiveHost(Packet<?> packet) {
        if (packet instanceof ClientboundBundlePacket bundle) bundle.subPackets().forEach(this::receiveHost);
        if (packet instanceof ClientboundSystemChatPacket chat
                && chat.content().getContents() instanceof TranslatableContents translated
                && DAILY_LIMIT.equals(translated.getKey())) hostNotices.add(translated.getKey());
    }

    private void create(MinecraftServer server, Run run) {
        var owner = server.getPlayerList().getPlayer(host);
        var members = new ArrayList<Actor>();
        members.add(Actor.player(peer));
        for (int i = 0; i < run.kind.roster; i++) {
            String name = "ScopeMaid" + run.kind + i;
            var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner, owner.blockPosition().south(6).east(i), name);
            run.names.add(name);
            run.maids.add(Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
        }
        members.addAll(run.maids);
        GroupChatService.handle(owner, new GroupChatPayloads.Request(run.creation, GroupChatPayloads.Action.CREATE,
                null, 0, "G01 " + run.kind, members));
        createdAt = System.nanoTime();
    }

    private OrdinaryParticipation configure(MinecraftServer server, Run run) throws IOException {
        var owner = server.getPlayerList().getPlayer(host);
        var other = server.getPlayerList().getPlayer(peer);
        var group = GroupPayerSmokeAccess.persistedGroup(server, run.group);
        require(group.members().size() == run.maids.size() + 2
                && group.members().getFirst().actor().equals(Actor.player(host))
                && group.member(Actor.player(peer)) != null
                && run.maids.stream().allMatch(maid -> group.member(maid) != null), "Wrong persisted G01 roster");
        GroupChatScheduler.payments(server).enableSponsor(owner, run.group, run.kind == Case.LIMIT ? 1 : 20);
        var profile = GroupChatService.textScheduling(owner,
                new GroupTextSchedulingPayloads.Request(UUID.randomUUID(), run.group, null, null));
        require(profile.status() == GroupChatPayloads.Status.OK && profile.canEdit(), "G01 profile read failed");
        var stored = GroupChatService.textScheduling(owner, new GroupTextSchedulingPayloads.Request(
                UUID.randomUUID(), run.group, profile.snapshot(), new TextProfile(2, 1)));
        require(stored.status() == GroupChatPayloads.Status.OK, "G01 profile save failed");

        var before = GroupChatService.readOrdinaryParticipation(owner, run.group);
        var selected = run.kind == Case.SELECTED ? run.maids.stream().map(Actor::id).toList() : List.<UUID>of();
        GroupChatService.updateOrdinaryParticipation(owner, run.group, before.version(), run.kind.mode, selected);
        if (run.kind == Case.SELECTED) GroupPayerSmokeAccess.disableMaid(server, run.maids.getLast().id());
        var saved = GroupChatService.readOrdinaryParticipation(owner, run.group);
        var peerView = GroupChatService.readOrdinaryParticipation(other, run.group);
        require(saved.version() > before.version() && saved.mode() == run.kind.mode && saved.selected().equals(selected)
                && saved.canEdit() && !peerView.canEdit() && peerView.version() == saved.version()
                && !saved.highBudget() && saved.reason() == null && saved.participants() == 2
                && saved.repliesPerParticipant() == 1 && saved.effectiveCapacity() == run.eligible().size()
                && saved.eligible().equals(run.eligible().stream().map(Actor::id).toList()), "G01 scope readback mismatch");
        return saved;
    }

    boolean tick(MinecraftServer server, DiamondCoopLocalPlayer other,
                 NightGroupVideoMediaProbe hostMedia, NightGroupVideoMediaProbe peerMedia) {
        Run run = active;
        if (created == null) created = server.submit(() -> create(server, run));
        if (!created.isDone()) return false;
        created.join();
        if (System.nanoTime() - createdAt < 150_000_000L) return false;
        if (configured == null) configured = server.submit(() -> {
            try {
                return configure(server, run);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
        if (!configured.isDone()) return false;
        run.saved = configured.join();
        if (!readSent) {
            other.sendPayload(new GroupOrdinaryParticipationPayloads.Request(run.read, run.group, null));
            other.sendPayload(new GroupOrdinaryParticipationPayloads.Request(run.denied, run.group,
                    new GroupOrdinaryParticipationPayloads.Change(run.saved.version(), OrdinaryMode.SMART, List.of())));
            readSent = true;
        }
        run.peerRead = results.get(run.read);
        run.peerDenied = results.get(run.denied);
        if (run.peerRead == null || run.peerDenied == null) return false;
        var view = run.peerRead.snapshot();
        require(run.peerRead.group().equals(run.group) && run.peerDenied.group().equals(run.group)
                && run.peerRead.status() == GroupChatPayloads.Status.OK && view != null
                && run.peerDenied.status() == GroupChatPayloads.Status.DENIED && run.peerDenied.snapshot() == null
                && view.version() == run.saved.version() && !view.canEdit() && !view.highBudget()
                && view.mode() == run.saved.mode() && view.selected().equals(run.saved.selected())
                && view.eligible().equals(run.saved.eligible()) && view.capacity() == run.saved.effectiveCapacity()
                && view.participants() == 2 && view.replies() == 1 && view.reason() == null, "G01 peer read/write mismatch");
        boolean personal = run.kind == Case.MENTION;
        boolean hostSend = run.kind == Case.LIMIT;
        if (!sent) {
            var request = new GroupChatPayloads.Request(run.request,
                    personal ? GroupChatPayloads.Action.SEND_MENTIONS : GroupChatPayloads.Action.SEND,
                    run.group, 0, run.text, List.of(), null, null,
                    personal ? List.of(new Mention(run.maids.getFirst(), 0)) : List.of());
            if (hostSend) PacketDistributor.sendToServer(request.payload());
            else other.sendPayload(request.payload());
            sent = true;
        }
        if (run.trigger == null) {
            var ack = (hostSend ? hostMedia : peerMedia).takeResponse(run.request);
            if (ack == null) return false;
            require(ack.status() == GroupChatPayloads.Status.OK && ack.messages().size() == 1, "G01 send failed");
            run.trigger = ack.messages().getFirst();
            require(run.trigger.sender().equals(Actor.player(hostSend ? host : peer))
                    && run.trigger.text().equals(run.text), "G01 trigger mismatch");
        }

        run.hostPosts = posts(hostMedia, run);
        run.peerPosts = posts(peerMedia, run);
        int expectedHttp = run.judgments() + run.kind.replies;
        require(run.http.size() <= expectedHttp && run.http.stream().allMatch(row -> row.status() == 200)
                && run.hostPosts.size() <= run.kind.replies && run.peerPosts.size() <= run.kind.replies,
                "Unexpected G01 supplier request or broadcast in " + run.kind);
        if (run.http.size() < expectedHttp || run.hostPosts.size() < run.kind.replies
                || run.peerPosts.size() < run.kind.replies || (hostSend && hostNotices.isEmpty())) return false;
        if (quietSince == 0) quietSince = System.nanoTime();
        if (System.nanoTime() - quietSince < QUIET) return false;
        if (sampled == null) sampled = server.submit(() -> sample(server, run));
        if (!sampled.isDone()) return false;
        run.sample = sampled.join();
        verify(run, other);
        int next = run.kind.ordinal() + 1;
        if (next == Case.values().length) {
            complete = true;
            return true;
        }
        active = new Run(Case.values()[next], host);
        runs.add(active);
        created = null;
        configured = null;
        sampled = null;
        quietSince = 0;
        readSent = false;
        sent = false;
        return false;
    }

    private static List<Message> posts(NightGroupVideoMediaProbe probe, Run run) {
        return probe.groupMessages().stream().filter(row -> row.sequence() > run.trigger.sequence())
                .filter(row -> run.maids.contains(row.sender())).distinct()
                .sorted(Comparator.comparingLong(Message::sequence)).toList();
    }

    boolean handles(JsonObject prompt) {
        return prompt.toString().contains("G01Fixture")
                || (prompt.has("character") && prompt.get("character").getAsString().startsWith("ScopeMaid"));
    }

    Exchange reply(String account, JsonObject prompt) {
        Run run = active;
        int index = run.http.size();
        boolean judgment = prompt.has("characters");
        boolean valid = account.equals(run.kind == Case.MENTION ? "peer" : "host")
                && index < run.judgments() + run.kind.replies;
        var rows = prompt.getAsJsonArray("messages");
        long trigger = 0;
        if (rows != null) {
            for (var item : rows) {
                var row = item.getAsJsonObject();
                if (row.get("text").getAsString().equals(run.text)) trigger = row.get("sequence").getAsLong();
            }
        }
        valid &= trigger > 0;
        var answer = new JsonObject();
        if (judgment) {
            valid &= run.judgments() == 1 && index == 0;
            var names = new ArrayList<String>();
            for (var candidate : prompt.getAsJsonArray("characters")) {
                names.add(candidate.getAsJsonObject().get("name").getAsString());
            }
            valid &= names.equals(run.names.subList(0, run.eligible().size()));
            boolean silent = run.kind == Case.SILENT;
            answer.addProperty("kind", silent ? "silent" : "followup");
            answer.addProperty("answerRequested", !silent);
            answer.addProperty("candidate", silent ? null : run.maidIndex(0));
            answer.addProperty("quote", silent ? null : trigger);
        } else {
            int actor = index - run.judgments();
            valid &= actor >= 0 && actor < run.kind.replies && prompt.has("character")
                    && run.names.get(run.maidIndex(actor)).equals(prompt.get("character").getAsString());
            if (run.kind != Case.MENTION) {
                var counts = prompt.getAsJsonObject("participantRepliesUsed");
                valid &= counts != null && counts.size() == run.eligible().size()
                        && prompt.get("repliesPerParticipant").getAsInt() == 1;
                if (counts != null) {
                    for (int i = 0; i < run.eligible().size(); i++) {
                        var used = counts.get(run.maids.get(i).id().toString());
                        valid &= used != null && used.getAsInt() == (i < actor ? 1 : 0);
                    }
                }
            }
            answer.addProperty("mode", "public");
            answer.addProperty("text", "G01 answer " + run.kind + " " + actor + ".");
            if (valid && actor + 1 < run.kind.replies) {
                answer.addProperty("nextActor", run.maids.get(run.maidIndex(actor + 1)).id().toString());
            } else if (run.kind != Case.MENTION) {
                answer.addProperty("dialogueDecision", "end_v1");
            }
        }
        var exchange = new Exchange(account, prompt, answer, valid ? 200 : 400);
        run.http.add(exchange);
        return exchange;
    }

    private Sample sample(MinecraftServer server, Run run) {
        try {
            var owner = server.getPlayerList().getPlayer(host);
            var payments = GroupChatScheduler.payments(server);
            var cycle = GroupPayerSmokeAccess.persistedCycle(server, run.group);
            return new Sample(GroupPayerSmokeAccess.persistedMessages(owner, run.group),
                    payments.ledger().stream().filter(row -> run.group.equals(row.group())).toList(),
                    payments.sponsorStatus(owner, run.group, true), cycle.get("state").getAsString(),
                    cycle.has("successfulTurns") ? cycle.get("successfulTurns").getAsInt() : 0);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void verify(Run run, DiamondCoopLocalPlayer other) {
        var ledger = run.sample.ledger();
        boolean personal = run.kind == Case.MENTION;
        require(run.sample.persisted().contains(run.trigger) && run.hostPosts.equals(run.peerPosts)
                && run.sample.persisted().stream().filter(row -> row.sequence() > run.trigger.sequence()).toList()
                        .equals(run.hostPosts), "G01 persisted and broadcast messages differ");
        int sharedRequest = !personal && run.kind.replies > 0 ? 1 : 0;
        require(ledger.size() == run.http.size() && ledger.stream().map(GroupPaymentService.Entry::requestId)
                .distinct().count() == ledger.size() - sharedRequest
                && ledger.stream().map(GroupPaymentService.Entry::operationId).distinct().count() == ledger.size(),
                "G01 payment count or identity mismatch");
        for (int i = 0; i < ledger.size(); i++) {
            int actor = i - run.judgments();
            var expectedStage = actor < 0 ? GroupPaymentService.Stage.JUDGMENT : GroupPaymentService.Stage.REPLY;
            var entry = ledger.stream().filter(row -> row.stage() == expectedStage
                    && (actor < 0 || run.maids.get(run.maidIndex(actor)).id().equals(row.maid())))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing G01 paid stage " + expectedStage));
            require(entry.status() == GroupPaymentService.Status.SUCCEEDED
                    && entry.units() == (personal ? 0 : 1)
                    && entry.submittedAt() != null && entry.settledAt() != null && entry.call() == null
                    && entry.requester().equals(run.trigger.sender().id())
                    && entry.event().source() == Source.GROUP_MESSAGE && entry.event().sequence() == run.trigger.sequence()
                    && entry.trigger() == (personal ? Trigger.EXPLICIT : Trigger.CONTEXT)
                    && entry.payerType() == (personal ? GroupPaymentService.PayerType.PERSONAL : GroupPaymentService.PayerType.SPONSOR)
                    && entry.payer().equals(personal ? peer : host)
                    && (personal || entry.authorizationVersion() == run.sample.sponsor().version()),
                    "Wrong G01 payment routing or settlement");
            if (actor < 0) {
                require(run.kind == Case.SILENT || run.http.get(i).answer().get("quote").getAsLong()
                        == run.trigger.sequence(), "G01 judgment quoted the wrong trigger");
            } else {
                var post = run.hostPosts.get(actor);
                require(entry.maid().equals(run.maids.get(run.maidIndex(actor)).id())
                        && post.sender().equals(run.maids.get(run.maidIndex(actor)))
                        && post.text().equals(run.http.get(i).answer().get("text").getAsString()),
                        "Wrong G01 model post or actor identity");
                if (!personal) {
                    require(post.quote() != null && post.quote().sequence() == run.trigger.sequence(),
                            "Wrong G01 public quote");
                    if (actor == 0) require(ledger.stream().anyMatch(row ->
                            row.stage() == GroupPaymentService.Stage.JUDGMENT
                                    && row.requestId().equals(entry.requestId())),
                            "G01 first reply did not use the triggering judgment request");
                }
            }
        }
        require(run.sample.sponsor().used() == (personal ? 0 : ledger.size()), "Wrong G01 sponsor consumption");
        if (!personal && run.kind.replies > 0) require("ENDED".equals(run.sample.cycleState())
                && run.sample.turns() == run.kind.replies, "G01 dialogue did not stop at model decision");
        if (run.kind == Case.LIMIT) require(hostNotices.equals(List.of(DAILY_LIMIT))
                && !other.textSourceNotices().contains(DAILY_LIMIT), "G01 daily_limit was not private and singular");
    }

    Map<String, Object> evidence() {
        return Map.of("host", host, "peer", peer, "runs", runs, "hostNotices", hostNotices,
                "quietMillis", QUIET / 1_000_000, "complete", complete);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
