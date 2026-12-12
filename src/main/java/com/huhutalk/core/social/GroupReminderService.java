package com.huhutalk.core.social;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidGroupChatMembers;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.GroupChatPayloads.Reminder;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Server-thread delivery of persisted reminders to the addressed player. */
public final class GroupReminderService {
    private static final long COOLDOWN = Duration.ofMinutes(5).toMillis();
    private static final Map<MinecraftServer, Set<UUID>> PENDING = new WeakHashMap<>();
    private static final Set<Connection> READY = Collections.newSetFromMap(new WeakHashMap<>());

    private GroupReminderService() {}

    public static void registerClient(ServerPlayer player) {
        READY.add(player.connection.connection);
    }

    static void track(MinecraftServer server, UUID group) {
        var groups = PENDING.get(server);
        if (groups != null) groups.add(group);
    }

    public static void stop(MinecraftServer server) {
        PENDING.remove(server);
        for (var player : server.getPlayerList().getPlayers()) READY.remove(player.connection.connection);
    }

    public static void tick(MinecraftServer server) {
        if (server.getTickCount() % 100 != 0 || !MaidModPresence.isLoaded()
                || server.getPlayerList().getPlayers().isEmpty()) return;

        long now = System.currentTimeMillis();
        var store = GroupChatService.store(server);
        try {
            var policy = SpaceService.socialPolicy(server);
            if (server.getPlayerList().getPlayers().stream().noneMatch(player -> eligible(player, policy))) return;
            var groups = PENDING.get(server);
            if (groups == null) {
                groups = new HashSet<>(store.reminderGroups(now));
                PENDING.put(server, groups);
            }
            var iterator = groups.iterator();
            while (iterator.hasNext()) {
                UUID group = iterator.next();
                try {
                    var pending = store.reminders(group, now);
                    if (pending == null) {
                        iterator.remove();
                        continue;
                    }
                    for (var source : pending.sources()) {
                        if (source.due(now) && !pending.muted().contains(source.recipient())) {
                            deliver(server, store, policy, pending, source, now);
                        }
                    }
                } catch (IOException failure) {
                    HuhuTalk.LOGGER.warn("Could not process group reminders for {}", group, failure);
                }
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not load pending group reminders", failure);
        }
    }

    private static boolean eligible(ServerPlayer player, SocialPolicyStore policy) {
        return player != null && player.isAlive() && !player.isSpectator() && !player.isSleeping()
                && READY.contains(player.connection.connection)
                && PacketTransport.supports(player.connection.connection)
                && policy.ownerRestrictions(player.getUUID()).groupReminder()
                && policy.effectiveOwner(player.getUUID()).social();
    }

    private static void deliver(MinecraftServer server, GroupChatStore store, SocialPolicyStore policy,
                                GroupChatStore.ReminderPage pending, GroupReminderSource source, long now)
            throws IOException {
        var player = server.getPlayerList().getPlayer(source.recipient());
        if (!eligible(player, policy)) return;

        var group = pending.group();
        Entity nearest = null;
        Scope speaker = null;
        for (var member : group.members()) {
            if (member.actor().kind() != Kind.MAID || group.member(Actor.player(member.owner())) == null) continue;
            var scope = new Scope(member.owner(), member.actor().id().toString());
            if (!policy.effective(scope).social()) continue;
            var maid = MaidGroupChatMembers.nearbyReminderSpeaker(player, member);
            if (maid != null && (nearest == null || player.distanceToSqr(maid) < player.distanceToSqr(nearest))) {
                nearest = maid;
                speaker = scope;
            }
        }
        if (nearest == null) return;

        var reservation = policy.reserveGroupReminder(speaker, source.recipient(), group.id(), source.sequence(),
                now, COOLDOWN);
        switch (reservation.admission()) {
            case DUPLICATE -> store.retireReminder(group.id(), source);
            case RESERVED -> {
                if (policy.settle(reservation.request().id(), SocialPolicyStore.Status.SUCCEEDED,
                        "in_person_reminder", null, null)) {
                    PacketDistributor.sendToPlayer(player, new Reminder(nearest.getId(), nearest.getUUID(),
                            group.id(), source.sequence(), group.name()));
                    store.retireReminder(group.id(), source);
                }
            }
            default -> { }
        }
    }
}
