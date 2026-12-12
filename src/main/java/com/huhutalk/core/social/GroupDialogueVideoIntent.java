package com.huhutalk.core.social;

import com.google.gson.JsonObject;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.network.GroupMediaOutletPayloads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.Objects;

final class GroupDialogueVideoIntent {
    enum State { SUBMISSION_UNKNOWN, INVITATION_SUBMITTED, REJECTED }
    record Receipt(UUID key, Actor maid, long source, State state) {
        Receipt {
            Objects.requireNonNull(key);
            Objects.requireNonNull(maid);
            Objects.requireNonNull(state);
            if (source < 1) throw new IllegalArgumentException("Missing public source");
        }
    }
    record Status(long source, State state) {}

    static boolean takeFlag(JsonObject envelope) {
        var flag = envelope.remove("video_owner");
        return flag != null && flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean()
                && flag.getAsBoolean();
    }

    static UUID key(UUID group, UUID cycle, Member maid) {
        String target = group + ":" + cycle + ":" + maid.actor().id() + ":video_owner:" + maid.owner();
        return UUID.nameUUIDFromBytes(target.getBytes(StandardCharsets.UTF_8));
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, Message source) throws IOException {
        if (!server.isSameThread()) return;
        var owner = server.getPlayerList().getPlayer(maid.owner());
        String maidId = maid.actor().id().toString();
        BooleanSupplier stillAllowed = () -> owner != null
                && allowed(server, store, bound, posted, maid, entity, source, owner);
        submit(store, bound, posted, maid, stillAllowed, (id, guard) -> {
            if (!VoiceCallService.canInvite(owner, maidId)) return false;
            var rules = GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), bound.group())
                    .profile().policy(GroupMediaOutletPayloads.Kind.VIDEO);
            return store.tryClaimOutletTempo(bound.group(), GroupMediaOutletPayloads.Kind.VIDEO,
                    server.overworld().getGameTime(), rules.intervalSeconds())
                    && VoiceCallService.invite(owner, maidId, id, MaidCallInvitation.Mode.VIDEO, guard);
        });
    }

    @FunctionalInterface
    interface Invitation {
        boolean offer(UUID id, BooleanSupplier stillAllowed) throws IOException;
    }

    static void submit(GroupChatStore store, GroupDialogueCycle.Snapshot bound, Message posted, Member maid,
                       BooleanSupplier stillAllowed, Invitation invitation) throws IOException {
        if (!GroupDialoguePrivateIntent.committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        UUID id = key(group, cycle, maid);
        var receipts = new ArrayList<>(store.videoOutletReceipts(group, cycle));
        if (receipts.stream().anyMatch(receipt -> receipt.key().equals(id))) return;
        int index = receipts.size();
        receipts.add(new Receipt(id, maid.actor(), posted.sequence(), State.SUBMISSION_UNKNOWN));
        store.writeVideoOutletReceipts(group, cycle, receipts);
        boolean offered = stillAllowed.getAsBoolean() && invitation.offer(id, stillAllowed);
        receipts.set(index, new Receipt(id, maid.actor(), posted.sequence(),
                offered ? State.INVITATION_SUBMITTED : State.REJECTED));
        store.writeVideoOutletReceipts(group, cycle, receipts);
    }

    private static boolean allowed(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                                   Message posted, Member maid, Entity entity, Message source, ServerPlayer owner) {
        if (!server.isSameThread() || owner.getServer() != server
                || server.getPlayerList().getPlayer(maid.owner()) != owner || owner.isSpectator()
                || owner.connection == null || !owner.connection.connection.isConnected()
                || !entity.isAlive() || entity.getServer() != server) return false;
        UUID group = bound.group();
        try {
            var root = server.getWorldPath(LevelResource.ROOT);
            var settings = GroupChatSchedulingSettings.load(root, false);
            if (!settings.highBudget(group) || settings.disabledGroups().contains(group)
                    || settings.disabledMaids().contains(maid.actor().id())
                    || !GroupChatSchedulingSettings.mediaOutlets(root, group).profile()
                            .policy(GroupMediaOutletPayloads.Kind.VIDEO).enabled()) return false;
            var roster = store.group(group);
            var current = store.dialogueSnapshot(group).cycle();
            if (roster == null || !maid.equals(roster.member(maid.actor()))
                    || source.sender().kind() != Kind.PLAYER || roster.member(source.sender()) == null
                    || MaidGroupChatMembers.replyContact(server, maid) != entity
                    || current == null || !current.id().equals(bound.cycle().id())
                    || current.state() == GroupDialogueCycle.State.CANCELLED
                    || current.state() == GroupDialogueCycle.State.SUPERSEDED) return false;

            var scope = GroupDialoguePrivateIntent.scope(maid);
            var policy = SpaceService.socialPolicy(server);
            if (!policy.effective(scope).allows(SocialPolicyStore.Stage.GROUP_PLAYER)
                    || !policy.allowsWorldContact(scope, SocialPolicyStore.WorldContact.VIDEO)
                    || !MaidSocialModel.phoneAvailable(owner, entity, scope.maidId())) return false;
            var history = store.publicAuthorizedHistory(group, maid,
                    id -> server.getPlayerList().getPlayer(id) != null);
            return visibleSource(history, source.sequence(), source.sender())
                    && visibleSource(history, posted.sequence(), maid.actor());
        } catch (IOException | SecurityException failure) {
            HuhuTalk.LOGGER.warn("Could not revalidate group video invitation for source {}", posted.sequence(), failure);
            return false;
        }
    }

    static List<Status> visible(GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history) throws IOException {
        var cycle = snapshot.cycle();
        if (cycle == null || !cycle.highProfile() || !cycle.state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var roster = store.group(snapshot.group());
        if (roster == null) return List.of();
        var statuses = new ArrayList<Status>();
        for (var receipt : store.videoOutletReceipts(snapshot.group(), cycle.id())) {
            var maid = roster.member(receipt.maid());
            if (maid != null && receipt.key().equals(key(snapshot.group(), cycle.id(), maid))
                    && receipt.source() <= cycle.committedThrough()
                    && visibleSource(history, receipt.source(), receipt.maid())) {
                statuses.add(new Status(receipt.source(), receipt.state()));
            }
        }
        return List.copyOf(statuses);
    }

    private static boolean visibleSource(GroupChatStore.AuthorizedHistory history, long sequence, Actor sender) {
        return history.messages().stream().anyMatch(row -> row.sequence() == sequence && row.sender().equals(sender));
    }
}
