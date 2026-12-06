package com.huhutalk.debug;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceIds;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.GroupMediaOutletPayloads;
import com.huhutalk.init.HuhuTalkItems;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;

final class GroupDialogueMediaTempoScenario {
    static final String CHECK = "group-media-outlet-tempo-restart";
    private static final String NAME = "FixtureMediaTempo";
    private static final int SECONDS = 3600;
    private static final List<String> QUESTIONS = List.of("What activities could you help with this morning?",
            "What is the first update on our plan?", "Now that we are back, is there another update?");
    private static final String PUBLIC = "Public tempo receipt ";
    private static final String PRIVATE = "Owner-only tempo receipt ";

    private volatile UUID group;
    private UUID hostId, peerId, entityId;
    private Actor maid;
    private Path root;
    private MinecraftServer original;
    private final List<JsonObject> http = new CopyOnWriteArrayList<>();
    private final List<Sample> committed = new ArrayList<>();
    private final List<GroupChatPayloads.Response> anchorReceipts = new ArrayList<>();
    private CompletableFuture<Void> setup;
    private CompletableFuture<Sample> sample;
    private GroupChatPayloads.Request request;
    private GroupChatPayloads.Response acknowledgment;
    private boolean declined;
    private UUID firstInvitation;
    private final List<InvitationObservation> invitationTimeline = new ArrayList<>();

    private record InvitationObservation(int phase, UUID originalOffer, List<UUID> ownerOffers,
                                         long ownerDismissals, List<UUID> observerOffers, long observerDismissals) {}

    record Sample(UUID cycle, long replySequence, long tick, JsonObject tempo, JsonObject privateReceipt,
                  JsonObject videoReceipt, JsonObject spaceReceipt, List<JsonObject> posts,
                  List<GroupPaymentService.Entry> payments, boolean archived, boolean canInvite) {}

