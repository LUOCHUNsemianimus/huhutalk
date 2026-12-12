package com.huhutalk.network;

import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PayloadRegistrar;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public final class MaidSpaceForwardPayloads {
    private static final Set<Connection> READY = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    private MaidSpaceForwardPayloads() {}

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Ready.TYPE, Ready.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player && player.getServer() != null
                    && player.getServer().getPlayerList().getPlayer(player.getUUID()) == player) {
                READY.add(player.connection.connection);
            }
        }));
    }

    public static boolean ready(ServerPlayer player) {
        return READY.contains(player.connection.connection);
    }

    public record Ready() implements CustomPacketPayload {
        public static final Type<Ready> TYPE = new Type<>(new ResourceLocation("huhutalk", "maid_space_ready"));
        public static final StreamCodec<FriendlyByteBuf, Ready> CODEC = StreamCodec.of(
                (buf, packet) -> {}, buf -> new Ready());

        @Override public Type<Ready> type() { return TYPE; }
    }
}
