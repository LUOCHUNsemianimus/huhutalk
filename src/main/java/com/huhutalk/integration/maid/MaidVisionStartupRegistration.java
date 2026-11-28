package com.huhutalk.integration.maid;

import com.huhutalk.core.vision.VisionSites;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;

public final class MaidVisionStartupRegistration {
    private MaidVisionStartupRegistration() {}

    public static void register(IEventBus eventBus) {
        // 识图平台：服务器起来时补齐本模组需要、而主模组没有的 LLM 站点预设（千帆/混元/阶跃/自定义）。
        // 用 ServerAboutToStart 而不是 mod 构造期，是因为主模组的站点表要到它自己的 common setup
        // 才由 SerializerRegister.init() → AvailableSites.init() 建好；服务器启动必然晚于那一步。
        // 该方法是幂等的「缺失才建」，不会覆盖玩家已有的任何站点配置。
        eventBus.addListener(ServerAboutToStartEvent.class, e -> VisionSites.ensureDefaults());
    }
}
