package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.event.FilmTransformHandler;
import com.huhutalk.core.status.MaidDeathHandler;
import com.huhutalk.core.status.MaidScanTicker;
import com.huhutalk.core.status.MaidStatusTicker;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.IEventBus;

import java.util.UUID;

public final class MaidStatusEventRegistration {
    private MaidStatusEventRegistration() {}

    public static void register(IEventBus eventBus) {
        eventBus.register(new FilmTransformHandler());
        eventBus.register(new MaidScanTicker());
        eventBus.register(new MaidDeathHandler());
        eventBus.register(new MaidStatusTicker());
        MaidWorldFactEvents.register(eventBus);
        eventBus.addListener(MaidPickupEvent.ItemResultPost.class, MaidStatusEventRegistration::onPickup);
    }

    private static void onPickup(MaidPickupEvent.ItemResultPost event) {
        var maid = event.getMaid();
        if (event.getPickupItem().isEmpty() || !(maid.level() instanceof ServerLevel level)
                || !(maid instanceof StableIdProvider identity)) return;
        SpaceService.recordMaidLifeEvent(level.getServer(), maid, maid.getOwnerUUID(), identity.getStableId(),
                Kind.ITEM_PICKED_UP, UUID.randomUUID().toString());
    }
}
