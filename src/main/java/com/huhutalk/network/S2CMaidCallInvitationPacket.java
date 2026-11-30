package com.huhutalk.network;

import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.VoiceCallProtocol;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** A null invitation clears only the matching incoming call. */
public record S2CMaidCallInvitationPacket(UUID id, MaidCallInvitation invitation) implements CustomPacketPayload {
    public static final Type<S2CMaidCallInvitationPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_call_invitation"));
    public static final String VERSION = "huhutalk-maid-invitation-v2";
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CMaidCallInvitationPacket> STREAM_CODEC =
            StreamCodec.of((buf, packet) -> {
                buf.writeUUID(packet.id);
                buf.writeBoolean(packet.invitation != null);
                if (packet.invitation != null) {
                    buf.writeUtf(packet.invitation.maidId(), VoiceCallProtocol.MAX_MAID_ID_CHARS);
                    buf.writeUtf(packet.invitation.displayName(), MaidCallInvitation.MAX_NAME_CHARS);
                    buf.writeEnum(packet.invitation.mode());
                }
            }, buf -> {
                UUID id = buf.readUUID();
                MaidCallInvitation invitation = buf.readBoolean()
                        ? new MaidCallInvitation(id, buf.readUtf(VoiceCallProtocol.MAX_MAID_ID_CHARS),
                                buf.readUtf(MaidCallInvitation.MAX_NAME_CHARS), buf.readEnum(MaidCallInvitation.Mode.class))
                        : null;
                return new S2CMaidCallInvitationPacket(id, invitation);
            });

    @Override
    public Type<S2CMaidCallInvitationPacket> type() {
        return TYPE;
    }
}
