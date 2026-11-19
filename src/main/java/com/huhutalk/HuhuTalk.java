package com.huhutalk;

import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.status.MaidDeathHandler;
import com.huhutalk.core.status.MaidScanTicker;
import com.huhutalk.core.status.MaidStatusTicker;
import com.huhutalk.command.ModCommands;
import com.huhutalk.core.event.FilmTransformHandler;
import com.huhutalk.core.event.PlayerStarterKit;
import com.huhutalk.core.chat.ChatBannerMuteController;
import com.huhutalk.core.chat.ImmersiveBubbleController;
import com.huhutalk.core.chat.MaidNarrativeBus;
import com.huhutalk.core.chat.PhoneChatSourceController;
import com.huhutalk.core.chat.SignalDelayManager;
import com.huhutalk.core.load.TicketManager;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.rescue.PlayerRescueHook;
import com.huhutalk.core.supply.RemoteSupplyHook;
import com.huhutalk.core.voice.PlayerVoiceService;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceMessageService;
import com.huhutalk.core.voice.VoiceSettingsController;
import com.huhutalk.core.voice.VoiceSettingsService;
import com.huhutalk.core.vision.VisionSettings;
import com.huhutalk.core.vision.VisionSites;
import com.huhutalk.init.HuhuTalkBlocks;
import com.huhutalk.init.HuhuTalkCreativeTabs;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SMaidImageChatPacket;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import com.huhutalk.network.C2SPotionRescueSettingPacket;
import com.huhutalk.network.C2SRemoteSupplyReplySettingPacket;
import com.huhutalk.network.C2SDeleteContactPacket;
import com.huhutalk.network.C2SDropTransferInboxPacket;
import com.huhutalk.network.C2SMaidChatWithItemsPacket;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.C2SRequestMaidStatusPacket;
import com.huhutalk.network.C2SRequestArchiveHistoryPacket;
import com.huhutalk.network.C2SRequestArchiveAssetPacket;
import com.huhutalk.network.C2SRequestSosTaskListPacket;
import com.huhutalk.network.C2SSetSosModePacket;
import com.huhutalk.network.C2SSOSPacket;
import com.huhutalk.network.C2SSyncWaypointsPacket;
import com.huhutalk.network.C2SToggleSosBindPacket;
import com.huhutalk.network.C2SRequestVisionSitesPacket;
import com.huhutalk.network.C2SVisionSelectionPacket;
import com.huhutalk.network.C2SVoiceMessagePacket;
import com.huhutalk.network.C2SVoiceCallPacket;
import com.huhutalk.network.C2SVoiceSettingsPacket;
import com.huhutalk.network.C2SVoiceUploadPacket;
import com.huhutalk.network.C2SVisionSiteEditPacket;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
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
    public static final String NETWORK_VERSION = "huhutalk-phone-voice-v2";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public HuhuTalk(IEventBus modEventBus) {
        // ========== 注册物品 / 方块 ==========
        HuhuTalkItems.ITEMS.register(modEventBus);
        HuhuTalkBlocks.BLOCKS.register(modEventBus);
        HuhuTalkCreativeTabs.TABS.register(modEventBus);
        HuhuTalkSounds.SOUND_EVENTS.register(modEventBus);

        // ========== 新增在这里 ==========
        // 注册游戏总线事件处理器（服务端、客户端通用）
        NeoForge.EVENT_BUS.register(new FilmTransformHandler());
        NeoForge.EVENT_BUS.register(new MaidScanTicker());
        NeoForge.EVENT_BUS.register(new MaidDeathHandler());
        NeoForge.EVENT_BUS.register(new MaidStatusTicker());
        // 玩家死亡远程救援：死亡登记 + 5s 对账 + 重生位置重定向（服务端权威，多人可用）
        NeoForge.EVENT_BUS.register(new PlayerRescueHook());
        // 远程补给：工作期计数 + 血/饱食自动补给 + 手机留痕（需求 2）
        NeoForge.EVENT_BUS.register(new RemoteSupplyHook());
        NeoForge.EVENT_BUS.register(new TicketManager());
        NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, ModCommands::register);
        // Agent 目标只存在于服务端内存；停服清空，避免跨存档/跨服务器残留。
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> AgentGoalService.onServerStopping(e.getServer()));
        // Agent 导航动作：只按活动动作的实体 UUID + 维度推进，不遍历实体或加载区块。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> AgentGoalService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> MaidMoveData.restoreOnServerStop());
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> ImmersiveBubbleController.restoreAll());
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> ChatBannerMuteController.restoreAll());
        // 玩家进入世界时清空其路径点缓存，客户端随后会重新同步当前世界的路径点，
        // 避免上一存档的路径点残留、被 move_to 工具误用（跨存档污染）
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class,
                e -> com.huhutalk.core.waypoint.WaypointCache.clearPlayer(e.getEntity().getUUID()));
        // 开局礼包：每个存档、每个玩家一次，发 Pro 版手机、电话手表、WiFi 方块各一个
        // （标记写在 SavedData 里 → 随存档走）
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, PlayerStarterKit::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> ImmersiveBubbleController.restoreAll());
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> ChatBannerMuteController.restoreAll());
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> MaidMoveData.tickMoveQueue());
        // 信号延迟队列：每 tick 对账，到点投递延迟的 AI 聊天回复
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> SignalDelayManager.tick(e.getServer()));
        // 女仆悄悄话气泡抑制：每 tick 对账，到点恢复被抑制女仆的气泡
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> ImmersiveBubbleController.tick(e.getServer()));
        // 沉浸式聊天公屏抑制：每 tick 对账，到点清除过期静音标记
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> ChatBannerMuteController.tick(e.getServer()));
        // 手机聊天来源窗口：每 tick 兜底关闭超时窗口（LLM 长时间无响应保护）
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> PhoneChatSourceController.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> PhoneChatSourceController.clearAll());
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
        // 语音设置：tick 清理 60s 上传/90s 异步任务；登出与停服释放 controller 状态。
        // 实时语音通话：主线程 tick 检查心跳/归属/手机/阶段超时；登出与停服释放 future。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> VoiceCallService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VoiceCallService.onLogout(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> VoiceCallService.onStop(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> VoiceSettingsController.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VoiceSettingsController.onPlayerGone(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> VoiceSettingsController.onServerStopping(e.getServer()));
        // 玩家原声分块上传：每 tick 清 60 秒过期会话；登出/停服释放 buffer。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class,
                e -> PlayerVoiceService.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> PlayerVoiceService.onPlayerGone(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class,
                e -> PlayerVoiceService.onServerStopping(e.getServer()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, e -> PhoneChatSourceController.clearAll());

        // 识图平台：服务器起来时补齐本模组需要、而主模组没有的 LLM 站点预设（千帆/混元/阶跃/自定义）。
        // 用 ServerAboutToStart 而不是 mod 构造期，是因为主模组的站点表要到它自己的 common setup
        // 才由 SerializerRegister.init() → AvailableSites.init() 建好；服务器启动必然晚于那一步。
        // 该方法是幂等的「缺失才建」，不会覆盖玩家已有的任何站点配置。
        NeoForge.EVENT_BUS.addListener(ServerAboutToStartEvent.class, e -> VisionSites.ensureDefaults());
        // 「识图走哪个平台」是纯会话偏好（客户端每次登录重推），登出即清、停服全清，避免长开服累积
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> VisionSettings.clear(e.getEntity().getUUID()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> VisionSettings.clearAll());

        // 女仆叙事总线（任务 1 × 任务 2 的兼容层）：救援与补给的"要她说的话"在这里合并成同一轮注入。
        // ⚠ 必须注册在 PlayerRescueHook / RemoteSupplyHook 之后：它们的 ServerTick 钩子会 submit 事件，
        //   本监听器随后 flush，这样同一 tick 提交的事件就能被合并（见 §12）。
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, e -> MaidNarrativeBus.tick(e.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, e -> MaidNarrativeBus.clearAll());
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                e -> MaidNarrativeBus.onPlayerGone(e.getEntity().getUUID()));

        modEventBus.addListener(RegisterPayloadHandlersEvent.class, this::setupPackets);
    }

    private void setupPackets(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar(NETWORK_VERSION);
        // 客户端 → 服务端：聊天消息
        registrar.playToServer(C2SMaidChatPacket.TYPE, C2SMaidChatPacket.STREAM_CODEC, C2SMaidChatPacket::handle);
        // 客户端 → 服务端：带一张图片的聊天（图片走 vision_tmp 共享目录，包内只传 token）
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
        // 客户端 → 服务端：同步 JourneyMap 路径点
        registrar.playToServer(C2SSyncWaypointsPacket.TYPE, C2SSyncWaypointsPacket.STREAM_CODEC, C2SSyncWaypointsPacket::handle);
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
        // 客户端 → 服务端：语音消息（手动合成 / 只读回放）；S2C 下一张卡注册
        registrar.playToServer(C2SVoiceMessagePacket.TYPE, C2SVoiceMessagePacket.STREAM_CODEC, C2SVoiceMessagePacket::handle);
        // 客户端 → 服务端：玩家 WAV 分块上传 BEGIN/CHUNK/COMMIT/CANCEL
        registrar.playToServer(C2SVoiceUploadPacket.TYPE, C2SVoiceUploadPacket.STREAM_CODEC,
                C2SVoiceUploadPacket::handle);
        // 客户端 → 服务端：语音设置快照/编辑/音色创建与克隆/预览/取消
        registrar.playToServer(C2SVoiceSettingsPacket.TYPE,
                C2SVoiceSettingsPacket.STREAM_CODEC, C2SVoiceSettingsPacket::handle);
        // 客户端 → 服务端：实时语音通话请求；S2C 注册留客户端下一张卡。
        registrar.playToServer(C2SVoiceCallPacket.TYPE,
                C2SVoiceCallPacket.STREAM_CODEC, C2SVoiceCallPacket::handle);
        // 注意：S2C 包在 ClientPayloadSetup 中注册
    }
}