package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerItemMessage;
import java.util.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerItemTransferPacket(UUID requestId, UUID peer, Operation operation, Result result, List<PlayerItemMessage> messages) implements CustomPacketPayload {
    public enum Operation { SEND, CLAIM, HISTORY, DELIVERY, UPDATE }
    public enum Result { OK, INVALID_REQUEST, UNAVAILABLE, ERROR, INVENTORY_FULL, RATE_LIMITED }
    public static final int MAX_HISTORY = 4, MAX_STACKS = 10, MAX_ID = 256, MAX_SNBT = 512;
    public static final Type<S2CPlayerItemTransferPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_item_transfer"));
    public S2CPlayerItemTransferPacket {
        Objects.requireNonNull(peer); Objects.requireNonNull(operation); Objects.requireNonNull(result); messages = List.copyOf(messages);
        boolean unsolicited = operation == Operation.DELIVERY || operation == Operation.UPDATE;
        if (unsolicited != (requestId == null) || messages.size() > MAX_HISTORY
                || (result != Result.OK && !messages.isEmpty()) || (unsolicited && (result != Result.OK || messages.size() != 1))
                || (result == Result.OK && operation != Operation.HISTORY && messages.size() != 1)) throw new IllegalArgumentException("Invalid item response");
        for (var m : messages) {
            if (m.stacks().size() > MAX_STACKS) throw new IllegalArgumentException("Too many stacks");
            for (var s : m.stacks()) if (s.itemId().length() > MAX_ID || s.stackNbt().length() > MAX_SNBT) throw new IllegalArgumentException("Preview too large");
        }
    }
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerItemTransferPacket> STREAM_CODEC = StreamCodec.of((b,p) -> {
        b.writeBoolean(p.requestId != null); if (p.requestId != null) b.writeUUID(p.requestId);
        b.writeUUID(p.peer); b.writeEnum(p.operation); b.writeEnum(p.result); b.writeVarInt(p.messages.size());
        for (var m : p.messages) {
            writeMessage(b, m);
        }
    }, b -> {
        UUID request = b.readBoolean() ? b.readUUID() : null, peer = b.readUUID(); Operation op = b.readEnum(Operation.class); Result result = b.readEnum(Result.class);
        int n = b.readVarInt(); if (n < 0 || n > MAX_HISTORY) throw new IllegalArgumentException("Invalid message count");
        List<PlayerItemMessage> messages = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            messages.add(readMessage(b));
        }
        return new S2CPlayerItemTransferPacket(request, peer, op, result, messages);
    });
    static void writeMessage(RegistryFriendlyByteBuf b, PlayerItemMessage m) {
        b.writeUUID(m.messageId()); b.writeLong(m.sequence()); b.writeUUID(m.sender()); b.writeUUID(m.recipient()); b.writeUUID(m.requestId()); b.writeLong(m.timestampMillis());
        b.writeBoolean(m.claimRequestId() != null); if (m.claimRequestId() != null) b.writeUUID(m.claimRequestId());
        b.writeVarInt(m.stacks().size()); for (var s : m.stacks()) { b.writeUtf(s.itemId(), MAX_ID); b.writeVarInt(s.count()); b.writeUtf(s.stackNbt(), MAX_SNBT); }
    }

    static PlayerItemMessage readMessage(RegistryFriendlyByteBuf b) {
        UUID id = b.readUUID(); long seq = b.readLong(); UUID sender = b.readUUID(), recipient = b.readUUID(), sent = b.readUUID(); long time = b.readLong();
        UUID claim = b.readBoolean() ? b.readUUID() : null; int count = b.readVarInt();
        if (count < 1 || count > MAX_STACKS) throw new IllegalArgumentException("Invalid stack count");
        List<PlayerItemMessage.Stack> stacks = new ArrayList<>(count);
        for (int j = 0; j < count; j++) stacks.add(new PlayerItemMessage.Stack(b.readUtf(MAX_ID), b.readVarInt(), b.readUtf(MAX_SNBT)));
        return new PlayerItemMessage(id, seq, sender, recipient, sent, time, stacks, claim);
    }

    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
