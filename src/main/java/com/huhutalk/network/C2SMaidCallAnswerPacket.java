package com.huhutalk.network;

import com.huhutalk.common.voice.MaidCallInvitation.Answer;
import com.huhutalk.common.voice.MaidCallInvitation.Decision;
import com.huhutalk.core.voice.VoiceCallService;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record C2SMaidCallAnswerPacket(Answer answer) implements CustomPacketPayload {
    public static final Type<C2SMaidCallAnswerPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "maid_call_answer"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SMaidCallAnswerPacket> STREAM_CODEC =
            StreamCodec.of((buf, packet) -> {
                buf.writeUUID(packet.answer.invitationId());
                buf.writeEnum(packet.answer.decision());
            }, buf -> new C2SMaidCallAnswerPacket(new Answer(buf.readUUID(), buf.readEnum(Decision.class))));

    @Override
    public Type<C2SMaidCallAnswerPacket> type() {
        return TYPE;
    }

    public static void handle(C2SMaidCallAnswerPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) VoiceCallService.answerInvitation(player, packet.answer);
        });
    }
}
