package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.ErrorCode;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol.UploadStage;
import com.huhutalk.common.voice.VoiceProtocol;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record S2CPlayerVoiceMessagePacket(UUID requestId, UUID peer, Result result) implements CustomPacketPayload {
    public sealed interface Result permits UploadReceipt, Delivery, HistoryPage, PlaybackChunk, Error {}
    /** COMMIT carries the server-assigned message; other successful stages do not. */
    public record UploadReceipt(UploadStage stage, PlayerVoiceMessage message) implements Result {
        public UploadReceipt { Objects.requireNonNull(stage); if ((stage == UploadStage.COMMIT) != (message != null)) throw new IllegalArgumentException("Invalid upload receipt"); }
    }
    public record Delivery(PlayerVoiceMessage message) implements Result { public Delivery { Objects.requireNonNull(message); } }
    /** Empty page terminates iteration; otherwise advance to its last sequence. */
    public record HistoryPage(List<PlayerVoiceMessage> messages) implements Result { public HistoryPage { messages = PlayerVoiceMessageProtocol.page(messages); } }
    public record PlaybackChunk(PlayerVoiceMessage message, int index, int count, byte[] data) implements Result {
        public PlaybackChunk {
            Objects.requireNonNull(message);
            if (count != VoiceProtocol.chunkCount(message.byteSize()) || index < 0 || index >= count) throw new IllegalArgumentException("Invalid playback chunk index/count");
            data = PlayerVoiceMessageProtocol.copyChunk(data);
            if (data.length != VoiceProtocol.chunkLength(message.byteSize(), index)) throw new IllegalArgumentException("Invalid playback chunk length");
        }
        @Override public byte[] data() { return data.clone(); }
    }
    public record Error(ErrorCode code) implements Result { public Error { Objects.requireNonNull(code); } }
    private enum Kind { UPLOAD_RECEIPT, DELIVERY, HISTORY, PLAYBACK_CHUNK, ERROR }
    public S2CPlayerVoiceMessagePacket { Objects.requireNonNull(requestId); Objects.requireNonNull(peer); Objects.requireNonNull(result); }
    public static final Type<S2CPlayerVoiceMessagePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_voice_result"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerVoiceMessagePacket> STREAM_CODEC = StreamCodec.of((b, p) -> {
        b.writeUUID(p.requestId); b.writeUUID(p.peer);
        Result result = p.result;
        if (result instanceof UploadReceipt x) { b.writeEnum(Kind.UPLOAD_RECEIPT); b.writeEnum(x.stage()); if (x.message() != null) writeMessage(b, x.message()); }
        else if (result instanceof Delivery x) { b.writeEnum(Kind.DELIVERY); writeMessage(b, x.message()); }
        else if (result instanceof HistoryPage x) { b.writeEnum(Kind.HISTORY); b.writeVarInt(x.messages().size()); for (var message : x.messages()) writeMessage(b, message); }
        else if (result instanceof PlaybackChunk x) { b.writeEnum(Kind.PLAYBACK_CHUNK); writeMessage(b, x.message()); b.writeInt(x.index()); b.writeInt(x.count()); b.writeByteArray(x.data()); }
        else if (result instanceof Error x) { b.writeEnum(Kind.ERROR); b.writeEnum(x.code()); }
        else throw new IllegalArgumentException("Unknown result");
    }, b -> {
        UUID request = b.readUUID(), peer = b.readUUID();
        Result result = switch (b.readEnum(Kind.class)) {
            case UPLOAD_RECEIPT -> { UploadStage stage = b.readEnum(UploadStage.class); yield new UploadReceipt(stage, stage == UploadStage.COMMIT ? readMessage(b) : null); }
            case DELIVERY -> new Delivery(readMessage(b));
            case HISTORY -> { int count = b.readVarInt(); if (count < 0 || count > PlayerVoiceMessageProtocol.MAX_HISTORY) throw new IllegalArgumentException("Invalid history count"); List<PlayerVoiceMessage> messages = new ArrayList<>(count); for (int i = 0; i < count; i++) messages.add(readMessage(b)); yield new HistoryPage(messages); }
            case PLAYBACK_CHUNK -> new PlaybackChunk(readMessage(b), b.readInt(), b.readInt(), b.readByteArray(PlayerVoiceMessageProtocol.MAX_CHUNK_BYTES));
            case ERROR -> new Error(b.readEnum(ErrorCode.class));
        };
        return new S2CPlayerVoiceMessagePacket(request, peer, result);
    });
    private static void writeMessage(RegistryFriendlyByteBuf b, PlayerVoiceMessage m) {
        b.writeUUID(m.messageId()); b.writeLong(m.sequence()); b.writeUUID(m.sender()); b.writeLong(m.timestampMillis()); b.writeInt(m.byteSize()); b.writeLong(m.durationMillis()); b.writeUtf(m.contentHash(), 64);
    }
    private static PlayerVoiceMessage readMessage(RegistryFriendlyByteBuf b) {
        return new PlayerVoiceMessage(b.readUUID(), b.readLong(), b.readUUID(), b.readLong(), b.readInt(), b.readLong(), b.readUtf(64));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
