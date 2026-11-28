package com.huhutalk.network;

import com.huhutalk.core.chat.PlayerTextMessageService;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SPlayerTextHistoryPacket(UUID requestId, UUID peer, long afterSequence, int limit) implements CustomPacketPayload {
    public static final Type<C2SPlayerTextHistoryPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_text_history"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerTextHistoryPacket> STREAM_CODEC = StreamCodec.of(
        (b, p) -> { b.writeUUID(p.requestId); b.writeUUID(p.peer); b.writeLong(p.afterSequence); b.writeInt(p.limit); },
        b -> new C2SPlayerTextHistoryPacket(b.readUUID(), b.readUUID(), b.readLong(), b.readInt()));
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerTextHistoryPacket p, IPayloadContext c) {
        c.enqueueWork(() -> { if (c.player() instanceof ServerPlayer player) PlayerTextMessageService.history(player, p); });
    }
}
