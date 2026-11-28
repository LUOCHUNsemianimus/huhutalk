package com.huhutalk.network;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The sender is determined by the connection, never by this payload. */
public record C2SPlayerCallMediaPacket(PlayerCallMediaFrame frame) implements CustomPacketPayload {
    public C2SPlayerCallMediaPacket { Objects.requireNonNull(frame, "frame"); }
    public static final Type<C2SPlayerCallMediaPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_call_media_c2s"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SPlayerCallMediaPacket> STREAM_CODEC =
            StreamCodec.of((b, p) -> writeFrame(b, p.frame), b -> new C2SPlayerCallMediaPacket(readFrame(b)));

    static void writeFrame(RegistryFriendlyByteBuf b, PlayerCallMediaFrame f) {
        b.writeUUID(f.callId()); b.writeUUID(f.peer()); b.writeEnum(f.kind());
        b.writeLong(f.sequence()); b.writeInt(f.fragmentIndex()); b.writeInt(f.fragmentCount());
        b.writeByteArray(f.data());
    }
    static PlayerCallMediaFrame readFrame(RegistryFriendlyByteBuf b) {
        return new PlayerCallMediaFrame(b.readUUID(), b.readUUID(), b.readEnum(PlayerCallMediaFrame.Kind.class),
                b.readLong(), b.readInt(), b.readInt(), b.readByteArray(PlayerCallMediaFrame.MAX_VIDEO_FRAGMENT_BYTES));
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
