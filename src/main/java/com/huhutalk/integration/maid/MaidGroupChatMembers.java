package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ToolRegister;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.chatbubble.implement.TextChatBubbleData;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.chat.InventorySaveReceipt;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.network.GroupChatPayloads.Reminder;
import com.huhutalk.network.S2CMaidChatResponsePacket;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Isolates optional maid entity classes from the player-only group transport. */
public final class MaidGroupChatMembers {
    private static final double REMINDER_DISTANCE_SQUARED = 36;

    private MaidGroupChatMembers() {}

    public static Entity nearbySpeaker(ServerPlayer player, Member member) {
        String id = member.actor().id().toString();
        var nearby = player.serverLevel().getEntitiesOfClass(EntityMaid.class, player.getBoundingBox().inflate(6),
                candidate -> candidate instanceof StableIdProvider provider && id.equals(provider.getStableId()));
        if (nearby.size() != 1) return null;
        var maid = nearby.getFirst();
        if (!member.owner().equals(maid.getOwnerUUID()) || !maid.isAlive()
                || maid.isPassenger() || maid.isSleeping() || !maid.getConfigManager().isChatBubbleShow()
                || maid.distanceToSqr(player) > REMINDER_DISTANCE_SQUARED || !maid.hasLineOfSight(player)
                || !player.hasLineOfSight(maid) || busy(player.getServer(), member, maid)) return null;
        return maid;
    }

    public static void showReminder(Player player, Reminder reminder) {
        if (player.level().getEntity(reminder.maidEntity()) instanceof EntityMaid maid
                && maid.getUUID().equals(reminder.maidUuid()) && maid.isAlive()
                && maid.distanceToSqr(player) <= REMINDER_DISTANCE_SQUARED) {
            var text = Component.translatable("gui.huhutalk.group_chat.in_person_reminder",
                    reminder.groupName(), Long.toString(reminder.sequence()));
            maid.getChatBubbleManager().getChatBubbleDataCollection().add(TextChatBubbleData.type2(text));
        }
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

    public static Member authenticated(MinecraftServer server, Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new SecurityException("Expected a maid entity");
        Member member = identity(server, maid);
        if (member == null || MaidStableIdHelper.findMaid(server, member.actor().id().toString()) != maid) {
            throw new SecurityException("Maid identity unavailable");
        }
        return member;
    }

    public static Entity find(MinecraftServer server, Member member) {
        return replyContact(server, member).maid();
    }

    public static boolean ownsCallCamera(ServerPlayer owner, Entity entity, Member member) {
        return entity instanceof EntityMaid maid && maid.isOwnedBy(owner) && MaidSpacePublishing.isEligible(maid)
                && PhoneHelper.hasPhone(maid) && maid instanceof StableIdProvider provider
                && member.actor().id().toString().equals(provider.getStableId());
    }

    public record ReplyContact(Entity maid, String unavailableReason) {}

    /** Resolve a remote group reply without loading chunks or changing the maid's equipment. */
    public static ReplyContact replyContact(MinecraftServer server, Member member) {
        var maid = MaidStableIdHelper.findMaid(server, member.actor().id().toString());
        if (maid == null) return new ReplyContact(null, "maid_not_loaded");
        if (!member.owner().equals(maid.getOwnerUUID())) return new ReplyContact(null, "maid_owner_changed");
        if (!MaidSpacePublishing.isEligible(maid)) return new ReplyContact(null, "maid_invalid_entity");
        if (!PhoneHelper.hasPhone(maid)) return new ReplyContact(null, "maid_phone_not_equipped");
        return new ReplyContact(maid, null);
    }

    public static boolean canReceivePrivateReply(ServerPlayer player, Entity entity, Member member) {
        return player != null && player.isAlive() && player.connection != null
                && player.getUUID().equals(member.owner())
                && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player
                && entity instanceof EntityMaid maid && maid.isOwnedBy(player)
                && replyContact(player.getServer(), member).maid() == maid
                && MaidSocialModel.phoneGate(player, maid, member.actor().id().toString())
                        == com.huhutalk.core.social.OutingService.Why.CHOSEN
                && NetworkRegistry.hasChannel(player.connection, S2CMaidChatResponsePacket.TYPE.id());
    }

    public static void deliverPrivateReply(ServerPlayer player, Entity entity, Member member, UUID request, String text) {
        if (!(entity instanceof EntityMaid maid) || !canReceivePrivateReply(player, maid, member)) {
            throw new SecurityException("Private group reply contact unavailable");
        }
        String stableId = member.actor().id().toString();
        if (ArchiveService.recordGroupPrivateReply(player, maid, stableId, request, text)) {
            var original = Quote.from(MaidConversationArchive.quote(player, stableId, request.toString()));
            PacketDistributor.sendToPlayer(player, new S2CMaidChatResponsePacket(stableId, text, "", null, original));
        }
    }

    public static Entity pickupMaid(ServerPlayer owner, Member member) {
        return owner.getUUID().equals(member.owner()) ? transferDestination(owner.getServer(), member) : null;
    }

    public static Entity transferDestination(MinecraftServer server, Member member) {
        var maid = MaidStableIdHelper.findMaid(server, member.actor().id().toString());
        if (maid == null || !java.util.Objects.equals(member.owner(), maid.getOwnerUUID())
                || !InventorySaveReceipt.canSaveEntity(maid)) return null;
        var identity = identity(server, maid);
        return identity != null && identity.actor().equals(member.actor()) ? maid : null;
    }

    public static IItemHandlerModifiable pickupBackpack(Entity entity) {
        if (!(entity instanceof EntityMaid maid)) throw new SecurityException("Expected a maid entity");
        return maid.getAvailableBackpackInv();
    }

    public static boolean mediaEnabled(String tool, boolean voice) {
        return AIConfig.LLM_ENABLED.get() && (!voice || AIConfig.TTS_ENABLED.get())
                && ToolRegister.getTool(tool) != null;
    }

    public static boolean busy(MinecraftServer server, Member member, Entity entity) {
        return entity instanceof EntityMaid maid && (maid.getTarget() != null
                || MaidSocialModel.isOccupied(server, member.owner(), maid, member.actor().id().toString()));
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
