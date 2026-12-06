package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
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
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueHighProfileScenario {
    static final String CHECK = "high-profile-model-directed-anchor";
    private static final Gson JSON = new Gson();
    private static final List<String> NAMES = List.of("FixtureHighCedar", "FixtureHighLinden");
    private static final String ANCHOR = "@FixtureHighCedar Can you plan the garden path?";
    private static final List<String> LINES = List.of(
            "We can start at the gate.", "The path should bend around the pond.",
            "Flat stones will make it easier to walk.", "Leave room for flowers along the edge.",
            "We could put a bench under the tree.", "Linden, where should the path end?",
            "Let it end by the greenhouse. Does that work for you?");
    private static final int INTERVAL_SECONDS = 2;

    record Observation(String account, JsonObject prompt, long receivedNanos, int status, JsonObject answer) {}
    private record Post(UUID request, Message message, List<Mention> mentions) {}
    private record Snapshot(List<Post> posts, JsonObject cycle, List<Entry> ledger) {}

    private final UUID host;
    private final UUID group;
    private final UUID create = UUID.randomUUID();
    private final UUID anchor = UUID.randomUUID();
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private Map<String, Actor> maids = Map.of();
    private JsonObject settingsEvidence;
    private Snapshot latest;
    private CompletableFuture<Snapshot> pending;
    private long quietSince;
    private long nextSample;

    GroupDialogueHighProfileScenario(UUID host, UUID owner) {
        this.host = host;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner + ":" + create).getBytes(StandardCharsets.UTF_8));
    }

    void start(MinecraftServer server, net.minecraft.server.level.ServerPlayer owner) {
        try {
            require(owner != null, "High profile owner disconnected");
            var members = new LinkedHashMap<String, Actor>();
            for (String name : NAMES) {
                var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner,
                        owner.blockPosition().south(4).east(members.size()), name);
                members.put(name, Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
            }
            maids = Map.copyOf(members);
            GroupChatService.handle(owner, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                    null, 0, "High profile fixture", java.util.stream.Stream.concat(
                            java.util.stream.Stream.of(Actor.player(host)), members.values().stream()).toList()));

            settingsEvidence = configure(server, group, false);
            latest = snapshot(server);
            require(latest.posts().isEmpty() && latest.cycle() == null && latest.ledger().isEmpty(),
                    "High profile fixture did not start empty");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static JsonObject configure(MinecraftServer server, UUID group, boolean privateOutlet) throws IOException {
        Path path = root(server).resolve("huhutalk_group_scheduling.json");
        var settings = read(path);
        var highGroups = settings.getAsJsonArray("highBudgetGroups");
        if (highGroups == null) {
            highGroups = new JsonArray();
            settings.add("highBudgetGroups", highGroups);
        }
        highGroups.add(group.toString());
        settings.addProperty("highBudgetIntervalSeconds", INTERVAL_SECONDS);
        var overrides = settings.getAsJsonObject("groupTextOverrides");
        if (overrides == null) {
            overrides = new JsonObject();
            settings.add("groupTextOverrides", overrides);
        }
        overrides.add(group.toString(), JSON.toJsonTree(new TextProfile(1, 1)));
        if (privateOutlet) {
            var groups = settings.getAsJsonArray("privateOutletGroups");
            if (groups == null) {
                groups = new JsonArray();
                settings.add("privateOutletGroups", groups);
            }
            groups.add(group.toString());
        }
        Files.writeString(path, settings.toString());
        return read(path);
    }

    void submit() {
        PacketDistributor.sendToServer(new GroupChatPayloads.Request(anchor, GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, ANCHOR, List.of(), null, null, List.of(new Mention(maids.get(NAMES.getFirst()), 0))).payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    Observation reply(String account, JsonObject prompt, long receivedNanos) {
        int index = http.size();
        var names = prompt.getAsJsonObject("participantNames");
        boolean valid = index < LINES.size() && "host".equals(account) && names != null
                && maids.entrySet().stream().allMatch(member -> {
                    var name = names.get(member.getValue().id().toString());
                    return name != null && member.getKey().equals(name.getAsString());
                }) && names.size() == maids.size() && !prompt.has("participantRepliesUsed");
        var answer = new JsonObject();
        if (valid) {
            var next = maids.get(NAMES.get(index == LINES.size() - 2 ? 1 : 0)).id().toString();
            answer.addProperty("mode", "public");
            answer.addProperty("text", LINES.get(index));
            answer.addProperty("nextActor", next);
            if (index == LINES.size() - 1) answer.addProperty("dialogueDecision", "wait_for_player_v1");
        }
        var row = new Observation(account, prompt, receivedNanos, valid ? 200 : 400, answer);
        http.add(row);
        return row;
    }

    boolean tick(MinecraftServer server) {
        var observed = List.copyOf(http);
        require(observed.size() <= LINES.size() && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected high profile supplier request");
        if (observed.size() < LINES.size()) return false;
        long now = System.nanoTime();
        if (pending == null) {
            if (now < nextSample) return false;
            pending = server.submit(() -> snapshot(server));
        }
        if (!pending.isDone()) return false;
        latest = pending.join();
        pending = null;
        nextSample = now + TimeUnit.MILLISECONDS.toNanos(250);
        require(latest.posts().size() <= LINES.size() + 1 && latest.ledger().size() <= LINES.size(),
                "Unexpected high profile post or payment");
        if (latest.posts().size() < LINES.size() + 1) return false;
        verify(observed);
        if (quietSince == 0) quietSince = now;
        return now - quietSince >= TimeUnit.SECONDS.toNanos(2L * INTERVAL_SECONDS + 1);
    }

    private Snapshot snapshot(MinecraftServer server) {
        try {
            var document = read(root(server).resolve("huhutalk_group_chat").resolve(group + ".json"));
            var posts = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> JSON.fromJson(row, Post.class)).toList();
            return new Snapshot(posts, document.getAsJsonObject("cycle"), GroupChatScheduler.payments(server)
                    .ledger().stream().filter(row -> group.equals(row.group())).toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void verify(List<Observation> observed) {
        var opening = latest.posts().getFirst();
        var anchorPost = opening.message();
        require(opening.request().equals(anchor) && anchorPost.sender().equals(Actor.player(host))
                        && ANCHOR.equals(anchorPost.text())
                        && List.of(new Mention(maids.get(NAMES.getFirst()), 0)).equals(opening.mentions()),
                "Durable anchor was not a single public client mention");
        require(latest.ledger().size() == LINES.size()
                        && latest.ledger().stream().map(Entry::requestId).distinct().count() == LINES.size()
                        && latest.ledger().stream().map(Entry::operationId).distinct().count() == LINES.size(),
                "Expected exactly one unique payment operation for every reply");
        for (int i = 0; i < LINES.size(); i++) {
            var row = observed.get(i);
            var prior = latest.posts().get(i).message();
            var post = latest.posts().get(i + 1);
            var message = post.message();
            String name = NAMES.get(i == LINES.size() - 1 ? 1 : 0);
            var maid = maids.get(name);
            require(name.equals(row.prompt().get("character").getAsString())
                            && message.sender().equals(maid) && message.type() == MessageType.TEXT
                            && message.text().equals(LINES.get(i)) && message.sequence() == prior.sequence() + 1,
                    "Model-selected speaker or durable reply did not match");
            require(row.prompt().getAsJsonArray("messages").asList().stream().map(item -> item.getAsJsonObject())
                            .anyMatch(item -> item.get("sequence").getAsLong() == prior.sequence()
                                    && prior.text().equals(item.get("text").getAsString())),
                    "Supplier did not receive the preceding committed post");
            var entry = latest.ledger().stream().filter(item -> item.requestId().equals(post.request()))
                    .findFirst().orElseThrow();
            require(entry.trigger() == Trigger.EXPLICIT && entry.event().source() == Source.GROUP_MESSAGE
                            && entry.event().sequence() == anchorPost.sequence()
                            && host.equals(entry.requester()) && entry.call() == null && maid.id().equals(entry.maid())
                            && entry.stage() == GroupPaymentService.Stage.REPLY
                            && entry.status() == GroupPaymentService.Status.SUCCEEDED
                            && entry.payerType() == GroupPaymentService.PayerType.PERSONAL && host.equals(entry.payer())
                            && entry.llmVersion() == latest.ledger().getFirst().llmVersion()
                            && entry.units() == 0 && entry.submittedAt() != null && entry.settledAt() != null
                            && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(entry.usage()),
                    "Reply did not settle against the original personal payer with the supplier usage");
            if (i > 0) {
                long gap = TimeUnit.NANOSECONDS.toMillis(row.receivedNanos() - observed.get(i - 1).receivedNanos());
                require(gap >= INTERVAL_SECONDS * 1000L && gap <= 8_000
                                && entry.submittedAt() - prior.timestampMillis() >= INTERVAL_SECONDS * 1000L,
                        "Continuation did not observe the configured interval");
            }
        }
        var cycle = latest.cycle();
        require(cycle != null && "high-profile".equals(cycle.get("profile").getAsString())
                        && "WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                        && cycle.get("triggerSequence").getAsLong() == anchorPost.sequence()
                        && cycle.get("committedThrough").getAsLong() == latest.posts().getLast().message().sequence()
                        && cycle.get("successfulTurns").getAsInt() == LINES.size(),
                "The same high profile cycle did not persist the model's wait decision");
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("host", host);
        result.put("maids", maids);
        result.put("anchor", anchor);
        result.put("settings", settingsEvidence);
        result.put("http", List.copyOf(http));
        result.put("latest", latest);
        result.put("quietWindowMillis", quietSince == 0 ? 0 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - quietSince));
        return result;
    }

    private static Path root(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT);
    }

    private static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
