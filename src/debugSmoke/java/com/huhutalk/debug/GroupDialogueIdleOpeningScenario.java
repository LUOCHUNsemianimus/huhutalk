package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.network.GroupChatPayloads;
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
import net.minecraft.world.level.storage.LevelResource;

final class GroupDialogueIdleOpeningScenario {
    static final String CHECK = "two-maids-idle-opening";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureIdleAster", "FixtureIdleMyrtle");
    private static final List<String> LINES = List.of("The garden is quiet this evening.", "Shall we wait here?");
    private static final long INTERVAL = TimeUnit.SECONDS.toNanos(30);
    private static final int DAILY_LIMIT = 8;

    record Observation(String account, JsonObject prompt, long receivedNanos, int status, JsonObject answer) {}
    record Snapshot(List<Message> posts, JsonObject cycle, List<Entry> ledger, SponsorStatus sponsor) {}

    private final UUID host;
    private final UUID request = UUID.randomUUID();
    private final UUID group;
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private Map<String, Actor> maids = Map.of();
    private Snapshot initial;
    private Snapshot latest;
    private long enabledNanos;
    private long enabledMillis;
    private long quietSince;
    private long nextSample;
    private CompletableFuture<Snapshot> pending;

    GroupDialogueIdleOpeningScenario(UUID host) {
        this.host = host;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host + ":" + request).getBytes(StandardCharsets.UTF_8));
    }

    void start(MinecraftServer server) {
        try {
            maids = prepare(server, host, request, group, NAMES, "Idle opening fixture", DAILY_LIMIT);
            initial = snapshot(server, host, group);
            require(initial.posts().isEmpty() && initial.ledger().isEmpty() && initial.sponsor().used() == 0
                    && initial.sponsor().enabled() && initial.sponsor().own(), "Idle fixture did not start empty and sponsored");

            Path file = root(server).resolve("huhutalk_group_scheduling.json");
            var settings = read(file);
            require(!settings.has("openingIdleSeconds"), "Idle fixture requires the default opening interval");
            var overrides = settings.has("groupOverrides") && !settings.get("groupOverrides").isJsonNull()
                    ? settings.getAsJsonObject("groupOverrides") : new JsonObject();
            overrides.add(group.toString(), JSON.toJsonTree(new Scheduling(true,
                    settings.get("playerRounds").getAsInt(), 2)));
            settings.add("groupOverrides", overrides);
            enabledNanos = System.nanoTime();
            enabledMillis = System.currentTimeMillis();
            Files.writeString(file, settings.toString());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static Map<String, Actor> prepare(MinecraftServer server, UUID host, UUID request, UUID group,
                                     List<String> names, String title, int limit) throws IOException {
        var members = createGroup(server, host, request, names, title);
        GroupChatScheduler.payments(server).enableSponsor(server.getPlayerList().getPlayer(host), group, limit);
        return members;
    }

    static Map<String, Actor> createGroup(MinecraftServer server, UUID host, UUID request,
                                         List<String> names, String title) {
        return createGroup(server, host, request, names, title, null);
    }

    static Map<String, Actor> createGroup(MinecraftServer server, UUID host, UUID request,
                                         List<String> names, String title, UUID peer) {
        var owner = server.getPlayerList().getPlayer(host);
        require(owner != null, "Idle fixture owner disconnected");
        var members = new LinkedHashMap<String, Actor>();
        for (String name : names) {
            var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                    owner.blockPosition().west(4).south(members.size()), name);
            members.put(name, Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
        }
        var selected = new java.util.ArrayList<>(members.values());
        if (peer != null) selected.add(Actor.player(peer));
        GroupChatService.handle(owner, new GroupChatPayloads.Request(request, GroupChatPayloads.Action.CREATE,
                null, 0, title, List.copyOf(selected)));
        return Map.copyOf(members);
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    Observation reply(String account, JsonObject prompt) {
        int index = http.size();
        boolean valid = index < LINES.size() && "host".equals(account);
        var answer = new JsonObject();
        if (valid) {
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
            if (index == 1) answer.addProperty("dialogueDecision", "wait_for_player_v1");
        }
        var row = new Observation(account, prompt, System.nanoTime(), valid ? 200 : 400, answer);
        http.add(row);
        return row;
    }

    boolean tick(MinecraftServer server) {
        var observed = List.copyOf(http);
        require(observed.size() <= 2 && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected idle model request or payer");
        if (observed.size() < 2) return false;
        long now = System.nanoTime();
        if (pending == null) {
            if (now < nextSample) return false;
            pending = server.submit(() -> snapshot(server, host, group));
        }
        if (!pending.isDone()) return false;
        latest = pending.join();
        pending = null;
        nextSample = now + TimeUnit.SECONDS.toNanos(1);
        require(latest.posts().size() <= 2 && latest.ledger().size() <= 2, "Unexpected idle post or charge");
        if (latest.posts().size() < 2) return false;
        verify(observed);
        if (quietSince == 0) quietSince = now;
        return now - quietSince >= INTERVAL + TimeUnit.SECONDS.toNanos(2);
    }

    static Snapshot snapshot(MinecraftServer server, UUID host, UUID group) {
        try {
            var document = read(root(server).resolve("huhutalk_group_chat").resolve(group + ".json"));
            var posts = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> JSON.fromJson(row.getAsJsonObject().get("message"), Message.class)).toList();
            var payments = GroupChatScheduler.payments(server);
            return new Snapshot(posts, document.getAsJsonObject("cycle"),
                    payments.ledger().stream().filter(row -> group.equals(row.group())).toList(),
                    payments.sponsorStatus(server.getPlayerList().getPlayer(host), group, true));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void verify(List<Observation> observed) {
        var first = latest.posts().getFirst();
        var second = latest.posts().getLast();
        require(!first.sender().equals(second.sender()), "Idle continuation repeated the first maid");
        require(interval(TimeUnit.NANOSECONDS.toMillis(observed.getFirst().receivedNanos() - enabledNanos)),
                "First idle request did not wait the default interval");
        for (int i = 0; i < observed.size(); i++) {
            var prompt = observed.get(i).prompt();
            var post = latest.posts().get(i);
            var messages = prompt.getAsJsonArray("messages");
            require(messages.size() == i && prompt.has("role") && post.type() == MessageType.TEXT
                            && post.sender().equals(maids.get(prompt.get("character").getAsString()))
                            && post.text().equals(LINES.get(i)),
                    "Idle prompt history or durable post does not match the scenario");
            if (i == 1) {
                var prior = messages.get(0).getAsJsonObject();
                require(prior.get("sequence").getAsLong() == first.sequence()
                                && first.text().equals(prior.get("text").getAsString()),
                        "Second idle prompt did not contain the committed first post");
            }
            long through = i == 0 ? 0 : first.sequence();
            var entry = latest.ledger().stream().filter(row -> row.event().sequence() == through + 1)
                    .findFirst().orElseThrow();
            require(entry.trigger() == Trigger.IDLE && entry.event().source() == Source.IDLE_EPOCH
                            && group.equals(entry.requester()) && entry.call() == null
                            && entry.stage() == GroupPaymentService.Stage.REPLY
                            && entry.status() == GroupPaymentService.Status.SUCCEEDED
                            && entry.payerType() == GroupPaymentService.PayerType.SPONSOR && host.equals(entry.payer())
                            && post.sender().id().equals(entry.maid()) && entry.units() == 1
                            && entry.submittedAt() != null && entry.settledAt() != null
                            && interval(entry.submittedAt() - (i == 0 ? enabledMillis : first.timestampMillis()))
                            && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(entry.usage()),
                    "Idle request did not settle with the expected sponsor, interval and usage");
        }
        var cycle = latest.cycle();
        require("WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                        && cycle.get("committedThrough").getAsLong() == second.sequence()
                        && latest.ledger().stream().map(Entry::requestId).distinct().count() == 2
                        && latest.ledger().stream().map(Entry::operationId).distinct().count() == 2
                        && latest.sponsor().dailyLimit() == DAILY_LIMIT && latest.sponsor().used() == 2
                        && latest.sponsor().confirmed() == 2 && latest.sponsor().unknown() == 0
                        && latest.sponsor().reserved() == 0,
                "Idle fixture did not persist the wait decision and exactly two confirmed charges");
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("host", host);
        result.put("maids", maids);
        result.put("initial", initial);
        result.put("latest", latest);
        result.put("enabledMillis", enabledMillis);
        result.put("http", List.copyOf(http));
        result.put("quietWindowMillis", quietSince == 0 ? 0 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - quietSince));
        return result;
    }

    private static boolean interval(long millis) {
        return millis >= 30_000 && millis <= 40_000;
    }

    static Path root(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT);
    }

    static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
