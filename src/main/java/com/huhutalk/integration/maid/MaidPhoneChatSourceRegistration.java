package com.huhutalk.integration.maid;

import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class MaidPhoneChatSourceRegistration {
    private MaidPhoneChatSourceRegistration() {}

    public static void registerTickAndStop(IEventBus eventBus) {
        eventBus.addListener(ServerTickEvent.Post.class, e -> PhoneChatSourceController.tick(e.getServer()));
        eventBus.addListener(ServerStoppingEvent.class, e -> PhoneChatSourceController.clearAll());
    }

    public static void registerLogout(IEventBus eventBus) {
        eventBus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> PhoneChatSourceController.clearAll());
    }

    public static void registerPayload(PayloadRegistrar registrar) {
        registrar.playToServer(C2SPhoneTypingDonePacket.TYPE, C2SPhoneTypingDonePacket.STREAM_CODEC, C2SPhoneTypingDonePacket::handle);
    }
}
