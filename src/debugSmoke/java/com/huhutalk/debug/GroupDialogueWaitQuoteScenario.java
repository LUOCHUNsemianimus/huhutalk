package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueWaitQuoteScenario {
    static final String CHECK = "high-profile-player-quoted-continuation";
    private static final Gson JSON = new Gson();
    private static final String FIRST = "FixtureQuoteAlder";
    private static final String SECOND = "FixtureQuoteHazel";
    private static final String ANCHOR = "@" + FIRST + " Can you plan the lantern colors?";
    private static final String OPENING = "Hazel, let's plan the lantern colors.";
    private static final String QUESTION = "Should we hang the amber lantern by the gate?";
    private static final String PEER_TEXT = "I would put it near the barn.";
    private static final String HOST_TEXT = "Yes, put the amber lantern by the gate.";
    private static final String REPLY = "I'll put the amber lantern by the gate. Shall we add a blue one?";
    private static final long QUIET = TimeUnit.SECONDS.toNanos(5);
    // Cross GroupChatService's 100 ms network throttle after the first acknowledgement.
    private static final long REPLAY_DELAY = TimeUnit.MILLISECONDS.toNanos(150);

    private record Post(UUID request, Message message) {}
    private record Snapshot(List<Post> posts, JsonObject cycle, List<GroupPaymentService.Entry> ledger,
                            GroupPaymentService.SponsorStatus sponsor, String quoteId, String answerId) {}

    private final UUID host;
    private final UUID owner;
    private final UUID create = UUID.randomUUID();
    private final UUID anchor = UUID.randomUUID();
    private final UUID peerAnswer = UUID.randomUUID();
    private final UUID hostAnswer = UUID.randomUUID();
    private final List<GroupDialogueHighProfileScenario.Observation> http = new CopyOnWriteArrayList<>();
    private Actor first;
    private Actor second;
    private CompletableFuture<Snapshot> sample;
    private Snapshot waiting;
    private Snapshot rejected;
    private Snapshot latest;
    private JsonObject settings;
    private long quietSince;
    private long nextSample;
    private Request answer;
    private Response firstAnswerResponse;
    private Response replayAnswerResponse;
    private long replayAfter;
    private boolean replaySent;
    private Message hostDisplay;
    private Message peerDisplay;
    final UUID group;

    GroupDialogueWaitQuoteScenario(UUID host, UUID owner) {
        this.host = host;
        this.owner = owner;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner + ":" + create).getBytes(StandardCharsets.UTF_8));
    }

    void start(MinecraftServer server, ServerPlayer peer) throws IOException {
        first = spawn(peer, FIRST, 0);
        second = spawn(peer, SECOND, 1);
        GroupChatService.handle(peer, new Request(create, Action.CREATE, null, 0,
                "Quoted wait fixture", List.of(Actor.player(host), first, second)));
        GroupDialogueHighProfileScenario.configure(server, group, false);
        GroupChatScheduler.payments(server).enableSponsor(server.getPlayerList().getPlayer(host), group, 4);
    }

    private static Actor spawn(ServerPlayer owner, String name, int offset) {
        var maid = NightGroupVideoAcceptanceDriver.spawnMaid(owner, owner.blockPosition().south(6).east(offset), name);
        return Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)));
    }

    void submit() {
        PacketDistributor.sendToServer(new Request(anchor, Action.SEND_MENTIONS, group, 0, ANCHOR,
                List.of(), null, null, List.of(new Mention(first, 0))).payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && List.of(FIRST, SECOND).contains(prompt.get("character").getAsString());
    }

    GroupDialogueHighProfileScenario.Observation reply(String account, JsonObject prompt, long receivedNanos) {
        int index = http.size();
        boolean valid = index < 3 && "host".equals(account)
                && (index == 0 ? FIRST : SECOND).equals(prompt.get("character").getAsString());
        var response = new JsonObject();
        if (valid) {
            response.addProperty("mode", "public");
            response.addProperty("text", List.of(OPENING, QUESTION, REPLY).get(index));
            if (index == 0) response.addProperty("nextActor", second.id().toString());
            else response.addProperty("dialogueDecision", "wait_for_player_v1");
        }
        var row = new GroupDialogueHighProfileScenario.Observation(account, prompt, receivedNanos,
                valid ? 200 : 400, response);
        http.add(row);
        return row;
    }

    boolean tick(MinecraftServer server, DiamondCoopLocalPlayer peer,
                 NightGroupVideoMediaProbe hostMedia, NightGroupVideoMediaProbe peerMedia) {
        long now = System.nanoTime();
        require(http.size() <= (answer == null ? 2 : 3) && http.stream().allMatch(row -> row.status() == 200),
                "Unexpected quoted wait provider traffic");
        if (sample == null) {
            if (now < nextSample) return false;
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
        nextSample = now + TimeUnit.MILLISECONDS.toNanos(250);
        if (waiting == null) {
            if (latest.quoteId() == null) return false;
            require(latest.posts().size() == 3 && latest.ledger().size() == 2 && http.size() == 2,
                    "Expected exactly two paid public opening turns");
            verifyPost(0, anchor, Actor.player(host), ANCHOR);
            verifyPost(1, null, first, OPENING);
            verifyPost(2, null, second, QUESTION);
            verifyWait(2);
            verifyPaid(1, first, 0);
            verifyPaid(2, second, 0);
            Message question = latest.posts().getLast().message();
            if (!hostMedia.groupMessages().contains(question) || !peerMedia.groupMessages().contains(question)) return false;
            waiting = latest;
            peer.sendPayload(quote(peerAnswer, PEER_TEXT).payload());
            return false;
        }
        if (answer == null) {
            if (latest.posts().size() == 3) return false;
            require(latest.posts().size() == 4 && latest.cycle().equals(waiting.cycle())
                            && latest.ledger().equals(waiting.ledger()) && http.size() == 2,
                    "The peer quote took over the personal wait or caused provider work");
            verifyQuote(3, peerAnswer, owner, PEER_TEXT);
            if (quietSince == 0) quietSince = now;
            if (now - quietSince < QUIET) return false;
            rejected = latest;
            answer = quote(hostAnswer, HOST_TEXT);
            PacketDistributor.sendToServer(answer.payload());
            quietSince = 0;
            return false;
        }
        require(latest.posts().size() <= 6 && latest.ledger().size() <= 3,
                "Duplicate input, reply or settlement");
        if (firstAnswerResponse == null) {
            var response = hostMedia.takeResponse(hostAnswer);
            if (response == null) return false;
            require(response.status() == Status.OK && response.messages().size() == 1,
                    "First host quote did not return one message with OK: " + response.status());
            firstAnswerResponse = response;
            replayAfter = System.nanoTime() + REPLAY_DELAY;
        }
        if (latest.posts().size() < 5) return false;
        verifyQuote(4, hostAnswer, host, HOST_TEXT);
        Message submitted = latest.posts().get(4).message();
        require(firstAnswerResponse.messages().equals(List.of(submitted)),
                "First host quote did not acknowledge the durable answer");
        if (!replaySent) {
            if (now < replayAfter) return false;
            PacketDistributor.sendToServer(answer.payload());
            replaySent = true;
            return false;
        }
        if (replayAnswerResponse == null) {
            var response = hostMedia.takeResponse(hostAnswer);
            if (response == null) return false;
            require(response.status() == Status.OK && response.messages().equals(List.of(submitted)),
                    "Host quote replay did not return the durable answer with OK: " + response.status());
            replayAnswerResponse = response;
        }
        if (latest.posts().size() < 6 || latest.ledger().size() < 3) return false;
        verifyPost(5, null, second, REPLY);
        verifyPaid(1, first, 0);
        verifyPaid(2, second, 0);
        verifyPaid(5, second, 4);
        require(latest.ledger().containsAll(waiting.ledger()), "The opening settlements changed after continuation");
        require(http.size() == 3 && latest.cycle().get("id").equals(waiting.cycle().get("id"))
                        && latest.cycle().get("triggerSequence").getAsLong() == submitted.sequence(),
                "The reply did not use the original cycle");
        verifyWait(3);
        verifyPrompt();
        Message reply = latest.posts().getLast().message();
        require(reply.quote() != null && reply.quote().id().equals(latest.answerId())
                        && reply.quote().sequence() == submitted.sequence(),
                "The public continuation does not quote the durable answer");
        hostDisplay = hostMedia.groupMessages().stream().filter(reply::equals).findFirst().orElse(null);
        peerDisplay = peerMedia.groupMessages().stream().filter(reply::equals).findFirst().orElse(null);
        if (hostDisplay == null || peerDisplay == null) return false;
        if (quietSince == 0) quietSince = now;
        return now - quietSince >= QUIET;
    }

    private Request quote(UUID request, String text) {
        return new Request(request, Action.SEND_QUOTE, group, 0, text,
                List.of(), null, null, List.of(), waiting.quoteId());
    }

    private Snapshot snapshot(MinecraftServer server) throws IOException {
        var root = server.getWorldPath(LevelResource.ROOT);
        var document = JsonParser.parseString(Files.readString(root.resolve("huhutalk_group_chat")
                .resolve(group + ".json"))).getAsJsonObject();
        var posts = document.getAsJsonArray("entries").asList().stream().map(row -> JSON.fromJson(row, Post.class)).toList();
        var cycle = document.getAsJsonObject("cycle");
        var payments = GroupChatScheduler.payments(server);
        var player = server.getPlayerList().getPlayer(host);
        var ledger = payments.ledger().stream().filter(row -> group.equals(row.group())).toList();
        var sponsor = payments.sponsorStatus(player, group, true);
        require(sponsor.enabled() && sponsor.own() && sponsor.used() == 0 && sponsor.reserved() == 0,
                "The armed sponsor did not stay unused");
        var archive = GroupChatService.archive(player, group);
        var question = archive.stream().filter(row -> QUESTION.equals(row.text()))
                .findFirst().orElse(null);
        if (settings == null && question != null && cycle != null
                && "WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())) {
            var path = root.resolve("huhutalk_group_scheduling.json");
            var config = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
            override(config, "groupOverrides", new Scheduling(true, config.get("playerRounds").getAsInt(), 2));
            override(config, "groupIdleTextOverrides", new TextProfile(2, 2));
            override(config, "groupAutonomyOverrides", new AutonomyProfile(2, false, 0));
            Files.writeString(path, config.toString());
            settings = config;
        }
        var answerId = posts.stream().filter(post -> hostAnswer.equals(post.request())).findFirst()
                .flatMap(post -> archive.stream().filter(row -> row.sequence() == post.message().sequence()).findFirst())
                .map(row -> row.id()).orElse(null);
        return new Snapshot(posts, cycle, ledger, sponsor, settings == null ? null : question.id(), answerId);
    }

    private void override(JsonObject config, String key, Object value) {
        if (!config.has(key)) config.add(key, new JsonObject());
        config.getAsJsonObject(key).add(group.toString(), JSON.toJsonTree(value));
    }

    private void verifyPost(int index, UUID request, Actor sender, String text) {
        var post = latest.posts().get(index);
        require((request == null || request.equals(post.request())) && sender.equals(post.message().sender())
                        && text.equals(post.message().text())
                        && (index == 0 || post.message().sequence() == latest.posts().get(index - 1).message().sequence() + 1),
                "Unexpected durable post at index " + index);
    }

    private void verifyQuote(int index, UUID request, UUID player, String text) {
        verifyPost(index, request, Actor.player(player), text);
        var quote = latest.posts().get(index).message().quote();
        require(quote != null && waiting.quoteId().equals(quote.id())
                        && quote.sequence() == waiting.posts().getLast().message().sequence(),
                "Stored input does not quote the real question");
    }

    private void verifyWait(int turns) {
        var cycle = latest.cycle();
        require(cycle != null && !cycle.get("id").isJsonNull()
                        && "high-profile".equals(cycle.get("profile").getAsString())
                        && "WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                        && cycle.get("successfulTurns").getAsInt() == turns
                        && cycle.get("committedThrough").getAsLong() == latest.posts().getLast().message().sequence(),
                "Missing durable high-profile waiting waterline");
        UUID.fromString(cycle.get("id").getAsString());
    }

    private void verifyPaid(int index, Actor actor, int sourceIndex) {
        var post = latest.posts().get(index);
        var row = latest.ledger().stream().filter(entry -> post.request().equals(entry.requestId()))
                .findFirst().orElseThrow();
        require(row.stage() == GroupPaymentService.Stage.REPLY && row.status() == GroupPaymentService.Status.SUCCEEDED
                        && row.payerType() == GroupPaymentService.PayerType.PERSONAL && host.equals(row.payer())
                        && host.equals(row.requester()) && actor.id().equals(row.maid()) && row.call() == null
                        && new Event(Source.GROUP_MESSAGE, latest.posts().get(sourceIndex).message().sequence()).equals(row.event())
                        && row.llmVersion() == latest.ledger().getFirst().llmVersion()
                        && row.submittedAt() != null && row.settledAt() != null
                        && new GroupPaymentService.Usage(3L, 2L, 5L, null, null, null, null).equals(row.usage()),
                "The public reply did not settle once on the original personal payer");
    }

    private void verifyPrompt() {
        var prompt = http.getLast().prompt();
        require(prompt.get("replyTo").getAsLong() == latest.posts().get(4).message().sequence()
                        && prompt.get("quotedSequence").getAsLong() == latest.posts().get(2).message().sequence(),
                "Provider did not receive the exact reply and quote sequences");
        var history = prompt.getAsJsonArray("messages").asList();
        var expected = latest.posts().subList(0, 5).stream().map(Post::message).toList();
        require(history.size() == expected.size(), "Unexpected provider history size");
        for (int i = 0; i < expected.size(); i++) {
            var message = expected.get(i);
            var row = history.get(i).getAsJsonObject();
            require(message.sequence() == row.get("sequence").getAsLong()
                            && message.text().equals(row.get("text").getAsString())
                            && message.sender().equals(JSON.fromJson(row.get("sender"), Actor.class)),
                    "Wrong provider history text, actor or order at index " + i);
        }
    }

    Map<String, Object> evidence() {
        var result = new java.util.LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("settings", settings);
        result.put("waiting", waiting);
        result.put("peerQuoteQuiet", rejected);
        result.put("latest", latest);
        result.put("http", List.copyOf(http));
        result.put("hostDisplay", hostDisplay);
        result.put("peerDisplay", peerDisplay);
        result.put("firstAnswerResponse", firstAnswerResponse);
        result.put("replayAnswerResponse", replayAnswerResponse);
        return result;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
