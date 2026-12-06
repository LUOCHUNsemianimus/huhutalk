package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupTextSchedulingPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.minecraft.server.MinecraftServer;

import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.read;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.require;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.root;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.snapshot;

final class GroupDialogueIdleTextCycleScenario {
    static final String CHECK = "idle-text-two-by-two";
    private static final Gson JSON = new Gson();
    private static final List<String> SPEAKERS = List.of("FixtureCycleLinden", "FixtureCycleIris");
    private static final String DISABLED = "FixtureCycleDisabled";
    private static final String UNLOADED = "FixtureCycleUnloaded";
    private static final List<String> MEMBERS = List.of(DISABLED, UNLOADED, SPEAKERS.getFirst(), SPEAKERS.getLast());
    private static final List<String> LINES = List.of("The lanterns are lit.", "I can see the path now.",
            "The gate is still open.", "I will close it before dusk.");
    private static final int INTERVAL_SECONDS = 2;

    private static final TextProfile ORDINARY_PROFILE = new TextProfile(1, 1);
    private static final TextProfile IDLE_PROFILE = new TextProfile(2, 2);

    record Observation(String account, JsonObject payload, JsonObject prompt, long receivedNanos, JsonObject binding,
                       TextProfile savedOrdinaryProfile, TextProfile savedIdleProfile, int status, JsonObject answer) {}

    private final UUID host;
    private final UUID request = UUID.randomUUID();
    private final UUID group;
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private volatile Path archive;
    private Path settings;
    private Map<String, Actor> maids = Map.of();
    private GroupDialogueIdleOpeningScenario.Snapshot initial;
    private GroupDialogueIdleOpeningScenario.Snapshot latest;
    private CompletableFuture<GroupDialogueIdleOpeningScenario.Snapshot> pending;
    private TextProfileSnapshot ordinaryReadback;
    private long enabledNanos;
    private long closedNanos;

