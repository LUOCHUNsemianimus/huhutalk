package com.huhutalk.debug;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.network.GroupChatPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

final class GroupDialogueFiveThreeScenario {
    static final String CHECK = "multi-mention-five-three";
    static final String EVIDENCE = "multi-mention-five-three.json";
    private static final List<String> NAMES = List.of("FixtureAsh", "FixtureBirch", "FixtureCedar",
            "FixtureElm", "FixtureFir");
    private static final int ROUNDS = 3;
    private static final int FULL = NAMES.size() * ROUNDS;
    private static final long QUIET_NANOS = 5_000_000_000L;

    record Observation(String account, JsonObject prompt, String text, UUID nextActor, int status) {}
    private record Snapshot(List<Entry> ledger, JsonObject cycle) {}

    private static final class Run {
        final String label;
        final int expected;
        final GroupChatPayloads.Request request;
        final List<Observation> http = new CopyOnWriteArrayList<>();
        Message trigger;
        List<Message> posts = List.of();
        Snapshot paymentAndCycle;
        long quietSince;
        transient CompletableFuture<Snapshot> sample;

        Run(String label, int expected, GroupChatPayloads.Request request) {
            this.label = label;
            this.expected = expected;
            this.request = request;
        }
    }

    final UUID group;
    private final UUID host;
    private final UUID owner;
    private final List<Actor> maids;
    private final List<Run> runs = new ArrayList<>();
    private volatile Run active;

    private GroupDialogueFiveThreeScenario(UUID group, UUID host, UUID owner, List<Actor> maids) {
        this.group = group;
        this.host = host;
        this.owner = owner;
        this.maids = List.copyOf(maids);
    }

    static GroupDialogueFiveThreeScenario prepare(ServerPlayer host, ServerPlayer owner) throws IOException {
        UUID request = UUID.randomUUID();
        UUID group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner.getUUID() + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
        var maids = new ArrayList<Actor>();
        var members = new ArrayList<Actor>();
        members.add(Actor.player(host.getUUID()));
        for (int i = 0; i < NAMES.size(); i++) {
            var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                    host.blockPosition().south(3).east(i), NAMES.get(i));
            maids.add(Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
        }
        members.addAll(maids);
        GroupChatService.handle(owner, new GroupChatPayloads.Request(request, GroupChatPayloads.Action.CREATE,
                null, 0, "Public mention fixture", members));
        Path file = host.server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json");
        JsonObject settings = Files.exists(file)
                ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : JsonParser.parseString("""
                        {"autonomousEnabled":false,"playerRounds":2,"autonomousRounds":2,
                         "autonomousGroups":[],"disabledGroups":[],"disabledMaids":[]}
                        """).getAsJsonObject();
        JsonObject overrides = settings.has("groupTextOverrides") && !settings.get("groupTextOverrides").isJsonNull()
                ? settings.getAsJsonObject("groupTextOverrides") : new JsonObject();
        var profile = new JsonObject();
        profile.addProperty("participants", NAMES.size());
        profile.addProperty("repliesPerParticipant", ROUNDS);
        overrides.add(group.toString(), profile);
        settings.add("groupTextOverrides", overrides);
        Files.writeString(file, settings.toString());
        return new GroupDialogueFiveThreeScenario(group, host.getUUID(), owner.getUUID(), maids);
    }