    UUID group() { return group; }
    MinecraftServer original() { return original; }
    Path root() { return root; }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAME.equals(prompt.get("character").getAsString());
    }

    JsonObject reply(String account, JsonObject prompt, String instruction) {
        int index = http.size();
        require(index < QUESTIONS.size() && "peer".equals(account)
                && prompt.toString().contains(QUESTIONS.get(index))
                && instruction.contains("private_owner") && instruction.contains("video_owner")
                && instruction.contains("space_owner"), "Wrong paid media tempo supply");
        http.add(prompt.deepCopy());
        var response = new JsonObject();
        response.addProperty("mode", "public");
        response.addProperty("text", PUBLIC + index);
        response.addProperty("dialogueDecision", "end_v1");
        var privateIntent = new JsonObject();
        privateIntent.addProperty("text", PRIVATE + index);
        response.add("private_owner", privateIntent);
        response.addProperty("video_owner", true);
        response.addProperty("space_owner", true);
        return response;
    }

    void initialize(MinecraftServer server, ServerPlayer owner, ServerPlayer peer) {
        setup = server.submit(() -> {
            try {
                original = server;
                root = server.getWorldPath(LevelResource.ROOT).toRealPath();
                hostId = owner.getUUID();
                peerId = peer.getUUID();
                require(owner.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                        || owner.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())), "Owner phone absent");
                var entity = NightGroupVideoAcceptanceDriver.spawnMaid(owner, owner.blockPosition().east(5), NAME);
                entityId = entity.getUUID();
                maid = Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(entity)));
                VoiceSettingsService.setMaidVoice(owner, maid.id().toString(), VoiceIds.DEFAULT_VOICE);
                var policy = SpaceService.socialPolicy(server);
                var flags = policy.ownerRestrictions(hostId).withWorldContact(WorldContact.GREETING, true)
                        .withWorldContact(WorldContact.VIDEO, true);
                policy.setOwnerRestrictions(hostId, flags);
                require(VoiceCallService.canInvite(owner, maid.id().toString()), "Initial actual video unavailable");

                var create = UUID.randomUUID();
                group = UUID.nameUUIDFromBytes(("huhutalk:group:" + hostId + ":" + create).getBytes(StandardCharsets.UTF_8));
                GroupChatService.handle(owner, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                        null, 0, NAME, List.of(Actor.player(peerId), maid)));
                GroupDialogueHighProfileScenario.configure(server, group, false);
                require(!GroupChatService.changeAutonomousSpaceOutlet(peer, group, maid.id(), false, true)
                        && GroupChatService.changeAutonomousSpaceOutlet(owner, group, maid.id(), false, true),
                        "Only the real maid owner may opt in to Space");
                var before = GroupChatService.mediaOutlets(owner,
                        new GroupMediaOutletPayloads.Request(UUID.randomUUID(), group, null, null));
                var paced = new GroupMediaOutletPayloads.Policy(true, SECONDS);
                var profile = new GroupMediaOutletPayloads.Profile(paced, paced, paced);
                var receipt = GroupChatService.mediaOutlets(owner, new GroupMediaOutletPayloads.Request(UUID.randomUUID(),
                        group, before.snapshot().version(), profile));
                require(receipt.status() == GroupChatPayloads.Status.OK && profile.equals(receipt.snapshot().profile()),
                        "Creator did not set exact pacing");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    // Returns 2 at the exact point where the caller must cold-close and reopen the world.
    int tick(MinecraftServer server, ServerPlayer owner, DiamondCoopLocalPlayer peer,
             NightGroupVideoMediaProbe host, NightGroupVideoMediaProbe observer) throws IOException {
        if (!setup.isDone()) return 0;
        setup.join();
        int index = committed.size();
        if (index == 3) return 3;
        require(hostId.equals(owner.getUUID()) && peerId.equals(peer.joinedPlayer().getUUID()),
                "Actual current owner or peer changed");
        if (index == 2 && server == original) return 2;
        if (index == 2) require(!original.isRunning() && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(root),
                "Expected a fresh server opening the same isolated save");
        host.observeOutingMaids(Set.of(maid.id().toString()));
        observer.observeOutingMaids(Set.of(maid.id().toString()));
        if (index == 1 && !declined) {
            require(firstInvitation != null, "No real invitation to decline");
            PacketDistributor.sendToServer(new C2SMaidCallAnswerPacket(
                    new MaidCallInvitation.Answer(firstInvitation, MaidCallInvitation.Decision.REJECT)));
            declined = true;
        }
        if (index == 1 && dismissals(host, firstInvitation) == 0) return 0;
        if (request == null) {
            if (sample == null) {
                sample = server.submit(() -> {
                    var entity = owner.serverLevel().getEntity(entityId);
                    boolean available = entity instanceof EntityMaid && VoiceCallService.canInvite(owner, maid.id().toString());
                    return new Sample(null, 0, server.overworld().getGameTime(), null, null, null, null,
                            List.of(), List.of(), false, available);
                });
                return 0;
            }
            if (!sample.isDone()) return 0;
            boolean available = sample.join().canInvite();
            sample = null;
            if (!available) return 0;
            request = new GroupChatPayloads.Request(UUID.randomUUID(), GroupChatPayloads.Action.SEND_MENTIONS, group,
                    0, "@" + NAME + " " + QUESTIONS.get(index), List.of(), null, null, List.of(new Mention(maid, 0)));
            peer.sendPayload(request.payload());
            return 0;
        }
        if (acknowledgment == null) acknowledgment = observer.takeResponse(request.id());
        if (acknowledgment == null) return 0;
        require(acknowledgment.status() == GroupChatPayloads.Status.OK
                && acknowledgment.messages().size() == 1, "Actual tempo anchor not acknowledged");
        if (sample == null) {
            sample = server.submit(() -> {
                try {
                    return sample(owner, index);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            });
            return 0;
        }
        if (!sample.isDone()) return 0;
        var value = sample.join();
        sample = null;
        if (value == null) return 0;
        var ownerOffers = offers(host);
        var observerOffers = offers(observer);
        if (index == 0 && (ownerOffers.isEmpty()
                || host.outingPackets().stream().noneMatch(notice -> notice.stableId().equals(maid.id().toString()))))
            return 0;
        if (index == 0) firstInvitation = ownerOffers.getFirst();
        long ownerDismissals = dismissals(host, firstInvitation);
        long observerDismissals = dismissals(observer, firstInvitation);
        invitationTimeline.add(new InvitationObservation(index, firstInvitation, ownerOffers, ownerDismissals,
                observerOffers, observerDismissals));
        String expectedPrivate = index == 0 ? "NOTIFICATION_SUBMITTED" : "REJECTED";
        String expectedVideo = index == 0 ? "INVITATION_SUBMITTED" : "REJECTED";
        String expectedSpace = index == 0 ? "PUBLISHED" : "REJECTED";
        require(state(value.privateReceipt()).equals(expectedPrivate)
                        && state(value.videoReceipt()).equals(expectedVideo) && state(value.spaceReceipt()).equals(expectedSpace)
                        && value.archived() == (index == 0) && value.posts().size() == 1,
                "Actual per-type outlet outcomes differ: " + value);
        require(observer.outingPackets().isEmpty() && observerOffers.isEmpty() && observerDismissals == 0,
                "Non-owner peer received a private notice or a video invitation lifecycle packet");
        require(value.payments().size() == index + 1 && http.size() == index + 1
                && value.payments().stream().allMatch(row -> row.stage() == GroupPaymentService.Stage.REPLY
                        && row.status() == GroupPaymentService.Status.SUCCEEDED && row.settledAt() != null
                        && row.payerType() == GroupPaymentService.PayerType.PERSONAL && peerId.equals(row.payer())
                        && peerId.equals(row.requester()) && maid.id().equals(row.maid())),
                "Model response did not settle the exact current personal payer");
        if (index == 0) {
            require(value.tempo().size() == 3, "Each authorized outlet needs its own durable clock");
        } else {
            var first = committed.getFirst();
            require(first.tempo().equals(value.tempo()) && first.posts().equals(value.posts())
                            && value.payments().containsAll(committed.getLast().payments())
                            && committed.stream().noneMatch(previous -> previous.cycle().equals(value.cycle()))
                            && value.tempo().entrySet().stream().allMatch(stamp -> value.tick() >= stamp.getValue().getAsLong()
                                    && value.tick() - stamp.getValue().getAsLong() < 20L * SECONDS),
                    "A paced attempt reset the original quota or crossed its real time window");
        }
        long ownerNotices = host.outingPackets().stream().filter(row -> row.stableId().equals(maid.id().toString())).count();
        var expectedOffers = index < 2 ? List.of(firstInvitation) : List.<UUID>of();
        require(ownerNotices == (index < 2 ? 1 : 0) && ownerOffers.equals(expectedOffers)
                        && (index == 1 ? ownerDismissals > 0 : ownerDismissals == 0),
                "Paced result dispatched a new or repeated owner action or changed the invitation lifecycle");
        committed.add(value);
        anchorReceipts.add(acknowledgment);
        request = null;
        acknowledgment = null;
        return committed.size();
    }

    private Sample sample(ServerPlayer owner, int index) throws IOException {
        var directory = root.resolve("huhutalk_group_chat");
        var document = read(directory.resolve(group + ".json"));
        var cycle = document.getAsJsonObject("cycle");
        if (cycle == null || !"ENDED".equals(cycle.get("state").getAsString())) return null;
        var active = UUID.fromString(cycle.get("id").getAsString());
        var reply = com.huhutalk.core.social.GroupPayerSmokeAccess.persistedMessages(owner, group).stream()
                .filter(row -> row.sender().equals(maid) && row.text().equals(PUBLIC + index)).findFirst().orElse(null);
        if (reply == null) return null;
        var priv = read(directory.resolve(group + ".private-outlet")).getAsJsonArray("receipts").get(0).getAsJsonObject();
        var video = receipt(directory.resolve(group + "." + active + ".video-outlet"));
        var space = receipt(directory.resolve(group + "." + active + ".space-outlet"));
        if (video == null || space == null) return null;
        require(List.of(priv, video, space).stream().allMatch(row -> row.get("source").getAsLong() == reply.sequence()),
                "A durable outlet receipt was not bound to this committed reply");
        var postFile = root.resolve("huhutalk_space/space.json");
        List<JsonObject> posts = Files.notExists(postFile) ? List.of() : read(postFile).getAsJsonArray("posts").asList()
                .stream().map(row -> row.getAsJsonObject()).filter(row -> maid.id().toString().equals(
                        row.getAsJsonObject("post").getAsJsonObject("author").get("id").getAsString())).toList();
        require(posts.stream().allMatch(row -> "AUTONOMOUS_GROUP_NOTE".equals(row.get("maidSourceId").getAsString())
                        && hostId.toString().equals(row.get("topicOwner").getAsString())),
                "Space post changed its fixed source or owner-only topic owner");
        var payments = GroupChatScheduler.payments(owner.server).ledger().stream()
                .filter(row -> group.equals(row.group())).toList();
        var entity = owner.serverLevel().getEntity(entityId);
        require(entity instanceof EntityMaid, "Expected actual reloaded maid");
        boolean archived = MaidSocialModel.hasArchivedLifeMessage(owner, entity, maid.id().toString(),
                UUID.fromString(priv.get("key").getAsString()));
        return new Sample(active, reply.sequence(), owner.server.overworld().getGameTime(), document.getAsJsonObject("outletTempo"),
                priv, video, space, posts, payments, archived, VoiceCallService.canInvite(owner, maid.id().toString()));
    }

    private List<UUID> offers(NightGroupVideoMediaProbe probe) {
        return probe.callInvitations().stream()
                .filter(packet -> packet.invitation() != null && maid.id().toString().equals(packet.invitation().maidId()))
                .map(com.huhutalk.network.S2CMaidCallInvitationPacket::id).toList();
    }

    private static long dismissals(NightGroupVideoMediaProbe probe, UUID invitation) {
        return probe.callInvitations().stream()
                .filter(packet -> packet.invitation() == null && packet.id().equals(invitation)).count();
    }

    private static JsonObject read(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static JsonObject receipt(Path path) throws IOException {
        return Files.exists(path) ? JsonParser.parseString(Files.readString(path)).getAsJsonArray().get(0).getAsJsonObject() : null;
    }

    private static String state(JsonObject receipt) { return receipt.get("state").getAsString(); }

    Map<String, Object> evidence() {
        return Map.of("stages", List.copyOf(committed), "wire", List.copyOf(http),
                "receipts", List.copyOf(anchorReceipts), "invitationTimeline", List.copyOf(invitationTimeline));
    }

    private static void require(boolean value, String detail) {
        if (!value) throw new IllegalStateException(detail);
    }
}

