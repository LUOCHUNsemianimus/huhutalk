package com.huhutalk.debug;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.core.social.OutingService;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.huhutalk.phone.voice.VoiceInput;
import com.huhutalk.common.voice.VoiceIds;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.item.ItemStack;

final class GroupDialogueVideoOutletScenario {
    static final String CHECK = "group-video-owner-invitation";
    static final String NAME = "FixtureVideoOwnerAlder";
    private static final String INPUT = "@" + NAME + " Where should we put the bench?";
    private static final List<String> PUBLIC = List.of("The bench could face the garden.",
            "Facing the flower beds would work too.");
    private static final int QUIET_TICKS = 20;

    private enum Phase { PENDING, REVOKING, ANSWERED, HANGUP, COMPLETE }
    private record Sample(int tick, boolean active, boolean worldVideo) {}

    private final UUID owner;
    private final UUID requester;
    private final boolean revoke;
    private final UUID create = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final UUID group;
    private final List<GroupDialogueHighProfileScenario.Observation> http = new CopyOnWriteArrayList<>();
    private final Map<String, Object> evidence = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
    private Actor maid;
    private SocialPolicyStore.Scope scope;
    private SocialPolicyStore.Restrictions original;
    private MinecraftServer server;
    private Path root;
    private Phase phase = Phase.PENDING;
    private CompletableFuture<Sample> pending;
    private int receivedAt = -1;
    private int closedAt = -1;

    GroupDialogueVideoOutletScenario(UUID owner, UUID requester, boolean revoke) {
        this.owner = owner;
        this.requester = requester;
        this.revoke = revoke;
        group = stable("huhutalk:group:" + owner + ":" + create);
        evidence.put("group", group);
        evidence.put("owner", owner);
        evidence.put("requester", requester);
        evidence.put("request", request);
    }

    UUID group() {
        return group;
    }

    static boolean handles(JsonObject prompt) {
        return prompt.has("character") && NAME.equals(prompt.get("character").getAsString());
    }

