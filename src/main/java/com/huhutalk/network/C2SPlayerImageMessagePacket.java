package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessage;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** No actor or filesystem path is accepted from the client. */
public record C2SPlayerImageMessagePacket(UUID requestId, UUID peer, Operation operation) implements CustomPacketPayload {
    public sealed interface Operation permits Begin, Chunk, Commit, Cancel, History, Read {}
    public record Begin(int byteSize, String contentHash, String caption, PlayerImageMessage.Kind kind) implements Operation {
        public Begin(int byteSize, String contentHash, String caption) { this(byteSize, contentHash, caption, PlayerImageMessage.Kind.IMAGE); }
        public Begin { Objects.requireNonNull(kind, "kind"); PlayerImageMessageProtocol.requireSize(byteSize); PlayerImageMessageProtocol.requireHash(contentHash); PlayerImageMessageProtocol.requireCaption(caption); }
    }
    public record Chunk(int index, byte[] data) implements Operation {
        public Chunk { PlayerImageMessageProtocol.requireIndex(index); data = PlayerImageMessageProtocol.copyChunk(data); }
        @Override public byte[] data() { return data.clone(); }
    }
    public record Commit() implements Operation {}
    public record Cancel() implements Operation {}
    public record History(long afterSequence, int limit) implements Operation {
        public History { if (afterSequence < 0 || limit < 1 || limit > PlayerImageMessageProtocol.MAX_HISTORY) throw new IllegalArgumentException("Invalid history request"); }
    }
    public record Read(UUID messageId) implements Operation { public Read { Objects.requireNonNull(messageId); } }
    private enum Kind { BEGIN, CHUNK, COMMIT, CANCEL, HISTORY, READ }
    public C2SPlayerImageMessagePacket { Objects.requireNonNull(requestId); Objects.requireNonNull(peer); Objects.requireNonNull(operation); }
    public static final Type<C2SPlayerImageMessagePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_image_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerImageMessagePacket> STREAM_CODEC = StreamCodec.of((b, p) -> {
        b.writeUUID(p.requestId); b.writeUUID(p.peer);
        Operation op = p.operation;
        if (op instanceof Begin x) { b.writeEnum(Kind.BEGIN); b.writeInt(x.byteSize()); b.writeUtf(x.contentHash(), 64); b.writeUtf(x.caption(), PlayerImageMessageProtocol.MAX_CAPTION_CHARS); b.writeEnum(x.kind()); }
        else if (op instanceof Chunk x) { b.writeEnum(Kind.CHUNK); b.writeInt(x.index()); b.writeByteArray(x.data()); }
        else if (op instanceof Commit) b.writeEnum(Kind.COMMIT);
        else if (op instanceof Cancel) b.writeEnum(Kind.CANCEL);
        else if (op instanceof History x) { b.writeEnum(Kind.HISTORY); b.writeLong(x.afterSequence()); b.writeInt(x.limit()); }
        else if (op instanceof Read x) { b.writeEnum(Kind.READ); b.writeUUID(x.messageId()); }
        else throw new IllegalArgumentException("Unknown operation");
    }, b -> {
        UUID request = b.readUUID(), peer = b.readUUID();
        Operation op = switch (b.readEnum(Kind.class)) {
            case BEGIN -> new Begin(b.readInt(), b.readUtf(64), b.readUtf(PlayerImageMessageProtocol.MAX_CAPTION_CHARS), b.readEnum(PlayerImageMessage.Kind.class));
            case CHUNK -> new Chunk(b.readInt(), b.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
            case COMMIT -> new Commit();
            case CANCEL -> new Cancel();
            case HISTORY -> new History(b.readLong(), b.readInt());
            case READ -> new Read(b.readUUID());
        };
        return new C2SPlayerImageMessagePacket(request, peer, op);
    });
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
