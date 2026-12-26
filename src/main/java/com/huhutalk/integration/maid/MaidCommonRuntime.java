package com.huhutalk.integration.maid;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceCallProtocol;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.core.voice.VoiceSettingsController;
import com.huhutalk.network.C2SVoiceSettingsPacket;
import com.huhutalk.network.MaidCallHistoryPayloads;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.C2SVoiceMessagePacket;
import com.huhutalk.network.C2SMaidCallAnswerPacket;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.core.status.MaidDeathHandler;
import com.huhutalk.core.status.MaidScanTicker;
import com.huhutalk.core.status.MaidStatusTicker;
import com.huhutalk.command.ModCommands;
import com.huhutalk.core.event.FilmTransformHandler;
import com.huhutalk.core.chat.ChatBannerMuteController;
import com.huhutalk.core.chat.ImmersiveBubbleController;
import com.huhutalk.core.chat.MaidNarrativeBus;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.load.TicketManager;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.rescue.PlayerRescueHook;
import com.huhutalk.core.supply.RemoteSupplyHook;
import com.huhutalk.core.vision.VisionSettings;
import com.huhutalk.core.vision.VisionSites;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SDeleteContactPacket;
import com.huhutalk.network.C2SDropTransferInboxPacket;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SMaidChatWithItemsPacket;
import com.huhutalk.network.C2SMaidImageChatPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import com.huhutalk.network.C2SPotionRescueSettingPacket;
import com.huhutalk.network.C2SRemoteSupplyReplySettingPacket;
import com.huhutalk.network.C2SRequestArchiveAssetPacket;
import com.huhutalk.network.C2SRequestArchiveHistoryPacket;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.C2SRequestMaidStatusPacket;
import com.huhutalk.network.C2SRequestSosTaskListPacket;
import com.huhutalk.network.C2SRequestVisionSitesPacket;
import com.huhutalk.network.C2SSOSPacket;
import com.huhutalk.network.C2SSetSosModePacket;
import com.huhutalk.network.C2SToggleSosBindPacket;
import com.huhutalk.network.C2SVisionSelectionPacket;
import com.huhutalk.network.C2SVisionSiteEditPacket;
import com.huhutalk.network.transport.PayloadRegistrar;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Shared-side entry points loaded only when the maid mod is present. */
public final class MaidCommonRuntime {
    private MaidCommonRuntime() {}

