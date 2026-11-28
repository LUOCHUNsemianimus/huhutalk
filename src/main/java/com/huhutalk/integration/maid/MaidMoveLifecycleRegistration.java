package com.huhutalk.integration.maid;

import com.huhutalk.core.move.MaidMoveData;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaidMoveLifecycleRegistration {
    private MaidMoveLifecycleRegistration() {}

    public static void registerRestoreOnStop(IEventBus eventBus) {
        eventBus.addListener(ServerStoppingEvent.class, e -> MaidMoveData.restoreOnServerStop());
    }

    public static void registerMoveQueue(IEventBus eventBus) {
        eventBus.addListener(ServerTickEvent.Post.class, e -> MaidMoveData.tickMoveQueue());
    }
}
