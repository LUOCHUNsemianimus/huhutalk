package com.huhutalk.debug;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.GroupPayerSmokeAccess;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.core.social.groupdialogue.GroupPayerSmokePayments;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.Change;
import java.nio.file.Path;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.world.level.storage.LevelResource;

final class GroupDialoguePaidSummaryScenario {
    static final String CHECK = "group-history-paid-summary";
    static final String IDLE_CHECK = "g03-idle-consumes-paid-summary-runtime";
    private static final String IDLE_REPLY = "PaidSummaryIdle731: The cedar gate is still blue.";
    private static final Gson JSON = new Gson();
    private static final String MAID = "FixturePaidSummary";
    private static final String OLD = "PaidSummaryCedar731";
    private static final String QUESTION = "PaidSummaryQuestion731: Who will check the cedar gate?";
    private static final String REPLY = "PaidSummaryReply731: The cedar gate is blue. The repainting is still a proposal.";
    private static final JsonObject CONTENT = JSON.toJsonTree(Map.of(
            "text", "The owner proposed repainting the gate, but has not done so.",
            "facts", List.of("The owner recorded that the cedar gate is blue."),
            "openTopics", List.of("Who will check the cedar gate?"))).getAsJsonObject();

    record Http(String account, String model, Stage stage, int status, int promptChars,
                JsonObject prompt, JsonObject answer) {
        int inputTokens() { return 11 + stage.ordinal(); }
    }

    record Snapshot(JsonObject summary, JsonObject groupFile, List<Message> history, List<Entry> ledger, SponsorStatus sponsor) {}

    private final UUID request = UUID.randomUUID();
    private final List<Http> http = new CopyOnWriteArrayList<>();
    private final boolean joint;
    private final int recentOriginals;
    private final List<SocialPolicyStore.Request> worldUsage = new java.util.ArrayList<>();

    GroupDialoguePaidSummaryScenario(boolean joint) {
        this.joint = joint;
        recentOriginals = joint ? 32 : 31;
    }

    private UUID group;
    private Group groupSnapshot;
    private GroupAutonomyPayloads.HistorySnapshot activePreferences;
    private GroupAutonomyPayloads.HistorySnapshot reopenedPreferences;
    private Map<String, Object> measuredBeforeCompression;
    private Actor owner;
    private Actor sender;
    private Actor maid;
    private EntityMaid entity;
    private String ownerName;
    private List<Message> originals;
    private SponsorStatus grant;
    private Snapshot initial;
    private Snapshot committed;
    private Snapshot reopened;
    private Message receipt;
    private List<Message> hostDelivery = List.of();
    private List<Message> peerDelivery = List.of();
    private long quietSince;

    private record IdleHttp(Http response, JsonObject body, JsonObject cycle) {}

    private final List<IdleHttp> idleHttp = new CopyOnWriteArrayList<>();
    private volatile Path idleGroupFile;
    private Path idleSettings;
    private String disabledSettings;
    private GroupChatService.OrdinaryParticipation idleScope;
    private SponsorStatus idleGrant;
    private Snapshot idleSettled;
    private SocialPolicyStore.Request idleWorldReceipt;
    private List<Message> idleHost = List.of();
    private List<Message> idlePeer = List.of();
    private volatile String idlePhase = "pending";

    UUID group() {
        return group;
    }

    Group groupSnapshot() { return groupSnapshot; }

    void verifyPreferences(ServerPlayer host, GroupAutonomyPayloads.HistorySnapshot fromPhone) {
        activePreferences = readPreferences(host);
        require(activePreferences.equals(fromPhone)
                        && activePreferences.profile().equals(GroupDialogueHistoryPhone.TARGET),
                "The paid group does not have the real phone's history settings");
    }