    public static void registerLifecycle() {
        var bus = MinecraftForge.EVENT_BUS;
        MaidWorldFactEvents.register(bus);
        com.huhutalk.core.agent.AgentAnimalSearch.registerListeners(bus);
        bus.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class,
                event -> com.huhutalk.core.agent.AgentGoalService.onServerStopping(event.getServer()));
        bus.addListener(EventPriority.LOWEST, false,
                com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent.ItemResultPre.class,
                com.huhutalk.core.agent.AgentGoalService::beforeNativeMaidPickup);
        bus.addListener(EventPriority.HIGHEST, false,
                com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent.ItemResultPost.class,
                com.huhutalk.core.agent.AgentGoalService::afterNativeMaidPickup);
        bus.addListener(EventPriority.NORMAL, false, net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent.class,
                com.huhutalk.core.agent.AgentRanchField::cleanupLeash);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            VoiceCallService.onLogout(e.getEntity().getUUID());
            VoiceMessageService.onPlayerGone(e.getEntity().getUUID());
            VoiceSettingsController.onPlayerGone(e.getEntity().getUUID());
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> {
            VoiceCallService.onStop(e.getServer());
            VoiceMessageService.onServerStopping(e.getServer());
            VoiceSettingsController.onServerStopping(e.getServer());
            VoiceSettingsService.onServerStopping(e.getServer());
        });
        // 注册游戏总线事件处理器（服务端、客户端通用）
        MinecraftForge.EVENT_BUS.register(new FilmTransformHandler());
        MinecraftForge.EVENT_BUS.register(new MaidScanTicker());
        MinecraftForge.EVENT_BUS.register(new MaidDeathHandler());
        MinecraftForge.EVENT_BUS.register(new MaidStatusTicker());
        // 玩家死亡远程救援：死亡登记 + 5s 对账 + 重生位置重定向（服务端权威，多人可用）
        MinecraftForge.EVENT_BUS.register(new PlayerRescueHook());
        // 远程补给：工作期计数 + 血/饱食自动补给 + 手机留痕（需求 2）
        MinecraftForge.EVENT_BUS.register(new RemoteSupplyHook());
        MinecraftForge.EVENT_BUS.register(new TicketManager());
        // Only register protection and cleanup. Never promote unknown terrain to mineable.
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false,
                net.minecraftforge.event.level.BlockEvent.EntityPlaceEvent.class,
                com.huhutalk.core.agent.AgentProspectGuard::onEntityPlace);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false,
                net.minecraftforge.event.level.ChunkEvent.Unload.class,
                com.huhutalk.core.agent.AgentProspectGuard::onChunkUnload);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class,
                com.huhutalk.core.agent.AgentProspectGuard::onServerStopping);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, RegisterCommandsEvent.class, ModCommands::register);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> MaidMoveData.restoreOnServerStop());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> ImmersiveBubbleController.restoreAll());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> ChatBannerMuteController.restoreAll());
        // 玩家进入世界时清空其路径点缓存，客户端随后会重新同步当前世界的路径点，
        // 避免上一存档的路径点残留、被 move_to 工具误用（跨存档污染）
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedInEvent.class,
                e -> {
                    com.huhutalk.core.waypoint.WaypointCache.clearPlayer(e.getEntity().getUUID());
                    if (e.getEntity() instanceof ServerPlayer player) {
                        PhoneChatSourceController.sync(player);
                        com.huhutalk.core.transfer.MaidTransferService.restoreIronReturnInbox(player);
                    }
                });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, e -> ImmersiveBubbleController.restoreAll());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, e -> ChatBannerMuteController.restoreAll());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> PhoneChatSourceController.clearAll(e.getServer()));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class,
                e -> C2SRequestArchiveHistoryPacket.clearRateLimits());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class,
                e -> C2SRequestArchiveAssetPacket.clearRateLimits());

        // 识图平台：服务器起来时补齐本模组需要、而主模组没有的 LLM 站点预设（千帆/混元/阶跃/自定义）。
        // 用 ServerAboutToStart 而不是 mod 构造期，是因为主模组的站点表要到它自己的 common setup
        // 才由 SerializerRegister.init() → AvailableSites.init() 建好；服务器启动必然晚于那一步。
        // 该方法是幂等的「缺失才建」，不会覆盖玩家已有的任何站点配置。
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerAboutToStartEvent.class, e -> VisionSites.ensureDefaults());
        // 「识图走哪个平台」是纯会话偏好（客户端每次登录重推），登出即清、停服全清，避免长开服累积
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VisionSettings.clear(e.getEntity().getUUID()));
        MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, e -> VisionSettings.clearAll());
    }

    public static void tick(MinecraftServer server) {
        com.huhutalk.core.agent.AgentGoalService.tick(server);
        VoiceCallService.tick(server);
        VoiceSettingsController.tick(server);
        MaidMoveData.tickMoveQueue();
        // 信号延迟队列：每 tick 对账，到点投递延迟的 AI 聊天回复
        SignalDelayManager.tick(server);
        // 女仆悄悄话气泡抑制：每 tick 对账，到点恢复被抑制女仆的气泡
        ImmersiveBubbleController.tick(server);
        // 沉浸式聊天公屏抑制：每 tick 对账，到点清除过期静音标记
        ChatBannerMuteController.tick(server);
        // 手机聊天来源窗口：每 tick 兜底关闭超时窗口（LLM 长时间无响应保护）
        PhoneChatSourceController.tick(server);
        // 必须最后 flush：救援/补给 hook 已在同一 tick 的 END 阶段 submit。
        MaidNarrativeBus.tick(server);
    }

    public static void registerPayloads(PayloadRegistrar registrar) {
        registrar.playToServer(MaidCallHistoryPayloads.Request.TYPE, MaidCallHistoryPayloads.Request.CODEC,
                MaidCallHistoryPayloads::handle);
        registrar.playToServer(C2SVoiceSettingsPacket.TYPE, C2SVoiceSettingsPacket.STREAM_CODEC,
                C2SVoiceSettingsPacket::handle);
        registrar.playToServer(C2SVoiceMessagePacket.TYPE, C2SVoiceMessagePacket.STREAM_CODEC,
                C2SVoiceMessagePacket::handle);
        registrar.playToServer(C2SVoiceCallPacket.TYPE, C2SVoiceCallPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (!(context.player() instanceof ServerPlayer player)) return;
                    try {
                        VoiceCallService.handle(player, VoiceCallProtocol.Request.decodeJson(packet.payloadJson()));
                    } catch (VoiceException invalid) {
                        HuhuTalk.LOGGER.debug("Rejected maid call request from {}: {}", player.getUUID(), invalid.code());
                    }
                }));
        registrar.playToServer(C2SMaidCallAnswerPacket.TYPE, C2SMaidCallAnswerPacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        VoiceCallService.answerInvitation(player, packet.answer());
                    }
                }));
        registrar.playToServer(C2SVideoCameraModePacket.TYPE, C2SVideoCameraModePacket.STREAM_CODEC,
                (packet, context) -> context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) {
                        VoiceCallService.setVideoCameraMode(player, packet.callId(), packet.revision(), packet.enabled());
                    }
                }));
        // 客户端 → 服务端：聊天消息
        registrar.playToServer(C2SMaidChatPacket.TYPE, C2SMaidChatPacket.STREAM_CODEC, C2SMaidChatPacket::handle);
        // 客户端 → 服务端：带一张图片的聊天（图片字节内联，分片由 transport 负责）
        registrar.playToServer(C2SMaidImageChatPacket.TYPE, C2SMaidImageChatPacket.STREAM_CODEC, C2SMaidImageChatPacket::handle);
        // 客户端 → 服务端：领取女仆发来的物品（M→P 传文件）
        registrar.playToServer(C2SClaimTransferPacket.TYPE, C2SClaimTransferPacket.STREAM_CODEC, C2SClaimTransferPacket::handle);
        // 客户端 → 服务端：文字 + 随信物品（P→M）
        registrar.playToServer(C2SMaidChatWithItemsPacket.TYPE, C2SMaidChatWithItemsPacket.STREAM_CODEC, C2SMaidChatWithItemsPacket::handle);
        // 客户端 → 服务端：删除会话时清空该会话收件箱（未领物品掉玩家脚下）
        registrar.playToServer(C2SDropTransferInboxPacket.TYPE, C2SDropTransferInboxPacket.STREAM_CODEC, C2SDropTransferInboxPacket::handle);
        // 客户端 → 服务端：删除联系人
        registrar.playToServer(C2SDeleteContactPacket.TYPE, C2SDeleteContactPacket.STREAM_CODEC, C2SDeleteContactPacket::handle);
        // 客户端 → 服务端：请求女仆列表
        registrar.playToServer(C2SRequestMaidListPacket.TYPE, C2SRequestMaidListPacket.STREAM_CODEC, C2SRequestMaidListPacket::handle);
        // 客户端 → 服务端：按需请求女仆状态
        registrar.playToServer(C2SRequestMaidStatusPacket.TYPE, C2SRequestMaidStatusPacket.STREAM_CODEC, C2SRequestMaidStatusPacket::handle);
        // 客户端 → 服务端：按需读取女仆长期聊天档案（只读、固定上界分页）
        registrar.playToServer(C2SRequestArchiveHistoryPacket.TYPE,
                C2SRequestArchiveHistoryPacket.STREAM_CODEC, C2SRequestArchiveHistoryPacket::handle);
        // 客户端 → 服务端：按需读取当前档案会话引用的一张图片
        registrar.playToServer(C2SRequestArchiveAssetPacket.TYPE,
                C2SRequestArchiveAssetPacket.STREAM_CODEC, C2SRequestArchiveAssetPacket::handle);
        // 客户端 → 服务端：SOS 紧急呼叫
        registrar.playToServer(C2SSOSPacket.TYPE, C2SSOSPacket.STREAM_CODEC, C2SSOSPacket::handle);
        // 客户端 → 服务端：切换 SOS 绑定
        registrar.playToServer(C2SToggleSosBindPacket.TYPE, C2SToggleSosBindPacket.STREAM_CODEC, C2SToggleSosBindPacket::handle);
        // 客户端 → 服务端：设置 SOS 绑定女仆的工作模式
        registrar.playToServer(C2SSetSosModePacket.TYPE, C2SSetSosModePacket.STREAM_CODEC, C2SSetSosModePacket::handle);
        // 客户端 → 服务端：请求可用工作模式列表（SOS 绑定页渲染用）
        registrar.playToServer(C2SRequestSosTaskListPacket.TYPE, C2SRequestSosTaskListPacket.STREAM_CODEC, C2SRequestSosTaskListPacket::handle);
        // 客户端 → 服务端：本条回复的逐条打字显示已播完（关闭手机来源窗口 → 动画放下段）
        registrar.playToServer(C2SPhoneTypingDonePacket.TYPE, C2SPhoneTypingDonePacket.STREAM_CODEC, C2SPhoneTypingDonePacket::handle);
        // 客户端 → 服务端：同步「药水复活」开关（服务端只在会话内缓存该偏好）
        registrar.playToServer(C2SPotionRescueSettingPacket.TYPE, C2SPotionRescueSettingPacket.STREAM_CODEC, C2SPotionRescueSettingPacket::handle);
        // 客户端 → 服务端：同步「远程补给触发女仆回复」开关（同样只在会话内缓存）
        registrar.playToServer(C2SRemoteSupplyReplySettingPacket.TYPE, C2SRemoteSupplyReplySettingPacket.STREAM_CODEC, C2SRemoteSupplyReplySettingPacket::handle);
        // 客户端 → 服务端：识图平台列表（拉取 / 改密钥 / 同步选中的平台与模型）
        registrar.playToServer(C2SRequestVisionSitesPacket.TYPE, C2SRequestVisionSitesPacket.STREAM_CODEC, C2SRequestVisionSitesPacket::handle);
        registrar.playToServer(C2SVisionSiteEditPacket.TYPE, C2SVisionSiteEditPacket.STREAM_CODEC, C2SVisionSiteEditPacket::handle);
        registrar.playToServer(C2SVisionSelectionPacket.TYPE, C2SVisionSelectionPacket.STREAM_CODEC, C2SVisionSelectionPacket::handle);
    }
}