    void submit(boolean full) {
        String label = full ? "Five-three" : "Omit-next";
        var text = new StringBuilder();
        var mentions = new ArrayList<Mention>();
        for (int i = 0; i < maids.size(); i++) {
            mentions.add(new Mention(maids.get(i), text.length()));
            text.append('@').append(NAMES.get(i)).append(' ');
        }
        text.append(label).append(" fixture conversation?");
        var request = new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, text.toString(), List.of(), null, null, mentions);
        active = new Run(label, full ? FULL : NAMES.size(), request);
        runs.add(active);
        PacketDistributor.sendToServer(request.payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    Observation reply(String account, JsonObject prompt) {
        Run run = active;
        require(run != null, "Unexpected public fixture model request before the trigger");
        int index = run.http.size();
        boolean valid = index < run.expected && account.equals("host")
                && NAMES.get(index % NAMES.size()).equals(prompt.get("character").getAsString());
        UUID next = valid && index >= NAMES.size() - 1 && index + 1 < run.expected
                ? maids.get((index + 1) % maids.size()).id() : null;
        var observation = new Observation(account, prompt, run.label + " reply " + (index + 1) + ".",
                next, valid ? 200 : 400);
        run.http.add(observation);
        return observation;
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe media) {
        Run run = active;
        if (run.trigger == null) {
            var ack = media.takeResponse(run.request.id());
            if (ack == null) return false;
            require(ack.status() == GroupChatPayloads.Status.OK && ack.messages().size() == 1,
                    "Real client mention submission failed");
            run.trigger = ack.messages().getFirst();
            require(run.trigger.sender().equals(Actor.player(host)) && run.trigger.text().equals(run.request.text()),
                    "Unexpected persisted trigger");
        }
        run.posts = media.groupMessages().stream()
                .filter(row -> row.sequence() > run.trigger.sequence())
                .distinct().sorted(java.util.Comparator.comparingLong(Message::sequence)).toList();
        var observed = List.copyOf(run.http);
        require(observed.size() <= run.expected && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected public fixture model request");
        require(run.posts.size() <= run.expected, "Unexpected extra public post");
        if (run.posts.size() < run.expected || observed.size() < run.expected) return false;
        if (run.quietSince == 0) run.quietSince = System.nanoTime();
        if (System.nanoTime() - run.quietSince < QUIET_NANOS) return false;
        if (run.sample == null) run.sample = server.submit(() -> snapshot(server));
        if (!run.sample.isDone()) return false;
        run.paymentAndCycle = run.sample.join();
        verify(run, observed);
        return true;
    }

    private Snapshot snapshot(MinecraftServer server) {
        try {
            var ledger = GroupChatScheduler.payments(server).ledger().stream()
                    .filter(entry -> group.equals(entry.group())).toList();
            Path file = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_chat")
                    .resolve(group + ".json");
            var cycle = JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject("cycle");
            return new Snapshot(ledger, cycle);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void verify(Run run, List<Observation> observed) {
        for (int i = 0; i < run.expected; i++) {
            var row = run.posts.get(i);
            var request = observed.get(i);
            require(row.sender().equals(maids.get(i % maids.size())) && row.text().equals(request.text()),
                    "Public post order or author mismatch at " + i);
            var prompt = request.prompt();
            require(prompt.get("repliesPerParticipant").getAsInt() == ROUNDS
                            && prompt.getAsJsonObject("participantRepliesUsed").size() == maids.size()
                            && contains(prompt, run.trigger),
                    "Model did not see the five-person quota and the public trigger");
            if (i >= maids.size()) {
                require(contains(prompt, run.posts.get(i - 1)),
                        "Followup request omitted the preceding committed public post at " + i);
            }
        }
        var cycle = run.paymentAndCycle.cycle();
        require("ENDED".equals(cycle.get("state").getAsString())
                        && cycle.get("successfulTurns").getAsInt() == run.expected
                        && cycle.get("committedThrough").getAsLong() == run.posts.getLast().sequence()
                        && observed.getLast().nextActor() == null,
                "Public cycle did not end on the final committed post");
        var all = run.paymentAndCycle.ledger();
        var entries = all.stream().filter(row -> row.event().sequence() == run.trigger.sequence()).toList();
        require(all.size() == runs.stream().mapToInt(item -> item.expected).sum()
                        && entries.size() == run.expected
                        && all.stream().map(Entry::requestId).distinct().count() == all.size()
                        && all.stream().map(Entry::operationId).distinct().count() == all.size(),
                "Unexpected payment count or repeated request/operation identity");
        require(entries.stream().allMatch(row -> row.submittedAt() != null && row.settledAt() != null
                        && row.trigger() == Trigger.EXPLICIT && row.call() == null
                        && row.stage() == GroupPaymentService.Stage.REPLY
                        && row.status() == GroupPaymentService.Status.SUCCEEDED
                        && row.payerType() == GroupPaymentService.PayerType.PERSONAL
                        && host.equals(row.payer()) && host.equals(row.requester())),
                "Public mention payment did not settle under the submitting player");
        for (Actor maid : maids) {
            require(entries.stream().filter(row -> maid.id().equals(row.maid())).count()
                            == run.expected / maids.size(), "Unexpected paid request count for " + maid);
        }
    }

    private static boolean contains(JsonObject prompt, Message expected) {
        for (var item : prompt.getAsJsonArray("messages")) {
            var row = item.getAsJsonObject();
            if (row.get("sequence").getAsLong() == expected.sequence()
                    && row.get("text").getAsString().equals(expected.text())) return true;
        }
        return false;
    }

    Map<String, Object> evidence() {
        return Map.of("group", group, "requester", host, "maidOwner", owner, "maids", maids,
                "names", NAMES, "participants", NAMES.size(), "repliesPerParticipant", ROUNDS,
                "quietWindowMillis", QUIET_NANOS / 1_000_000, "runs", runs);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
