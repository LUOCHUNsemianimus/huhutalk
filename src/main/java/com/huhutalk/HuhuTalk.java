package com.huhutalk;

import com.huhutalk.integration.maid.MaidAgentLifecycleRegistration;
import com.huhutalk.integration.maid.MaidBubbleLifecycleRegistration;
import com.huhutalk.integration.maid.MaidCallLifecycleRegistration;
import com.huhutalk.integration.maid.MaidCallPayloadRegistration;
import com.huhutalk.integration.maid.MaidChatPayloadRegistration;
import com.huhutalk.integration.maid.MaidContactQueryPayloadRegistration;
import com.huhutalk.integration.maid.MaidMoveLifecycleRegistration;
import com.huhutalk.integration.maid.MaidPhoneChatSourceRegistration;
import com.huhutalk.integration.maid.MaidRescueSupplyRegistration;
import com.huhutalk.integration.maid.MaidSosPayloadRegistration;
import com.huhutalk.integration.maid.MaidStatusEventRegistration;
import com.huhutalk.integration.maid.MaidVisionPayloadRegistration;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.GroupChatScheduler;
import com.huhutalk.core.social.GroupReminderService;
import com.huhutalk.network.SpacePayloadRegistration;
import com.huhutalk.network.SocialSettingsPayloads;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import com.huhutalk.integration.maid.MaidVisionStartupRegistration;
import com.huhutalk.command.ModCommands;
import com.huhutalk.core.event.PlayerStarterKit;
import com.huhutalk.core.chat.ChatBannerMuteController;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.load.TicketManager;
import com.huhutalk.core.voice.PlayerVoiceService;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceSettingsController;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.core.vision.VisionSettings;
import com.huhutalk.init.HuhuTalkBlocks;
import com.huhutalk.init.HuhuTalkCreativeTabs;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SPotionRescueSettingPacket;
import com.huhutalk.network.C2SRemoteSupplyReplySettingPacket;
import com.huhutalk.network.C2SDeleteContactPacket;
import com.huhutalk.network.C2SDropTransferInboxPacket;
import com.huhutalk.network.C2SRequestArchiveHistoryPacket;
import com.huhutalk.network.C2SRequestArchiveAssetPacket;
import com.huhutalk.network.C2SSyncWaypointsPacket;
import com.huhutalk.network.C2SVisionSelectionPacket;
import com.huhutalk.network.C2SVoiceMessagePacket;
import com.huhutalk.network.C2SVoiceSettingsPacket;
import com.huhutalk.network.C2SVoiceUploadPacket;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(HuhuTalk.MOD_ID)
public class HuhuTalk {
    public static final String MOD_ID = "huhutalk";
    /**
     * 手机聊天网络协议版本。引用字段改变了回复包布局，旧客户端必须因版本不匹配被拒绝，
     * 而不是按旧布局错解包。服务端与客户端注册必须共用这个常量。
     */
    public static final String NETWORK_VERSION = "huhutalk-phone-social-outing-v4";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public HuhuTalk(IEventBus modEventBus) {
        // ========== 注册物品 / 方块 ==========
        HuhuTalkItems.ITEMS.register(modEventBus);
        HuhuTalkBlocks.BLOCKS.register(modEventBus);
        HuhuTalkCreativeTabs.TABS.register(modEventBus);
        HuhuTalkSounds.SOUND_EVENTS.register(modEventBus);

        boolean maidLoaded = com.huhutalk.integration.maid.MaidModPresence.isLoaded();

        // ========== 新增在这里 ==========
        // 注册游戏总线事件处理器（服务端、客户端通用）
        if (maidLoaded) {
            MaidStatusEventRegistration.register(NeoForge.EVENT_BUS);
            MaidRescueSupplyRegistration.registerHooks(NeoForge.EVENT_BUS);
            NeoForge.EVENT_BUS.register(new TicketManager());
        }
        if (maidLoaded) {
            NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, ModCommands::register);
            MaidAgentLifecycleRegistration.register(NeoForge.EVENT_BUS);
            MaidMoveLifecycleRegistration.registerRestoreOnStop(NeoForge.EVENT_BUS);
            MaidBubbleLifecycleRegistration.registerRestoreOnStop(NeoForge.EVENT_BUS);
        }
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> ChatBannerMuteController.restoreAll());
        // 玩家进入世界时清空其路径点缓存，客户端随后会重新同步当前世界的路径点，
        // 避免上一存档的路径点残留、被 move_to 工具误用（跨存档污染）
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class,
                e -> com.huhutalk.core.waypoint.WaypointCache.clearPlayer(e.getEntity().getUUID()));
        // 开局礼包：每个存档、每个玩家一次，发 Pro 版手机、电话手表、WiFi 方块各一个
        // （标记写在 SavedData 里 → 随存档走）
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class,
                com.huhutalk.core.chat.PlayerItemInventoryTransfer::onLogin);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, PlayerStarterKit::onPlayerLoggedIn);
        if (maidLoaded) {
            MaidBubbleLifecycleRegistration.registerRestoreOnLogout(NeoForge.EVENT_BUS);
            NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, event -> {
                if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer owner) {
                    com.huhutalk.core.transfer.MaidTransferService.restoreIronReturnInbox(owner);
                }
            });
        }
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> ChatBannerMuteController.restoreAll());
        if (maidLoaded) {
            MaidMoveLifecycleRegistration.registerMoveQueue(NeoForge.EVENT_BUS);
        }
        // 信号延迟队列：每 tick 对账，到点投递延迟的 AI 聊天回复
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> SignalDelayManager.tick(e.getServer()));
        // 女仆悄悄话气泡抑制：每 tick 对账，到点恢复被抑制女仆的气泡
        if (maidLoaded) {
            MaidBubbleLifecycleRegistration.registerTick(NeoForge.EVENT_BUS);
        }
        // 沉浸式聊天公屏抑制：每 tick 对账，到点清除过期静音标记
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> ChatBannerMuteController.tick(e.getServer()));
        // 手机聊天来源窗口：每 tick 兜底关闭超时窗口（LLM 长时间无响应保护）
        if (maidLoaded) {
            MaidPhoneChatSourceRegistration.registerTickAndStop(NeoForge.EVENT_BUS);
        }
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> C2SRequestArchiveHistoryPacket.clearRateLimits());
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> C2SRequestArchiveAssetPacket.clearRateLimits());
        // 语音：登出取消该玩家的挂起合成；停服取消全部挂起任务并关闭自有 I/O 执行器
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VoiceMessageService.onPlayerGone(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> VoiceMessageService.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> VoiceSettingsService.onServerStopping(e.getServer()));
        if (maidLoaded) {
            MaidCallLifecycleRegistration.register(NeoForge.EVENT_BUS);
        }
        // 语音设置：tick 清理 60s 上传/90s 异步任务；登出与停服释放 controller 状态。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> VoiceSettingsController.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VoiceSettingsController.onPlayerGone(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> VoiceSettingsController.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> com.huhutalk.core.voice.PlayerVoiceMessageService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) com.huhutalk.core.voice.PlayerVoiceMessageService.onPlayerGone(player);
        });
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> com.huhutalk.core.voice.PlayerVoiceMessageService.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> com.huhutalk.core.chat.PlayerImageMessageService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) com.huhutalk.core.chat.PlayerImageMessageService.onPlayerGone(player);
        });
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> com.huhutalk.core.chat.PlayerImageMessageService.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> SpaceService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> GroupChatScheduler.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> com.huhutalk.core.social.GroupMediaService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                com.huhutalk.core.social.GroupMediaService.onPlayerGone(player);
            }
        });
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> GroupReminderService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> com.huhutalk.core.social.GroupItemService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> GroupReminderService.stop(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> GroupChatScheduler.stop(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> com.huhutalk.core.social.GroupMining.stop(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> SpaceService.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) SpaceService.clearPlayer(player);
        });
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) SpaceService.clearPlayer(player);
        });
        if (maidLoaded) {
            NeoForge.EVENT_BUS.addListener(EntityJoinLevelEvent.class, e -> {
                if (!e.isCanceled() && e.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
                    SpaceService.onEntityJoin(level.getServer(), e.getEntity());
                }
            });
            NeoForge.EVENT_BUS.addListener(EntityLeaveLevelEvent.class, e -> {
                if (e.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
                    SpaceService.onEntityLeave(level.getServer(), e.getEntity());
                }
            });
        }
        // 玩家原声分块上传：每 tick 清 60 秒过期会话；登出/停服释放 buffer。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> PlayerVoiceService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> PlayerVoiceService.onPlayerGone(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> PlayerVoiceService.onServerStopping(e.getServer()));
        if (maidLoaded) {
            MaidPhoneChatSourceRegistration.registerLogout(NeoForge.EVENT_BUS);

            MaidVisionStartupRegistration.register(NeoForge.EVENT_BUS);
        }
        // 「识图走哪个平台」是纯会话偏好（客户端每次登录重推），登出即清、停服全清，避免长开服累积
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VisionSettings.clear(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> VisionSettings.clearAll());

        if (maidLoaded) {
            MaidRescueSupplyRegistration.registerNarrativeLifecycle(NeoForge.EVENT_BUS);
        }

        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> com.huhutalk.core.voice.PlayerCallSignalService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) com.huhutalk.core.voice.PlayerCallSignalService.logout(player);
        });
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> com.huhutalk.core.voice.PlayerCallSignalService.stop(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> {
            com.huhutalk.core.voice.PlayerCallMediaRelay.tick(e.getServer());
            com.huhutalk.core.social.GroupVideoService.tick(e.getServer());
        });
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> {
            if (e.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                com.huhutalk.core.voice.PlayerCallMediaRelay.disconnect(player);
                com.huhutalk.core.social.GroupVideoService.logout(player);
            }
        });
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> {
            com.huhutalk.core.voice.PlayerCallMediaRelay.stop(e.getServer());
            com.huhutalk.core.social.GroupVideoService.stop(e.getServer());
        });
        com.huhutalk.core.event.PhonePoseRelay.register(NeoForge.EVENT_BUS);
        modEventBus.addListener(RegisterPayloadHandlersEvent.class, this::setupPackets);
    }

    private void setupPackets(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(NETWORK_VERSION);
        com.huhutalk.network.AutonomyPayloads.register(registrar);
        com.huhutalk.network.PhonePosePayloads.register(registrar);
        com.huhutalk.network.PlayerVoiceMessagePayloadRegistration.register(registrar);
        com.huhutalk.network.PlayerImageMessagePayloadRegistration.register(registrar);
        SpacePayloadRegistration.register(registrar);
        SocialSettingsPayloads.register(registrar);
        com.huhutalk.network.GroupDialoguePaymentPayloads.register(registrar);
        com.huhutalk.network.PlayerTextPayloadRegistration.register(registrar);
        com.huhutalk.network.GroupChatPayloads.register(registrar);
        // 问问 AI 桌面：女仆名/稳定 ID 只读目录（可选只读频道，无 TLM 类型依赖）
        com.huhutalk.network.AskAiMaidDirectoryPayloads.register(registrar);
        com.huhutalk.network.GroupOrdinaryParticipationPayloads.register(registrar);
        com.huhutalk.network.GroupDiagnosticPayloads.register(registrar);
        com.huhutalk.network.GroupRepairPayloads.register(registrar);
        com.huhutalk.network.GroupTracePayloads.register(registrar);
        com.huhutalk.network.GroupBudgetPayloads.register(registrar);
        com.huhutalk.network.GroupPlanPayloads.register(registrar);
        com.huhutalk.network.ConversationArchivePayloads.register(registrar);
        com.huhutalk.network.PlayerContactPayloadRegistration.register(registrar);
        com.huhutalk.network.PlayerCallPayloadRegistration.register(registrar);
        com.huhutalk.network.PlayerCallMediaPayloadRegistration.register(registrar);
        com.huhutalk.network.GroupVideoPayloads.register(registrar);
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            // 客户端 → 服务端：文字和图片聊天
            MaidChatPayloadRegistration.registerChat(registrar);
            // 客户端 → 服务端：领取女仆发来的物品（M→P 传文件）
            registrar.playToServer(C2SClaimTransferPacket.TYPE, C2SClaimTransferPacket.STREAM_CODEC, C2SClaimTransferPacket::handle);
            // 客户端 → 服务端：文字 + 随信物品（P→M）
            MaidChatPayloadRegistration.registerChatWithItems(registrar);
            // 客户端 → 服务端：删除会话时清空该会话收件箱（未领物品掉玩家脚下）
            registrar.playToServer(C2SDropTransferInboxPacket.TYPE, C2SDropTransferInboxPacket.STREAM_CODEC, C2SDropTransferInboxPacket::handle);
            // 客户端 → 服务端：删除联系人
            registrar.playToServer(C2SDeleteContactPacket.TYPE, C2SDeleteContactPacket.STREAM_CODEC, C2SDeleteContactPacket::handle);
            // 客户端 → 服务端：请求女仆列表及按需状态
            MaidContactQueryPayloadRegistration.register(registrar);
        }
        // 客户端 → 服务端：按需读取女仆长期聊天档案（只读、固定上界分页）
        registrar.playToServer(C2SRequestArchiveHistoryPacket.TYPE,
                C2SRequestArchiveHistoryPacket.STREAM_CODEC, C2SRequestArchiveHistoryPacket::handle);
        // 客户端 → 服务端：按需读取当前档案会话引用的一张图片
        registrar.playToServer(C2SRequestArchiveAssetPacket.TYPE,
                C2SRequestArchiveAssetPacket.STREAM_CODEC, C2SRequestArchiveAssetPacket::handle);
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            // 客户端 → 服务端：SOS 呼叫、绑定和工作模式
            MaidSosPayloadRegistration.register(registrar);
        }
        // 客户端 → 服务端：同步 JourneyMap 路径点
        registrar.playToServer(C2SSyncWaypointsPacket.TYPE, C2SSyncWaypointsPacket.STREAM_CODEC, C2SSyncWaypointsPacket::handle);
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            // 客户端 → 服务端：本条回复的逐条打字显示已播完（关闭手机来源窗口 → 动画放下段）
            MaidPhoneChatSourceRegistration.registerPayload(registrar);
            // 客户端 → 服务端：同步「药水复活」开关（服务端只在会话内缓存该偏好）
            registrar.playToServer(C2SPotionRescueSettingPacket.TYPE, C2SPotionRescueSettingPacket.STREAM_CODEC, C2SPotionRescueSettingPacket::handle);
            // 客户端 → 服务端：同步「远程补给触发女仆回复」开关（同样只在会话内缓存）
            registrar.playToServer(C2SRemoteSupplyReplySettingPacket.TYPE, C2SRemoteSupplyReplySettingPacket.STREAM_CODEC, C2SRemoteSupplyReplySettingPacket::handle);
            // 客户端 → 服务端：识图平台列表（拉取 / 改密钥 / 同步选中的平台与模型）
            MaidVisionPayloadRegistration.register(registrar);
            registrar.playToServer(C2SVisionSelectionPacket.TYPE, C2SVisionSelectionPacket.STREAM_CODEC, C2SVisionSelectionPacket::handle);
        }
        // 客户端 → 服务端：语音消息（手动合成 / 只读回放）；S2C 下一张卡注册
        registrar.playToServer(C2SVoiceMessagePacket.TYPE, C2SVoiceMessagePacket.STREAM_CODEC, C2SVoiceMessagePacket::handle);
        // 客户端 → 服务端：玩家 WAV 分块上传 BEGIN/CHUNK/COMMIT/CANCEL
        registrar.playToServer(C2SVoiceUploadPacket.TYPE, C2SVoiceUploadPacket.STREAM_CODEC,
                C2SVoiceUploadPacket::handle);
        // 客户端 → 服务端：语音设置快照/编辑/音色创建与克隆/预览/取消
        registrar.playToServer(C2SVoiceSettingsPacket.TYPE,
                C2SVoiceSettingsPacket.STREAM_CODEC, C2SVoiceSettingsPacket::handle);
        if (com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            // 客户端 → 服务端：实时语音通话请求；S2C 注册留客户端下一张卡。
            MaidCallPayloadRegistration.register(registrar);
        }
        com.huhutalk.network.ClientboundPayloadRegistration.register(registrar);
    }
}
