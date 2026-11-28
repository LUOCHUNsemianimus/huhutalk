package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.UploadStage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerImageMessagePacket(UUID requestId, UUID peer, Result result) implements CustomPacketPayload {
    public sealed interface Result permits UploadReceipt, Delivery, HistoryPage, ReadBegin, ReadChunk, ReadEnd, Error {}
    /** COMMIT alone carries the server-assigned message. */
    public record UploadReceipt(UploadStage stage, PlayerImageMessage message) implements Result {
        public UploadReceipt { Objects.requireNonNull(stage); if ((stage == UploadStage.COMMIT) != (message != null)) throw new IllegalArgumentException("Invalid upload receipt"); if (message != null) validateMessage(message); }
    }
    public record Delivery(PlayerImageMessage message) implements Result { public Delivery { validateMessage(message); } }
    /** Pages are ascending; an empty page terminates iteration. */
    public record HistoryPage(List<PlayerImageMessage> messages) implements Result { public HistoryPage { messages = PlayerImageMessageProtocol.page(messages); } }
    public record ReadBegin(PlayerImageMessage message) implements Result { public ReadBegin { validateMessage(message); } }
    /** The receiver checks exact chunk length against the associated ReadBegin metadata. */
    public record ReadChunk(int index, byte[] data) implements Result {
        public ReadChunk { PlayerImageMessageProtocol.requireIndex(index); data = PlayerImageMessageProtocol.copyChunk(data); }
        @Override public byte[] data() { return data.clone(); }
    }
    public record ReadEnd() implements Result {}
    public record Error(ErrorCode code) implements Result { public Error { Objects.requireNonNull(code); } }
    private enum Kind { RESULT, NEW, HISTORY, READ_BEGIN, READ_CHUNK, READ_END, ERROR }
    public S2CPlayerImageMessagePacket { Objects.requireNonNull(requestId); Objects.requireNonNull(peer); Objects.requireNonNull(result); }
    public static final Type<S2CPlayerImageMessagePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_image_result"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerImageMessagePacket> STREAM_CODEC = StreamCodec.of((b, p) -> {
        b.writeUUID(p.requestId); b.writeUUID(p.peer);
        Result result = p.result;
        if (result instanceof UploadReceipt x) { b.writeEnum(Kind.RESULT); b.writeEnum(x.stage()); if (x.message() != null) writeMessage(b, x.message()); }
        else if (result instanceof Delivery x) { b.writeEnum(Kind.NEW); writeMessage(b, x.message()); }
        else if (result instanceof HistoryPage x) { b.writeEnum(Kind.HISTORY); b.writeVarInt(x.messages().size()); for (var message : x.messages()) writeMessage(b, message); }
        else if (result instanceof ReadBegin x) { b.writeEnum(Kind.READ_BEGIN); writeMessage(b, x.message()); }
        else if (result instanceof ReadChunk x) { b.writeEnum(Kind.READ_CHUNK); b.writeInt(x.index()); b.writeByteArray(x.data()); }
        else if (result instanceof ReadEnd) b.writeEnum(Kind.READ_END);
        else if (result instanceof Error x) { b.writeEnum(Kind.ERROR); b.writeEnum(x.code()); }
        else throw new IllegalArgumentException("Unknown result");
    }, b -> {
        UUID request = b.readUUID(), peer = b.readUUID();
        Result result = switch (b.readEnum(Kind.class)) {
            case RESULT -> { UploadStage stage = b.readEnum(UploadStage.class); yield new UploadReceipt(stage, stage == UploadStage.COMMIT ? readMessage(b) : null); }
            case NEW -> new Delivery(readMessage(b));
            case HISTORY -> { int count = b.readVarInt(); if (count < 0 || count > PlayerImageMessageProtocol.MAX_HISTORY) throw new IllegalArgumentException("Invalid history count"); List<PlayerImageMessage> messages = new ArrayList<>(count); for (int i = 0; i < count; i++) messages.add(readMessage(b)); yield new HistoryPage(messages); }
            case READ_BEGIN -> new ReadBegin(readMessage(b));
            case READ_CHUNK -> new ReadChunk(b.readInt(), b.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
            case READ_END -> new ReadEnd();
            case ERROR -> new Error(b.readEnum(ErrorCode.class));
        };
        return new S2CPlayerImageMessagePacket(request, peer, result);
    });
    private static void validateMessage(PlayerImageMessage m) { Objects.requireNonNull(m); PlayerImageMessageProtocol.requireCaption(m.caption()); }
    private static void writeMessage(RegistryFriendlyByteBuf b, PlayerImageMessage m) {
        b.writeUUID(m.messageId()); b.writeLong(m.sequence()); b.writeUUID(m.sender()); b.writeLong(m.createdAtMillis()); b.writeInt(m.byteSize()); b.writeUtf(m.contentHash(), 64); b.writeUtf(m.caption(), PlayerImageMessageProtocol.MAX_CAPTION_CHARS); b.writeEnum(m.kind());
    }
    private static PlayerImageMessage readMessage(RegistryFriendlyByteBuf b) {
        return new PlayerImageMessage(b.readUUID(), b.readLong(), b.readUUID(), b.readLong(), b.readInt(), b.readUtf(64), b.readUtf(PlayerImageMessageProtocol.MAX_CAPTION_CHARS), b.readEnum(PlayerImageMessage.Kind.class));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
