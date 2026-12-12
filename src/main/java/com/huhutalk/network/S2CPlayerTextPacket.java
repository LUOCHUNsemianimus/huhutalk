package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerTextPacket(Kind kind, Status status, UUID requestId, UUID peer, List<PlayerTextMessage> messages) implements CustomPacketPayload {
    public enum Kind { SEND, DELIVERY, HISTORY, FORWARDED }
    public enum Status { OK, INVALID_REQUEST, UNKNOWN_PLAYER, CONFLICT, ERROR }
    public static final Type<S2CPlayerTextPacket> TYPE = new Type<>(new ResourceLocation("huhutalk", "player_text"));
    public S2CPlayerTextPacket {
        Objects.requireNonNull(kind); Objects.requireNonNull(status); Objects.requireNonNull(requestId); Objects.requireNonNull(peer);
        messages = List.copyOf(messages);
        if (messages.size() > 100 || (status != Status.OK && (!messages.isEmpty() || kind == Kind.DELIVERY || kind == Kind.FORWARDED))
                || (kind == Kind.FORWARDED && messages.stream().anyMatch(message -> message.postId() == null))
                || (status == Status.OK && kind != Kind.HISTORY && messages.size() != 1)) throw new IllegalArgumentException("Invalid response shape");
    }
    public static final StreamCodec<FriendlyByteBuf, S2CPlayerTextPacket> STREAM_CODEC = StreamCodec.of((b, p) -> {
        b.writeEnum(p.kind); b.writeEnum(p.status); b.writeUUID(p.requestId); b.writeUUID(p.peer); b.writeVarInt(p.messages.size());
        for (var m : p.messages) {
            writeMessage(b, m);
        }
        if (p.messages.stream().anyMatch(m -> m.quote() != null)) {
            for (var message : p.messages) {
                b.writeNullable(message.quote(), S2CPlayerTextPacket::writeQuote);
            }
        }
    }, b -> {
        Kind kind = b.readEnum(Kind.class); Status status = b.readEnum(Status.class); UUID request = b.readUUID(); UUID peer = b.readUUID();
        int n = b.readVarInt(); if (n < 0 || n > 100) throw new IllegalArgumentException("Invalid message count");
        List<PlayerTextMessage> messages = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            messages.add(readMessage(b));
        }
        if (b.isReadable()) {
            for (int i = 0; i < n; i++) {
                var quote = b.readNullable(S2CPlayerTextPacket::readQuote);
                if (quote != null) messages.set(i, messages.get(i).withQuote(quote));
            }
            if (b.isReadable()) throw new IllegalArgumentException("Unexpected player quote data");
        }
        return new S2CPlayerTextPacket(kind, status, request, peer, messages);
    });
    static void writeMessage(FriendlyByteBuf b, PlayerTextMessage m) {
        b.writeUUID(m.messageId());
        b.writeLong(m.sequence());
        b.writeUUID(m.sender());
        b.writeLong(m.timestampMillis());
        b.writeBoolean(m.postId() != null);
        if (m.postId() != null) b.writeUUID(m.postId());
        else b.writeUtf(m.text(), 2048);
    }

    static PlayerTextMessage readMessage(FriendlyByteBuf b) {
        UUID id = b.readUUID();
        long sequence = b.readLong();
        UUID sender = b.readUUID();
        long timestamp = b.readLong();
        return b.readBoolean()
                ? PlayerTextMessage.forwardedPost(id, sequence, sender, timestamp, b.readUUID())
                : new PlayerTextMessage(id, sequence, sender, b.readUtf(2048), timestamp);
    }

    static void writeQuote(FriendlyByteBuf buffer, Quote quote) {
        buffer.writeUtf(quote.id(), ConversationArchive.ID_LIMIT);
        buffer.writeVarLong(quote.sequence());
        buffer.writeUtf(quote.author(), ConversationArchive.AUTHOR_LIMIT);
        buffer.writeUtf(quote.preview(), ConversationArchive.PREVIEW_LIMIT);
    }

    static Quote readQuote(FriendlyByteBuf buffer) {
        return new Quote(buffer.readUtf(ConversationArchive.ID_LIMIT), buffer.readVarLong(),
                buffer.readUtf(ConversationArchive.AUTHOR_LIMIT), buffer.readUtf(ConversationArchive.PREVIEW_LIMIT));
    }

    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
