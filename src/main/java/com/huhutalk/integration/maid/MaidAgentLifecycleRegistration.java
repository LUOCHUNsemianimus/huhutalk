package com.huhutalk.integration.maid;

import com.huhutalk.core.agent.AgentAnimalSearch;
import com.huhutalk.core.agent.AgentGoalService;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaidAgentLifecycleRegistration {
    private MaidAgentLifecycleRegistration() {}

    public static void register(IEventBus eventBus) {
        AgentAnimalSearch.registerListeners(eventBus);
        // Agent 目标只存在于服务端内存；停服清空，避免跨存档/跨服务器残留。
        eventBus.addListener(ServerStoppingEvent.class,
                e -> AgentGoalService.onServerStopping(e.getServer()));
        // Agent 导航动作：只按活动动作的实体 UUID + 维度推进，不遍历实体或加载区块。
        eventBus.addListener(ServerTickEvent.Post.class, e -> AgentGoalService.tick(e.getServer()));
    }
}
