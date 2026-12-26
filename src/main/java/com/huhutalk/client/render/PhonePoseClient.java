package com.huhutalk.client.render;

import com.huhutalk.HuhuTalk;
import com.huhutalk.network.PhonePosePayloads;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class PhonePoseClient {
    private static final Map<AbstractClientPlayer, State> REMOTE = new HashMap<>();
    private static ClientLevel world;
    private static int sent;
    private static long tick;
    private static long lastSent = -40;

    private static final class State {
        int code;
        long updated;
        float previous;
        float progress;
    }

    private PhonePoseClient() {}

    @Mod.EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void register(FMLClientSetupEvent event) {
            event.enqueueWork(() -> PhonePosePayloads.registerClient(PhonePoseClient::receive));
        }
    }

    private static void receive(PhonePosePayloads.Update packet) {
        var mc = Minecraft.getInstance();
        syncWorld(mc.level);
        if (world == null || mc.player == null
                || !(world.getPlayerByUUID(packet.player()) instanceof AbstractClientPlayer player)
                || player == mc.player) return;
        if (packet.code() == 0) {
            REMOTE.remove(player);
            return;
        }
        State state = REMOTE.computeIfAbsent(player, key -> new State());
        state.code = packet.code();
        state.updated = tick;
    }

    public static int code(AbstractClientPlayer player) {
        State state = REMOTE.get(player);
        return state != null && visible(player) && ProPhoneHandRenderer.heldPhoneHand(player) != null
                && !PhonePosePayloads.expired(tick, state.updated, 120) ? state.code : 0;
    }

    public static float gripProgress(AbstractClientPlayer player) {
        State state = REMOTE.get(player);
        if (state == null || code(player) == 0) return 0;
        return Mth.lerp(Minecraft.getInstance().getFrameTime(), state.previous, state.progress);
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var mc = Minecraft.getInstance();
        syncWorld(mc.level);
        if (world == null || mc.player == null || mc.getConnection() == null) return;
        tick++;
        REMOTE.entrySet().removeIf(entry -> !visible(entry.getKey())
                || PhonePosePayloads.expired(tick, entry.getValue().updated, 120));
        for (State state : REMOTE.values()) {
            state.previous = state.progress;
            float target = state.code >= 3 ? 1 : 0;
            state.progress += Mth.clamp(target - state.progress, -0.2F, 0.2F);
        }

        var connection = mc.getConnection().getConnection();
        if (!PhonePosePayloads.supports(connection)) {
            sent = 0;
            return;
        }
        int code = PhonePlayerPose.localCode();
        if (PhonePosePayloads.expired(tick, lastSent, 2)
                && (code != sent || (code != 0 && PhonePosePayloads.expired(tick, lastSent, 40)))) {
            PhonePosePayloads.send(connection, code);
            sent = code;
            lastSent = tick;
        }
    }

    private static boolean visible(AbstractClientPlayer player) {
        var mc = Minecraft.getInstance();
        return mc.player != null && player.level() == mc.level && player.isAlive()
                && !player.isInvisibleTo(mc.player);
    }

    @SubscribeEvent
    public static void leave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof AbstractClientPlayer player) {
            REMOTE.remove(player);
        }
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset(null);
    }

    private static void syncWorld(ClientLevel level) {
        if (world != level) reset(level);
    }

    private static void reset(ClientLevel level) {
        REMOTE.clear();
        world = level;
        tick = 0;
        sent = 0;
        lastSent = -40;
    }
}
