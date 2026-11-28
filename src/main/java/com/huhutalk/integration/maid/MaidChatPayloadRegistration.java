package com.huhutalk.integration.maid;

import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SMaidChatWithItemsPacket;
import com.huhutalk.network.C2SMaidImageChatPacket;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidChatPayloadRegistration {
    private MaidChatPayloadRegistration() {
    }

    public static void registerChat(PayloadRegistrar registrar) {
        registrar.playToServer(C2SMaidChatPacket.TYPE, C2SMaidChatPacket.STREAM_CODEC, C2SMaidChatPacket::handle);
        registrar.playToServer(C2SMaidImageChatPacket.TYPE, C2SMaidImageChatPacket.STREAM_CODEC, C2SMaidImageChatPacket::handle);
    }

    public static void registerChatWithItems(PayloadRegistrar registrar) {
        registrar.playToServer(C2SMaidChatWithItemsPacket.TYPE, C2SMaidChatWithItemsPacket.STREAM_CODEC, C2SMaidChatWithItemsPacket::handle);
    }
}
