package com.huhutalk.network;

import com.huhutalk.client.render.PhonePoseClient;
import com.huhutalk.core.event.PhonePoseRelay;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import java.util.UUID;

public final class PhonePosePayloads {
    private PhonePosePayloads() {}
    public static boolean valid(int code) { return code >= 0 && code <= 4; }
    public static boolean expired(long now, long last, long lifetime) { return now - last >= lifetime || now < last; }
    public static boolean supported(boolean request, boolean update) { return request && update; }
    public record Pending(int code, long lastApplied) {
        public Pending latest(int nextCode) { return new Pending(nextCode, lastApplied); }
        public boolean due(long now) { return expired(now, lastApplied, 2); }
    }

    public record Request(int code) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "phone_pose_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, p) -> buf.writeVarInt(p.code), buf -> new Request(buf.readVarInt()));
        @Override public Type<Request> type() { return TYPE; }
    }
    public record Update(UUID player, int code) implements CustomPacketPayload {
        public static final Type<Update> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "phone_pose_update"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Update> CODEC = StreamCodec.of(
                (buf, p) -> { buf.writeUUID(p.player); buf.writeVarInt(p.code); },
                buf -> new Update(buf.readUUID(), buf.readVarInt()));
        @Override public Type<Update> type() { return TYPE; }
    }
    public static void register(PayloadRegistrar registrar) {
        var version = registrar.versioned("huhutalk-phone-pose-v1").optional();
        version.playToServer(Request.TYPE, Request.CODEC, (payload, context) -> {
            if (context.player() instanceof ServerPlayer player)
                context.enqueueWork(() -> PhonePoseRelay.receive(player, payload.code()));
        });
        version.playToClient(Update.TYPE, Update.CODEC, (payload, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT)
                context.enqueueWork(() -> PhonePoseClient.receive(payload));
        });
    }
}
