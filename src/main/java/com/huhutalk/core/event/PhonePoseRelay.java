package com.huhutalk.core.event;

import com.huhutalk.HuhuTalk;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.PhonePosePayloads;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = HuhuTalk.MOD_ID)
public final class PhonePoseRelay {
    private static final Map<ServerPlayer, Set<ServerPlayer>> TRACKERS = new HashMap<>();
    private static final Map<ServerPlayer, State> STATES = new HashMap<>();

    private static final class State {
        final ServerLevel level;
        long applied;
        long refreshed;
        int code;
        PhonePosePayloads.Pending pending;

        State(ServerLevel level, long now) {
            this.level = level;
            applied = now - 2;
            refreshed = now;
        }
    }

    private PhonePoseRelay() {}

    public static void receive(ServerPlayer player, int code) {
        if (!PhonePosePayloads.valid(code) || !online(player) || !player.isAlive()
                || !PhonePosePayloads.supports(player.connection.connection)) return;
        long now = player.serverLevel().getGameTime();
        State state = STATES.get(player);
        if (state != null && (state.level != player.serverLevel() || now < state.applied)) {
            clear(player);
            state = null;
        }
        if (!holdingPhone(player)) {
            clear(player);
            return;
        }
        if (state == null) {
            state = new State(player.serverLevel(), now);
            STATES.put(player, state);
        }
        state.pending = state.pending == null
                ? new PhonePosePayloads.Pending(code, state.applied) : state.pending.latest(code);
        if (state.pending.due(now)) apply(player, state, now);
    }

    private static void apply(ServerPlayer player, State state, long now) {
        int code = state.pending.code();
        state.pending = null;
        state.applied = now;
        if (state.code != code) {
            state.code = code;
            state.refreshed = now;
            broadcast(player, code);
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var iterator = STATES.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ServerPlayer player = entry.getKey();
            State state = entry.getValue();
            long now = state.level.getGameTime();
            if (!online(player) || !player.isAlive() || player.serverLevel() != state.level
                    || !holdingPhone(player) || !PhonePosePayloads.supports(player.connection.connection)
                    || PhonePosePayloads.expired(now, state.applied, 120)) {
                iterator.remove();
                if (state.code != 0) broadcast(player, 0);
                continue;
            }
            if (state.pending != null && state.pending.due(now)) apply(player, state, now);
            if (state.code != 0 && PhonePosePayloads.expired(now, state.refreshed, 40)) {
                state.refreshed = now;
                broadcast(player, state.code);
            }
        }
    }

    @SubscribeEvent
    public static void startTracking(PlayerEvent.StartTracking event) {
        if (event.getTarget() instanceof ServerPlayer subject && event.getEntity() instanceof ServerPlayer viewer
                && subject != viewer) {
            TRACKERS.computeIfAbsent(subject, key -> new HashSet<>()).add(viewer);
        }
    }

    @SubscribeEvent
    public static void stopTracking(PlayerEvent.StopTracking event) {
        if (event.getTarget() instanceof ServerPlayer subject && event.getEntity() instanceof ServerPlayer viewer) {
            var viewers = TRACKERS.get(subject);
            if (viewers != null && viewers.remove(viewer) && viewers.isEmpty()) TRACKERS.remove(subject);
        }
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) removePlayer(player);
    }

    @SubscribeEvent
    public static void changeWorld(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) clear(player);
    }

    @SubscribeEvent
    public static void clonePlayer(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer player) removePlayer(player);
    }

    @SubscribeEvent
    public static void death(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) clear(player);
    }

    @SubscribeEvent
    public static void stop(ServerStoppingEvent event) {
        STATES.clear();
        TRACKERS.clear();
    }

    private static void removePlayer(ServerPlayer player) {
        clear(player);
        TRACKERS.remove(player);
        TRACKERS.values().removeIf(viewers -> {
            viewers.remove(player);
            return viewers.isEmpty();
        });
    }

    private static void clear(ServerPlayer player) {
        State state = STATES.remove(player);
        if (state != null && state.code != 0) broadcast(player, 0);
    }

    private static void broadcast(ServerPlayer subject, int code) {
        for (ServerPlayer viewer : TRACKERS.getOrDefault(subject, Set.of())) {
            if (online(viewer) && viewer.serverLevel() == subject.serverLevel()
                    && subject.broadcastToPlayer(viewer) && !subject.isInvisibleTo(viewer)) {
                PhonePosePayloads.send(viewer, subject.getUUID(), code);
            }
        }
    }

    private static boolean online(ServerPlayer player) {
        var server = player.getServer();
        return server != null && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    private static boolean holdingPhone(ServerPlayer player) {
        return player.getMainHandItem().is(HuhuTalkItems.PHONE_SMART.get())
                || player.getOffhandItem().is(HuhuTalkItems.PHONE_SMART.get());
    }
}
