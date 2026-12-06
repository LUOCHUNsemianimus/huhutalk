package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.S2CMaidOutingPacket;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

final class GroupDialoguePrivateOutletScenario {
    static final String CHECK = "group-private-owner-outlet";
    private static final List<String> NAMES = List.of("FixturePrivateBirch", "FixturePrivateElm");
    private static final String ANCHOR = "@FixturePrivateBirch How should we arrange the garden?";
    private static final List<String> PUBLIC = List.of("Let's start with the garden gate.",
            "We can mark the public path.", "The beds can go by the fence.", "Let's wait for feedback.");
    private static final List<String> PRIVATE = List.of("G06: the spare lantern is inside the blue crate.",
            "G06: look in the blue crate for our extra lantern.", "G06: the spare key is under the red pot.");

    private final UUID host;
    private final UUID owner;
    private final UUID create = UUID.randomUUID();
    private final UUID anchor = UUID.randomUUID();
    private final UUID group;
    private final NightGroupVideoMediaProbe ownerProbe;
    private final NightGroupVideoMediaProbe otherProbe;
    private final List<GroupDialogueHighProfileScenario.Observation> http = new CopyOnWriteArrayList<>();
    private List<EntityMaid> entities;
    private List<Actor> maids;
    private MinecraftServer server;
    private Path groupFile;
    private Path receiptFile;
    private JsonObject settings;
    private volatile Map<String, Object> accessLoss;
    private record Commit(JsonArray posts, UUID deliveredKey, Map<String, Object> evidence) {}

    private Commit committed;
    private CompletableFuture<Commit> pending;
    private long quietSince;
    private long nextSample;

    GroupDialoguePrivateOutletScenario(UUID host, UUID owner, NightGroupVideoMediaProbe ownerProbe,
                                       NightGroupVideoMediaProbe otherProbe) {
        this.host = host;
        this.owner = owner;
        this.ownerProbe = ownerProbe;
        this.otherProbe = otherProbe;
        group = stable("huhutalk:group:" + owner + ":" + create);
    }

