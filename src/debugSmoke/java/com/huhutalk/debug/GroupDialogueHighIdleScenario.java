package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;

import com.huhutalk.debug.GroupDialogueIdleOpeningScenario.Snapshot;

import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.createGroup;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.read;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.require;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.root;
import static com.huhutalk.debug.GroupDialogueIdleOpeningScenario.snapshot;

final class GroupDialogueHighIdleScenario {
    static final String CHECK = "high-profile-idle-epoch";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureIdleHazel", "FixtureIdleRowan");
    private static final String DISABLED = "FixtureIdleDisabled";
    private static final List<String> LINES = List.of("The garden is quiet.", "The lantern by the gate is lit.",
            "The path is ready for visitors.");
    private static final int REQUESTS = 1 + LINES.size();
    private static final int SPONSOR_LIMIT = REQUESTS + 1;
    private static final long CREATE_SPACING = TimeUnit.MILLISECONDS.toNanos(100);
    private static final int INTERVAL_SECONDS = 30;
    private static final long INTERVAL = TimeUnit.SECONDS.toNanos(INTERVAL_SECONDS);
    private static final TextProfile LOW = new TextProfile(1, 1);

    record Observation(String account, JsonObject payload, JsonObject prompt, long receivedNanos,
                       JsonObject cycle, int status, JsonObject answer) {}
    private record Sample(Snapshot high, Snapshot disabled) {}
    private record Creation(int tick, long checkedAtNanos) {}

    private final UUID host;
    private final UUID create = UUID.randomUUID();
    private final UUID createDisabled = UUID.randomUUID();
    private final UUID group;
    private final UUID disabled;
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private volatile Map<String, Actor> maids = Map.of();
    private Path archive;
    private Path settings;
    private JsonObject enabledSettings;
    private JsonObject closedSettings;
    private Sample initial;
    private Creation positiveCreation;
    private Creation negativeCreation;
    private Sample latest;
    private Snapshot silence;
    private CompletableFuture<Sample> pending;
    private CompletableFuture<Void> closing;
    private long enabledAt;
    private final long playerQuietAt = System.nanoTime();
    private long waitingAt;
    private long observedUntil;
    private List<Message> broadcasts = List.of();
    private long nextSample;

    GroupDialogueHighIdleScenario(UUID host) {
        this.host = host;
        group = groupId(create);
        disabled = groupId(createDisabled);
    }

    UUID group() {
        return group;
    }

