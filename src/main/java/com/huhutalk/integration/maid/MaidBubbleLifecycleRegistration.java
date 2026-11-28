package com.huhutalk.integration.maid;

import com.huhutalk.core.chat.ImmersiveBubbleController;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaidBubbleLifecycleRegistration {
    private MaidBubbleLifecycleRegistration() {}

    public static void registerRestoreOnStop(IEventBus eventBus) {
        eventBus.addListener(ServerStoppingEvent.class, e -> ImmersiveBubbleController.restoreAll());
    }

    public static void registerRestoreOnLogout(IEventBus eventBus) {
        eventBus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> ImmersiveBubbleController.restoreAll());
    }

    public static void registerTick(IEventBus eventBus) {
        eventBus.addListener(ServerTickEvent.Post.class, e -> ImmersiveBubbleController.tick(e.getServer()));
    }
}
