package com.huhutalk.core.event;

import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.PhonePosePayloads;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class PhonePoseRelay {
    private static final long TTL = 120;
    private static final Map<UUID, State> STATES = new HashMap<>();
    private static final Map<UUID, Long> LAST = new HashMap<>();
    private static final Map<UUID, Queued> PENDING = new HashMap<>();
    private record State(ServerPlayer player, int code, long updated) {}
    private record Queued(ServerPlayer player, net.minecraft.server.level.ServerLevel level, PhonePosePayloads.Pending request) {}
    private PhonePoseRelay() {}
    public static void register(IEventBus bus) {
        bus.addListener(ServerTickEvent.Post.class, e -> tick(e.getServer().getTickCount()));
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> { if (e.getEntity() instanceof ServerPlayer p) clear(p); });
        bus.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, e -> { if (e.getEntity() instanceof ServerPlayer p) clear(p); });
        bus.addListener(ServerStoppingEvent.class, e -> { STATES.clear(); LAST.clear(); PENDING.clear(); });
    }
    private static boolean eligible(ServerPlayer p) {
        return p.isAlive() && (p.getMainHandItem().is(HuhuTalkItems.PHONE_SMART.get()) || p.getOffhandItem().is(HuhuTalkItems.PHONE_SMART.get()));
    }
    public static void receive(ServerPlayer player, int code) {
        if (!PhonePosePayloads.valid(code) || !NetworkRegistry.hasChannel(player.connection, PhonePosePayloads.Request.TYPE.id())) return;
        long now = player.getServer().getTickCount();
        Long last = LAST.get(player.getUUID());
        if (last != null && !PhonePosePayloads.expired(now, last, 2)) {
            Queued queued = PENDING.get(player.getUUID());
            var request = queued == null ? new PhonePosePayloads.Pending(code, last) : queued.request().latest(code);
            PENDING.put(player.getUUID(), new Queued(player, player.serverLevel(), request));
            return;
        }
        PENDING.remove(player.getUUID());
        apply(player, code, now);
    }
    private static void apply(ServerPlayer player, int code, long now) {
        LAST.put(player.getUUID(), now);
        if (code != 0 && !eligible(player)) code = 0;
        State previous = STATES.get(player.getUUID());
        if (code == 0) {
            if (previous != null) { STATES.remove(player.getUUID()); broadcast(previous.player(), 0); }
        } else {
            STATES.put(player.getUUID(), new State(player, code, now));
            if (previous == null || previous.code() != code) broadcast(player, code);
        }
    }
    private static void tick(long now) {
        var pending = PENDING.values().iterator();
        while (pending.hasNext()) {
            Queued queued = pending.next();
            ServerPlayer player = queued.player();
            if (player.getServer().getPlayerList().getPlayer(player.getUUID()) != player
                    || player.serverLevel() != queued.level() || !player.isAlive()
                    || !NetworkRegistry.hasChannel(player.connection, PhonePosePayloads.Request.TYPE.id())) {
                pending.remove();
            } else if (queued.request().due(now)) {
                pending.remove();
                apply(player, queued.request().code(), now);
            }
        }
        var iterator = STATES.values().iterator();
        while (iterator.hasNext()) {
            State state = iterator.next();
            if (!eligible(state.player()) || PhonePosePayloads.expired(now, state.updated(), TTL)) {
                iterator.remove();
                broadcast(state.player(), 0);
            } else if (now % 40 == 0) broadcast(state.player(), state.code());
        }
        if (now % 200 == 0) LAST.entrySet().removeIf(e -> PhonePosePayloads.expired(now, e.getValue(), 200));
    }
    private static void clear(ServerPlayer player) {
        State old = STATES.remove(player.getUUID());
        LAST.remove(player.getUUID());
        PENDING.remove(player.getUUID());
        if (old != null) broadcast(old.player(), 0);
    }
    private static void broadcast(ServerPlayer player, int code) {
        for (ServerPlayer recipient : player.serverLevel().getChunkSource().chunkMap.getPlayersWatching(player)) {
            if (recipient != player && player.broadcastToPlayer(recipient) && !player.isInvisibleTo(recipient)
                    && NetworkRegistry.hasChannel(recipient.connection, PhonePosePayloads.Update.TYPE.id()))
                PacketDistributor.sendToPlayer(recipient, new PhonePosePayloads.Update(player.getUUID(), code));
        }
    }
}
