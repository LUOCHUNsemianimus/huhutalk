package com.huhutalk.integration.maid;

import com.huhutalk.core.voice.VoiceCallService;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

public final class MaidCallLifecycleRegistration {
    private MaidCallLifecycleRegistration() {}

    public static void register(IEventBus eventBus) {
        // 实时语音通话：主线程 tick 检查心跳/归属/手机/阶段超时；登出与停服释放 future。
        eventBus.addListener(ServerTickEvent.Post.class,
                e -> VoiceCallService.tick(e.getServer()));
        eventBus.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VoiceCallService.onLogout(e.getEntity().getUUID()));
        eventBus.addListener(ServerStoppingEvent.class,
                e -> VoiceCallService.onStop(e.getServer()));
    }
}
