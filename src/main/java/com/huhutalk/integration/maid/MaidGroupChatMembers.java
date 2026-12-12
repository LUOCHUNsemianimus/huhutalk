package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.core.chat.InventorySaveReceipt;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.voice.VoiceCallService;
import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.TextChatBubbleData;
import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.WaitingChatBubbleData;
import net.minecraftforge.items.IItemHandlerModifiable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import com.huhutalk.network.GroupChatPayloads.Reminder;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/** Resolves owned maid candidates without loading chunks. */
public final class MaidGroupChatMembers {
    private static final double REMINDER_DISTANCE_SQUARED = 36;
    private MaidGroupChatMembers() {}

    public static Entity nearbyReminderSpeaker(ServerPlayer player, Member member) {
        var contact = resolveReplyContact(player.getServer(), member);
        if (!(contact.maid() instanceof EntityMaid maid) || maid.level() != player.level()
                || maid.distanceToSqr(player) > REMINDER_DISTANCE_SQUARED || maid.isPassenger() || maid.isSleeping()
                || !maid.getConfigManager().isChatBubbleShow() || !maid.hasLineOfSight(player)
                || !player.hasLineOfSight(maid) || busy(player.getServer(), member, maid)) return null;
        return maid;
    }

    public static boolean showNearbyReminder(Player player, Reminder reminder, Component text) {
        if (!(player.level().getEntity(reminder.maidEntity()) instanceof EntityMaid maid)
                || !maid.getUUID().equals(reminder.maidUuid()) || !maid.isAlive()
                || maid.distanceToSqr(player) > REMINDER_DISTANCE_SQUARED) return false;
        return maid.getChatBubbleManager().getChatBubbleDataCollection().add(TextChatBubbleData.type2(text)) >= 0;
    }

