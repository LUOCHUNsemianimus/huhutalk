package com.huhutalk.network;

import com.huhutalk.core.chat.PlayerItemTransferNetwork;
import java.util.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SPlayerItemTransferPacket(UUID requestId, UUID peer, Operation operation, List<Integer> slots, UUID messageId, long afterSequence) implements CustomPacketPayload {
    public enum Operation { SEND, CLAIM, HISTORY }
    public static final int MAX_SLOTS = 10;
    public static final Type<C2SPlayerItemTransferPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_item_transfer_request"));
    public C2SPlayerItemTransferPacket {
        Objects.requireNonNull(requestId); Objects.requireNonNull(peer); Objects.requireNonNull(operation);
        slots = List.copyOf(slots);
        if (slots.size() > MAX_SLOTS || new HashSet<>(slots).size() != slots.size() || slots.stream().anyMatch(s -> s < 0 || s > 35)
                || afterSequence < 0 || (operation == Operation.SEND ? slots.isEmpty() || messageId != null || afterSequence != 0
                : operation == Operation.CLAIM ? !slots.isEmpty() || messageId == null || afterSequence != 0
                : !slots.isEmpty() || messageId != null)) throw new IllegalArgumentException("Invalid item request");
    }
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerItemTransferPacket> STREAM_CODEC = StreamCodec.of((b,p) -> {
        b.writeUUID(p.requestId); b.writeUUID(p.peer); b.writeEnum(p.operation); b.writeVarInt(p.slots.size());
        for (int slot : p.slots) b.writeVarInt(slot);
        b.writeBoolean(p.messageId != null); if (p.messageId != null) b.writeUUID(p.messageId); b.writeLong(p.afterSequence);
    }, b -> {
        UUID request = b.readUUID(), peer = b.readUUID(); Operation op = b.readEnum(Operation.class);
        int n = b.readVarInt(); if (n < 0 || n > MAX_SLOTS) throw new IllegalArgumentException("Invalid slot count");
        List<Integer> slots = new ArrayList<>(n); for (int i = 0; i < n; i++) slots.add(b.readVarInt());
        UUID message = b.readBoolean() ? b.readUUID() : null;
        return new C2SPlayerItemTransferPacket(request, peer, op, slots, message, b.readLong());
    });
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(C2SPlayerItemTransferPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> { if (context.player() instanceof ServerPlayer player) PlayerItemTransferNetwork.handle(player, packet); });
    }
}