    void start(ServerPlayer player) {
        server = player.getServer();
        root = server.getWorldPath(LevelResource.ROOT);
        try {
            require(player.getInventory().contains(stack -> stack.is(HuhuTalkItems.PHONE_SMART.get()))
                    || player.getInventory().add(new ItemStack(HuhuTalkItems.PHONE_SMART.get())),
                    "Video invitation owner has no phone");
            var entity = NightGroupVideoAcceptanceDriver.spawnMaid(player, player.blockPosition().east(6), NAME);
            String id = MaidStableIdHelper.getOrCreateStableId(entity);
            maid = Actor.maid(UUID.fromString(id));
            scope = new SocialPolicyStore.Scope(owner, id);
            VoiceSettingsService.setMaidVoice(player, id, VoiceIds.DEFAULT_VOICE);
            var policy = SpaceService.socialPolicy(server);
            original = policy.ownerRestrictions(owner);
            boolean before = policy.allowsWorldContact(scope, WorldContact.VIDEO);
            policy.setOwnerRestrictions(owner, original.withWorldContact(WorldContact.GREETING, true)
                    .withWorldContact(WorldContact.VIDEO, true));
            require(policy.allowsWorldContact(scope, WorldContact.VIDEO)
                    && policy.effective(scope).social()
                    && MaidSocialModel.phoneGate(player, entity, id) == OutingService.Why.CHOSEN,
                    "Owner lacks effective social, phone or world video access");
            boolean canInvite = VoiceCallService.canInvite(player, id);
            evidence.put("individualCallCanInvite", canInvite);
            evidence.put("fakeCredentialInjected", VoiceCallSmokeBackend.fakeCredentialInjected());
            require(canInvite, "Individual call failed the invitation eligibility gate");
            evidence.put("initialWorldVideo", before);
            GroupChatService.handle(player, new GroupChatPayloads.Request(create, GroupChatPayloads.Action.CREATE,
                    null, 0, "Video owner invitation fixture", List.of(Actor.player(requester), maid)));
            var settings = GroupDialogueHighProfileScenario.configure(server, group, false);
            var enabled = settings.getAsJsonArray("videoOutletGroups");
            if (enabled == null) {
                enabled = new JsonArray();
                settings.add("videoOutletGroups", enabled);
            }
            enabled.add(group.toString());
            Files.writeString(root.resolve("huhutalk_group_scheduling.json"), settings.toString());
            evidence.put("settings", settings);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void submit(DiamondCoopLocalPlayer peer) {
        peer.sendPayload(new GroupChatPayloads.Request(request, GroupChatPayloads.Action.SEND_MENTIONS,
                group, 0, INPUT, List.of(), null, null, List.of(new Mention(maid, 0))).payload());
    }

    GroupDialogueHighProfileScenario.Observation reply(String account, JsonObject prompt, long nanos) {
        int index = http.size();
        require("peer".equals(account) && index < PUBLIC.size(), "Unexpected video outlet supplier request");
        require(!prompt.toString().contains(owner.toString()), "Supplier prompt exposed video owner");
        var statuses = prompt.getAsJsonArray("videoOutletStatuses");
        if (index == 1) {
            var expected = JsonParser.parseString("[{\"source\":2,\"state\":\"INVITATION_SUBMITTED\"}]");
            require(expected.equals(statuses), "Supplier did not see the public invitation-only status");
        }
        var answer = new JsonObject();
        answer.addProperty("mode", "public");
        answer.addProperty("text", PUBLIC.get(index));
        answer.addProperty("video_owner", true);
        if (index == 0) answer.addProperty("nextActor", maid.id().toString());
        else answer.addProperty("dialogueDecision", "wait_for_player_v1");
        var result = new GroupDialogueHighProfileScenario.Observation(account, prompt, nanos, 200, answer);
        http.add(result);
        return result;
    }

    private Sample sample() {
        try {
            return new Sample(server.getTickCount(), VoiceCallService.hasActiveCallForPlayer(server, owner),
                    SpaceService.socialPolicy(server).allowsWorldContact(scope, WorldContact.VIDEO));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    boolean tick(NightGroupVideoMediaProbe ownerProbe, NightGroupVideoMediaProbe peerProbe) {
        if (pending == null) {
            pending = server.submit(this::sample);
            return false;
        }
        if (!pending.isDone()) return false;
        var sample = pending.join();
        pending = null;
        String connectedCallId = VoiceCallClient.connectedCallId();
        var offers = ownerProbe.callInvitations().stream().filter(packet -> packet.invitation() != null
                && maid.id().toString().equals(packet.invitation().maidId())).toList();
        require(offers.size() <= 1, "Owner received a duplicate video invitation");
        if (offers.isEmpty()) {
            require(!sample.active() && connectedCallId == null, "Call connected before invitation delivery");
            return false;
        }
        var offer = offers.getFirst();
        require(offer.invitation().mode() == MaidCallInvitation.Mode.VIDEO
                && peerProbe.callInvitations().stream().noneMatch(packet -> packet.id().equals(offer.id())),
                "Wrong invitation mode or non-owner received the same ID");
        var answers = ownerProbe.callAnswers().stream()
                .filter(packet -> offer.id().equals(packet.answer().invitationId())).toList();
        require(answers.size() <= 1 && answers.stream().allMatch(
                packet -> packet.answer().decision() == MaidCallInvitation.Decision.ACCEPT),
                "Unexpected answer for the actual video invitation");
        var incoming = PlayerIncomingCallUi.fullscreen();
        if (incoming == null) incoming = PlayerIncomingCallUi.bubble();
        if (incoming == null && phase == Phase.PENDING && PhoneOverlay.isPhoneEntered()) {
            PlayerIncomingCallUi.revealVideoOnPhoneEntry();
            incoming = PlayerIncomingCallUi.fullscreen();
        }
        boolean onScreen = incoming != null && offer.id().equals(incoming.id());
        boolean closed = ownerProbe.callInvitations().contains(new S2CMaidCallInvitationPacket(offer.id(), null));
        switch (phase) {
            case PENDING -> {
                require(!sample.active() && connectedCallId == null && sample.worldVideo() && !closed && answers.isEmpty(),
                        "Invitation did not stay pending with permission and zero active calls");
                if (receivedAt < 0) {
                    receivedAt = sample.tick();
                    evidence.put("received", offer);
                    evidence.put("pendingStart", sample);
                }
                if (sample.tick() - receivedAt < QUIET_TICKS || !onScreen
                        || peerProbe.groupMessages().stream().filter(message -> maid.equals(message.sender()))
                                .count() < PUBLIC.size()) return false;
                pending = server.submit(() -> verifyCommitted(offer));
                phase = Phase.REVOKING;
            }
            case REVOKING -> {
                require(!sample.active() && connectedCallId == null && sample.worldVideo() != revoke && answers.isEmpty(),
                        "Unexpected permission or activity immediately before answer");
                if (!onScreen) {
                    require(!closed, "Invitation closed before owner attempted to answer");
                    return false;
                }
                require(VoiceInput.supportsOriginalAudio(), "Client does not support original audio");
                evidence.put("originalAudioSupported", true);
                evidence.put("beforeAnswer", sample);
                evidence.put("displayedAfterPermissionChange", onScreen);
                PlayerIncomingCallUi.accept();
                phase = Phase.ANSWERED;
            }
            case ANSWERED -> {
                if (revoke) {
                    require(!sample.active() && connectedCallId == null, "Revoked invitation connected");
                    if (answers.isEmpty() || !closed || onScreen) return false;
                    if (closedAt < 0) closedAt = sample.tick();
                    if (sample.tick() - closedAt < QUIET_TICKS) return false;
                    require(!VoiceCallClient.isActive(), "Revoked invitation did not return to idle");
                    evidence.put("deniedAfterAnswer", sample);
                    phase = Phase.COMPLETE;
                } else {
                    if (answers.isEmpty() || !sample.active() || connectedCallId == null || !closed
                            || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)
                            || !maid.id().toString().equals(page.callMaidId()) || !page.hasActiveVideo()) return false;
                    evidence.put("connectedServer", sample);
                    evidence.put("connectedClient", VoiceCallClient.snapshot());
                    evidence.put("connectedCallId", connectedCallId);
                    VoiceCallClient.hangup();
                    phase = Phase.HANGUP;
                }
            }
            case HANGUP -> {
                if (sample.active() || connectedCallId != null || VoiceCallClient.isActive()) return false;
                evidence.put("ended", sample);
                phase = Phase.COMPLETE;
            }
            case COMPLETE -> {
                return true;
            }
        }
        if (phase == Phase.COMPLETE) {
            evidence.put("acceptUplink", answers.getFirst());
            evidence.put("closePacket", new S2CMaidCallInvitationPacket(offer.id(), null));
            evidence.put("peerMatchingPackets", List.of());
            var peerPosts = peerProbe.groupMessages().stream().filter(message -> maid.equals(message.sender())).toList();
            require(peerPosts.stream().map(message -> message.text()).toList().equals(PUBLIC)
                    && peerPosts.stream().allMatch(message -> message.attachment() == null),
                    "Non-owner did not receive only the public replies");
            evidence.put("peerPublicReplies", peerPosts);
        }
        return false;
    }

    private Sample verifyCommitted(S2CMaidCallInvitationPacket offer) {
        try {
            var folder = root.resolve("huhutalk_group_chat");
            var document = JsonParser.parseString(Files.readString(folder.resolve(group + ".json"))).getAsJsonObject();
            var posts = document.getAsJsonArray("entries");
            var cycle = document.getAsJsonObject("cycle");
            var cycleId = cycle.get("id").getAsString();
            UUID invitation = stable(group + ":" + cycleId + ":" + maid.id() + ":video_owner:" + owner);
            require(invitation.equals(offer.id()) && "WAITING_FOR_PLAYER".equals(cycle.get("state").getAsString())
                    && posts.size() == PUBLIC.size() + 1, "Unexpected cycle or stable invitation ID");
            var texts = posts.asList().stream().map(row -> row.getAsJsonObject().getAsJsonObject("message"))
                    .map(message -> message.get("text").getAsString()).toList();
            require(texts.equals(List.of(INPUT, PUBLIC.getFirst(), PUBLIC.getLast()))
                    && request.toString().equals(posts.get(0).getAsJsonObject().get("request").getAsString())
                    && !posts.toString().contains(invitation.toString()) && !posts.toString().contains(owner.toString())
                    && !posts.toString().contains("video_owner"), "Public ledger differs from the request or exposes the outlet");
            var receipts = JsonParser.parseString(Files.readString(folder.resolve(group + "." + cycleId + ".video-outlet")))
                    .getAsJsonArray();
            require(receipts.size() == 1, "Video outlet ledger contains duplicate receipts");
            var receipt = receipts.get(0).getAsJsonObject();
            require(invitation.toString().equals(receipt.get("key").getAsString())
                    && receipt.get("source").getAsLong() == 2
                    && "INVITATION_SUBMITTED".equals(receipt.get("state").getAsString()),
                    "Group ledger did not record exactly the first invitation submission");
            var payments = GroupChatScheduler.payments(server).ledger().stream()
                    .filter(row -> group.equals(row.group())).toList();
            require(payments.size() == PUBLIC.size() && payments.stream().map(GroupPaymentService.Entry::operationId)
                    .distinct().count() == PUBLIC.size() && payments.stream().allMatch(row ->
                    row.status() == GroupPaymentService.Status.SUCCEEDED
                            && row.stage() == GroupPaymentService.Stage.REPLY && row.event().sequence() == 1
                            && row.payerType() == GroupPaymentService.PayerType.PERSONAL
                            && requester.equals(row.requester()) && requester.equals(row.payer())
                            && maid.id().equals(row.maid())), "Video replies lack settled peer payments");
            evidence.put("committed", Map.of("cycle", cycle, "posts", posts, "payments", payments, "receipt", receipt));
            var before = sample();
            require(before.worldVideo() && !before.active(), "Owner lost access or started a session before answer");
            if (revoke) {
                var policy = SpaceService.socialPolicy(server);
                policy.setOwnerRestrictions(owner, policy.ownerRestrictions(owner).withWorldContact(WorldContact.VIDEO, false));
                evidence.put("worldVideoBeforeRevocation", before);
            }
            return sample();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void restore() {
        if (original == null) return;
        try {
            SpaceService.socialPolicy(server).setOwnerRestrictions(owner, original);
            evidence.put("restoredWorldVideo", sample().worldVideo());
            original = null;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    Map<String, Object> evidence() {
        Map<String, Object> result;
        synchronized (evidence) {
            result = new LinkedHashMap<>(evidence);
        }
        result.put("http", List.copyOf(http));
        return result;
    }

    private static UUID stable(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
