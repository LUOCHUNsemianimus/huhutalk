package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupChatPayloads;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

final class GroupDialogueHighContextScenario {
    static final String CHECK = "high-profile-context-zero-n";
    private static final Gson JSON = new Gson();
    private static final String MARKER = "FixtureHighContextZeroN";
    private static final List<String> NAMES = List.of("FixtureContextBirch", "FixtureContextElm");
    private static final int REPLIES = 13;

    record Observation(String account, JsonObject prompt, long receivedNanos, int status, JsonObject answer) {}
    private record Post(UUID request, Message message, List<Mention> mentions) {}
    private record Snapshot(List<Post> posts, JsonObject cycle, List<Entry> ledger) {}

    private final UUID owner;
    private final UUID sender;
    private final UUID create = UUID.randomUUID();
    final UUID group;
    private final List<Observation> http = new CopyOnWriteArrayList<>();
    private final Map<String, Actor> maids = new LinkedHashMap<>();
    private final List<TextProfileSnapshot> profiles = new CopyOnWriteArrayList<>();
    private final List<UUID> requests = List.of(UUID.randomUUID(), UUID.randomUUID());
    private SponsorStatus sponsor;
    private CompletableFuture<Snapshot> pending;
    private CompletableFuture<Void> disabling;
    private Snapshot latest;
    private String highCycleId;
    private long intervalMillis;
    private long quietSince;
    private boolean ordinarySent;
    private List<Message> ownerBroadcast = List.of();
    private final Map<UUID, List<Message>> senderReceipts = new LinkedHashMap<>();
    private List<Message> peerBroadcast = List.of();

