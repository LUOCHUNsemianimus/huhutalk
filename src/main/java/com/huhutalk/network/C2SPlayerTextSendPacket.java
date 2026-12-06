package com.huhutalk.network;

import com.huhutalk.core.chat.PlayerTextMessageService;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SPlayerTextSendPacket(UUID requestId, UUID peer, String text, UUID quoteId) implements CustomPacketPayload {
    public C2SPlayerTextSendPacket(UUID requestId, UUID peer, String text) {
        this(requestId, peer, text, null);
    }

    public static final Type<C2SPlayerTextSendPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_text_send"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerTextSendPacket> STREAM_CODEC = StreamCodec.of(
        (b, p) -> {
            b.writeUUID(p.requestId); b.writeUUID(p.peer); b.writeUtf(p.text, 2048);
            if (p.quoteId != null) b.writeUUID(p.quoteId);
        },
        b -> {
            UUID request = b.readUUID(), peer = b.readUUID();
            String text = b.readUtf(2048);
            UUID quote = b.isReadable() ? b.readUUID() : null;
            if (b.isReadable()) throw new IllegalArgumentException("Unexpected player text request data");
            return new C2SPlayerTextSendPacket(request, peer, text, quote);
        });
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerTextSendPacket p, IPayloadContext c) {
        c.enqueueWork(() -> { if (c.player() instanceof ServerPlayer player) PlayerTextMessageService.send(player, p); });
    }
}