    private GroupAutonomyPayloads.HistorySnapshot readPreferences(ServerPlayer host) {
        var receipt = GroupChatService.history(host, new GroupAutonomyPayloads.HistoryRequest(
                UUID.randomUUID(), group, null, null));
        require(receipt.status() == GroupChatPayloads.Status.OK && receipt.canEdit()
                        && group.equals(receipt.group()) && receipt.snapshot() != null,
                "Authenticated current history profile read failed");
        return receipt.snapshot();
    }

    void start(ServerPlayer host, ServerPlayer peer) throws IOException {
        owner = Actor.player(host.getUUID());
        sender = Actor.player(peer.getUUID());
        ownerName = host.getGameProfile().getName();
        UUID create = UUID.randomUUID();
        group = UUID.nameUUIDFromBytes(("huhutalk:group:" + host.getUUID() + ":" + create)
                .getBytes(StandardCharsets.UTF_8));
        entity = NightGroupVideoAcceptanceDriver.spawnMaid(host, host.blockPosition().south(5), MAID);
        maid = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(entity)));
        GroupChatService.handle(host, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                null, 0, MAID, List.of(sender, maid)));
        groupSnapshot = GroupPayerSmokeAccess.persistedGroup(host.server, group);
        var path = host.server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_scheduling.json");
        var settings = Files.exists(path) ? JsonParser.parseString(Files.readString(path)).getAsJsonObject()
                : new JsonObject();
        if (joint) {
            var policy = SpaceService.socialPolicy(host.server);
            policy.setWorld(policy.world().withActivity(SocialPolicyStore.Activity.ACTIVE)
                    .withBudget(0, true, false));
        }
        if (!settings.has("groupOverrides")) settings.add("groupOverrides", new JsonObject());
        settings.getAsJsonObject("groupOverrides").add(group.toString(), JSON.toJsonTree(new Scheduling(false, 0, 0)));
        Files.writeString(path, settings.toString());

        var payments = GroupChatScheduler.payments(host.server);
        var prior = payments.sponsorStatus(host, group, true);
        require(payments.hasPersonalDialoguePath(peer, peer.getUUID())
                && payments.configureSponsor(host, group, true, prior.version(), 3), "Sponsor setup failed");
        grant = payments.sponsorStatus(host, group, true);
        require(grant.enabled() && grant.own() && grant.dailyLimit() == 3 && grant.used() == 0,
                "Expected fresh finite sponsor");
        originals = GroupPayerSmokeAccess.seedSummaryOriginals(host, group, OLD, recentOriginals, joint ? 700 : 1950);
        var high = GroupChatService.highBudget(host, new GroupAutonomyPayloads.HighRequest(
                UUID.randomUUID(), group, null, null));
        require(high.canEdit(), "High preset unavailable");
        var changed = GroupChatService.highBudget(host, new GroupAutonomyPayloads.HighRequest(
                UUID.randomUUID(), group, high.snapshot(), true));
        require(changed.snapshot() != null && changed.snapshot().effective(), "High preset inactive");
        initial = snapshot(host);
        require(initial.summary() == null && initial.ledger().isEmpty() && entries(initial).size() == originals.size(),
                "Seed must contain only original public history");
    }

    void submit(DiamondCoopLocalPlayer peer) {
        peer.sendPayload(new GroupChatPayloads.Request(request, GroupChatPayloads.Action.SEND,
                group, 0, QUESTION, List.of()).payload());
    }

    static boolean handles(JsonObject prompt) {
        String data = prompt.toString();
        return data.contains(OLD) || data.contains(QUESTION) || data.contains(MAID);
    }

    Http reply(String account, String model, JsonObject prompt, String instruction) {
        int index = http.size();
        Stage stage = Stage.REPLY;
        var answer = new JsonObject();
        boolean valid = "host".equals(account) && "qwen-plus".equals(model);
        var rows = prompt.getAsJsonArray("messages");
        if (prompt.has("characters") && !prompt.has("character") && rows != null) {
            stage = Stage.JUDGMENT;
            var choices = prompt.getAsJsonArray("characters");
            valid &= index == 0 && choices.size() == 1
                    && MAID.equals(choices.get(0).getAsJsonObject().get("name").getAsString())
                    && rows.asList().stream().map(row -> row.getAsJsonObject())
                    .anyMatch(row -> QUESTION.equals(row.get("text").getAsString())
                            && row.get("sequence").getAsLong() == triggerSequence());
            answer.addProperty("kind", "followup");
            answer.addProperty("candidate", 0);
            answer.addProperty("quote", triggerSequence());
        } else if (prompt.keySet().equals(java.util.Set.of("messages"))
                && instruction.startsWith("Merge the authorized public conversation data")) {
            stage = Stage.SUMMARY;
            valid &= index == 1 && rows != null && rows.size() == 24
                    && instruction.length() + prompt.toString().length() <= 65_536;
            for (int i = 0; valid && i < 24; i++) {
                var row = rows.get(i).getAsJsonObject();
                valid = matches(row, originals.get(i)) && ownerName.equals(row.get("author").getAsString());
            }
            for (var field : CONTENT.entrySet()) answer.add(field.getKey(), field.getValue());
        } else if (prompt.has("character") && prompt.has("replyTo") && prompt.has("publicHistorySummary")) {
            var summary = prompt.getAsJsonObject("publicHistorySummary");
            valid &= index == 2 && MAID.equals(prompt.get("character").getAsString())
                    && prompt.get("replyTo").getAsLong() == triggerSequence()
                    && summary.get("through").getAsLong() == originals.get(23).sequence()
                    && CONTENT.equals(summary.get("content")) && rows != null && rows.size() == recentOriginals + 1;
            for (int i = 0; valid && i < recentOriginals; i++) valid = matches(rows.get(i).getAsJsonObject(), originals.get(24 + i));
            if (valid) {
                var trigger = rows.get(recentOriginals).getAsJsonObject();
                valid = trigger.get("sequence").getAsLong() == triggerSequence()
                        && QUESTION.equals(trigger.get("text").getAsString())
                        && JSON.toJsonTree(sender).equals(trigger.get("sender"));
            }
            answer.addProperty("mode", "public");
            if (valid && joint) {
                var uncompressed = prompt.deepCopy();
                uncompressed.remove("publicHistorySummary");
                var originalRows = new JsonArray();
                originalRows.addAll(http.get(1).prompt().getAsJsonArray("messages"));
                originalRows.addAll(rows);
                uncompressed.add("messages", originalRows);
                String json = JSON.toJson(uncompressed);
                int estimated = (json.getBytes(StandardCharsets.UTF_8).length + 3) / 4;
                boolean automatic = GroupProviderTransport.shouldCompressHistory(json);
                valid = !automatic && activePreferences != null
                        && estimated >= activePreferences.profile().compressionTokens();
                measuredBeforeCompression = Map.of("reconstructedRawRows", originalRows.size(),
                        "rawJsonUtf16Chars", json.length(), "approximateTokens", estimated,
                        "automaticCharGuard", automatic);
            }
            answer.addProperty("text", REPLY);
            answer.addProperty("dialogueDecision", "end_v1");
        } else {
            valid = false;
        }
        var result = new Http(account, model, stage, valid ? 200 : 400, prompt.toString().length(), prompt, answer);
        http.add(result);
        return result;
    }

    private long triggerSequence() { return originals.getLast().sequence() + 1; }

    private static boolean matches(JsonObject row, Message message) {
        return row.get("sequence").getAsLong() == message.sequence()
                && message.text().equals(row.get("text").getAsString())
                && JSON.toJsonTree(message.sender()).equals(row.get("sender"));
    }

    boolean delivered(NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe peer) {
        require(http.size() <= 3 && http.stream().allMatch(row -> row.status() == 200), "Unexpected summary HTTP");
        var ack = peer.takeResponse(request);
        if (ack != null) {
            require(ack.status() == GroupChatPayloads.Status.OK && ack.messages().size() == 1, "SEND failed");
            receipt = ack.messages().getFirst();
            require(receipt.sequence() == triggerSequence() && receipt.sender().equals(sender)
                    && QUESTION.equals(receipt.text()), "Wrong SEND receipt");
        }
        var hostTrigger = host.groupMessages().stream().filter(row -> QUESTION.equals(row.text())).toList();
        var hostReplies = host.groupMessages().stream().filter(row -> REPLY.equals(row.text())).toList();
        var peerReplies = peer.groupMessages().stream().filter(row -> REPLY.equals(row.text())).toList();
        require(hostTrigger.size() <= 1 && hostReplies.size() <= 1 && peerReplies.size() <= 1, "Duplicate delivery");
        if (http.size() != 3 || receipt == null || !hostTrigger.equals(List.of(receipt))
                || hostReplies.isEmpty() || !hostReplies.equals(peerReplies)) return false;
        require(hostReplies.getFirst().sender().equals(maid) && hostReplies.getFirst().sequence() == triggerSequence() + 1,
                "Wrong public reply");
        hostDelivery = List.of(hostTrigger.getFirst(), hostReplies.getFirst());
        peerDelivery = List.of(receipt, peerReplies.getFirst());
        if (quietSince == 0) quietSince = System.nanoTime();
        return System.nanoTime() - quietSince >= 5_000_000_000L;
    }

    void verifyAndReopen(ServerPlayer host, GroupPayerSmokePayments fixture) throws IOException {
        committed = snapshot(host);
        var ledger = committed.ledger();
        require(!joint || measuredBeforeCompression != null, "Threshold versus automatic behavior was not measured");
        require(committed.summary() != null && committed.summary().get("through").getAsLong() == originals.get(23).sequence()
                && CONTENT.equals(committed.summary().get("content")), "Summary did not commit");
        var posts = entries(committed);
        int seedCount = originals.size();
        require(posts.size() == seedCount + 2 && posts.subList(0, seedCount).equals(entries(initial)), "Original history changed");
        require(committed.history().size() == seedCount + 2 && committed.history().subList(0, seedCount).equals(originals)
                && committed.history().subList(seedCount, seedCount + 2).equals(hostDelivery), "Service history differs from original rows or delivery");
        var trigger = posts.get(seedCount);
        require(request.toString().equals(trigger.get("request").getAsString())
                && matches(trigger.getAsJsonObject("message"), receipt)
                && (!trigger.has("mentions") || trigger.getAsJsonArray("mentions").isEmpty()), "Trigger was not an ordinary SEND");
        var reply = posts.get(seedCount + 1);
        var post = reply.getAsJsonObject("message");
        require(REPLY.equals(post.get("text").getAsString()) && JSON.toJsonTree(maid).equals(post.get("sender"))
                && post.get("sequence").getAsLong() == triggerSequence() + 1, "Reply did not persist");
        require(ledger.size() == 3 && ledger.stream().map(Entry::operationId).distinct().count() == 3
                && committed.sponsor().used() == 3 && committed.sponsor().confirmed() == 3
                && committed.sponsor().reserved() == 0, "Expected three settled sponsor units");
        var judgment = ledger.stream().filter(row -> row.stage() == Stage.JUDGMENT).findFirst().orElseThrow();
        for (var call : http) {
            var row = ledger.stream().filter(entry -> entry.stage() == call.stage()).findFirst().orElseThrow();
            require(row.status() == Status.SUCCEEDED && row.submittedAt() != null && row.settledAt() != null
                    && row.requestId().equals(judgment.requestId()) && row.event().equals(judgment.event())
                    && row.event().source() == Source.GROUP_MESSAGE && row.event().sequence() == triggerSequence()
                    && row.trigger() == Trigger.CONTEXT && row.call() == null && row.requester().equals(sender.id())
                    && row.payerType() == PayerType.SPONSOR && owner.id().equals(row.payer())
                    && row.authorizationVersion() == grant.version() && row.llmVersion() == judgment.llmVersion()
                    && "dashscope-llm".equals(row.provider())
                    && java.util.Objects.equals(row.maid(), call.stage() == Stage.JUDGMENT ? null : maid.id())
                    && new Usage((long) call.inputTokens(), 2L, call.inputTokens() + 2L, null, null, null, null)
                            .equals(row.usage()), "Wrong settled stage or payer");
            if (joint) {
                var metered = SpaceService.socialPolicy(host.server).receipt(row.operationId()).orElseThrow();
                var expectedStage = switch (call.stage()) {
                    case JUDGMENT -> SocialPolicyStore.Stage.GROUP_JUDGMENT;
                    case SUMMARY -> SocialPolicyStore.Stage.GROUP_SUMMARY;
                    case REPLY -> SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY;
                    default -> throw new IllegalStateException("Unexpected paid stage " + call.stage());
                };
                require(metered.stage() == expectedStage && metered.status() == SocialPolicyStore.Status.SUCCEEDED
                        && new SocialPolicyStore.Usage(call.inputTokens() + 2).equals(metered.usage()),
                        "S02 receipt did not match the paid stage and provider token count");
                worldUsage.add(metered);
            }
        }
        require(judgment.requestId().toString().equals(reply.get("request").getAsString()), "Reply request mismatch");
        GroupChatScheduler.stop(host.server);
        GroupPayerSmokeAccess.install(host.server, fixture);
        reopened = snapshot(host);
        require(reopened.equals(committed), "Reopened summary, group or ledger differs");
        if (joint) {
            reopenedPreferences = readPreferences(host);
            require(reopenedPreferences.equals(activePreferences), "Reopened history profile differs");
        }
    }

    private static List<JsonObject> entries(Snapshot snapshot) {
        return snapshot.groupFile().getAsJsonArray("entries").asList().stream().map(row -> row.getAsJsonObject()).toList();
    }

    private Snapshot snapshot(ServerPlayer host) throws IOException {
        MinecraftServer server = host.server;
        var payments = GroupChatScheduler.payments(server);
        var file = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_chat").resolve(group + ".json");
        return new Snapshot(GroupPayerSmokeAccess.readSummary(server, entity, group),
                JsonParser.parseString(Files.readString(file)).getAsJsonObject(),
                GroupPayerSmokeAccess.readSummaryHistory(host, group),
                payments.ledger().stream().filter(row -> group.equals(row.group())).toList(),
                payments.sponsorStatus(host, group, true));
    }

    void startIdle(ServerPlayer host) throws IOException {
        idlePhase = "authorize";
        require(joint && reopened != null && reopened.equals(snapshot(host)), "Paid group changed before idle setup");
        var payments = GroupChatScheduler.payments(host.server);
        require(payments.configureSponsor(host, group, true, reopened.sponsor().version(), 4),
                "Fourth sponsor unit unavailable");
        idleGrant = payments.sponsorStatus(host, group, true);
        require(idleGrant.enabled() && idleGrant.own() && idleGrant.dailyLimit() == 4
                && idleGrant.used() == 3 && idleGrant.reserved() == 0, "Wrong idle sponsor grant");

        var prior = GroupChatService.idleParticipation(host, group, null);
        idleScope = GroupChatService.idleParticipation(host, group,
                new Change(prior.version(), GroupChatService.OrdinaryMode.SELECTED, List.of(maid.id())));
        require(idleScope.canEdit() && idleScope.selected().equals(List.of(maid.id())), "Wrong idle scope");
        var root = host.server.getWorldPath(LevelResource.ROOT);
        idleSettings = root.resolve("huhutalk_group_scheduling.json");
        disabledSettings = Files.readString(idleSettings);
        var settings = JsonParser.parseString(disabledSettings).getAsJsonObject();
        idleOverride(settings, "groupOverrides", new Scheduling(true, 0, 1));
        idleOverride(settings, "groupAutonomyOverrides", new AutonomyProfile(30, false, 0));
        idleOverride(settings, "groupIdleTextOverrides", new TextProfile(1, 1));
        idlePhase = "awaiting-opening";
        idleGroupFile = root.resolve("huhutalk_group_chat").resolve(group + ".json");
        Files.writeString(idleSettings, settings.toString());
    }

    private void idleOverride(JsonObject settings, String key, Object value) {
        if (!settings.has(key) || settings.get(key).isJsonNull()) settings.add(key, new JsonObject());
        settings.getAsJsonObject(key).add(group.toString(), JSON.toJsonTree(value));
    }

    Http replyForPhase(String account, JsonObject body, JsonObject prompt, String instruction) throws IOException {
        String model = body.get("model").getAsString();
        var file = idleGroupFile;
        if (file == null) return reply(account, model, prompt, instruction);
        var archive = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var cycle = archive.getAsJsonObject("cycle");
        var summary = prompt.getAsJsonObject("publicHistorySummary");
        var rows = prompt.getAsJsonArray("messages");
        var history = reopened.history();
        long through = reopened.summary().get("through").getAsLong();
        int start = Math.max(0, Math.min(history.size() - reopenedPreferences.profile().recentMessages(), 24));
        var expected = history.subList(start, history.size());
        boolean valid = idleHttp.isEmpty() && "host".equals(account) && "qwen-plus".equals(model)
                && instruction.startsWith("Start a new public conversation")
                && prompt.has("character") && MAID.equals(prompt.get("character").getAsString())
                && !prompt.has("replyTo") && summary != null && summary.has("through")
                && summary.get("through").getAsLong() == through
                && reopened.summary().get("content").equals(summary.get("content"))
                && rows != null && rows.size() == expected.size();
        for (int i = 0; valid && i < expected.size(); i++) {
            valid = matches(rows.get(i).getAsJsonObject(), expected.get(i));
        }
        var answer = new JsonObject();
        answer.addProperty("mode", "public");
        answer.addProperty("text", IDLE_REPLY);
        answer.addProperty("dialogueDecision", "end_v1");
        var response = new Http(account, model, Stage.REPLY, valid ? 200 : 400,
                prompt.toString().length(), prompt, answer);
        idleHttp.add(new IdleHttp(response, body, cycle));
        return response;
    }

    boolean idleDelivered(NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe peer) {
        idleHost = host.groupMessages().stream().filter(row -> IDLE_REPLY.equals(row.text())).toList();
        idlePeer = peer.groupMessages().stream().filter(row -> IDLE_REPLY.equals(row.text())).toList();
        require(idleHttp.size() <= 1 && idleHttp.stream().allMatch(row -> row.response().status() == 200)
                && idleHost.size() <= 1 && idlePeer.size() <= 1, "Unexpected idle HTTP or duplicate delivery");
        return idleHttp.size() == 1 && idleHost.size() == 1 && idleHost.equals(idlePeer);
    }

    void verifyIdle(ServerPlayer host) throws IOException {
        idlePhase = "settlement";
        try {
            idleSettled = snapshot(host);
            var ledger = idleSettled.ledger();
            require(ledger.size() == 4 && ledger.containsAll(reopened.ledger()), "Original ledger changed");
            var charge = ledger.stream().filter(row -> !reopened.ledger().contains(row)).findFirst().orElseThrow();
            idleWorldReceipt = SpaceService.socialPolicy(host.server).receipt(charge.operationId()).orElse(null);
            var call = idleHttp.getFirst();
            var cycle = call.cycle();
            var reply = idleHost.getFirst();
            long sequence = reopened.history().getLast().sequence() + 1;
            require(cycle != null && cycle.has("replyRequest") && cycle.has("paymentOperation")
                    && cycle.getAsJsonArray("candidates").equals(JSON.toJsonTree(List.of(maid)))
                    && group.toString().equals(cycle.getAsJsonObject("trigger").get("group").getAsString())
                    && charge.requestId().toString().equals(cycle.get("replyRequest").getAsString())
                    && charge.operationId().toString().equals(cycle.get("paymentOperation").getAsString())
                    && reopened.ledger().stream().noneMatch(row -> row.operationId().equals(charge.operationId())
                            || row.requestId().equals(charge.requestId()))
                    && charge.event().source() == Source.IDLE_EPOCH && charge.event().sequence() == sequence
                    && charge.trigger() == Trigger.IDLE && charge.stage() == Stage.REPLY
                    && charge.status() == Status.SUCCEEDED && charge.submittedAt() != null && charge.settledAt() != null
                    && group.equals(charge.group()) && group.equals(charge.requester()) && charge.call() == null
                    && owner.id().equals(charge.payer()) && charge.payerType() == PayerType.SPONSOR
                    && charge.authorizationVersion() == idleGrant.version() && maid.id().equals(charge.maid())
                    && "dashscope-llm".equals(charge.provider()), "Wrong independent idle operation");
            int tokens = call.response().inputTokens();
            require(new Usage((long) tokens, 2L, tokens + 2L, null, null, null, null).equals(charge.usage())
                    && idleWorldReceipt != null && idleWorldReceipt.stage() == SocialPolicyStore.Stage.GROUP_OPENING
                    && idleWorldReceipt.status() == SocialPolicyStore.Status.SUCCEEDED
                    && new SocialPolicyStore.Usage(tokens + 2).equals(idleWorldReceipt.usage())
                    && idleSettled.sponsor().used() == 4 && idleSettled.sponsor().confirmed() == 4
                    && idleSettled.sponsor().reserved() == 0, "Idle payment or world usage did not settle");
            var posts = entries(idleSettled);
            int count = reopened.history().size();
            require(reopened.summary().equals(idleSettled.summary())
                    && reply.sender().equals(maid) && reply.sequence() == sequence
                    && idleSettled.history().size() == count + 1
                    && idleSettled.history().subList(0, count).equals(reopened.history())
                    && idleSettled.history().getLast().equals(reply)
                    && posts.size() == count + 1 && posts.subList(0, count).equals(entries(reopened))
                    && matches(posts.getLast().getAsJsonObject("message"), reply)
                    && charge.requestId().toString().equals(posts.getLast().get("request").getAsString()),
                    "Idle reply or reopened history differed from durable group data");
        } finally {
            Files.writeString(idleSettings, disabledSettings);
        }
        idlePhase = "verified";
    }

    JsonObject idleEvidence() {
        var result = new JsonObject();
        result.addProperty("phase", idlePhase);
        result.addProperty("group", group == null ? null : group.toString());
        result.add("http", JSON.toJsonTree(idleHttp));
        result.add("reopened", JSON.toJsonTree(reopened));
        result.add("scope", JSON.toJsonTree(idleScope));
        result.add("grant", JSON.toJsonTree(idleGrant));
        result.add("settled", JSON.toJsonTree(idleSettled));
        result.add("worldReceipt", JSON.toJsonTree(idleWorldReceipt));
        result.add("hostDelivery", JSON.toJsonTree(idleHost));
        result.add("peerDelivery", JSON.toJsonTree(idlePeer));
        return result;
    }

    JsonObject evidence() {
        var result = new JsonObject();
        result.addProperty("group", group == null ? null : group.toString());
        result.add("http", JSON.toJsonTree(http));
        result.add("activePreferences", JSON.toJsonTree(activePreferences));
        result.add("reopenedPreferences", JSON.toJsonTree(reopenedPreferences));
        result.add("beforeCompression", JSON.toJsonTree(measuredBeforeCompression));
        result.add("worldUsage", JSON.toJsonTree(worldUsage));
        result.add("grant", JSON.toJsonTree(grant));
        result.add("initial", JSON.toJsonTree(initial));
        result.add("committed", JSON.toJsonTree(committed));
        result.add("reopened", JSON.toJsonTree(reopened));
        result.add("receipt", JSON.toJsonTree(receipt));
        result.add("hostDelivery", JSON.toJsonTree(hostDelivery));
        result.add("peerDelivery", JSON.toJsonTree(peerDelivery));
        return result;
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
