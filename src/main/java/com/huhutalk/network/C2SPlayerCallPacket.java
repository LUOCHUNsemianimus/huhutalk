package com.huhutalk.network;

import com.huhutalk.common.voice.PlayerCallState.Kind;
import com.huhutalk.core.voice.PlayerCallSignalService;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Fixed-size request: target is used for DIAL, callId for other operations. */
public record C2SPlayerCallPacket(UUID requestId, Operation operation, UUID subject, Kind kind) implements CustomPacketPayload {
    public enum Operation { DIAL, ACCEPT, REJECT, CANCEL, HANGUP }
    public C2SPlayerCallPacket { Objects.requireNonNull(requestId); Objects.requireNonNull(operation); Objects.requireNonNull(subject); Objects.requireNonNull(kind); }
    public static final Type<C2SPlayerCallPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_call_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerCallPacket> STREAM_CODEC = StreamCodec.of(
            (b, p) -> { b.writeUUID(p.requestId); b.writeEnum(p.operation); b.writeUUID(p.subject); b.writeEnum(p.kind); },
            b -> new C2SPlayerCallPacket(b.readUUID(), b.readEnum(Operation.class), b.readUUID(), b.readEnum(Kind.class)));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerCallPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> { if (context.player() instanceof ServerPlayer player) PlayerCallSignalService.handle(player, packet); });
    }
}
