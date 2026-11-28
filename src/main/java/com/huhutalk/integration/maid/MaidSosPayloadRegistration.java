package com.huhutalk.integration.maid;

import com.huhutalk.network.C2SRequestSosTaskListPacket;
import com.huhutalk.network.C2SSetSosModePacket;
import com.huhutalk.network.C2SSOSPacket;
import com.huhutalk.network.C2SToggleSosBindPacket;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidSosPayloadRegistration {
    private MaidSosPayloadRegistration() {
    }

    public static void register(PayloadRegistrar registrar) {
        // 客户端 → 服务端：SOS 紧急呼叫
        registrar.playToServer(C2SSOSPacket.TYPE, C2SSOSPacket.STREAM_CODEC, C2SSOSPacket::handle);
        // 客户端 → 服务端：切换 SOS 绑定
        registrar.playToServer(C2SToggleSosBindPacket.TYPE, C2SToggleSosBindPacket.STREAM_CODEC, C2SToggleSosBindPacket::handle);
        // 客户端 → 服务端：设置 SOS 绑定女仆的工作模式
        registrar.playToServer(C2SSetSosModePacket.TYPE, C2SSetSosModePacket.STREAM_CODEC, C2SSetSosModePacket::handle);
        // 客户端 → 服务端：请求可用工作模式列表（SOS 绑定页渲染用）
        registrar.playToServer(C2SRequestSosTaskListPacket.TYPE, C2SRequestSosTaskListPacket.STREAM_CODEC, C2SRequestSosTaskListPacket::handle);
    }
}
