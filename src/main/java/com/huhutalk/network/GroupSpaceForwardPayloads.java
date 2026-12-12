package com.huhutalk.network;

import com.huhutalk.core.social.GroupSpaceForwardService;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PayloadRegistrar;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

public final class GroupSpaceForwardPayloads {
    private GroupSpaceForwardPayloads() {}

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Ready.TYPE, Ready.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) GroupSpaceForwardService.ready(player);
        }));
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                context.reply(new Result(packet.id(), GroupSpaceForwardService.submit(player, packet)));
            }
        }));
        registrar.playToClient(Result.TYPE, Result.CODEC);
    }

    public enum Outcome { SENT, REJECTED, FAILED, BUSY }

    public record Ready() implements CustomPacketPayload {
        public static final Type<Ready> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_space_ready"));
        public static final StreamCodec<FriendlyByteBuf, Ready> CODEC = StreamCodec.of(
                (buf, packet) -> {}, buf -> new Ready());
        @Override public Type<Ready> type() { return TYPE; }
    }

    public record Request(UUID id, UUID group, UUID post) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_space_forward"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeUUID(packet.group());
            buf.writeUUID(packet.post());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readUUID()));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, Outcome outcome) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_space_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.id());
            buf.writeEnum(packet.outcome());
        }, buf -> new Result(buf.readUUID(), buf.readEnum(Outcome.class)));
        @Override public Type<Result> type() { return TYPE; }
    }
}
