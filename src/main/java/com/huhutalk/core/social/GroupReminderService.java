package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.GroupChatPayloads.Reminder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Delivers one private, in-world reminder per addressed unread message. Server thread only. */
public final class GroupReminderService {
    private static final long COOLDOWN = Duration.ofMinutes(5).toMillis();
    private static final Map<MinecraftServer, Set<UUID>> ACTIVE = new WeakHashMap<>();

    private GroupReminderService() {}

    static void track(MinecraftServer server, UUID group) {
        // Before the first poll, discovery will also find this newly written group.
        var groups = ACTIVE.get(server);
        if (groups != null) groups.add(group);
    }

    public static void stop(MinecraftServer server) {
        ACTIVE.remove(server);
    }

    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % 100 != 0 || !MaidModPresence.isLoaded()
                || server.getPlayerList().getPlayers().isEmpty()) return;
        long now = System.currentTimeMillis();
        try {
            var policy = SpaceService.socialPolicy(server);
            if (policy.usedToday(now) >= policy.world().dailyLimit()
                    || server.getPlayerList().getPlayers().stream()
                    .noneMatch(player -> policy.ownerRestrictions(player.getUUID()).groupReminder()
                            && policy.effectiveOwner(player.getUUID()).social())) return;
            var store = GroupChatService.store(server);
            var groups = ACTIVE.get(server);
            if (groups == null) {
                groups = new HashSet<>(store.reminderGroups(now));
                ACTIVE.put(server, groups);
            }
            for (var iterator = groups.iterator(); iterator.hasNext(); ) {
                UUID group = iterator.next();
                try {
                    var pending = store.reminders(group, now);
                    if (pending == null) {
                        iterator.remove();
                        continue;
                    }
                    for (var source : pending.sources()) {
                        if (source.due(now) && !pending.muted().contains(source.recipient())) {
                            deliver(server, store, policy, pending.group(), source, now);
                        }
                    }
                } catch (IOException failure) {
                    HuhuTalk.LOGGER.warn("Could not process reminders for group {}", group, failure);
                }
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not load group reminders", failure);
        }
    }

    private static void deliver(MinecraftServer server, GroupChatStore store, SocialPolicyStore policy,
                                Group group, GroupReminderSource source, long now) throws IOException {
        UUID recipient = source.recipient();
        ServerPlayer player = server.getPlayerList().getPlayer(recipient);
        if (player == null || !player.isAlive() || player.isSpectator() || player.isSleeping()
                || !NetworkRegistry.hasChannel(player.connection, Reminder.TYPE.id())
                || !policy.ownerRestrictions(recipient).groupReminder() || !policy.effectiveOwner(recipient).social()) return;
        Member speaker = null;
        Entity nearest = null;
        for (Member member : group.members()) {
            if (member.actor().kind() != Kind.MAID || group.member(Actor.player(member.owner())) == null
                    || !policy.effective(new Scope(member.owner(), member.actor().id().toString())).social()) continue;
            Entity maid = MaidGroupChatMembers.nearbySpeaker(player, member);
            if (maid != null && (nearest == null || maid.distanceToSqr(player) < nearest.distanceToSqr(player))) {
                speaker = member;
                nearest = maid;
            }
        }
        if (speaker == null) return;
        var scope = new Scope(speaker.owner(), speaker.actor().id().toString());
        var reservation = policy.reserveGroupReminder(scope, recipient, group.id(), source.sequence(), now, COOLDOWN);
        if (reservation.admission() == Admission.DUPLICATE) {
            store.retireReminder(group.id(), source);
        } else if (reservation.admission() == Admission.RESERVED
                && policy.settle(reservation.request().id(), SocialPolicyStore.Status.SUCCEEDED,
                "in_person_reminder", null, null)) {
            // Commit first: an interrupted send must never replay an already surfaced bubble.
            PacketDistributor.sendToPlayer(player, new Reminder(nearest.getId(), nearest.getUUID(), group.id(),
                    source.sequence(), group.name()));
            store.retireReminder(group.id(), source);
        }
    }
}