    public static Map<Actor, Member> owned(ServerPlayer owner) {
        var members = new LinkedHashMap<Actor, Member>();
        for (var level : owner.getServer().getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof EntityMaid maid && owner.getUUID().equals(maid.getOwnerUUID())) {
                    Member member = identity(owner.getServer(), maid);
                    if (member != null) members.put(member.actor(), member);
                }
            }
        }
        return members;
    }

    public record SpaceMaid(UUID owner, String name) {}

    public static Map<String, SpaceMaid> spaceMaids(MinecraftServer server) {
        var result = new LinkedHashMap<String, SpaceMaid>();
        for (var level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                        && maid instanceof StableIdProvider provider && provider.getStableId() != null) {
                    result.put(provider.getStableId(), new SpaceMaid(maid.getOwnerUUID(), maid.getDisplayName().getString()));
                }
            }
        }
        return result;
    }

    public static Entity findIdentifiedMaid(MinecraftServer server, Member member) {
        return resolveReplyContact(server, member).maid();
    }

    public static Member authenticated(MinecraftServer server, Entity entity) {
        if (!(entity instanceof EntityMaid maid) || !isEligibleWorldMaid(maid)) {
            throw new SecurityException("Expected a loaded maid entity");
        }
        var member = identity(server, maid);
        if (member == null || MaidStableIdHelper.findMaid(server, member.actor().id().toString()) != maid) {
            throw new SecurityException("Maid identity unavailable");
        }
        return member;
    }

    public static Entity findLoadedSocialMaid(MinecraftServer server, String stableId) {
        return MaidStableIdHelper.findMaid(server, stableId);
    }

    public static boolean isEligibleWorldMaid(Entity entity) {
        return entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                && maid.getOwnerUUID() != null && maid.level() instanceof net.minecraft.server.level.ServerLevel level
                && level.getEntity(maid.getUUID()) == maid;
    }

    // Adapted from HuhuTalk 57cad05 (Apache-2.0, see NOTICE).
    public static boolean canReceivePrivateReply(ServerPlayer player, Entity entity, Member member) {
        return player != null && player.isAlive() && player.connection != null
                && player.connection.connection.isConnected()
                && player.getUUID().equals(member.owner())
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player
                && entity instanceof EntityMaid maid
                && resolveReplyContact(player.getServer(), member).maid() == maid
                && MaidSocialModel.phoneAvailable(player, maid, member.actor().id().toString())
                && PacketTransport.supports(player.connection.connection);
    }

    public static void deliverPrivateReply(ServerPlayer player, Entity entity, Member member, UUID request, String text) {
        if (!(entity instanceof EntityMaid maid) || !canReceivePrivateReply(player, maid, member)) {
            throw new SecurityException("Private group reply contact unavailable");
        }
        String stableId = member.actor().id().toString();
        if (ArchiveService.recordGroupPrivateReply(player, maid, stableId, request, text)) {
            var record = ArchiveService.findByMessageId(player.getServer(), player.getUUID(), stableId,
                    request.toString()).orElseThrow();
            com.huhutalk.network.S2CMaidTimelineReplyPacket.send(player,
                    new S2CMaidChatResponsePacket(stableId, text, ""),
                    MaidConversationArchive.replyIdentity(player, stableId, record),
                    new S2CMaidChatResponsePacket(stableId, text, "", PhoneMessageQuote.fromRecord(record)));
        }
    }

    public record ReplyContact(Entity maid, String unavailableReason) {}

    public static ReplyContact resolveReplyContact(MinecraftServer server, Member member) {
        if (member == null) return new ReplyContact(null, "maid_not_loaded");
        var maid = MaidStableIdHelper.findMaid(server, member.actor().id().toString());
        if (maid == null) return new ReplyContact(null, "maid_not_loaded");
        if (!member.owner().equals(maid.getOwnerUUID())) return new ReplyContact(null, "maid_owner_changed");
        if (!isEligibleWorldMaid(maid)) {
            return new ReplyContact(null, "maid_invalid_entity");
        }
        if (!PhoneHelper.hasPhone(maid)) return new ReplyContact(null, "maid_phone_not_equipped");
        return new ReplyContact(maid, null);
    }

    public static Entity replyContact(MinecraftServer server, Member member) {
        return findIdentifiedMaid(server, member);
    }

    public static Runnable openGroupTyping(Entity entity, int ticks) {
        if (!(entity instanceof EntityMaid maid)) throw new SecurityException("Expected a maid entity");
        return PhoneChatSourceController.openGroupReply(maid, ticks);
    }

    public static void groupReplyPublished(Entity entity) {
        if (entity instanceof EntityMaid maid) PhoneChatSourceController.groupReplyPublished(maid);
    }

    public static boolean busy(MinecraftServer server, Member member, Entity entity) {
        if (!(entity instanceof EntityMaid maid)) return true;
        var maidId = member.actor().id().toString();
        var owner = server.getPlayerList().getPlayer(member.owner());
        return maid.getTarget() != null
                || VoiceCallService.hasReservedCall(server, member.owner(), maidId)
                || HuhuTalkChatCallback.isPhoneChatActive(maid)
                || (owner != null && SignalDelayManager.hasPendingReply(owner, maidId))
                || maid.getChatBubbleManager().getChatBubbleDataCollection().chatBubbles().values().stream()
                        .anyMatch(WaitingChatBubbleData.class::isInstance);
    }

    public static Entity pickupMaid(ServerPlayer owner, Member member) {
        var maid = MaidStableIdHelper.findMaid(owner.getServer(), member.actor().id().toString());
        if (maid == null || !owner.getUUID().equals(member.owner()) || !maid.isOwnedBy(owner)
                || !InventorySaveReceipt.canSaveEntity(maid) || !maid.isAlive() || maid.isRemoved()) return null;
        return maid;
    }

    public static IItemHandlerModifiable pickupBackpack(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new SecurityException("Expected a maid entity");
        return maid.getAvailableBackpackInv();
    }

    public static Entity findCallMaid(ServerPlayer owner, Member member) {
        var maid = MaidStableIdHelper.findMaid(owner.getServer(), member.actor().id().toString());
        return canUseCallCamera(owner, maid, member) ? maid : null;
    }

    public static boolean canUseCallCamera(ServerPlayer owner, Entity entity, Member member) {
        return entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                && maid.isOwnedBy(owner) && maid.level() == owner.level()
                && owner.serverLevel().getEntity(maid.getUUID()) == maid
                && maid.distanceToSqr(owner) <= 64 * 64 && PhoneHelper.hasPhone(maid)
                && maid instanceof StableIdProvider provider
                && member.actor().id().toString().equals(provider.getStableId());
    }

    private static Member identity(MinecraftServer server, EntityMaid maid) {
        if (maid.getServer() != server || !maid.isAlive() || maid.getOwnerUUID() == null
                || !(maid instanceof StableIdProvider provider) || provider.getStableId() == null) return null;
        UUID id = UUID.fromString(provider.getStableId());
        String name = maid.getName().getString();
        if (name.isBlank()) return null;
        return new Member(Actor.maid(id), name.substring(0, Math.min(name.length(), GroupChat.MAX_NAME)), maid.getOwnerUUID());
    }
}
