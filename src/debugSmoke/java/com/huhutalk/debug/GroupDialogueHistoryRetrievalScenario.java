package com.huhutalk.debug;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Entry;
import com.huhutalk.network.GroupChatPayloads;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueHistoryRetrievalScenario {
    static final String CHECK = "group-history-retrieval-once";
    private static final String ENABLED = "FixtureRecallEnabled";
    private static final String DISABLED = "FixtureRecallDisabled";
    private static final String TOKEN = "G05_SYNTHETIC_OLD_731";
    private static final String OFFER = "request original public history once";
    private static final String FINAL = "Do not request another query";
    private static final String DISABLED_REPLY = "The recent notes are available.";
    private static final long QUIET_NANOS = 5_000_000_000L;

    record Seed(UUID group, UUID requester, Actor author, String authorName, Actor maid,
                String character, long sequence, boolean enabled) {}
    record Result(int status, JsonObject answer) {}
    private record Observation(String account, JsonObject body, JsonObject prompt, Result response) {}
    private record Snapshot(List<Entry> ledger, JsonObject cycle, List<JsonObject> persistedReplies) {}

    private static final class Run {
        final Seed seed;
        final GroupChatPayloads.Request request;
        final List<Observation> http = new CopyOnWriteArrayList<>();
        final transient int peerOffset;
        Message trigger;
        List<Message> posts = List.of();
        Snapshot committed;
        transient long quietSince;
        transient CompletableFuture<Snapshot> sample;

        Run(Seed seed, int peerOffset) {
            this.seed = seed;
            this.peerOffset = peerOffset;
            request = new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS,
                    seed.group(), 0, "@" + seed.character() + " What did we record earlier?", List.of(),
                    null, null, List.of(new Mention(seed.maid(), 0)));
        }
    }

    private final List<Run> runs = new ArrayList<>();
    private volatile Run active;

    static Seed prepare(ServerPlayer host, ServerPlayer peer, boolean enabled) throws IOException {
        var server = host.server;
        String name = enabled ? ENABLED : DISABLED;
        UUID request = UUID.randomUUID();
        UUID group = UUID.nameUUIDFromBytes(("huhutalk:group:" + peer.getUUID() + ":" + request)
                .getBytes(StandardCharsets.UTF_8));
        var entity = NightGroupVideoAcceptanceDriver.spawnMaid(peer,
                host.blockPosition().south(5).east(enabled ? 1 : 0), name);
        var maid = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(entity)));
        GroupChatService.handle(peer, new GroupChatPayloads.Request(request, GroupChatPayloads.Action.CREATE,
                null, 0, name, List.of(Actor.player(host.getUUID()), maid)));
        long sequence = GroupPayerSmokeAccess.seedPublicHistory(peer, entity, group, TOKEN);
        if (enabled) {
            var file = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json");
            var settings = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            var groups = settings.has("historyRetrievalGroups")
                    ? settings.getAsJsonArray("historyRetrievalGroups") : new JsonArray();
            groups.add(group.toString());
            settings.add("historyRetrievalGroups", groups);
            Files.writeString(file, settings.toString());
        }
        return new Seed(group, host.getUUID(), Actor.player(peer.getUUID()), peer.getGameProfile().getName(),
                maid, name, sequence, enabled);
    }

    UUID group() {
        var run = active;
        return run == null ? null : run.seed.group();
    }

    void submit(Seed seed, NightGroupVideoMediaProbe peer) {
        if (active != null && active.seed.equals(seed)) return;
        var run = new Run(seed, peer.groupMessages().size());
        runs.add(run);
        active = run;
        PacketDistributor.sendToServer(run.request.payload());
    }

    static boolean handles(JsonObject prompt) {
        if (!prompt.has("character")) return false;
        String name = prompt.get("character").getAsString();
        return ENABLED.equals(name) || DISABLED.equals(name);
    }

    Result reply(String account, JsonObject body, JsonObject prompt, String instruction) {
        var run = active;
        var seed = run.seed;
        int index = run.http.size();
        var answer = new JsonObject();
        boolean valid = "host".equals(account) && "qwen-plus".equals(body.get("model").getAsString())
                && seed.character().equals(prompt.get("character").getAsString());
        if (index == 0) {
            valid &= !prompt.toString().contains(TOKEN) && !prompt.has("retrievedHistory")
                    && prompt.has("publicHistorySummary")
                    && prompt.getAsJsonObject("publicHistorySummary").get("through").getAsLong() == seed.sequence()
                    && prompt.has("messages") && prompt.getAsJsonArray("messages").size() == 33
                    && prompt.getAsJsonArray("messages").asList().stream()
                            .allMatch(row -> row.getAsJsonObject().get("sequence").getAsLong() > seed.sequence())
                    && instruction.contains(OFFER) == seed.enabled();
            if (seed.enabled()) {
                answer.addProperty("sequence", seed.sequence());
            } else {
                answer.addProperty("mode", "public");
                answer.addProperty("text", DISABLED_REPLY);
            }
        } else if (index == 1 && seed.enabled()) {
            var rows = prompt.getAsJsonArray("retrievedHistory");
            valid &= instruction.contains(FINAL) && !instruction.contains(OFFER) && rows != null && rows.size() == 1;
            if (valid) {
                var row = rows.get(0).getAsJsonObject();
                var sender = row.getAsJsonObject("sender");
                valid = seed.author().id().toString().equals(sender.get("id").getAsString())
                        && seed.author().kind().name().equals(sender.get("kind").getAsString())
                        && seed.authorName().equals(row.get("author").getAsString())
                        && seed.sequence() == row.get("sequence").getAsLong()
                        && TOKEN.equals(row.get("text").getAsString())
                        && run.http.getFirst().prompt().get("replyTo").equals(prompt.get("replyTo"));
                answer.addProperty("mode", "public");
                answer.addProperty("text", "I found " + row.get("author").getAsString() + "'s note #"
                        + row.get("sequence").getAsLong() + " with " + row.get("text").getAsString() + ".");
            }
        } else {
            valid = false;
        }
        if (answer.has("mode")) answer.addProperty("dialogueDecision", "end_v1");
        var result = new Result(valid ? 200 : 400, answer);
        run.http.add(new Observation(account, body, prompt, result));
        return result;
    }

    boolean tick(MinecraftServer server, NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe peer) {
        var run = active;
        if (run.trigger == null) {
            var ack = host.takeResponse(run.request.id());
            if (ack == null) return false;
            require(ack.status() == GroupChatPayloads.Status.OK && ack.messages().size() == 1,
                    "History fixture mention submission failed");
            run.trigger = ack.messages().getFirst();
            require(run.trigger.sender().equals(Actor.player(run.seed.requester()))
                            && run.trigger.text().equals(run.request.text()),
                    "History fixture trigger differs from the submitted mention");
        }
        var messages = peer.groupMessages();
        run.posts = messages.subList(run.peerOffset, messages.size()).stream()
                .filter(row -> row.sequence() > run.trigger.sequence()).toList();
        int count = run.seed.enabled() ? 2 : 1;
        var observed = List.copyOf(run.http);
        require(observed.size() <= count && observed.stream().allMatch(row -> row.response().status() == 200),
                "Unexpected history fixture HTTP request");
        require(run.posts.size() <= 1, "Unexpected additional recipient message");
        if (observed.size() < count || run.posts.isEmpty()) return false;
        if (run.quietSince == 0) run.quietSince = System.nanoTime();
        if (System.nanoTime() - run.quietSince < QUIET_NANOS) return false;
        if (run.sample == null) run.sample = server.submit(() -> snapshot(server, run.seed.group(), run.trigger.sequence()));
        if (!run.sample.isDone()) return false;
        run.committed = run.sample.join();
        var post = run.posts.getFirst();
        require(post.sender().equals(run.seed.maid())
                        && post.text().equals(observed.getLast().response().answer().get("text").getAsString()),
                "Recipient did not see the final model text from the selected maid");
        var cycle = run.committed.cycle();
        require("ENDED".equals(cycle.get("state").getAsString())
                        && cycle.get("successfulTurns").getAsInt() == 1
                        && cycle.get("committedThrough").getAsLong() == post.sequence()
                        && post.sequence() == run.trigger.sequence() + 1,
                "History fixture public cycle did not commit exactly one reply");
        var ledger = run.committed.ledger();
        require(ledger.size() == count && ledger.stream().map(Entry::requestId).distinct().count() == count
                        && ledger.stream().map(Entry::operationId).distinct().count() == count,
                "History fixture ledger count or request identity mismatch");
        var first = ledger.getFirst();
        require(ledger.stream().allMatch(row -> row.status() == GroupPaymentService.Status.SUCCEEDED
                        && row.submittedAt() != null && row.settledAt() != null
                        && row.trigger() == Trigger.EXPLICIT && row.stage() == GroupPaymentService.Stage.REPLY
                        && row.call() == null && row.event().equals(first.event())
                        && row.event().sequence() == run.trigger.sequence()
                        && row.maid().equals(run.seed.maid().id())
                        && row.payerType() == GroupPaymentService.PayerType.PERSONAL
                        && row.payer().equals(run.seed.requester()) && row.requester().equals(run.seed.requester())
                        && row.provider().equals("dashscope-llm")
                        && row.authorizationVersion() == first.authorizationVersion()
                        && row.llmVersion() == first.llmVersion()),
                "History fixture ledger did not settle under the same authorized payer and provider");
        var replies = run.committed.persistedReplies();
        require(replies.size() == 1, "Expected exactly one persisted reply after the mention");
        var persisted = replies.getFirst();
        var message = persisted.getAsJsonObject("message");
        var sender = message.getAsJsonObject("sender");
        require(message.get("sequence").getAsLong() == post.sequence()
                        && sender.get("kind").getAsString().equals(post.sender().kind().name())
                        && sender.get("id").getAsString().equals(post.sender().id().toString())
                        && message.get("text").getAsString().equals(post.text()),
                "Persisted reply differs from the recipient broadcast");
        // The public entry uses the turn request. Retrieval reserves a separate request for the final response.
        UUID turnRequest = UUID.fromString(persisted.get("request").getAsString());
        UUID finalRequest = run.seed.enabled()
                ? UUID.nameUUIDFromBytes(("group-text-retrieval-reply:" + turnRequest).getBytes(StandardCharsets.UTF_8))
                : turnRequest;
        require(ledger.stream().anyMatch(row -> row.requestId().equals(turnRequest))
                        && ledger.stream().anyMatch(row -> row.requestId().equals(finalRequest)),
                "Persisted reply request does not link to the final provider ledger request");
        return true;
    }

    private static Snapshot snapshot(MinecraftServer server, UUID group, long after) {
        try {
            var ledger = GroupChatScheduler.payments(server).ledger().stream()
                    .filter(entry -> group.equals(entry.group())).toList();
            var file = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_chat").resolve(group + ".json");
            var document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            var replies = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> row.getAsJsonObject())
                    .filter(row -> row.getAsJsonObject("message").get("sequence").getAsLong() > after)
                    .toList();
            return new Snapshot(ledger, document.getAsJsonObject("cycle"), replies);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    Map<String, Object> evidence() {
        return Map.of("runs", runs, "quietWindowMillis", QUIET_NANOS / 1_000_000);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
