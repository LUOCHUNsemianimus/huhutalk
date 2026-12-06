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
import java.util.Objects;
import java.util.UUID;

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

    static boolean takeFlag(JsonObject reply) {
        var flag = reply.remove("video_owner");
        return flag != null && flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean()
                && flag.getAsBoolean();
    }

    static UUID key(UUID group, UUID cycle, Actor maid, UUID owner) {
        return UUID.nameUUIDFromBytes((group + ":" + cycle + ":" + maid.id() + ":video_owner:" + owner)
                .getBytes(StandardCharsets.UTF_8));
    }

    static void deliver(MinecraftServer server, GroupChatStore store, GroupDialogueCycle.Snapshot bound,
                        Message posted, Member maid, Entity entity, Message source) throws IOException {
        if (!server.isSameThread() || !GroupDialoguePrivateIntent.committed(store, bound, posted, maid)) return;
        UUID group = bound.group();
        UUID cycle = bound.cycle().id();
        var owner = server.getPlayerList().getPlayer(maid.owner());
        UUID id = key(group, cycle, maid.actor(), maid.owner());
        String maidId = maid.actor().id().toString();
        submitOnce(store, group, cycle, id, maid.actor(), posted.sequence(), () -> {
            if (owner == null || !VoiceCallService.canInvite(owner, maidId)
                    || !stillAllowed(server, store, group, cycle, maid, entity, owner, source, posted)) return false;
            var rules = GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), group)
                    .profile().policy(GroupMediaOutletPayloads.Kind.VIDEO);
            if (!store.tryClaimOutletTempo(group, GroupMediaOutletPayloads.Kind.VIDEO,
                    server.overworld().getGameTime(), rules.intervalSeconds())) return false;
            return VoiceCallService.invite(owner, maidId, id, MaidCallInvitation.Mode.VIDEO,
                    () -> stillAllowed(server, store, group, cycle, maid, entity, owner, source, posted));
        });
    }

    @FunctionalInterface
    interface Invitation { boolean submit() throws IOException; }

    static void submitOnce(GroupChatStore store, UUID group, UUID cycle, UUID id, Actor maid, long source,
                           Invitation invite) throws IOException {
        var receipts = new ArrayList<>(store.videoOutletReceipts(group, cycle));
        if (receipts.stream().anyMatch(row -> row.key().equals(id))) return;
        int index = receipts.size();
        receipts.add(new Receipt(id, maid, source, State.SUBMISSION_UNKNOWN));
        store.writeVideoOutletReceipts(group, cycle, receipts);
        var state = invite.submit() ? State.INVITATION_SUBMITTED : State.REJECTED;
        receipts.set(index, new Receipt(id, maid, source, state));
        store.writeVideoOutletReceipts(group, cycle, receipts);
    }

    private static boolean stillAllowed(MinecraftServer server, GroupChatStore store, UUID group, UUID cycle,
                                        Member maid, Entity entity, ServerPlayer owner, Message source, Message posted) {
        if (!server.isSameThread() || owner.getServer() != server
                || server.getPlayerList().getPlayer(maid.owner()) != owner || owner.hasDisconnected()
                || owner.isSpectator() || entity.isRemoved() || entity.getServer() != server) return false;
        try {
            var settings = GroupChatSchedulingSettings.load(server.getWorldPath(LevelResource.ROOT), false);
            if (!settings.highBudget(group) || settings.disabledGroups().contains(group)
                    || settings.disabledMaids().contains(maid.actor().id())
                    || !GroupChatSchedulingSettings.mediaOutlets(server.getWorldPath(LevelResource.ROOT), group)
                            .profile().policy(GroupMediaOutletPayloads.Kind.VIDEO).enabled()) return false;
            var roster = store.group(group);
            if (roster == null || !maid.equals(roster.member(maid.actor()))
                    || source.sender().kind() != Kind.PLAYER || roster.member(source.sender()) == null
                    || MaidGroupChatMembers.replyContact(server, maid).maid() != entity) return false;
            var current = store.dialogueSnapshot(group).cycle();
            if (current == null || !current.id().equals(cycle)
                    || current.state() == GroupDialogueCycle.State.CANCELLED
                    || current.state() == GroupDialogueCycle.State.SUPERSEDED) return false;

            String maidId = maid.actor().id().toString();
            var scope = new SocialPolicyStore.Scope(maid.owner(), maidId);
            var policy = SpaceService.socialPolicy(server);
            if (!policy.effective(scope).allows(SocialPolicyStore.Stage.GROUP_PLAYER)
                    || !policy.allowsWorldContact(scope, SocialPolicyStore.WorldContact.VIDEO)
                    || MaidSocialModel.phoneGate(owner, entity, maidId) != OutingService.Why.CHOSEN) return false;
            var history = GroupChatService.publicAuthorizedHistory(server, entity, group);
            return visibleSource(history, source.sequence(), source.sender())
                    && visibleSource(history, posted.sequence(), maid.actor());
        } catch (IOException | SecurityException failure) {
            HuhuTalk.LOGGER.warn("Could not revalidate video invitation for public source {}", posted.sequence());
            return false;
        }
    }

    private static boolean visibleSource(GroupChatStore.AuthorizedHistory history, long source, Actor sender) {
        return history.messages().stream().anyMatch(row -> row.sequence() == source && row.sender().equals(sender));
    }

    static List<Status> visible(GroupChatStore store, GroupDialogueCycle.Snapshot snapshot,
                                GroupChatStore.AuthorizedHistory history) throws IOException {
        var cycle = snapshot.cycle();
        if (cycle == null || !cycle.highProfile() || !cycle.state().active()
                || history.committedThrough() != snapshot.ledgerThrough()) return List.of();
        var roster = store.group(snapshot.group());
        return store.videoOutletReceipts(snapshot.group(), cycle.id()).stream().filter(row -> {
            var maid = roster.member(row.maid());
            return maid != null && row.key().equals(key(roster.id(), cycle.id(), row.maid(), maid.owner()))
                    && row.source() <= cycle.committedThrough()
                    && visibleSource(history, row.source(), row.maid());
        }).map(row -> new Status(row.source(), row.state())).toList();
    }
}