    void start(MinecraftServer server, ServerPlayer player) {
        try {
            require(player != null && owner.equals(player.getUUID())
                    && NetworkRegistry.hasChannel(player.connection, S2CMaidOutingPacket.TYPE.id()),
                    "Private outlet owner or negotiated packet channel unavailable");
            this.server = server;
            var root = server.getWorldPath(LevelResource.ROOT).resolve("huhutalk_group_chat");
            groupFile = root.resolve(group + ".json");
            receiptFile = root.resolve(group + ".private-outlet");
            entities = List.of(
                    NightGroupVideoAcceptanceDriver.spawnMaid(player, player.blockPosition().south(6), NAMES.getFirst()),
                    NightGroupVideoAcceptanceDriver.spawnMaid(player, player.blockPosition().south(6).east(), NAMES.getLast()));
            maids = entities.stream().map(maid -> Actor.maid(
                    UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)))).toList();
            var watched = Set.of(maidId(0), maidId(1));
            ownerProbe.observeOutingMaids(watched);
            otherProbe.observeOutingMaids(watched);
            var policy = SpaceService.socialPolicy(server);
            for (int i = 0; i < maids.size(); i++) {
                require(policy.effective(scope(i)).privateChat()
                        && MaidSocialModel.phoneGate(player, entities.get(i), maidId(i))
                        == com.huhutalk.core.social.OutingService.Why.CHOSEN,
                        "Private outlet fixture requires effective private chat and both phones");
            }
            GroupChatService.handle(player, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                    null, 0, "Private outlet fixture", List.of(Actor.player(host), maids.getFirst(), maids.getLast())));
            settings = GroupDialogueHighProfileScenario.configure(server, group, true);
            require(read(groupFile).getAsJsonArray("entries").isEmpty() && Files.notExists(receiptFile),
                    "Private outlet group did not start empty");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    UUID group() {
        return group;
    }

    void submit() {
        PacketDistributor.sendToServer(new GroupChatPayloads.Request(anchor, GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, ANCHOR, List.of(), null, null, List.of(new Mention(maids.getFirst(), 0))).payload());
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAMES.contains(prompt.get("character").getAsString());
    }

    GroupDialogueHighProfileScenario.Observation reply(String account, JsonObject prompt, long nanos) {
        int index = http.size();
        int speaker = index == 2 ? 1 : 0;
        require(index < PUBLIC.size() && "host".equals(account)
                && NAMES.get(speaker).equals(prompt.get("character").getAsString()),
                "Unexpected private outlet model call");
        var statuses = prompt.getAsJsonArray("privateOutletStatuses");
        var expected = new JsonArray();
        if (index > 0) expected.add(status(2, "NOTIFICATION_SUBMITTED"));
        if (index == 3) expected.add(status(4, "REJECTED"));
        require(index == 0 ? statuses == null : expected.equals(statuses), "Supplier did not receive only the visible public outlet statuses");
        requireNoPrivateFields(prompt.toString());
        if (index == 2) server.submit(this::revokePrivateChat).join();

        var answer = new JsonObject();
        answer.addProperty("mode", "public");
        answer.addProperty("text", PUBLIC.get(index));
        if (index < PRIVATE.size()) {
            var intent = new JsonObject();
            intent.addProperty("text", PRIVATE.get(index));
            answer.add("private_owner", intent);
            answer.addProperty("nextActor", maidId(index == 1 ? 1 : 0));
        } else {
            answer.addProperty("dialogueDecision", "wait_for_player_v1");
        }
        var observation = new GroupDialogueHighProfileScenario.Observation(account, prompt, nanos, 200, answer);
        http.add(observation);
        return observation;
    }

    private void revokePrivateChat() {
        try {
            var document = read(groupFile);
            var cycle = document.getAsJsonObject("cycle");
            var policy = SpaceService.socialPolicy(server);
            require(document.getAsJsonArray("entries").size() == 3
                    && cycle.get("committedThrough").getAsLong() == 3
                    && cycle.get("successfulTurns").getAsInt() == 2
                    && policy.effective(scope(1)).privateChat(), "Rejection setup missed the in-flight turn");
            policy.setMaidRestrictions(scope(1), new SocialPolicyStore.Restrictions(false, true));
            require(!policy.effective(scope(1)).privateChat() && policy.effective(scope(1)).social()
                    && policy.effective(scope(0)).privateChat(), "Private-chat revocation changed the wrong access");
            accessLoss = Map.of("cycle", cycle, "ledgerThrough", 3, "before", true, "after", false,
                    "maid", maids.getLast());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    boolean tick(MinecraftServer server) {
        if (http.size() < PUBLIC.size()) return false;
        long now = System.nanoTime();
        if (pending == null) {
            if (now < nextSample) return false;
            pending = server.submit(this::verifyCommitted);
        }
        if (!pending.isDone()) return false;
        committed = pending.join();
        pending = null;
        nextSample = now + TimeUnit.MILLISECONDS.toNanos(250);
        if (committed == null || ownerProbe.outingPackets().isEmpty()) return false;
        var packet = new S2CMaidOutingPacket(maidId(0), committed.deliveredKey(), PRIVATE.getFirst());
        require(ownerProbe.outingPackets().equals(List.of(packet)) && otherProbe.outingPackets().isEmpty(),
                "Private packet was duplicated, misrouted or changed");
        var posts = committed.posts();
        boolean ownerReceived = verifyBroadcasts(publicReplies(ownerProbe), posts, "Owner");
        boolean otherReceived = verifyBroadcasts(publicReplies(otherProbe), posts, "Non-owner");
        if (!ownerReceived || !otherReceived) return false;
        if (quietSince == 0) quietSince = now;
        return now - quietSince >= TimeUnit.SECONDS.toNanos(5);
    }

    private List<Message> publicReplies(NightGroupVideoMediaProbe probe) {
        return probe.groupMessages().stream().filter(message -> maids.contains(message.sender())).toList();
    }

    private boolean verifyBroadcasts(List<Message> replies, JsonArray posts, String recipient) {
        require(replies.size() <= PUBLIC.size(), recipient + " received additional public maid replies");
        for (int i = 0; i < replies.size(); i++) {
            var reply = replies.get(i);
            var stored = posts.get(i + 1).getAsJsonObject().getAsJsonObject("message");
            var sender = stored.getAsJsonObject("sender");
            require(reply.sequence() == stored.get("sequence").getAsLong()
                    && reply.sender().id().toString().equals(sender.get("id").getAsString())
                    && reply.sender().kind().name().equals(sender.get("kind").getAsString())
                    && reply.text().equals(stored.get("text").getAsString())
                    && reply.type() == MessageType.TEXT && reply.attachment() == null
                    && matchesPublicQuote(reply, stored, posts),
                    recipient + " received a public maid reply that differs from the committed text message");
            requireNoPrivateFields(reply.text());
        }
        return replies.size() == PUBLIC.size();
    }

    private boolean matchesPublicQuote(Message reply, JsonObject stored, JsonArray posts) {
        var quote = reply.quote();
        var storedQuote = stored.get("quote");
        if (storedQuote == null || storedQuote.isJsonNull()) return quote == null;
        if (quote == null || !storedQuote.isJsonObject()) return false;

        var reference = storedQuote.getAsJsonObject();
        long sequence = quote.sequence();
        if (sequence <= 0 || sequence >= reply.sequence() || sequence > posts.size()
                || !quote.id().equals(group + ":" + sequence)
                || !quote.id().equals(reference.get("id").getAsString())
                || sequence != reference.get("sequence").getAsLong()) return false;

        var source = posts.get(Math.toIntExact(sequence - 1)).getAsJsonObject();
        var permission = source.get("privatePermission");
        return (permission == null || permission.isJsonNull())
                && source.getAsJsonObject("message").get("sequence").getAsLong() == sequence;
    }

    private Commit verifyCommitted() {
        try {
            var document = read(groupFile);
            var posts = document.getAsJsonArray("entries");
            if (posts.size() < PUBLIC.size() + 1) return null;
            require(posts.size() == PUBLIC.size() + 1, "Unexpected additional public message");
            requireNoPrivateFields(posts.toString());
            var opening = posts.get(0).getAsJsonObject();
            require(anchor.toString().equals(opening.get("request").getAsString())
                    && ANCHOR.equals(opening.getAsJsonObject("message").get("text").getAsString()),
                    "Public client anchor did not commit");
            for (int i = 0; i < PUBLIC.size(); i++) {
                var message = posts.get(i + 1).getAsJsonObject().getAsJsonObject("message");
                require(PUBLIC.get(i).equals(message.get("text").getAsString())
                        && "TEXT".equals(message.get("type").getAsString())
                        && message.get("sequence").getAsLong() == i + 2
                        && maidId(i == 2 ? 1 : 0).equals(message.getAsJsonObject("sender").get("id").getAsString()),
                        "Public post does not match the scheduled model reply");
            }
            var cycle = document.getAsJsonObject("cycle");
            var cycleId = cycle.get("id").getAsString();
            require(accessLoss != null && cycleId.equals(((JsonObject) accessLoss.get("cycle")).get("id").getAsString())
                    && "high-profile".equals(cycle.get("profile").getAsString())
                    && "WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                    && cycle.get("triggerSequence").getAsLong() == 1
                    && cycle.get("committedThrough").getAsLong() == 5
                    && cycle.get("successfulTurns").getAsInt() == PUBLIC.size(),
                    "Cycle did not preserve its identity, watermarks and wait decision");
            UUID delivered = key(cycleId, 0);
            UUID rejected = key(cycleId, 1);
            var ledger = read(receiptFile);
            var receipts = ledger.getAsJsonArray("receipts");
            require(cycleId.equals(ledger.get("cycle").getAsString()) && receipts.size() == 2
                    && receiptMatches(receipts, delivered, 2, "NOTIFICATION_SUBMITTED")
                    && receiptMatches(receipts, rejected, 4, "REJECTED"), "Private receipt keys or outcomes differ");
            requireNoPrivateFields(ledger.toString());
            var player = server.getPlayerList().getPlayer(owner);
            var archive = ArchiveService.query(server, owner, maidId(0), 0, 2, null, null);
            var rejectedArchive = ArchiveService.query(server, owner, maidId(1), 0, 1, null, null);
            require(archive.totalMatching() == 1 && rejectedArchive.totalMatching() == 0
                    && MaidSocialModel.hasArchivedLifeMessage(player, entities.getFirst(), maidId(0), delivered)
                    && delivered.toString().equals(archive.records().getFirst().messageId())
                    && PRIVATE.getFirst().equals(archive.records().getFirst().text()),
                    "Private archive was duplicated, changed or written after revocation");
            var payments = GroupChatScheduler.payments(server).ledger().stream()
                    .filter(row -> group.equals(row.group())).toList();
            require(payments.size() == PUBLIC.size() && payments.stream().map(GroupPaymentService.Entry::operationId)
                    .distinct().count() == PUBLIC.size() && payments.stream().allMatch(row ->
                            row.status() == GroupPaymentService.Status.SUCCEEDED
                            && row.stage() == GroupPaymentService.Stage.REPLY && row.event().sequence() == 1
                            && row.payerType() == GroupPaymentService.PayerType.PERSONAL && host.equals(row.payer())),
                    "Private outlet changed the normal model calls or payment outcomes");
            return new Commit(posts, delivered, Map.of("cycle", cycle, "posts", posts, "receipts", ledger,
                    "deliveredKey", delivered, "rejectedKey", rejected, "archive", archive.records(),
                    "payments", payments));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    Map<String, Object> evidence() {
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("group", group);
        evidence.put("owner", owner);
        evidence.put("otherPlayer", host);
        evidence.put("settings", settings);
        evidence.put("http", List.copyOf(http));
        evidence.put("accessLoss", accessLoss);
        evidence.put("committed", committed == null ? null : committed.evidence());
        if (maids != null) {
            evidence.put("ownerPublicReplies", publicReplies(ownerProbe));
            evidence.put("otherPublicReplies", publicReplies(otherProbe));
        }
        evidence.put("ownerPackets", ownerProbe.outingPackets());
        evidence.put("otherPackets", otherProbe.outingPackets());
        return evidence;
    }

    private String maidId(int index) {
        return maids.get(index).id().toString();
    }

    private SocialPolicyStore.Scope scope(int index) {
        return new SocialPolicyStore.Scope(owner, maidId(index));
    }

    private UUID key(String cycle, int maid) {
        return stable(group + ":" + cycle + ":" + maidId(maid) + ":private_owner:" + owner);
    }

    private static UUID stable(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean receiptMatches(JsonArray receipts, UUID key, long source, String state) {
        return receipts.asList().stream().map(row -> row.getAsJsonObject()).anyMatch(row ->
                key.toString().equals(row.get("key").getAsString()) && source == row.get("source").getAsLong()
                        && state.equals(row.get("state").getAsString()));
    }

    private static JsonObject status(long source, String state) {
        var status = new JsonObject();
        status.addProperty("source", source);
        status.addProperty("state", state);
        return status;
    }

    private void requireNoPrivateFields(String data) {
        require(!data.contains("G06:") && !data.contains("private_owner") && !data.contains(owner.toString()),
                "Public evidence contains private content or the owner target");
    }

    private static JsonObject read(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
