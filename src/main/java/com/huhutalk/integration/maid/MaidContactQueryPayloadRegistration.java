package com.huhutalk.integration.maid;

import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.C2SRequestMaidStatusPacket;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidContactQueryPayloadRegistration {
    private MaidContactQueryPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(C2SRequestMaidListPacket.TYPE, C2SRequestMaidListPacket.STREAM_CODEC, C2SRequestMaidListPacket::handle);
        registrar.playToServer(C2SRequestMaidStatusPacket.TYPE, C2SRequestMaidStatusPacket.STREAM_CODEC, C2SRequestMaidStatusPacket::handle);
    }
}