    private UUID groupId(UUID request) {
        return UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + request).getBytes(StandardCharsets.UTF_8));
    }

    void start(MinecraftServer server) {
        try {
            archive = root(server).resolve("huhutalk_group_chat").resolve(group + ".json");
            settings = root(server).resolve("huhutalk_group_scheduling.json");
            maids = createGroup(server, host, create, NAMES, "Sponsored high idle fixture");
            positiveCreation = authorizeCreatedGroup(server, group, maids);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Creation authorizeCreatedGroup(MinecraftServer server, UUID id, Map<String, Actor> members)
            throws IOException {
        var document = read(archive.resolveSibling(id + ".json"));
        var persisted = JSON.fromJson(document.get("group"), Group.class);
        require(id.equals(persisted.id()) && host.toString().equals(document.get("creator").getAsString())
                && persisted.member(Actor.player(host)) != null && persisted.members().size() == members.size() + 1
                && members.values().stream().allMatch(actor -> {
                    var member = persisted.member(actor);
                    return member != null && host.equals(member.owner());
                }), "High idle CREATE persisted unexpected members or owner for " + id);
        var owner = server.getPlayerList().getPlayer(host);
        require(owner != null, "High idle fixture owner disconnected");
        var payments = GroupChatScheduler.payments(server);
        require(payments.sponsorStatus(owner, id, true).mayEnable(), "High idle sponsor lacks permission for " + id);
        payments.enableSponsor(owner, id, SPONSOR_LIMIT);
        return new Creation(server.getTickCount(), System.nanoTime());
    }

    private Sample sampleOrFinishSetup(MinecraftServer server) {
        if (enabledAt != 0) return sample(server);
        if (server.getTickCount() <= positiveCreation.tick()
                || System.nanoTime() - positiveCreation.checkedAtNanos() <= CREATE_SPACING) return null;
        try {
            var members = createGroup(server, host, createDisabled, List.of(DISABLED), "Disabled high idle fixture");
            negativeCreation = authorizeCreatedGroup(server, disabled, members);
            var owner = server.getPlayerList().getPlayer(host);
            for (var actor : maids.values()) {
                var maid = MaidStableIdHelper.findMaid(server, actor.id().toString());
                require(maid != null, "High idle summary maid is unavailable");
                GroupPayerSmokeAccess.seedPublicHistory(owner, maid, group, "Earlier garden observation");
            }
            initial = sample(server);
            require(initial.high().cycle() == null && initial.high().ledger().isEmpty()
                    && initial.disabled().cycle() == null && initial.disabled().ledger().isEmpty()
                    && initial.high().sponsor().used() == 0 && initial.disabled().sponsor().used() == 0,
                    "High idle groups lack a clean initial history and sponsor ledger");
            verifySponsor(initial.high(), initial.high());
            verifySponsor(initial.disabled(), initial.disabled());
            var document = read(settings);
            for (var id : List.of(group, disabled)) {
                override(document, "groupOverrides", id, new Scheduling(true, document.get("playerRounds").getAsInt(), id.equals(group) ? 2 : 0));
                override(document, "groupAutonomyOverrides", id, new AutonomyProfile(INTERVAL_SECONDS, false, 0));
                array(document, "highBudgetGroups").add(id.toString());
            }
            override(document, "groupTextOverrides", group, LOW);
            override(document, "groupIdleTextOverrides", group, LOW);
            enabledAt = System.nanoTime();
            Files.writeString(settings, document.toString());
            enabledSettings = read(settings);
            verifyProfiles(server, enabledSettings);
            require(enabledSettings.getAsJsonObject("groupOverrides").get(disabled.toString())
                            .equals(JSON.toJsonTree(new Scheduling(true, document.get("playerRounds").getAsInt(), 0)))
                    && array(enabledSettings, "highBudgetGroups").asList().stream()
                            .anyMatch(row -> disabled.toString().equals(row.getAsString()))
                    && array(enabledSettings.deepCopy(), "disabledGroups").asList().stream()
                            .noneMatch(row -> disabled.toString().equals(row.getAsString())),
                    "Negative control must use high budget with the explicit legacy true/0 override");
            return initial;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static JsonArray array(JsonObject document, String key) {
        if (!document.has(key) || document.get(key).isJsonNull()) document.add(key, new JsonArray());
        return document.getAsJsonArray(key);
    }

    private static void override(JsonObject document, String key, UUID group, Object value) {
        if (!document.has(key) || document.get(key).isJsonNull()) document.add(key, new JsonObject());
        document.getAsJsonObject(key).add(group.toString(), JSON.toJsonTree(value));
    }

    private void verifyProfiles(MinecraftServer server, JsonObject document) {
        var ordinary = GroupChatService.textScheduling(server.getPlayerList().getPlayer(host),
                new GroupTextSchedulingPayloads.Request(create, group, null, null));
        require(ordinary.status() == Status.OK && LOW.equals(ordinary.snapshot().profile())
                && JSON.toJsonTree(LOW).equals(document.getAsJsonObject("groupIdleTextOverrides").get(group.toString())),
                "Low ordinary and idle N/R settings must remain 1/1");
    }

    static boolean handles(JsonObject prompt) {
        if (!prompt.has("character")) return false;
        var name = prompt.get("character").getAsString();
        return NAMES.contains(name) || DISABLED.equals(name);
    }

    synchronized Observation reply(String account, JsonObject payload, JsonObject prompt, long receivedNanos)
            throws IOException {
        int index = http.size();
        var cycle = read(archive).getAsJsonObject("cycle");
        var actor = maids.get(prompt.get("character").getAsString());
        boolean valid = index < REQUESTS && actor != null && "host".equals(account);
        var answer = new JsonObject();
        if (valid && index == 0) {
            answer.addProperty("mode", "silence");
            answer.addProperty("text", "");
        } else if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index - 1));
            if (index == REQUESTS - 1) {
                answer.addProperty("dialogueDecision", "wait_for_player_v1");
            } else {
                var candidates = cycle.getAsJsonArray("candidates").asList().stream()
                        .map(row -> JSON.fromJson(row, Actor.class)).toList();
                var next = index == 1 ? actor : candidates.stream().filter(item -> !actor.equals(item))
                        .findFirst().orElseThrow();
                require(candidates.contains(next), "Selected high idle continuation actor outside the cycle");
                answer.addProperty("nextActor", next.id().toString());
            }
        }
        var row = new Observation(account, payload, prompt, receivedNanos, cycle, valid ? 200 : 400, answer);
        http.add(row);
        return row;
    }

    private Sample sample(MinecraftServer server) {
        return new Sample(snapshot(server, host, group), snapshot(server, host, disabled));
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe media) {
        var observed = List.copyOf(http);
        require(observed.size() <= REQUESTS && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected high idle request or disabled group request");
        if (closing != null) {
            if (!closing.isDone()) return false;
            closing.join();
            return true;
        }
        long now = System.nanoTime();
        if (pending == null) {
            if (now < nextSample) return false;
            pending = server.submit(() -> sampleOrFinishSetup(server));
        }
        if (!pending.isDone()) return false;
        latest = pending.join();
        pending = null;
        nextSample = now + TimeUnit.MILLISECONDS.toNanos(250);
        if (latest == null) return false;
        require(latest.disabled().equals(initial.disabled()), "Disabled group changed posts, cycle or sponsor ledger");
        var current = latest.high();
        long through = initial.high().posts().getLast().sequence();
        if (silence == null && current.cycle() != null && "ENDED".equals(current.cycle().get("state").getAsString())
                && current.ledger().size() == 1 && current.ledger().getFirst().settledAt() != null) {
            require(current.posts().equals(initial.high().posts()) && current.cycle().get("successfulTurns").getAsInt() == 0
                    && current.cycle().get("committedThrough").getAsLong() == through,
                    "Paid silence changed history or recorded a successful post");
            silence = current;
        }
        if (observed.size() < REQUESTS || current.cycle() == null
                || !"WAITING_FOR_PLAYER".equals(current.cycle().get("state").getAsString())
                || current.ledger().size() < REQUESTS || current.ledger().stream().anyMatch(row -> row.settledAt() == null)) {
            return false;
        }
        verify(observed, current, through);
        if (waitingAt == 0) waitingAt = now;
        broadcasts = media.groupMessages().stream().filter(post -> LINES.contains(post.text())).toList();
        var replies = current.posts().subList(initial.high().posts().size(), current.posts().size());
        if (now - waitingAt < INTERVAL + TimeUnit.SECONDS.toNanos(1)) return false;
        require(broadcasts.equals(replies), "High idle broadcasts did not match durable replies");
        observedUntil = now;
        closing = server.submit(() -> close(server));
        return false;
    }

    private void close(MinecraftServer server) {
        try {
            var document = read(settings);
            override(document, "groupOverrides", group, new Scheduling(false, document.get("playerRounds").getAsInt(), 0));
            array(document, "highBudgetGroups").asList().removeIf(row -> group.toString().equals(row.getAsString())
                    || disabled.toString().equals(row.getAsString()));
            Files.writeString(settings, document.toString());
            closedSettings = read(settings);
            verifyProfiles(server, closedSettings);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void verifySponsor(Snapshot baseline, Snapshot current) {
        var sponsor = current.sponsor();
        require(sponsor.own() && sponsor.enabled() && !sponsor.paused() && !sponsor.unlimited()
                && sponsor.version() == baseline.sponsor().version()
                && sponsor.dailyLimit() == SPONSOR_LIMIT && sponsor.used() < sponsor.dailyLimit(),
                "High idle sponsor lacks a remaining unit under the original authorization");
    }

    private void verify(List<Observation> observed, Snapshot current, long through) {
        verifySponsor(initial.high(), current);
        require(current.sponsor().used() == REQUESTS && current.sponsor().confirmed() == REQUESTS,
                "High idle WAIT must retain one available unit after four confirmed charges");
        var first = observed.getFirst();
        var opening = observed.get(1);
        var cycle = current.cycle();
        require(silence != null && silence.cycle().get("id").equals(first.cycle().get("id"))
                && !first.cycle().get("id").equals(opening.cycle().get("id"))
                && opening.cycle().get("id").equals(cycle.get("id"))
                && opening.cycle().get("committedThrough").getAsLong() == through
                && first.receivedNanos() - enabledAt >= INTERVAL
                && opening.receivedNanos() - first.receivedNanos() >= INTERVAL - TimeUnit.MILLISECONDS.toNanos(250),
                "Second high idle opening did not use a fresh cycle at the same waterline after a full interval");
        require(current.posts().size() == initial.high().posts().size() + LINES.size()
                && current.posts().subList(0, initial.high().posts().size()).equals(initial.high().posts())
                && "high-idle-text-cycle".equals(cycle.get("profile").getAsString())
                && cycle.get("successfulTurns").getAsInt() == LINES.size()
                && cycle.get("committedThrough").getAsLong() == current.posts().getLast().sequence()
                && current.ledger().size() == REQUESTS
                && current.ledger().stream().map(GroupPaymentService.Entry::requestId).distinct().count() == REQUESTS
                && current.ledger().stream().map(GroupPaymentService.Entry::operationId).distinct().count() == REQUESTS
                && current.sponsor().reserved() == 0 && current.sponsor().unknown() == 0,
                "High idle wait changed durable history or produced unexpected payment activity");
        require(observed.stream().anyMatch(row -> row.prompt().has("publicHistorySummary")),
                "No high idle model request included the authorized history summary");
        for (int i = 0; i < observed.size(); i++) {
            var row = observed.get(i);
            var binding = row.cycle();
            var actor = maids.get(row.prompt().get("character").getAsString());
            var charge = current.ledger().stream()
                    .filter(entry -> entry.requestId().toString().equals(binding.get("replyRequest").getAsString()))
                    .findFirst().orElseThrow();
            require(binding.get("id").equals(i == 0 ? first.cycle().get("id") : cycle.get("id"))
                    && binding.get("paymentOperation").getAsString().equals(charge.operationId().toString())
                    && group.toString().equals(binding.getAsJsonObject("trigger").get("group").getAsString())
                    && group.equals(charge.group()) && group.equals(charge.requester()) && charge.call() == null
                    && host.equals(charge.payer()) && charge.payerType() == GroupPaymentService.PayerType.SPONSOR
                    && charge.authorizationVersion() == current.sponsor().version()
                    && charge.trigger() == Trigger.IDLE && charge.event().source() == Source.IDLE_EPOCH
                    && charge.event().sequence() == through + 1 && charge.maid().equals(actor.id())
                    && charge.stage() == GroupPaymentService.Stage.REPLY
                    && charge.status() == GroupPaymentService.Status.SUCCEEDED && charge.submittedAt() != null,
                    "High idle HTTP did not match its cycle, payer and source");
            for (var element : row.prompt().getAsJsonArray("messages")) {
                var message = element.getAsJsonObject();
                require(current.posts().stream().anyMatch(post -> post.sequence() == message.get("sequence").getAsLong()
                        && post.text().equals(message.get("text").getAsString())),
                        "High idle prompt contained a message absent from durable history");
            }
            if (i == 0) continue;
            var post = current.posts().get(initial.high().posts().size() + i - 1);
            require(post.sequence() == through + i && post.type() == MessageType.TEXT && post.sender().equals(actor) && post.text().equals(LINES.get(i - 1)),
                    "High idle public reply did not match the actual model request");
            if (i > 1) require(actor.id().toString().equals(observed.get(i - 1).answer().get("nextActor").getAsString()),
                    "High idle continuation ignored the selected actor");
        }
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("disabledGroup", disabled);
        result.put("host", host);
        result.put("positiveCreation", positiveCreation);
        result.put("negativeCreation", negativeCreation);
        result.put("enabledSettings", enabledSettings);
        result.put("closedSettings", closedSettings);
        result.put("playerQuietAtNanos", playerQuietAt);
        result.put("enabledAtNanos", enabledAt);
        result.put("waitingAtNanos", waitingAt);
        result.put("observedUntilNanos", observedUntil);
        result.put("broadcasts", broadcasts);
        result.put("initial", initial);
        result.put("silence", silence);
        result.put("latest", latest);
        result.put("http", List.copyOf(http));
        return result;
    }
}
