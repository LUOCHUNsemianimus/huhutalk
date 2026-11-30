package com.huhutalk.integration.maid;

import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.network.S2CMaidCallInvitationPacket;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidCallPayloadRegistration {
    private MaidCallPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.versioned(S2CMaidCallInvitationPacket.VERSION).optional().playToServer(C2SMaidCallAnswerPacket.TYPE,
                C2SMaidCallAnswerPacket.STREAM_CODEC, C2SMaidCallAnswerPacket::handle);
        registrar.playToServer(C2SVoiceCallPacket.TYPE,
                C2SVoiceCallPacket.STREAM_CODEC, C2SVoiceCallPacket::handle);
        registrar.optional().playToServer(C2SVideoCameraModePacket.TYPE, C2SVideoCameraModePacket.STREAM_CODEC, C2SVideoCameraModePacket::handle);
    }
}
