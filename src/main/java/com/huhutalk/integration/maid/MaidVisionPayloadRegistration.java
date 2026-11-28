package com.huhutalk.integration.maid;

import com.huhutalk.network.C2SRequestVisionSitesPacket;
import com.huhutalk.network.C2SVisionSiteEditPacket;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidVisionPayloadRegistration {
    private MaidVisionPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(C2SRequestVisionSitesPacket.TYPE, C2SRequestVisionSitesPacket.STREAM_CODEC, C2SRequestVisionSitesPacket::handle);
        registrar.playToServer(C2SVisionSiteEditPacket.TYPE, C2SVisionSiteEditPacket.STREAM_CODEC, C2SVisionSiteEditPacket::handle);
    }
}
