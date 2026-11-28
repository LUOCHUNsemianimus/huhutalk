package com.huhutalk.integration.maid;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.agent.AgentProspectGuard;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID)
public final class MaidAgentProspectEvents {
    private MaidAgentProspectEvents() {}

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (MaidModPresence.isLoaded()) {
            AgentProspectGuard.onChunkLoad(event);
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (MaidModPresence.isLoaded()) {
            AgentProspectGuard.onChunkUnload(event);
        }
    }

    @SubscribeEvent
    public static void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        if (MaidModPresence.isLoaded()) {
            AgentProspectGuard.onEntityPlace(event);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (MaidModPresence.isLoaded()) {
            AgentProspectGuard.onServerStopping(event);
        }
    }
}
