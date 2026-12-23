package com.huhutalk.client.render;

import com.huhutalk.HuhuTalk;
import com.huhutalk.network.PhonePosePayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class PhonePoseClient {
    private static final Map<UUID, State> REMOTE = new HashMap<>();
    private static Object world;
    private static int sent = 0;
    private static long tick = 0, lastSent = -100;
    private static final class State {
        int code;
        long updated;
        float previous, progress;
    }
    private PhonePoseClient() {}
    public static void receive(PhonePosePayloads.Update packet) {
        if (!PhonePosePayloads.valid(packet.code()) || Minecraft.getInstance().level == null) return;
        if (packet.code() == 0) { REMOTE.remove(packet.player()); return; }
        State state = REMOTE.computeIfAbsent(packet.player(), key -> new State());
        state.code = packet.code();
        state.updated = tick;
    }
    public static int code(AbstractClientPlayer player) {
        State state = REMOTE.get(player.getUUID());
        return state != null && player.isAlive() && ProPhoneHandRenderer.heldPhoneHand(player) != null
                && !PhonePosePayloads.expired(tick, state.updated, 120) ? state.code : 0;
    }
    public static float gripProgress(AbstractClientPlayer player) {
        State state = REMOTE.get(player.getUUID());
        if (state == null || code(player) == 0) return 0;
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        return state.previous + (state.progress - state.previous) * partial;
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (world != mc.level) { reset(); world = mc.level; }
        if (mc.level == null || mc.player == null || mc.getConnection() == null) return;
        tick++;
        REMOTE.entrySet().removeIf(e -> PhonePosePayloads.expired(tick, e.getValue().updated, 120));
        for (State state : REMOTE.values()) {
            state.previous = state.progress;
            float target = state.code >= 3 ? 1 : 0;
            state.progress += Math.max(-0.2F, Math.min(0.2F, target - state.progress));
        }
        var connection = mc.getConnection();
        if (!PhonePosePayloads.supported(NetworkRegistry.hasChannel(connection, PhonePosePayloads.Request.TYPE.id()),
                NetworkRegistry.hasChannel(connection, PhonePosePayloads.Update.TYPE.id()))) { sent = 0; return; }
        int code = PhonePlayerPose.localCode();
        if (tick - lastSent >= 2 && (code != sent || (code != 0 && tick - lastSent >= 40))) {
            PacketDistributor.sendToServer(new PhonePosePayloads.Request(code));
            sent = code;
            lastSent = tick;
        }
    }
    @SubscribeEvent public static void logout(ClientPlayerNetworkEvent.LoggingOut event) { reset(); world = null; }
    private static void reset() { REMOTE.clear(); sent = 0; tick = 0; lastSent = -100; }
}
