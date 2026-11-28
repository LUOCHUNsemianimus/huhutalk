package com.huhutalk.integration.maid;

import com.huhutalk.core.chat.MaidNarrativeBus;
import com.huhutalk.core.rescue.PlayerRescueHook;
import com.huhutalk.core.supply.RemoteSupplyHook;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaidRescueSupplyRegistration {
    private MaidRescueSupplyRegistration() {}

    public static void registerHooks(IEventBus eventBus) {
        // 玩家死亡远程救援：死亡登记 + 5s 对账 + 重生位置重定向（服务端权威，多人可用）
        eventBus.register(new PlayerRescueHook());
        // 远程补给：工作期计数 + 血/饱食自动补给 + 手机留痕（需求 2）
        eventBus.register(new RemoteSupplyHook());
    }

    public static void registerNarrativeLifecycle(IEventBus eventBus) {
        // 必须在救援和补给的 tick 钩子之后注册，以便先提交事件再合并并 flush。
        eventBus.addListener(ServerTickEvent.Post.class, e -> MaidNarrativeBus.tick(e.getServer()));
        eventBus.addListener(ServerStoppingEvent.class, e -> MaidNarrativeBus.clearAll());
        eventBus.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> MaidNarrativeBus.onPlayerGone(e.getEntity().getUUID()));
    }
}