    GroupDialogueHighContextScenario(UUID owner, UUID sender) {
        this.owner = owner;
        this.sender = sender;
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + owner + ":" + create).getBytes(StandardCharsets.UTF_8));
    }

    void start(ServerPlayer host, ServerPlayer peer) {
        try {
            require(host.getUUID().equals(owner) && peer.getUUID().equals(sender) && !owner.equals(sender),
                    "Expected distinct owner and sender connections");
            for (String name : NAMES) {
                var maid = NightGroupVideoAcceptanceDriver.spawnMaid(host,
                        host.blockPosition().south(5).east(maids.size()), name);
                maids.put(name, Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid))));
            }
            var members = new java.util.ArrayList<>(maids.values());
            members.add(Actor.player(sender));
            GroupChatService.handle(host, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                    null, 0, "High context zero N fixture", members));

            var settingsFile = root(host.server).resolve("huhutalk_group_scheduling.json");
            var settings = read(settingsFile);
            require(!settings.has("textProfile") || settings.get("textProfile").isJsonNull(),
                    "World text profile masks the legacy override");
            var overrides = settings.getAsJsonObject("groupOverrides");
            if (overrides == null) {
                overrides = new JsonObject();
                settings.add("groupOverrides", overrides);
            }
            overrides.add(group.toString(), JSON.toJsonTree(new Scheduling(false, 0, 0)));
            var interval = settings.get("highBudgetIntervalSeconds");
            intervalMillis = (interval == null || interval.isJsonNull() ? 2 : interval.getAsInt()) * 1000L;
            Files.writeString(settingsFile, settings.toString());
            readProfile(host);

            var payments = GroupChatScheduler.payments(host.server);
            require(payments.hasPersonalDialoguePath(peer, sender), "Sender has no personal model path");
            var before = payments.sponsorStatus(host, group, true);
            require(!before.enabled() && payments.configureSponsor(host, group, true, before.version(), -1),
                    "Could not configure the owner sponsor");
            sponsor = payments.sponsorStatus(host, group, true);
            require(sponsor.enabled() && sponsor.own() && sponsor.unlimited(), "Unlimited owner sponsor was not read back");
            setHigh(host, true);
            var initial = snapshot(host.server);
            require(initial.posts().isEmpty() && initial.ledger().isEmpty(), "New group is not empty");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void setHigh(ServerPlayer host, boolean enabled) {
        var before = GroupChatService.highBudget(host,
                new GroupAutonomyPayloads.HighRequest(UUID.randomUUID(), group, null, null));
        require(before.snapshot() != null && before.canEdit() && before.snapshot().enabled() != enabled,
                "Unexpected starting high budget setting");
        var changed = GroupChatService.highBudget(host,
                new GroupAutonomyPayloads.HighRequest(UUID.randomUUID(), group, before.snapshot(), enabled));
        require(changed.snapshot() != null && changed.snapshot().enabled() == enabled
                        && changed.snapshot().effective() == enabled,
                "High budget scheduling edit did not take effect");
        readProfile(host);
    }

    private void readProfile(ServerPlayer host) {
        var result = GroupChatService.textScheduling(host,
                new GroupTextSchedulingPayloads.Request(UUID.randomUUID(), group, null, null));
        var profile = result.snapshot();
        require(profile != null && profile.source() == TextProfileSource.LEGACY_GROUP
                        && profile.profile().equals(new TextProfile(0, 1)),
                "Scheduling readback did not resolve legacy N=0/R=1");
        profiles.add(profile);
    }

    private static String question(boolean ordinary) {
        return MARKER + (ordinary ? " ordinary" : " high") + " Can we plan the garden path?";
    }

    void submit(DiamondCoopLocalPlayer peer, boolean ordinary) {
        peer.sendPayload(new GroupChatPayloads.Request(requests.get(ordinary ? 1 : 0),
                GroupChatPayloads.Action.SEND, group, 0, question(ordinary), List.of()).payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.toString().contains(MARKER)
                || prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    Observation reply(String account, JsonObject prompt, long nanos) {
        int index = http.size();
        var answer = new JsonObject();
        boolean valid = "host".equals(account);
        if (index == 0 && valid && prompt.has("characters") && prompt.has("messages")) {
            var choices = prompt.getAsJsonArray("characters");
            var anchor = prompt.getAsJsonArray("messages").asList().stream().map(item -> item.getAsJsonObject())
                    .filter(item -> question(false).equals(item.get("text").getAsString())).findFirst();
            valid = choices.size() == NAMES.size() && anchor.isPresent()
                    && choices.asList().stream().map(item -> item.getAsJsonObject().get("name").getAsString())
                    .distinct().filter(NAMES::contains).count() == NAMES.size();
            if (valid) {
                answer.addProperty("kind", "followup");
                answer.addProperty("candidate", 0);
                answer.addProperty("quote", anchor.orElseThrow().get("sequence").getAsLong());
            }
        } else if (index > 0 && index <= REPLIES && valid && prompt.has("character")) {
            var choices = http.getFirst().prompt().getAsJsonArray("characters");
            String first = choices.get(0).getAsJsonObject().get("name").getAsString();
            String second = choices.get(1).getAsJsonObject().get("name").getAsString();
            valid = (index == REPLIES ? second : first).equals(prompt.get("character").getAsString())
                    && !prompt.has("participantRepliesUsed");
            answer.addProperty("mode", "public");
            answer.addProperty("text", MARKER + " garden path reply " + index);
            if (index < REPLIES) answer.addProperty("nextActor", maids.get(index == REPLIES - 1 ? second : first).id().toString());
            else answer.addProperty("dialogueDecision", "end_v1");
        } else {
            valid = false;
        }
        var observed = new Observation(account, prompt, nanos, valid ? 200 : 400, answer);
        http.add(observed);
        return observed;
    }

    boolean tick(MinecraftServer server, DiamondCoopLocalPlayer peer,
                 NightGroupVideoMediaProbe hostMedia, NightGroupVideoMediaProbe peerMedia) {
        var observed = List.copyOf(http);
        require(observed.size() <= REPLIES + 1 && observed.stream().allMatch(row -> row.status() == 200),
                "Unexpected high context supplier request");
        if (observed.size() < REPLIES + 1) return false;
        if (pending == null) pending = server.submit(() -> snapshot(server));
        if (!pending.isDone()) return false;
        latest = pending.join();
        pending = null;
        int postCount = REPLIES + (ordinarySent ? 2 : 1);
        require(latest.posts().size() <= postCount && latest.ledger().size() == REPLIES + 1,
                "Unexpected high context history or ledger count");
        if (latest.posts().size() < postCount) return false;
        if (!ordinarySent) {
            var cycle = latest.cycle();
            require(cycle != null && "high-profile".equals(cycle.get("profile").getAsString())
                            && cycle.get("triggerSequence").getAsLong() == latest.posts().getFirst().message().sequence()
                            && cycle.get("successfulTurns").getAsInt() == REPLIES
                            && cycle.get("committedThrough").getAsLong() == latest.posts().getLast().message().sequence(),
                    "The persisted high context cycle does not match the committed replies");
            String cycleId = cycle.get("id").getAsString();
            require(highCycleId == null || highCycleId.equals(cycleId),
                    "The high context cycle changed before closure");
            highCycleId = cycleId;
            if ("CONTINUING".equals(cycle.get("state").getAsString())) return false;
        }
        verify(observed);
        var expected = latest.posts().stream().map(Post::message).toList();
        ownerBroadcast = hostMedia.groupMessages().stream().filter(message -> message.text().contains(MARKER)).toList();
        peerBroadcast = peerMedia.groupMessages().stream().filter(message -> message.text().contains(MARKER)).toList();
        for (var post : latest.posts()) {
            if (!requests.contains(post.request())) continue;
            var response = peerMedia.takeResponse(post.request());
            if (response != null) senderReceipts.put(post.request(), response.messages());
            if (!List.of(post.message()).equals(senderReceipts.get(post.request()))) return false;
        }
        var replies = expected.stream().filter(message -> !Actor.player(sender).equals(message.sender())).toList();
        if (!expected.equals(ownerBroadcast) || !replies.equals(peerBroadcast)) return false;

        long now = System.nanoTime();
        if (quietSince == 0) quietSince = now;
        if (now - quietSince < TimeUnit.MILLISECONDS.toNanos(2 * intervalMillis + 1000)) return false;
        if (ordinarySent) return true;
        if (disabling == null) {
            disabling = server.submit(() -> {
                setHigh(server.getPlayerList().getPlayer(owner), false);
                return null;
            });
        }
        if (!disabling.isDone()) return false;
        disabling.join();
        submit(peer, true);
        ordinarySent = true;
        quietSince = 0;
        return false;
    }

    private void verify(List<Observation> observed) {
        var opening = latest.posts().getFirst();
        verifyQuestion(opening, 0);
        if (ordinarySent) verifyQuestion(latest.posts().getLast(), 1);
        long sequence = opening.message().sequence();
        var ledger = latest.ledger();
        var judgment = ledger.stream().filter(entry -> entry.stage() == Stage.JUDGMENT).findFirst().orElseThrow();
        require(ledger.stream().map(Entry::operationId).distinct().count() == REPLIES + 1
                        && ledger.stream().filter(entry -> entry.stage() == Stage.REPLY)
                                .map(Entry::requestId).distinct().count() == REPLIES,
                "Expected unique operation IDs and independent reply request IDs");
        for (var entry : ledger) {
            require(entry.trigger() == Trigger.CONTEXT && entry.event().source() == Source.GROUP_MESSAGE
                            && entry.event().sequence() == sequence && entry.call() == null
                            && sender.equals(entry.requester()) && owner.equals(entry.payer())
                            && entry.payerType() == PayerType.SPONSOR && entry.authorizationVersion() == sponsor.version()
                            && entry.llmVersion() == judgment.llmVersion() && entry.provider().equals(judgment.provider())
                            && entry.status() == Status.SUCCEEDED && entry.submittedAt() != null && entry.settledAt() != null
                            && new Usage(3L, 2L, 5L, null, null, null, null).equals(entry.usage()),
                    "Operation did not settle on the original context sponsor");
        }
        for (int i = 1; i <= REPLIES; i++) {
            var post = latest.posts().get(i);
            var row = observed.get(i);
            var prior = latest.posts().get(i - 1).message();
            var maid = maids.get(row.prompt().get("character").getAsString());
            var entry = ledger.stream().filter(item -> item.stage() == Stage.REPLY && item.requestId().equals(post.request())).findFirst().orElseThrow();
            require(entry.stage() == Stage.REPLY && maid.id().equals(entry.maid())
                            && post.message().sender().equals(maid) && post.message().sequence() == sequence + i
                            && post.message().text().equals(row.answer().get("text").getAsString()),
                    "Committed reply does not match the model selection and its ledger entry");
            require(row.prompt().getAsJsonArray("messages").asList().stream().map(item -> item.getAsJsonObject())
                            .anyMatch(item -> item.get("sequence").getAsLong() == prior.sequence()
                                    && prior.text().equals(item.get("text").getAsString())),
                    "Reply prompt does not include the preceding committed post");
            if (i > 1) {
                require(entry.submittedAt() - prior.timestampMillis() >= intervalMillis
                                && row.receivedNanos() > observed.get(i - 1).receivedNanos(),
                        "Continuation did not wait the configured interval");
            }
        }
        var cycle = latest.cycle();
        if (!ordinarySent) {
            require(cycle != null && "ENDED".equals(cycle.get("state").getAsString())
                            && "high-profile".equals(cycle.get("profile").getAsString())
                            && cycle.get("triggerSequence").getAsLong() == sequence
                            && cycle.get("successfulTurns").getAsInt() == REPLIES,
                    "The high context cycle did not end after the model stopped");
        }
    }

    private void verifyQuestion(Post post, int attempt) {
        require(requests.get(attempt).equals(post.request()) && Actor.player(sender).equals(post.message().sender())
                        && question(attempt == 1).equals(post.message().text())
                        && (post.mentions() == null || post.mentions().isEmpty()),
                "Expected the persisted unmentioned public question");
    }

    private Snapshot snapshot(MinecraftServer server) {
        try {
            var file = root(server).resolve("huhutalk_group_chat").resolve(group + ".json");
            var document = read(file);
            var posts = document.getAsJsonArray("entries").asList().stream()
                    .map(row -> JSON.fromJson(row, Post.class)).toList();
            return new Snapshot(posts, document.getAsJsonObject("cycle"), GroupChatScheduler.payments(server)
                    .ledger().stream().filter(row -> group.equals(row.group())).toList());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    Map<String, Object> evidence() {
        var result = new LinkedHashMap<String, Object>();
        result.put("group", group);
        result.put("owner", owner);
        result.put("sender", sender);
        result.put("sponsor", sponsor);
        result.put("intervalMillis", intervalMillis);
        result.put("profiles", List.copyOf(profiles));
        result.put("http", List.copyOf(http));
        result.put("latest", latest);
        result.put("ownerBroadcast", ownerBroadcast);
        result.put("peerBroadcast", peerBroadcast);
        result.put("senderReceipts", Map.copyOf(senderReceipts));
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
