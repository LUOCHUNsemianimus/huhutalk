package com.huhutalk.network;

import com.huhutalk.common.contact.PlayerContactProtocol.Kind;
import com.huhutalk.core.contact.PlayerContactService;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SPlayerContactPacket(UUID requestId, Kind kind, int page, String prefix, UUID target) implements CustomPacketPayload {
    public static final Type<C2SPlayerContactPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_contact_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerContactPacket> STREAM_CODEC = StreamCodec.of(
        (b,p) -> { b.writeUUID(p.requestId); b.writeEnum(p.kind); b.writeInt(p.page); b.writeUtf(p.prefix, 16); b.writeUUID(p.target); },
        b -> new C2SPlayerContactPacket(b.readUUID(), b.readEnum(Kind.class), b.readInt(), b.readUtf(16), b.readUUID()));
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerContactPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> { if (context.player() instanceof ServerPlayer player) PlayerContactService.handle(player, packet); });
    }
}
