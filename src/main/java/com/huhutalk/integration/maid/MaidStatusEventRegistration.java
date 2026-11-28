package com.huhutalk.integration.maid;

import com.huhutalk.core.event.FilmTransformHandler;
import com.huhutalk.core.status.MaidDeathHandler;
import com.huhutalk.core.status.MaidScanTicker;
import com.huhutalk.core.status.MaidStatusTicker;
import net.neoforged.bus.api.IEventBus;

public final class MaidStatusEventRegistration {
    private MaidStatusEventRegistration() {}

    public static void register(IEventBus eventBus) {
        eventBus.register(new FilmTransformHandler());
        eventBus.register(new MaidScanTicker());
        eventBus.register(new MaidDeathHandler());
        eventBus.register(new MaidStatusTicker());
    }
}
