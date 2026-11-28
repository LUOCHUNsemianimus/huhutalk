package com.huhutalk.network;

import com.huhutalk.common.voice.PlayerCallMediaFrame;
import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The peer identifies the remote participant for the receiving client. */
public record S2CPlayerCallMediaPacket(PlayerCallMediaFrame frame) implements CustomPacketPayload {
    public S2CPlayerCallMediaPacket { Objects.requireNonNull(frame, "frame"); }
    public static final Type<S2CPlayerCallMediaPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "player_call_media_s2c"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CPlayerCallMediaPacket> STREAM_CODEC =
            StreamCodec.of((b, p) -> C2SPlayerCallMediaPacket.writeFrame(b, p.frame),
                    b -> new S2CPlayerCallMediaPacket(C2SPlayerCallMediaPacket.readFrame(b)));
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