    GroupDialogueIdleTextCycleScenario(UUID host) {
        this.host = host;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + request).getBytes(StandardCharsets.UTF_8));
    }

    void start(MinecraftServer server) {
        try {
            archive = root(server).resolve("huhutalk_group_chat").resolve(group + ".json");
            settings = root(server).resolve("huhutalk_group_scheduling.json");
            maids = GroupDialogueIdleOpeningScenario.prepare(server, host, request, group, MEMBERS,
                    "Idle text cycle fixture", LINES.size());
            var created = JSON.fromJson(read(archive).get("group"), Group.class);
            require(created.members().stream().map(Member::actor).filter(maids.values()::contains).toList()
                    .equals(MEMBERS.stream().map(maids::get).toList()), "Idle group did not include the negative candidates first");
            initial = snapshot(server, host, group);
            require(initial.posts().isEmpty() && initial.ledger().isEmpty()
                    && initial.sponsor().own() && initial.sponsor().enabled() && initial.sponsor().used() == 0,
                    "Idle text fixture did not start empty and sponsored");

            var unavailable = MaidStableIdHelper.findMaid(server, maids.get(UNLOADED).id().toString());
            require(unavailable != null, "Missing fixture maid before removal");
            unavailable.discard();
            require(MaidStableIdHelper.findMaid(server, maids.get(UNLOADED).id().toString()) == null,
                    "Removed fixture maid is still loaded");
            var document = read(settings);
            var disabled = document.has("disabledMaids") && !document.get("disabledMaids").isJsonNull()
                    ? document.getAsJsonArray("disabledMaids")
                    : new JsonArray();
            disabled.add(maids.get(DISABLED).id().toString());
            document.add("disabledMaids", disabled);
            override(document, "groupTextOverrides", ORDINARY_PROFILE);
            override(document, "groupIdleTextOverrides", IDLE_PROFILE);
            override(document, "groupAutonomyOverrides", new AutonomyProfile(INTERVAL_SECONDS, false, 0));
            opening(document, true);
            enabledNanos = System.nanoTime();
            Files.writeString(settings, document.toString());
            var readback = GroupChatService.textScheduling(server.getPlayerList().getPlayer(host),
                    new GroupTextSchedulingPayloads.Request(request, group, null, null));
            require(readback.status() == Status.OK
                    && new TextProfileSnapshot(ORDINARY_PROFILE, TextProfileSource.GROUP_OVERRIDE, false)
                            .equals(readback.snapshot()), "Ordinary group scheduling did not read 1/1");
            ordinaryReadback = readback.snapshot();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void override(JsonObject document, String key, Object value) {
        var groups = document.has(key) && !document.get(key).isJsonNull()
                ? document.getAsJsonObject(key) : new JsonObject();
        groups.add(group.toString(), JSON.toJsonTree(value));
        document.add(key, groups);
    }

    private void opening(JsonObject document, boolean enabled) {
        override(document, "groupOverrides", new Scheduling(enabled, document.get("playerRounds").getAsInt(),
                enabled ? 2 : 0));
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && MEMBERS.contains(prompt.get("character").getAsString());
    }

    synchronized Observation reply(String account, JsonObject payload, JsonObject prompt, long receivedNanos) throws IOException {
        int index = http.size();
        boolean valid = index < LINES.size() && "host".equals(account)
                && SPEAKERS.contains(prompt.get("character").getAsString());
        var binding = read(archive).getAsJsonObject("cycle");
        var answer = new JsonObject();
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
            if (index == LINES.size() - 1) answer.addProperty("dialogueDecision", "end_v1");
        }
        var document = read(settings);
        var savedOrdinary = JSON.fromJson(document.getAsJsonObject("groupTextOverrides").get(group.toString()),
                TextProfile.class);
        var savedIdle = JSON.fromJson(document.getAsJsonObject("groupIdleTextOverrides").get(group.toString()),
                TextProfile.class);
        var row = new Observation(account, payload, prompt, receivedNanos, binding, savedOrdinary, savedIdle,
                valid ? 200 : 400, answer);
        http.add(row);
        return row;
    }

    boolean tick(MinecraftServer server) {
        var observed = List.copyOf(http);
        require(observed.size() <= LINES.size() && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected idle text model request, candidate or payer");
        if (observed.size() < LINES.size()) return false;
        if (pending == null) pending = server.submit(() -> sampleAndClose(server));
        if (!pending.isDone()) return false;
        latest = pending.join();
        pending = null;
        if (closedNanos == 0) return false;
        verify(observed);
        return System.nanoTime() - closedNanos >= TimeUnit.SECONDS.toNanos(INTERVAL_SECONDS + 1);
    }

    private GroupDialogueIdleOpeningScenario.Snapshot sampleAndClose(MinecraftServer server) {
        var current = snapshot(server, host, group);
        if (closedNanos == 0 && current.posts().size() >= LINES.size()) {
            try {
                var document = read(settings);
                opening(document, false);
                Files.writeString(settings, document.toString());
                closedNanos = System.nanoTime();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        return current;
    }

    private void verify(List<Observation> observed) {
        var cycle = latest.cycle();
        var id = cycle.get("id").getAsString();
        var firstDelay = TimeUnit.NANOSECONDS.toMillis(observed.getFirst().receivedNanos() - enabledNanos);
        require(firstDelay >= 2_000 && firstDelay <= 5_000, "Idle text opening did not wait 2–5 seconds");
        require(latest.posts().size() == LINES.size() && latest.ledger().size() == LINES.size(),
                "Expected exactly four durable posts and charges");
        var expectedSpeakers = Set.of(maids.get(SPEAKERS.getFirst()), maids.get(SPEAKERS.getLast()));
        var counts = latest.posts().stream().collect(Collectors.groupingBy(row -> row.sender(), Collectors.counting()));
        require(counts.keySet().equals(expectedSpeakers) && counts.values().stream().allMatch(count -> count == 2),
                "Expected exactly two public posts per eligible maid");
        var candidates = cycle.getAsJsonArray("candidates");
        require(candidates.size() == 2 && candidates.asList().stream()
                .map(row -> JSON.fromJson(row, Actor.class)).collect(Collectors.toSet()).equals(expectedSpeakers),
                "Persistent cycle selected unexpected candidates");

        for (int i = 0; i < observed.size(); i++) {
            var row = observed.get(i);
            require(ORDINARY_PROFILE.equals(row.savedOrdinaryProfile()) && IDLE_PROFILE.equals(row.savedIdleProfile()),
                    "Saved ordinary 1/1 and idle 2/2 did not coexist during the idle request");
            var post = latest.posts().get(i);
            var history = row.prompt().getAsJsonArray("messages");
            require(post.type() == MessageType.TEXT && post.text().equals(LINES.get(i))
                    && post.sender().equals(maids.get(row.prompt().get("character").getAsString()))
                    && history.size() == i && row.prompt().has("role") && !row.prompt().has("request"),
                    "Idle text prompt or committed reply did not match");
            for (int previous = 0; previous < i; previous++) {
                var committed = latest.posts().get(previous);
                var prior = history.get(previous).getAsJsonObject();
                require(prior.get("sequence").getAsLong() == committed.sequence()
                        && prior.get("text").getAsString().equals(committed.text()), "Idle history lost a committed reply");
            }
            var charge = latest.ledger().stream().filter(entry -> entry.event().sequence() == post.sequence())
                    .findFirst().orElseThrow();
            var binding = row.binding();
            require(id.equals(binding.get("id").getAsString()) && cycle.get("trigger").equals(binding.get("trigger"))
                    && binding.get("committedThrough").getAsLong() == post.sequence() - 1
                    && charge.operationId().toString().equals(binding.get("paymentOperation").getAsString())
                    && charge.requestId().toString().equals(binding.get("replyRequest").getAsString())
                    && post.sender().equals(JSON.fromJson(binding.get("pendingActor"), Actor.class)),
                    "Model request was not bound to the same persistent cycle");
            require(charge.trigger() == Trigger.IDLE && charge.event().source() == Source.IDLE_EPOCH
                    && charge.call() == null && group.equals(charge.requester())
                    && host.equals(charge.payer()) && charge.payerType() == GroupPaymentService.PayerType.SPONSOR
                    && charge.stage() == GroupPaymentService.Stage.REPLY
                    && charge.status() == GroupPaymentService.Status.SUCCEEDED && charge.units() == 1
                    && post.sender().id().equals(charge.maid()) && charge.submittedAt() != null && charge.settledAt() != null
                    && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(charge.usage()),
                    "Incorrect idle text sponsor settlement or usage");
        }
        var sponsor = latest.sponsor();
        var quota = cycle.getAsJsonObject("quota");
        require("idle-text-cycle".equals(cycle.get("profile").getAsString())
                && "ENDED".equals(cycle.get("state").getAsString())
                && cycle.get("triggerSequence").getAsLong() == 0
                && id.equals(cycle.getAsJsonObject("trigger").get("id").getAsString())
                && cycle.get("successfulTurns").getAsInt() == LINES.size()
                && cycle.get("committedThrough").getAsLong() == latest.posts().getLast().sequence()
                && quota.get("candidateLimit").getAsInt() == 2 && quota.get("turnsPerActor").getAsInt() == 2
                && latest.ledger().stream().map(GroupPaymentService.Entry::requestId).distinct().count() == LINES.size()
                && latest.ledger().stream().map(GroupPaymentService.Entry::operationId).distinct().count() == LINES.size()
                && sponsor.dailyLimit() == LINES.size() && sponsor.used() == LINES.size()
                && sponsor.confirmed() == LINES.size() && sponsor.unknown() == 0 && sponsor.reserved() == 0,
                "Idle text cycle did not finish with exactly four confirmed charges");
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("host", host);
        result.put("maids", maids);
        result.put("eligibility", Map.of(DISABLED, "disabledMaids", UNLOADED, "removed entity"));
        result.put("openingIntervalSeconds", INTERVAL_SECONDS);
        result.put("enabledNanos", enabledNanos);
        result.put("closedNanos", closedNanos);
        result.put("closedWindowMillis", closedNanos == 0 ? 0
                : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closedNanos));
        result.put("ordinaryReadback", ordinaryReadback);
        result.put("ordinaryProfileSource", "groupTextOverrides");
        result.put("idleProfileSource", "groupIdleTextOverrides");
        result.put("initial", initial);
        result.put("latest", latest);
        result.put("http", List.copyOf(http));
        return result;
    }
}
