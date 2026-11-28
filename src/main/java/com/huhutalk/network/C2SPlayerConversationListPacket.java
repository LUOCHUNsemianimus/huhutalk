package com.huhutalk.network;

import com.huhutalk.core.chat.PlayerTextMessageService;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SPlayerConversationListPacket(UUID requestId, String after, int limit) implements CustomPacketPayload {
    public static final Type<C2SPlayerConversationListPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_conversation_list_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerConversationListPacket> STREAM_CODEC = StreamCodec.of(
            (b, p) -> { b.writeUUID(p.requestId); b.writeUtf(p.after, 36); b.writeInt(p.limit); },
            b -> new C2SPlayerConversationListPacket(b.readUUID(), b.readUtf(36), b.readInt()));
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerConversationListPacket p, IPayloadContext c) {
        c.enqueueWork(() -> { if (c.player() instanceof ServerPlayer player) PlayerTextMessageService.conversations(player, p); });
    }
}
