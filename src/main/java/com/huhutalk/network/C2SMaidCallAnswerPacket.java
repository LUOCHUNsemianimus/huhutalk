package com.huhutalk.network;

import com.huhutalk.common.voice.MaidCallInvitation.Answer;
import com.huhutalk.common.voice.MaidCallInvitation.Decision;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record C2SMaidCallAnswerPacket(Answer answer) implements CustomPacketPayload {
    public static final Type<C2SMaidCallAnswerPacket> TYPE =
            new Type<>(new ResourceLocation("huhutalk", "maid_call_answer"));
    public static final StreamCodec<FriendlyByteBuf, C2SMaidCallAnswerPacket> STREAM_CODEC =
            StreamCodec.of((buf, packet) -> {
                buf.writeUUID(packet.answer.invitationId());
                buf.writeEnum(packet.answer.decision());
            }, buf -> new C2SMaidCallAnswerPacket(new Answer(buf.readUUID(), buf.readEnum(Decision.class))));

    @Override
    public Type<C2SMaidCallAnswerPacket> type() {
        return TYPE;
    }
}
