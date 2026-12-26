package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ChatReplyUnits;
import com.huhutalk.api.phone.camera.PhoneCameraHost;
import com.huhutalk.api.phone.camera.CameraGrip;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.PlayerStickerCatalog;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.client.PlayerStickerCatalog.Entry;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.common.voice.PlayerCallState;
import java.util.UUID;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.MaidStatusCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.render.LandscapePhoneViewfinder;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.CallEndSnapshot;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.client.voice.VoiceMessageClient;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.network.ConversationTimelinePayloads;
import com.huhutalk.network.ConversationTimelinePayloads.MaidRow;
import com.huhutalk.network.ConversationTimelinePayloads.MaidWindow;
import com.huhutalk.network.ConversationTimelinePayloads.PlayerWindow;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.network.C2SMaidChatWithItemsPacket;
import com.huhutalk.network.C2SMaidImageChatPacket;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import com.huhutalk.network.C2SRequestMaidStatusPacket;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.api.phone.ui.PhoneLayout;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.phone.voice.VoiceInput;
import com.huhutalk.util.MessageSplitter;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 聊天页面（完整版）。
 * 所有键（历史/草稿/未读/发消息）统一使用 stableId，死亡/复活不丢失数据。
 * <p>
 * 本页同时是一个 {@link PhoneCameraHost}：聊天里的 📷 会切进相机模式，
 * 于是"手机体透明 + 擦除机壳 + 侧键接管 + 取景姿态"这套由 {@code PhoneOverlay} 驱动的行为
 * 自动生效。判据是接口而不是页面类，所以独立相机页（另一个类）也复用同一套通路。
 */
public class ChatPage implements CameraGrip {
    private final CameraGrip.Motion grip = new CameraGrip.Motion();
    @Override public float gripProgress() { return grip.progress(orientation); }
    @Override public float gripShutterPress() { return grip.press(); }
    @Override public boolean gripActive() { return cameraActive && cameraShot == null; }
    static final int AVATAR = 12;
    static final int MARGIN = 6;
    static final int CHAT_BACKGROUND = 0xFFF0E4EA;
    static final int INPUT_BACKGROUND = 0xFFFFF5F8;
    private static final int INACTIVE_SEND_COLOR = 0xFFABBBC4;
    static final int MAX_VISIBLE_INPUT_LINES = 3;
    /** 状态小字缩放（半字号，避免从标题栏凸出） */
    private static final float STATUS_SCALE = 0.5f;
    /** 引用 header 的相对字号；实际像素高度/宽度都经 PhoneText 缩放测量。 */
    private static final float QUOTE_HEADER_SCALE = 0.75f;
    /** 引用右上角原发送时间比预览小一档，作为次要文字；header 高度仍按预览字号计算。 */
    private static final float QUOTE_TIME_SCALE = 0.5f;
    /** 语音条最短宽度用这三个全宽汉字按普通文本气泡的排版结果来量。 */
    private static final String VOICE_MIN_WIDTH_SAMPLE = "测测测";
    /** 引用右上角原发送时间：月-日 时:分（客户端本地时区）。 */
    private static final DateTimeFormatter QUOTE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private static final String[] BOTTOM_ICONS = {"🎤", "🦊", "🖼️", "📷", "+"};
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("huhutalk.chat_page");

    private final String stableId;
    private final UUID playerId;
    private List<PlayerConversationClient.TimelineRow> liveSnapshot;
    private List<PlayerTimelineEntry> mergedSnapshot;
    private List<PlayerTimelineEntry> playerRows = List.of();
    private long playerItemAck;
    private final String maidName;
    private final ChatPop pop = new ChatPop();
    private final List<ChatMessage> messages = new ArrayList<>();
    private final java.util.Map<ChatMessage, PlayerTextMessage> playerTextRows = new java.util.IdentityHashMap<>();
    private Quote maidDraftQuote;
    static final int FOCUS_COLOR = 0xFFF5B647;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private final java.util.NavigableMap<Long, PlayerTimelineEntry> playerWindow = new java.util.TreeMap<>();
    private final java.util.NavigableMap<Long, MaidRow> maidWindow = new java.util.TreeMap<>();
    private final java.util.Map<ChatMessage, Quote> originals = new java.util.IdentityHashMap<>();
    private final java.util.Map<ChatMessage, Quote> sentQuotes = new java.util.IdentityHashMap<>();
    private final java.util.Map<ChatMessage, String> knownMaidIds = new java.util.IdentityHashMap<>();
    private final java.util.Map<UUID, ChatMessage> pendingMaidSends = new java.util.HashMap<>();
    private UUID latestMaidTextRequest;
    private boolean windowedPlayer;
    private boolean historicalMaid;
    private boolean timelineOlder;
    private boolean timelineNewer;
    private String timelineStatus = "";
    private String focusedId;
    private boolean centerFocus;
    private ChatMessage heldMessage;
    private Quote pendingReplyOriginal;
    /**
     * <b>隔离演示模式</b>（供附属模组 HuhuTalk-Demo 使用，见 {@link #ChatPage(String, String, boolean)}）。
     * <p>
     * true = 这个聊天页：不加载真实历史/草稿、<b>一个网络包都不发</b>、任何写入都不落盘、
     * 物品气泡不可领取、输入与发送路径全部短路；消息只由 {@code demoXxx} 系列方法注入内存。
     * <p>
     * 为什么必须有它：演示录制要的是"和真聊天页一模一样的渲染与断句动画"，但又绝不能污染
     * 真实历史、更不能碰 LLM。默认 false，普通玩家的聊天路径一行都不受影响。
     */
    private final boolean demoIsolated;
    private DemoSpacePages demoOwner;
    private UUID demoLocalActor, demoPeerActor;

    // ==================== 语音消息（生成 / 播放） ====================
    /** 本页唯一的播放器；reset 由 onOpen/onClose/enterCameraMode 统一驱动。 */
    private final PhoneVoicePlayer voicePlayer;
    private List<VoiceHit> renderedVoiceHits = List.of();
    /** 上次合并历史 voice 时的 VoiceMessageClient.revision；-1 强制下次刷新重新扫描。 */
    private int lastVoiceRevision = -1;

    // ==================== P→M 传文件：随消息发送的物品队列 ====================
    /** 最多可随一条消息发送的物品格数（2行×5） */
    public static final int TRANSFER_CELLS = 10;
    /** 待发送物品队列：每个格子引用"我的背包"一个主槽位（-1=空）。随下次聊天发送一并发给女仆 */
    private final int[] transferQueue = new int[TRANSFER_CELLS];
    /** 是否正在等待一条"带物品消息"的服务端确认（确认前不再次发送） */
    private boolean itemSendAwait = false;
    /** 待确认那条消息的文字（便于确认成功后补气泡 / 失败后还原到输入框） */
    private String pendingItemText = "";
    private String currentInput = "";
    final PhoneGoalControls goalControls = new PhoneGoalControls();
    private boolean inputActive = false;
    private int cursorIndex = 0;
    /** 当前打开的是底部哪个图标的扩展面板（-1 表示未打开） */
    private int extPanelIcon = -1;
    private int drawnPanelIcon = -1;
    private int drawnPanelHeight;
    private int panelStartHeight;
    private AnimTween panelTween;
    private int inputScrollOffset = 0;
    /** 是否正在等待女仆回复（用于"对方正在输入…"） */
    private boolean waitingResponse = false;
    /** 消息区纵向滚动偏移（像素），滚轮上滚看更早消息 */
    private int scrollOffset = 0;
    /** 滚轮滚动速度（像素/格） */
    private static final int SCROLL_SPEED = 12;

    // ==================== 表情包（左二 🦊 按钮） ====================
    /** 表情面板每行数量 */
    private static final int EMOTE_COLS = 3;
    /** 表情单元格边距（像素） */
    private static final int EMOTE_ITEM_PAD = 4;
    /** 表情在气泡里的绘制尺寸（像素） */
    /** 表情面板纵向滚动偏移（像素），滚轮在面板内滚动 */
    private int emojiScrollOffset = 0;
    /** 已枚举的女仆表情缓存（首次打开时填充） */
    private List<Entry> cachedEmotes = null;
    /** 待回复的表情定时时间戳队列（System.currentTimeMillis）。每次发送表情入队一个，到点随机补一条回复 */
    private final List<Long> pendingEmoteReplies = new ArrayList<>();
    private static final Random EMOTE_RANDOM = new Random();

    /** 车万女仆(TLM)自带表情包路径前缀 */
    /** 一张女仆表情（资源位置 + 纹理宽高，尺寸从文件名 `-WxH.png` 解析，默认 24x24） */

    // ==================== 拍照 & 图片（📷 / 🖼️） ====================
    /** 相机模式：正在拍照界面（替代整个聊天界面渲染） */
    private boolean cameraActive = false;
    /**
     * 相机当前是否使用<b>前摄</b>（自拍）。默认 false = 后摄，与改造前完全一致。
     * <p>只在取景态可切（{@link #cameraToggleFacing()}）；拍成后的确认页保留该标志，
     * 于是"重拍"回到自拍取景时仍是前摄，而"退出相机"会把它重置回后摄。
     */
    private boolean frontCamera = false;
    private com.huhutalk.api.phone.camera.PhotoOrientation orientation = com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT;
    /** 相机已拍下的 PNG 字节（null=还没拍） */
    private byte[] cameraShot = null;
    /**
     * 前摄抓图请求是否在途（防重复按快门）。
     * <p>按下快门到 {@link SelfieCameraTarget} 回调之间有一帧左右的延迟，
     * 期间 {@code cameraShot} 仍是 null；没有这个标志，连按就会排队多次请求。
     */
    private boolean selfieShotPending = false;
    /**
     * 前摄抓图的请求序号。每次新请求 / 切后摄 / 退出相机都自增，
     * 回调只有序号仍然匹配、且页面仍处于前摄取景时才允许落照片 —— <b>旧请求绝不复活</b>。
     */
    private long selfieRequestSeq = 0L;
    /**
     * 上一张拍到的照片 key（相机界面左下角预览用）。
     * <p>
     * 与 {@link #cameraShot} 的区别：{@code cameraShot} 是"这一张还没确认的"，
     * 一经确认/返回就清空；而预览需要在<b>取景中也能看到上一张</b>，
     * 所以单独记住上一次拍到的 key，跨"退出相机再进入"仍然保留。
     */
    private String lastCamShotKey = null;
    /** 当前选中待发送的图片 key（图库文件名或 captured id；null=未选） */
    private String selectedImageKey = null;
    private final java.util.Set<UUID> playerImageRequested = new java.util.HashSet<>();
    private final java.util.Map<UUID, String> playerImageKeys = new java.util.HashMap<>();
    private java.util.concurrent.CompletableFuture<byte[]> playerImageRead;
    private long playerImageNext;
    private String submittedImageKey;
    private byte[] submittedImageBytes;
    private boolean imageSending;

    /** 选中图片的 PNG 字节（发送用） */
    private byte[] selectedImageBytes = null;
    /** 已发送、等待识图结果的图片 key（用于灰滤镜与错误红!标记）；null=无待识图 */
    private String pendingImageKey = null;
    /** 图片栏横向滚动偏移（像素） */
    private int galleryScrollOffset = 0;
    /**
     * 画廊拖动时「一个滚动单位」折算成几像素内容位移。
     * <p>
     * ⚠ 拖动侧的单位是 {@code PhoneOverlay.DRAG_PIXELS_PER_SCROLL_UNIT = 10} 像素手势 = 1 个单位，
     * 所以这里必须填 <b>10</b> 才是严格跟手（拖 10 像素内容走 10 像素）；填 1 会慢 10 倍。
     * 调小则更"黏"、调大则更"滑"。
     */
    private static final int GALLERY_DRAG_SPEED = 10;
    /** 图片缩略图画廊的绘制边长 */
    private static final int GALLERY_ITEM = 56;
    /** 玩家图片消息气泡里图片的绘制边长 */

    // ==================== 断句逐条显示（任务2） ====================
    // 打字耗时由设置里的「每字耗时 / 单句上限」控制（见 typingMillis），不再用硬编码常量。
    /** 待逐条显示的短句队列（整段回复按断句符拆分后填充） */
    private final List<ChatReplyUnits.Unit> splitQueue = new ArrayList<>();
    /** 每条短句应落屏的绝对时间戳（毫秒，System.currentTimeMillis）；与 splitQueue 一一对应 */
    private final List<Long> splitSchedule = new ArrayList<>();
    /** 下一条要显示的短句在 splitQueue 中的下标 */
    private int splitIndex = 0;
    /** 当前断句回复的发送时间（游戏时间 tick）：同一回复被拆成的短句共享一致时间，便于分组显示 */
    private long splitGameTime = 0;
    /** 是否正在断句逐条显示（期间"对方正在输入…"保持） */
    private boolean splitting = false;
    /** 本次回复待显示的表情附件（ResourceLocation 字符串，null=无）。文本短句显示完后，作为同组附件尾部出现 */
    /**
     * 本次断句回复的引用；只在第一条短句（splitIndex == 0）使用，尾表情和后续短句都不带。
     */
    private PhoneMessageQuote pendingReplyQuote = null;
    /** 本次回复的逐条显示是否已回执服务端（用于关闭手机来源窗口 → 动画放下段）。每次回复复位 */
    private boolean splitDoneNotified = false;

    // ==================== 语音（按住说话） ====================
    /** 语音输入来源：鼠标按住按钮 / F 快捷键 */
    public enum VoiceSource { MOUSE, KEY, SIDE_BUTTON }
    /** 是否正在录音（按住说话进行中） */
    private boolean voiceActive = false;
    /** 当前录音来源 */
    private VoiceSource voiceSource = VoiceSource.KEY;
    /** 语音面板里的固定本地化状态（不显示 HTTP/凭据/服务端原文）。 */
    private String voiceFeedbackKey = null;
    private final VoiceInput.MessageListener voiceListener = new VoiceInput.MessageListener() {
        @Override
        public void onRecordingStarted() {
            voiceFeedbackKey = null;
        }

        @Override
        public void onUploading() {
            voiceFeedbackKey = "gui.huhutalk.chat.voice_processing";
            PhoneOverlay.requestRedraw();
        }

        @Override
        public void onRecognitionFailed(boolean audioKept) {
            voiceFeedbackKey = audioKept
                    ? "gui.huhutalk.chat.voice_recognition_failed_audio"
                    : "gui.huhutalk.chat.voice_recognition_failed";
            notifyVoice(voiceFeedbackKey);
        }

        @Override
        public void onRecordingFailed() {
            voiceFeedbackKey = "gui.huhutalk.chat.voice_recording_failed";
            notifyVoice(voiceFeedbackKey);
        }

        @Override
        public void onUploadFailed() {
            voiceFeedbackKey = "gui.huhutalk.chat.voice_upload_failed";
            notifyVoice(voiceFeedbackKey);
        }

        @Override
        public void onDelivered() {
            voiceFeedbackKey = "gui.huhutalk.chat.voice_delivered";
            PhoneOverlay.requestRedraw();
        }

        @Override
        public void onCancelled() {
            voiceFeedbackKey = null;
            PhoneOverlay.requestRedraw();
        }

        @Override
        public void onTimedOut() {
            voiceFeedbackKey = "gui.huhutalk.chat.voice_upload_timeout";
            notifyVoice(voiceFeedbackKey);
        }
    };

    private GroupChatPage groupTools;
    private PlayerVoiceRecorder groupRecorder;
    private boolean groupRecording;
    private boolean sideVoiceHold;
    private boolean groupFinishing;
    private String groupCameraKey;

    ChatPage(GroupChatPage groupTools) {
        this("group-media", "", true);
        this.groupTools = groupTools;
        this.groupRecorder = new PlayerVoiceRecorder();
        this.groupCameraKey = CAM_SHOT_KEY + java.util.UUID.randomUUID();
    }

    public ChatPage(String stableId, String maidName) {
        this(stableId, maidName, false);
    }

    /**
     * @param demoIsolated true = <b>隔离演示页</b>：不读真实历史/草稿、不发包、不落盘、
     *                     物品不可领取；内容只由 {@code demoXxx} 方法注入。
     *                     附属模组 HuhuTalk-Demo 用它做"逐条消息放动画"的录制演示。
     */
    public ChatPage(String stableId, String maidName, boolean demoIsolated) {
        this.stableId = java.util.Objects.requireNonNull(stableId);
        this.playerId = null;
        this.maidName = maidName;
        this.demoIsolated = demoIsolated;
        this.voicePlayer = new PhoneVoicePlayer(this, stableId, demoIsolated);
        if (!demoIsolated) {
            for (ChatHistoryStorage.ChatMessageEntry e : ChatHistoryStorage.getMessages(stableId)) {
                int start = messages.size();
                if (e.outingId() != null) {
                    messages.add(new ChatMessage(com.huhutalk.client.MaidOutingClient.display(e.text()),
                            false, false, false, e.gameTime(), null, null));
                } else if (e.postId() != null) {
                    messages.add(forwardedPost(e.postId(), e.isPlayer(), e.gameTime()));
                } else if (e.voice() != null) {
                    // 历史恢复优先 voice：语音消息即使带正文也不按逗号拆句，保持一条可点击气泡。
                    addVoiceFromHistory(e);
                } else if (e.item() != null) {
                    // 物品气泡：M→P（女仆发来的文件）与 P→M（我发出去的文件）共用同一张表，
                    // 左右分侧与"能否领取"都由 isPlayer 决定，不能像以前那样写死 false
                    messages.add(new ChatMessage("", e.isPlayer(), false, false, e.gameTime(), null, null,
                            e.item(), e.quote()));
                } else if (e.image() != null) {
                    // 图片消息：直接整条恢复（图片已持久化在 chat_images，重进后仍可渲染）
                    messages.add(new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            e.emote(), e.image(), null, e.quote()));
                } else if (e.emote() != null) {
                    // 表情消息：直接整条恢复（不按逗号拆句），保留 emote 路径
                    messages.add(new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            e.emote(), null, null, e.quote()));
                } else if (!e.isPlayer() && !e.isError()) {
                    // 历史中的女仆正常回复：按断句规则拆成多条气泡显示（与实时收到时一致），
                    // 避免重新进入世界后整段回复被合成一个大块。错误/玩家消息保持原样。
                    // 引用只属于归档的整段回复，因此恢复时也只挂在第一条断句上。
                    List<String> segments = e.literal() ? List.of(e.text()) : messageSegments(e.text());
                    for (int i = 0; i < segments.size(); i++) {
                        messages.add(new ChatMessage(segments.get(i), false, false, false, e.gameTime(),
                                null, null, null, i == 0 ? e.quote() : null));
                    }
                } else {
                    messages.add(new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            null, null, null, e.quote()));
                }
                for (int index = start; index < messages.size(); index++) {
                    var bubble = messages.get(index);
                    if (e.original() != null) originals.put(bubble, e.original());
                    if (e.requestId() != null) pendingMaidSends.put(e.requestId(), bubble);
                    if (e.outingId() != null) knownMaidIds.put(bubble, e.outingId().toString());
                }
            }
            this.currentInput = ChatHistoryStorage.getDraft(stableId);
            this.cursorIndex = currentInput.length();
            NotificationManager.clear(stableId);
            // 按需请求一次该女仆的当前状态（打开聊天页立刻刷新状态小字）
            PacketDistributor.sendToServer(new C2SRequestMaidStatusPacket(List.of(stableId)));
        }
        for (int i = 0; i < TRANSFER_CELLS; i++) {
            transferQueue[i] = -1;
        }
    }

    public ChatPage(UUID playerId, String name) {
        this.stableId = null;
        this.playerId = java.util.Objects.requireNonNull(playerId);
        this.maidName = java.util.Objects.requireNonNull(name);
        this.demoIsolated = false;
        this.voicePlayer = new PhoneVoicePlayer(this, ref -> PlayerVoiceMessageClient.read(this.playerId, UUID.fromString(ref.messageId())));
        java.util.Arrays.fill(transferQueue, -1);
        playerItemAck = PlayerConversationClient.itemAck(playerId);
        var pendingSlots = PlayerConversationClient.pendingItemSlots(playerId);
        for (int i = 0; i < pendingSlots.size(); i++) transferQueue[i] = pendingSlots.get(i);
    }

    public boolean matchesMaid(String id) { return stableId != null && stableId.equals(id); }

    public void onMaidOuting(String text) {
        if (PhoneOverlay.isVisible()) playMaidMessageSound();
        messages.add(new ChatMessage(text, false, false, false, currentGameTime(), null, null));
    }
    public boolean matchesPlayer(UUID id) { return playerId != null && playerId.equals(id); }

    private void refreshPlayerMessages() {
        long ack = PlayerConversationClient.itemAck(playerId);
        if (ack != playerItemAck) { transferClearAll(); playerItemAck = ack; }
        var imageState = PlayerConversationClient.imageState(playerId);
        if (imageSending && imageState != PlayerConversationClient.SendState.SENDING) {
            if (imageState == PlayerConversationClient.SendState.IDLE && java.util.Objects.equals(selectedImageKey, submittedImageKey)
                    && java.util.Arrays.equals(selectedImageBytes, submittedImageBytes)) {
                selectedImageKey = null; selectedImageBytes = null;
            }
            imageSending = false;
        }
        var live = PlayerConversationClient.timeline(playerId);
        if (live != liveSnapshot) {
            var liveRows = live.stream()
                    .map(row -> new PlayerTimelineEntry(row.text(), row.voice(), row.image(), row.item())).toList();
            List<PlayerTimelineEntry> rows = liveRows;
            if (windowedPlayer) {
                var merged = new java.util.TreeMap<>(playerWindow);
                if (!playerWindow.isEmpty()) {
                    long start = playerWindow.firstKey(), end = playerWindow.lastKey();
                    for (var row : liveRows) {
                        long sequence = row.sequence();
                        if (sequence >= start && (sequence <= end || !timelineNewer)) merged.put(sequence, row);
                    }
                } else if (!timelineNewer) {
                    for (var row : liveRows) merged.put(row.sequence(), row);
                }
                rows = List.copyOf(merged.values());
            }
            liveSnapshot = live;
            mergedSnapshot = rows;
        }
        var rows = mergedSnapshot;
        if ((playerImageRead == null || playerImageRead.isDone()) && System.nanoTime() >= playerImageNext) {
            for (var row : rows) {
                var image = row.image();
                if (image == null || !playerImageRequested.add(image.messageId())) continue;
                String key = "player_" + image.messageId() + "_" + image.contentHash() + ".png";
                if (java.nio.file.Files.isRegularFile(PhotoLibrary.chatImageDir().resolve(key))) { playerImageKeys.put(image.messageId(), key); continue; }
                var mc = Minecraft.getInstance();
                var connection = mc.getConnection();
                playerImageNext = System.nanoTime() + 300_000_000L;
                playerImageRead = com.huhutalk.client.chat.PlayerImageMessageClient.read(playerId, image.messageId());
                var request = playerImageRead;
                request.whenComplete((bytes, error) -> mc.execute(() -> {
                    if (Minecraft.getInstance() != mc || mc.getConnection() != connection || playerImageRead != request) return;
                    if (error == null && playerImageRequested.contains(image.messageId())) {
                        String saved = PhotoLibrary.persistPlayerChatImage(image.messageId(), image.contentHash(), bytes);
                        if (saved != null) { playerImageKeys.put(image.messageId(), saved); playerRows = List.of(); PhoneOverlay.requestRedraw(); }
                        else playerImageRequested.remove(image.messageId());
                    } else playerImageRequested.remove(image.messageId());
                }));
                break;
            }
        }
        if (!rows.equals(playerRows)) {
            playerRows = rows;
            messages.clear();
            originals.clear();
            playerTextRows.clear();
            UUID local = Minecraft.getInstance().player == null ? null : Minecraft.getInstance().player.getUUID();
            for (var row : rows) {
                int start = messages.size();
                var text = row.text();
                var voice = row.voice();
                var image = row.image();
                var item = row.item();
                UUID sender = text != null ? text.sender() : voice != null ? voice.sender() : image != null ? image.sender() : item.sender();
                long timestamp = text != null ? text.timestampMillis() : voice != null ? voice.timestampMillis() : image != null ? image.createdAtMillis() : item.timestampMillis();
                long ticks = currentGameTime() - Math.max(0, (System.currentTimeMillis() - timestamp) / 50);
                VoiceMessageRef ref = voice == null ? null : new VoiceMessageRef(voice.messageId().toString(), voice.contentHash(), voice.byteSize(), voice.durationMillis(), "player");
                if (item != null) messages.add(new ChatMessage("", sender.equals(local), false, false, ticks, null, null, item.payload()));
                else if (image != null) {
                    if (!image.caption().isBlank()) messages.add(new ChatMessage(image.caption(), sender.equals(local), false, false, ticks, null, null));
                    String imageKey = playerImageKeys.getOrDefault(image.messageId(), "player_loading_" + image.messageId());
                    String sticker = image.kind() == com.huhutalk.common.chat.PlayerImageMessage.Kind.STICKER ? imageKey : null;
                    messages.add(new ChatMessage("", sender.equals(local), false, false, ticks, sticker, imageKey));
                } else if (text != null && text.postId() != null) {
                    messages.add(forwardedPost(text.postId(), sender.equals(local), ticks));
                } else {
                    var message = new ChatMessage(text == null ? "" : text.text(), sender.equals(local), false, false,
                            ticks, null, null, null, null, ref);
                    messages.add(message);
                    if (text != null) playerTextRows.put(message, text);
                }
                String name = sender.equals(local) && Minecraft.getInstance().player != null
                        ? Minecraft.getInstance().player.getGameProfile().getName() : maidName;
                var original = new Quote(row.id().toString(), row.sequence(), name, row.archiveText());
                for (int index = start; index < messages.size(); index++) originals.put(messages.get(index), original);
            }
            if (!windowedPlayer) scrollOffset = 0;
        }
        if (!inputActive) {
            String draft = PlayerConversationClient.draft(playerId);
            if (!currentInput.equals(draft)) { currentInput = draft; cursorIndex = Math.min(cursorIndex, draft.length()); }
        }
    }

    private final SpaceForwardBubble forwardBubbles = new SpaceForwardBubble();

    private static ChatMessage forwardedPost(UUID postId, boolean isPlayer, long gameTime) {
        return new ChatMessage("", isPlayer, false, false, gameTime,
                null, null, null, null, null, postId);
    }

    public void onForwardedPost(UUID postId, long gameTime) {
        messages.add(forwardedPost(postId, true, gameTime));
        scrollOffset = 0;
        PhoneOverlay.requestRedraw();
    }

    private void saveDraft(String text) {
        if (demoIsolated) return;
        if (playerId != null) {
            if (!PlayerConversationClient.draft(playerId).equals(text)) PlayerConversationClient.draft(playerId, text);
        }
        else ChatHistoryStorage.setDraft(stableId, text);
    }

    /**
     * 把一条历史 voice 合并进内存消息列表；按 messageId 去重。
     * 持久化由 VoiceMessageClient 收到 READY 时完成，这里绝不再次 append。
     */
    private void addVoiceFromHistory(ChatHistoryStorage.ChatMessageEntry entry) {
        VoiceMessageRef voice = entry.voice();
        if (voice == null) {
            return;
        }
        for (ChatMessage existing : messages) {
            if (existing.voice() != null
                    && voice.messageId().equals(existing.voice().messageId())) {
                return;
            }
        }
        messages.add(new ChatMessage(entry.text(), entry.isPlayer(), entry.isError(),
                entry.pending(), entry.gameTime(), null, null, null, entry.quote(), voice));
    }

    /**
     * 按 VoiceMessageClient.revision 合并尚未显示的 voice。生成 READY 即使在页面被覆盖时到达，
     * 返回本页的 onOpen 也会重新扫描并出现；同 messageId 不会重复添加。
     */
    private boolean refreshVoiceMessages() {
        if (demoIsolated || playerId != null) {
            return false;
        }
        int revision = VoiceMessageClient.revision();
        if (revision == lastVoiceRevision) {
            return false;
        }
        lastVoiceRevision = revision;
        boolean added = false;
        for (ChatHistoryStorage.ChatMessageEntry entry : ChatHistoryStorage.getMessages(stableId)) {
            if (entry.voice() == null) {
                continue;
            }
            int before = messages.size();
            addVoiceFromHistory(entry);
            if (messages.size() > before) {
                added = true;
            }
        }
        return added;
    }

    @Override
    public void onOpen() {
        pop.reset();
        if (groupTools != null) return;
        forwardBubbles.open();
        if (playerId != null) {
            if (windowedPlayer) PlayerConversationClient.openWindow(playerId, maidName);
            else PlayerConversationClient.open(playerId, maidName);
            currentInput = PlayerConversationClient.draft(playerId);
            cursorIndex = currentInput.length();
            refreshPlayerMessages();
        } else if (!demoIsolated && !historicalMaid && ConversationTimeline.available()) {
            requestTimeline(Direction.LATEST);
        }
        // 返回本页时从 0 开始：同一条语音重新打开不保留旧的暂停帧位置。
        voicePlayer.reset();
        lastVoiceRevision = -1;
        if (!historicalMaid && refreshVoiceMessages()) scrollOffset = 0;
        PhoneOverlay.requestRedraw();
    }

    @Override
    public void onClose() {
        ModernInk.release();
        endSideVoiceHold(true);
        forwardBubbles.close();
        dismissMaidDialing();
        goalControls.reset();
        if (groupTools != null) {
            cameraActive = false;
            cameraShot = null;
            selfieShotPending = false;
            selfieRequestSeq++;
            releaseGroupCameraTexture();
            return;
        }
        setBottomPanel(extPanelIcon, false);
        timeline.clear();
        heldMessage = null;
        if (playerId != null) { PlayerConversationClient.close(playerId); if (playerImageRead != null) playerImageRead.cancel(false); playerImageRequested.clear(); playerImageKeys.clear(); playerImageRead = null; playerRows = List.of(); }
        selfieRequestSeq++;
        selfieShotPending = false;
        voicePlayer.reset();
        // 只取消本页仍在按住录音的会话；已松手的识别/上传继续，不依赖本页继续存在。
        if (voiceActive) {
            stopVoice(true);
        }
    }

    /** 是否处于隔离演示模式（附属模组 HuhuTalk-Demo 用）。 */
    public boolean isDemoIsolated() {
        return demoIsolated;
    }

    /** 是否正在"断句逐条显示"（演示播放器据此决定何时喂下一条）。 */
    public boolean isSplitting() {
        return splitting;
    }

    public boolean isWaitingResponse() { return waitingResponse; }
    public void setWaitingResponse(boolean waiting) { this.waitingResponse = waiting; }

    /** 本地新增一条女仆发来的物品气泡（M→P）。历史持久化由网络接收端负责，这里只加到内存列表。 */
    public void onReceiveItemTransfer(com.huhutalk.phone.ItemTransfer.Payload payload) {
        if (payload == null) {
            return;
        }
        clearPending();
        scrollOffset = 0;
        messages.add(new ChatMessage("", false, false, false, currentGameTime(), null, null, payload));
    }

    /**
     * 女仆独立自拍图片消息：只追加女仆一侧的图片气泡（历史已由客户端接收端落盘）。
     * <p>
     * 自拍是独立消息，不是对玩家提问的聊天回复：绝不清输入/草稿、
     * 不改 {@code waitingResponse}/断句队列，也不触发玩家发图/识图路径。
     */
    public void onReceiveSelfieImage(String imageKey) {
        if (demoIsolated || imageKey == null || imageKey.isEmpty()) {
            return;
        }
        scrollOffset = 0;
        messages.add(new ChatMessage("", false, false, false, currentGameTime(), null, imageKey));
        playMaidMessageSound();
        PhoneOverlay.requestRedraw();
    }

    /**
     * 女仆自拍失败/不可用时的可翻译状态：只追加本地提示气泡，不落历史，
     * 不改输入/等待/断句状态，也不结束本轮聊天。
     */
    public void onSelfieNotice(String text) {
        if (demoIsolated || text == null || text.isEmpty()) {
            return;
        }
        scrollOffset = 0;
        messages.add(new ChatMessage(text, false, true, false, currentGameTime(), null, null));
        PhoneOverlay.requestRedraw();
    }

    /** 收到领取结果后，更新对应物品气泡的待领取数（0 = 已接收）。 */
    public void onItemClaimResult(String transferId, int newPending) {
        if (transferId == null) {
            return;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage m = messages.get(i);
            com.huhutalk.phone.ItemTransfer.Payload p = m.item();
            if (p != null && transferId.equals(p.transferId)) {
                messages.set(i, new ChatMessage("", false, false, false, m.gameTime(), null, null,
                        p.withPending(newPending), m.quote(), m.voice()));
                break;
            }
        }
    }

    /**
     * 是否处于相机界面。**取景中与已拍成都是相机**：两个状态的侧键语义、取景姿态都一样，
     * 只有"外观"和"显示什么"不同（见 {@link #cameraScreenTransparent()}）。
     */
    @Override
    public boolean isCameraMode() { return cameraActive; }

    /**
     * 只有<b>后摄取景中</b>才让手机体透明、机壳换成擦除版，好让游戏画面从取景框里透出来。
     * <p>
     * <b>前摄取景必须返回 false</b>：前摄的取景框由核心镜像画面覆盖，机身要实心、机壳用正常纹理，
     * 否则会露出擦除机壳；<b>已拍成（确认页）同样返回 false</b>，否则照片半透、世界穿过来。
     */
    @Override
    public boolean cameraScreenTransparent() { return cameraActive && cameraShot == null && !frontCamera && orientation == com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT; }

    /**
     * 前摄取景状态：<b>取景中</b>且切换到了前摄。
     * <p>已拍成（确认页）不算前摄取景 —— 那时手机该"放下"，用常规地图姿态看照片；
     * 后摄则恒为 false，行为与改造前一致。
     */
    @Override
    public boolean isRearLandscapeMode() { return cameraActive && cameraShot == null && !frontCamera && orientation == com.huhutalk.api.phone.camera.PhotoOrientation.LANDSCAPE; }

    @Override
    public boolean isSelfieMode() {
        return cameraActive && cameraShot == null && frontCamera;
    }

    /** 只有相机界面开着时才支持前/后摄切换（V 键与页内按钮据此生效）。 */
    @Override
    public boolean supportsCameraFacingSwitch() {
        return cameraActive;
    }

    /**
     * 切换前/后摄。<b>只在取景中可切</b>：确认页是"这张照片的处置"页面，不该换镜头；
     * 切换会作废任何在途的前摄抓图请求（避免旧照片在切换后才落屏）。
     */
    @Override
    public boolean supportsCameraOrientation() { return true; }

    @Override
    public com.huhutalk.api.phone.camera.PhotoOrientation cameraOrientation() { return orientation; }

    @Override
    public void cameraToggleOrientation() {
        if (!cameraActive || cameraShot != null) return;
        grip.turn(orientation);
        orientation = orientation.toggle();
        selfieRequestSeq++;
        selfieShotPending = false;
        SelfieCameraTarget.setOrientation(orientation);
        PhoneOverlay.requestRedraw();
    }

    @Override
    public void cameraToggleFacing() {
        if (!cameraActive || cameraShot != null) {
            return;
        }
        frontCamera = !frontCamera;
        selfieRequestSeq++;
        selfieShotPending = false;
        PhoneOverlay.requestRedraw();
    }

    /**
     * 前摄拍完后的确认页改用<b>常规地图式双手持握</b>（把手机放下看照片）；
     * 后摄流程保持抬到眼前的取景姿态，完全不变。
     */
    @Override
    public boolean cameraUseDefaultHoldPose() {
        return cameraShot != null && frontCamera;
    }

    /** 把最后一条"玩家发送"的消息标红"!"（消息入离线队列、尚未送达）。本地+落盘 */
    public void markLastSentPending() {
        if (demoIsolated) {
            return;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage m = messages.get(i);
            if (m.isPlayer()) {
                messages.set(i, new ChatMessage(m.text(), true, m.isError(), true, m.gameTime(), m.emote(),
                        m.image(), null, m.quote(), m.voice()));
                break;
            }
        }
        ChatHistoryStorage.markLastSentPending(stableId);
    }

    /** 清除所有未送达标记（女仆回复到达即视为送达）。本地+落盘 */
    public void clearPending() {
        // 隔离演示页不碰真实会话的落盘状态（否则会清掉真实聊天里的未送达"!"）
        if (demoIsolated) {
            this.pendingImageKey = null;
            return;
        }
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage m = messages.get(i);
            if (m.pending()) {
                messages.set(i, new ChatMessage(m.text(), m.isPlayer(), m.isError(), false, m.gameTime(), m.emote(),
                        m.image(), null, m.quote(), m.voice()));
            }
        }
        ChatHistoryStorage.clearPending(stableId);
        // 图片识图等待态：回复/送达到达即视为图片已被女仆看到
        this.pendingImageKey = null;
    }

    /** 消息入离线队列：停止"输入中"并标红"!"（不显示提示文字） */
    public void onQueued() {
        if (demoIsolated) {
            return;
        }
        this.waitingResponse = false;
        // 入离线队列 → 女仆未响应，中断任何断句显示
        this.splitting = false;
        this.splitQueue.clear();
        this.splitIndex = 0;
        this.pendingReplyQuote = null;
        PENDING_SPLIT.remove(this);
        markLastSentPending();
    }

    public String getStableId() { return stableId; }
    public String getCurrentInputText() { return currentInput; }
    public int getCursorIndex() { return cursorIndex; }

    public void setCursorIndex(int idx) {
        this.cursorIndex = Math.max(0, Math.min(currentInput.length(), idx));
    }

    public void onInputChanged(String text) {
        this.currentInput = text;
        this.cursorIndex = Math.min(this.cursorIndex, text.length());
        ensureCursorVisible();
        if (!demoIsolated) {
            saveDraft(text);
        }
    }

    public void onInputFinished(String text, boolean send) {
        this.inputActive = false;
        this.currentInput = text;
        if (send) {
            routeChatSend();
        } else if (!demoIsolated) {
            saveDraft(text);
        }
    }

    public void onInputClosed() {
        this.inputActive = false;
    }

    public void onPageHide() {
        // 隔离演示页不写草稿（它的输入框不参与真实会话）
        if (!demoIsolated) {
            saveDraft(currentInput);
        }
        if (voiceActive) {
            stopVoice(true);
        }
    }

    // ==================== 隔离演示模式 API（供附属模组 HuhuTalk-Demo 调用） ====================
    /*
     * 全部只在 demoIsolated 页上生效：普通聊天页调用它们会直接返回，
     * 避免"注入了内存消息却没有落盘"这种半状态把真实会话搞乱。
     *
     * 女仆文本刻意不走这里，而是复用公开的 onReceiveMessage()：断句拆分、打字节奏、
     * 头像 1/4/7 合并、时间标签、接收音全部是原始逻辑，演示出来的动画与真实收到回复逐帧一致。
     */

    /** 清空演示页的全部消息并复位断句/等待状态（重播前调用）。 */
    public void demoClearMessages() {
        if (!demoIsolated) {
            return;
        }
        messages.clear();
        splitQueue.clear();
        splitSchedule.clear();
        splitIndex = 0;
        splitting = false;
        pendingReplyQuote = null;
        pendingEmoteReplies.clear();
        waitingResponse = false;
        scrollOffset = 0;
        transferClearAll();
    }

    void loadDemoHistory(DemoSpacePages owner, com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation conversation) {
        if (!demoIsolated) throw new IllegalStateException("Demo history requires an isolated chat");
        demoOwner = owner;
        demoLocalActor = conversation.localActorId();
        demoPeerActor = conversation.peerActorId();
        demoClearMessages();
        long now = System.currentTimeMillis(), game = currentGameTime();
        for (var m : conversation.messages()) {
            boolean own = m.authorId().equals(demoLocalActor);
            long ticks = game - Math.max(0, (now - m.createdAtMillis()) / 50);
            switch (m.type()) {
                case TEXT -> messages.add(new ChatMessage(m.content(), own, false, false, ticks, null, null));
                case EMOTE -> messages.add(new ChatMessage("", own, false, false, ticks, m.content(), null));
                case IMAGE -> messages.add(new ChatMessage("", own, false, false, ticks, null, m.content()));
                case FILE -> messages.add(new ChatMessage("", own, false, false, ticks, null, null,
                        m.item()));
            }
        }
        scrollOffset = 0;
    }

    /** 演示：注入一条"玩家发送"的文本气泡（右侧）。 */
    public void demoAddPlayerText(String text) {
        if (!demoIsolated || text == null || text.isBlank()) {
            return;
        }
        messages.add(new ChatMessage(text, true, false, false, currentGameTime(), null, null));
        scrollOffset = 0;
    }

    /** 演示：注入一条玩家侧图片气泡（imageKey = 图库文件名 / chat_images 文件名 / captured id）。 */
    public void demoAddPlayerImage(String imageKey) {
        if (!demoIsolated || imageKey == null || imageKey.isEmpty()) {
            return;
        }
        messages.add(new ChatMessage("", true, false, false, currentGameTime(), null, imageKey));
        scrollOffset = 0;
    }

    /** 演示：注入一条玩家侧表情气泡。 */
    public void demoAddPlayerEmote(String emoteRl) {
        demoAddEmote(emoteRl, true);
    }

    /** 演示：注入一条女仆侧表情气泡。 */
    public void demoAddMaidEmote(String emoteRl) {
        demoAddEmote(emoteRl, false);
    }

    private void demoAddEmote(String emoteRl, boolean isPlayer) {
        if (!demoIsolated || emoteRl == null || emoteRl.isEmpty()) {
            return;
        }
        messages.add(new ChatMessage("", isPlayer, false, false, currentGameTime(), emoteRl, null));
        scrollOffset = 0;
    }

    /** 演示：注入一条女仆发来的文件气泡（M→P）。演示页里点击不会去领取。 */
    public void demoAddMaidItem(com.huhutalk.phone.ItemTransfer.Payload payload) {
        if (!demoIsolated || payload == null) {
            return;
        }
        messages.add(new ChatMessage("", false, false, false, currentGameTime(), null, null, payload));
        scrollOffset = 0;
    }

    /** 演示：注入一条玩家发出的文件气泡（P→M，右侧）。 */
    public void demoAddPlayerItem(com.huhutalk.phone.ItemTransfer.Payload payload) {
        if (!demoIsolated || payload == null) {
            return;
        }
        messages.add(new ChatMessage("", true, false, false, currentGameTime(), null, null, payload));
        scrollOffset = 0;
    }

    // ==================== 语音（按住说话 / F 快捷键） ====================

    /** 开始录音（按住说话）。未配置 STT、已有语音会话或已在录音时不会重复开启。 */
    public void startVoice(VoiceSource source) {
        if (demoIsolated) {
            return; // 演示页不录音（转文字会走真实发送）
        }
        if (voiceActive) return;
        if (playerId != null) {
            var state = PlayerConversationClient.voiceState(playerId);
            if (state == PlayerConversationClient.VoiceState.PROCESSING || state == PlayerConversationClient.VoiceState.SENDING) return;
            if (state == PlayerConversationClient.VoiceState.FAILED && PlayerConversationClient.voiceRetryable(playerId)) {
                PlayerConversationClient.uploadVoice(playerId);
                PhoneOverlay.requestRedraw();
                return;
            }
            voicePlayer.reset();
            HuhuTalkSounds.playVoiceHold();
            PlayerConversationClient.record(playerId);
            voiceActive = PlayerConversationClient.voiceState(playerId) == PlayerConversationClient.VoiceState.RECORDING;
            voiceSource = source;
            PhoneOverlay.requestRedraw();
            return;
        }
        if (VoiceInput.isBusy()) {
            notifyVoice("gui.huhutalk.chat.voice_processing");
            return;
        }
        // 录音前停止本页语音播放，避免把扬声器声音重新录进去。
        voicePlayer.reset();
        // 按键音：点击说话键 / 按住快捷语音输入键的即时反馈（不受 DND 影响）
        HuhuTalkSounds.playVoiceHold();
        if (!VoiceInput.isConfigured()) {
            notifyVoice("gui.huhutalk.chat.voice_not_configured");
            return;
        }
        if (!VoiceInput.supportsOriginalAudio()) {
            // PLAYER2 远端录音拿不到本地 WAV：明确提示后保留原文字识别功能。
            notifyVoice("gui.huhutalk.chat.voice_remote_no_audio");
            if (VoiceInput.start(this::sendText)) {
                voiceActive = true;
                voiceSource = source;
                voiceFeedbackKey = null;
            }
            return;
        }
        if (VoiceInput.startMessage(stableId, voiceListener)) {
            voiceActive = true;
            voiceSource = source;
            voiceFeedbackKey = null;
        }
    }

    /** 停止录音并发送识别文字/原声。cancel=true 丢弃本次结果（右键取消）。 */
    public void stopVoice(boolean cancel) {
        if (playerId != null) {
            if (!voiceActive) return;
            voiceActive = false;
            if (cancel) PlayerConversationClient.cancelVoice(playerId);
            else PlayerConversationClient.finishRecording(playerId);
            PhoneOverlay.requestRedraw();
            return;
        }
        if (!voiceActive && !VoiceInput.isRecording()) return;
        voiceActive = false;
        VoiceInput.stop(cancel);
    }

    /** 右键取消：停止录音并丢弃结果 */
    public void cancelVoice() {
        stopVoice(true);
    }

    public void releaseQuickVoice() {
        if (voiceActive && voiceSource == VoiceSource.KEY) stopVoice(false);
    }

    /** 是否正在录音（供 PhoneOverlay 在右键时拦截为取消） */
    public boolean isVoiceRecording() {
        return voiceActive && (playerId != null
                ? PlayerConversationClient.voiceState(playerId) == PlayerConversationClient.VoiceState.RECORDING
                : VoiceInput.isRecording());
    }

    /** 固定本地化提示，不携带请求/凭据/服务端错误原文。 */
    private void notifyVoice(String key) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal(PhoneText.tr(key)));
        }
        PhoneOverlay.requestRedraw();
    }

    /** 把一段文字作为"玩家发送"的消息加入聊天并发送给当前女仆（语音转文字结果走这里） */
    private void sendText(String text) {
        if (demoIsolated || text == null || text.isBlank()) return;
        // 保险：若上一条回复还在逐条读条，先一口气列完，再发本条
        flushPendingSplitting();
        messages.add(new ChatMessage(text, true, false, false, currentGameTime(), null, null));
        ChatHistoryStorage.appendMessage(stableId, text, true, false);
        ChatHistoryStorage.setDraft(stableId, "");
        PacketDistributor.sendToServer(new C2SMaidChatPacket(stableId, text,
                HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled()));
        this.waitingResponse = true;
        scrollOffset = 0;
    }

    public void onReceiveMessage(String text, boolean isError) {
        onReceiveMessage(text, isError, null, null);
    }

    /**
     * 收到女仆回复。
     *
     * @param emote 可选的表情附件（ResourceLocation 字符串，null/空=无）。有附件时，表情作为本次回复的
     *              附件在同一时刻分组尾部显示。
     */
    public void onReceiveMessage(String text, boolean isError, String emote) {
        onReceiveMessage(text, isError, emote, null);
    }

    /**
     * 收到女仆回复（带可选只读引用）。
     *
     * @param quote 只挂在本条回复的第一条断句气泡上；尾表情和后续断句都不带引用。
     */
    public void onReceiveMessage(String text, boolean isError, String emote, PhoneMessageQuote quote) {
        onReceiveMessage(text, isError, emote, quote, null);
    }

    public void onReceiveMessage(String text, boolean isError, String emote, PhoneMessageQuote quote, Quote original) {
        if (!isError) {
            onReceiveUnits(ChatReplyUnits.legacy(text, emote), quote, original);
            return;
        }
        flushPendingSplitting();
        clearPending();
        scrollOffset = 0;
        HuhuTalkSounds.playSendFail();
        messages.add(new ChatMessage(text, false, true, false, currentGameTime(), null, null));
        waitingResponse = false;
    }

    public void onReceiveUnits(List<ChatReplyUnits.Unit> units, PhoneMessageQuote quote, Quote original) {
        if (units.isEmpty()) return;
        flushPendingSplitting();
        clearPending();
        scrollOffset = 0;
        splitIndex = 0;
        splitDoneNotified = false;
        splitGameTime = currentGameTime();
        pendingReplyQuote = quote;
        pendingReplyOriginal = original;
        splitQueue.clear();
        splitQueue.addAll(units);
        if (!HuhuTalkClientSettings.isMessageAnimationEnabled() || units.size() == 1) {
            playMaidMessageSound();
            while (splitIndex < splitQueue.size()) appendSplitSegment();
            splitQueue.clear();
            waitingResponse = false;
            pendingReplyQuote = null;
            notifySplitDone();
            return;
        }
        splitSchedule.clear();
        splitSchedule.addAll(typingSchedule(units.stream().map(unit -> unit.isText() ? unit.value() : "").toList(),
                System.currentTimeMillis()));
        splitting = true;
        waitingResponse = true;
        PENDING_SPLIT.add(this);
    }

    // ==================== 断句显示的推进（与页面栈解耦） ====================

    /**
     * 正在进行「断句逐条显示」的聊天页。
     *
     * <h2>为什么需要这份登记表</h2>
     * 逐条显示必须由<b>真实时间</b>推进（见 {@link #advanceSplitting()}）。原来只有两个推进点：
     * 本页 {@code render()}（要求这一页正在被画）和 {@code ClientCacheEvents.onClientTick}
     * 里那句 {@code getCurrentPage() instanceof ChatPage}（要求这一页<b>正好是栈顶</b>）。
     * 于是玩家在"等回复"期间切到别的页面、或把手机收起来时，推进就停了：
     * 短句不落屏、{@code waitingResponse} 一直为真、{@code C2SPhoneTypingDonePacket} 迟迟不发，
     * 服务端只能等 30s 兜底关窗 —— 表现就是"回复没出来，退出再进才刷出来"，
     * 以及"女仆一直举着手机不放"。
     * <p>
     * 所以改成：谁开了断句谁登记，客户端 tick 遍历登记表推进，<b>与页面栈无关</b>。
     * 用 {@link WeakHashMap} 兜底：万一某页既没播完也没被回收，也不会永久占着引用。
     * <p>
     * <b>线程</b>：写入（收包 {@code enqueueWork}）、推进（tick / render）都在客户端主线程，无需同步。
     */
    private static final Set<ChatPage> PENDING_SPLIT =
            Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * 客户端每 tick 推进<b>所有</b>尚未播完断句的聊天页（由 {@code ClientCacheEvents.onClientTick} 调用）。
     * <p>与"当前页是谁"无关，所以玩家切页/收起手机都不会让逐条显示停摆。
     */
    public static void tickAllSplitting() {
        if (PENDING_SPLIT.isEmpty()) {
            return;
        }
        // 遍历副本：advanceSplitting 播完时会把自己从登记表里摘掉
        for (ChatPage page : List.copyOf(PENDING_SPLIT)) {
            page.advanceSplitting();
        }
    }

    /** 退出世界时清空登记表（页面实例随世界一起作废）。 */
    public static void clearPendingSplits() {
        PENDING_SPLIT.clear();
    }

    /**
     * 按绝对时间推进断句显示：把所有"应落屏时间已到"的短句补上。
     * <p>
     * 幂等且与调用频率无关——既由渲染每帧调用（手机打开时最跟手），
     * 也由客户端每 tick 调用（手机收起 / 切到别的页面时仍按真实时间推进）。
     * 全部短句与尾随表情落屏后，回执服务端关闭手机来源窗口，动画进入放下段。
     */
    public void advanceSplitting() {
        if (!splitting) {
            // 已经播完（或从未开始）：顺手摘掉登记，避免登记表残留
            PENDING_SPLIT.remove(this);
            return;
        }
        if (!HuhuTalkClientSettings.isMessageAnimationEnabled()) {
            flushPendingSplitting();
            return;
        }
        long now = System.currentTimeMillis();
        while (splitIndex < splitQueue.size() && now >= splitSchedule.get(splitIndex)) {
            if (splitIndex == 0) playMaidMessageSound();
            appendSplitSegment();
        }
        if (splitIndex >= splitQueue.size()) {
            splitting = false;
            waitingResponse = false;
            pendingReplyQuote = null;
            PENDING_SPLIT.remove(this);
            notifySplitDone();
        }
    }

    /**
     * 追加下一条待显示断句（推进/立刻完成两条路径共用）。
     * 只有第一条断句携带本次回复的引用；尾表情不经过这里，因此永远无引用。
     */
    private void appendSplitSegment() {
        int index = splitIndex;
        PhoneMessageQuote quote = index == 0 ? pendingReplyQuote : null;
        var unit = splitQueue.get(index);
        addOriginal(new ChatMessage(unit.isText() ? unit.value() : "", false, false, false, splitGameTime,
                unit.isText() ? null : unit.value(), null, null, quote), pendingReplyOriginal);
        splitIndex++;
        if (index == 0) {
            pendingReplyQuote = null;
        }
    }

    /**
     * 回执服务端：「这条回复已经播完」→ 关闭手机来源窗口 → 动画放下手机。
     *
     * <h2>⚠ 每一条回复路径都必须走到这里</h2>
     * 服务端只有收到这个回执（{@link C2SPhoneTypingDonePacket}）才会提前关窗；
     * 漏掉的路径只能等 {@code PhoneChatSourceController.WINDOW_TICKS}（30 秒）兜底，
     * 表现就是<b>女仆一直举着手机不放</b>。曾经漏掉的是"整段单句 + 无表情"那条分支
     * （回复里一个标点都没有时走它），所以这里收成一个入口，三条路径共用。
     *
     * <p>幂等（{@link #splitDoneNotified}）；隔离演示页不发包——服务端从未为它开过窗口。
     */
    private void notifySplitDone() {
        if (splitDoneNotified) {
            return;
        }
        splitDoneNotified = true;
        if (!demoIsolated) {
            PacketDistributor.sendToServer(new C2SPhoneTypingDonePacket(stableId));
        }
    }

    static List<String> messageSegments(String text) {
        if (!HuhuTalkClientSettings.isMessageAnimationEnabled()) return List.of(text);
        var segments = MessageSplitter.split(text);
        return segments.size() > 1 ? segments : List.of(text);
    }

    static List<Long> typingSchedule(List<String> segments, long start) {
        var schedule = new ArrayList<Long>(segments.size());
        for (String segment : segments) {
            start += typingMillis(segment);
            schedule.add(start);
        }
        return schedule;
    }

    /** 按字数计费的单句打字耗时：字数 × 设置里的「每字耗时」，封顶设置里的「单句上限」。 */
    private static long typingMillis(String segment) {
        int len = segment == null ? 0 : segment.length();
        return Math.min(len * HuhuTalkClientSettings.getCharTypingMs(), HuhuTalkClientSettings.getMaxTypingMs());
    }

    /**
     * 立即结束当前"断句逐条显示"状态，把尚未排完的剩余短句与待显示表情一口气全部列出。
     * 用于玩家在回复仍逐条播放时抢先发送下一条：先落定本条，再进入下一条的推理。
     */
    private void flushPendingSplitting() {
        if (!splitting) {
            return;
        }
        // 剩余未显示短句全部追加（共享同一分组时间）
        while (splitIndex < splitQueue.size()) {
            appendSplitSegment();
        }
        // 复位断句状态，解除"对方正在输入…"
        splitting = false;
        waitingResponse = false;
        pendingReplyQuote = null;
        splitQueue.clear();
        splitSchedule.clear();
        splitIndex = 0;
        PENDING_SPLIT.remove(this);
        // 内容已全部落屏（玩家抢先发了下一条）：同样回执服务端关闭窗口，动画才能放下手机
        notifySplitDone();
    }

    // ==================== P→M 传文件：队列访问（供 FileTransferPage 使用） ====================

    /** 是否还有待随消息发送的物品（有则底栏"+"角标显示粉点）。 */
    public boolean hasPendingTransfers() {
        for (int s : transferQueue) {
            if (s >= 0) return true;
        }
        return false;
    }

    /** 待发送物品文件数。 */
    public int transferCount() {
        int c = 0;
        for (int s : transferQueue) {
            if (s >= 0) c++;
        }
        return c;
    }

    /** 某发送格引用的"我的背包"源槽位（-1=空）。 */
    public int transferSlot(int cell) {
        if (cell < 0 || cell >= TRANSFER_CELLS) return -1;
        return transferQueue[cell];
    }

    /** 某个背包源槽位是否已在队列中被占用（避免同一格重复发两次）。 */
    public boolean transferSourceUsed(int srcSlot) {
        for (int s : transferQueue) {
            if (s == srcSlot) return true;
        }
        return false;
    }

    /** 把某背包源槽位放入指定发送格。若该源已在队列或格子越界则不放入。 */
    public boolean isPlayerTransfer() { return playerId != null; }
    private boolean transferLocked() { return playerId != null && PlayerConversationClient.itemLocked(playerId); }

    public boolean transferSet(int cell, int srcSlot) {
        if (transferLocked()) return false;
        if (cell < 0 || cell >= TRANSFER_CELLS) return false;
        if (transferSourceUsed(srcSlot)) return false;
        transferQueue[cell] = srcSlot;
        return true;
    }

    /** 把某背包源槽位放进队列的第一个空格。该源已在队列或队列满则失败。 */
    public boolean transferAdd(int srcSlot) {
        if (transferLocked()) return false;
        if (transferSourceUsed(srcSlot)) return false;
        for (int i = 0; i < TRANSFER_CELLS; i++) {
            if (transferQueue[i] < 0) {
                transferQueue[i] = srcSlot;
                return true;
            }
        }
        return false;
    }

    /** 移除某发送格。 */
    public void transferRemove(int cell) {
        if (transferLocked()) return;
        if (cell >= 0 && cell < TRANSFER_CELLS) {
            transferQueue[cell] = -1;
        }
    }

    /** 发送成功后清空整条队列。 */
    public void transferClearAll() {
        for (int i = 0; i < TRANSFER_CELLS; i++) {
            transferQueue[i] = -1;
        }
    }

    // ==================== 发送：普通文字 / 图片 / 带物品 ====================

    /** 中央分发：文字 / 图片 / 带物品三条发送路径择一。隔离演示页一律不发（不碰 LLM）。 */
    private void routeChatSend() {
        if (draftQuote() != null && (hasPendingTransfers() || transferLocked() || selectedImageKey != null)) {
            messages.add(new ChatMessage(ConversationArchivePage.tr("text_only"), false, true, false,
                    currentGameTime(), null, null));
            PhoneOverlay.requestRedraw();
            return;
        }
        if (playerId != null) {
            saveDraft(currentInput);
            if (hasPendingTransfers() || transferLocked()) {
                var slots = new java.util.ArrayList<Integer>();
                for (int slot : transferQueue) if (slot >= 0) slots.add(slot);
                PlayerConversationClient.sendItems(playerId, slots);
            } else if (selectedImageKey != null) {
                byte[] bytes = selectedImageBytes != null ? selectedImageBytes : PhotoLibrary.readBytes(selectedImageKey);
                byte[] scaled = PhotoLibrary.downscalePng(bytes, 512);
                submittedImageKey = selectedImageKey; submittedImageBytes = selectedImageBytes;
                PlayerConversationClient.sendImage(playerId, currentInput, scaled);
                imageSending = PlayerConversationClient.imageState(playerId) == PlayerConversationClient.SendState.SENDING;
            } else {
                PlayerConversationClient.send(playerId);
                if (timelineNewer && PlayerConversationClient.sendState(playerId) == PlayerConversationClient.SendState.SENDING) {
                    requestTimeline(Direction.LATEST);
                }
            }
            return;
        }
        if (demoIsolated) {
            return;
        }
        boolean hasItems = hasPendingTransfers();
        boolean hasImg = selectedImageKey != null;
        boolean hasText = !currentInput.isBlank();
        if (!hasText && !hasImg && !hasItems) {
            return;
        }
        if (hasItems) {
            // 有物品随消息：走 ack 流（整条成功后女仆才收到），物品优先于图片附件
            trySendWithItems();
            return;
        }
        if (hasImg) {
            sendImageChat();
            return;
        }
        sendCurrentMessage();
    }

    /**
     * 发送"文字 + 队列里的物品"（P→M，随消息发给女仆）。
     * 文字可以为空（仅发物品）。发送后本地不立即提交，等服务端 ack 决定成/败。
     */
    private void trySendWithItems() {
        if (itemSendAwait) {
            return; // 上一条还在等确认，先忽略
        }
        String text = currentInput;
        // 记录待确认文字（空则只发物品）
        pendingItemText = text == null ? "" : text;
        List<Integer> slots = new ArrayList<>();
        for (int s : transferQueue) {
            if (s >= 0) slots.add(s);
        }
        if (slots.isEmpty()) {
            return; // 无物品也不该走这里
        }
        if (!pendingItemText.isBlank()) {
            flushPendingSplitting();
        }
        // 本地不提交文字，先清输入框等待确认
        currentInput = "";
        cursorIndex = 0;
        inputScrollOffset = 0;
        ChatHistoryStorage.setDraft(stableId, "");
        itemSendAwait = true;
        PacketDistributor.sendToServer(new C2SMaidChatWithItemsPacket(stableId, pendingItemText, slots,
                HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled()));
    }

    /**
     * 服务端确认成功：整条已发给女仆。补上玩家的文字气泡、清空物品队列、进入"对方正在输入…"。
     * 历史落盘由网络处理端负责（含不在当前页的情况），这里只更新内存视图。
     */
    public void onItemSendAccepted() {
        onItemSendAccepted(null);
    }

    /**
     * 服务端确认成功：整条已发给女仆。补上玩家的文字气泡与<b>玩家侧文件气泡</b>、
     * 清空物品队列、进入"对方正在输入…"。
     * 历史落盘由网络处理端负责（含不在当前页的情况），这里只更新内存视图。
     *
     * @param sentItems 实际发出去的物品（服务端 ack 带回的预览；null = 无预览可用）
     */
    public void onItemSendAccepted(com.huhutalk.phone.ItemTransfer.Payload sentItems) {
        String text = pendingItemText;
        itemSendAwait = false;
        pendingItemText = "";
        transferClearAll();
        scrollOffset = 0;
        if (text != null && !text.isBlank()) {
            messages.add(new ChatMessage(text, true, false, false, currentGameTime(), null, null));
            waitingResponse = true;
        }
        if (sentItems != null) {
            // 与女仆侧的 M→P 文件气泡对称：玩家自己发出去的文件也留一条气泡（右侧）
            messages.add(new ChatMessage("", true, false, false, currentGameTime(), null, null, sentItems));
        }
    }

    /**
     * 服务端确认失败（放不下/不在线等）：整条未发送。还原文字到输入框、保留物品队列、提示原因。
     *
     * @param message 未加提示前缀的原因（模组自有系统字段，已由调用方 {@code PhoneText.system} 解析）。
     *                本方法内部补本地化「提示」前缀与空值默认，保持原公开方法调用约定；调用者无需改变。
     */
    public void onItemSendRejected(String message) {
        String text = pendingItemText;
        itemSendAwait = false;
        pendingItemText = "";
        // 还原文字
        if (text != null && !text.isBlank()) {
            currentInput = text;
            cursorIndex = currentInput.length();
            ChatHistoryStorage.setDraft(stableId, text);
        }
        // 队列保留（粉点还在，可稍后再发）
        String notice = message == null || message.isEmpty()
                ? PhoneText.tr("gui.huhutalk.chat.item_send_failed") : message;
        messages.add(new ChatMessage(PhoneText.tr("gui.huhutalk.chat.notice", notice),
                false, true, false, currentGameTime(), null, null));
    }

    private void sendCurrentMessage() {
        if (currentInput.isBlank()) return;
        String text = currentInput;
        if (maidDraftQuote == null && goalControls.typed(text)) {
            ChatHistoryStorage.setDraft(stableId, "");
            currentInput = "";
            cursorIndex = 0;
            inputScrollOffset = 0;
            PhoneOverlay.requestRedraw();
            return;
        }
        // 保险：若上一条回复还在逐条读条，先一口气列完，再发本条
        flushPendingSplitting();
        var bubble = new ChatMessage(text, true, false, false, currentGameTime(), null, null);
        messages.add(bubble);
        if (maidDraftQuote != null) sentQuotes.put(bubble, maidDraftQuote);
        var connection = Minecraft.getInstance().getConnection();
        UUID requestId = connection != null && net.neoforged.neoforge.network.registration.NetworkRegistry.hasChannel(
                connection, ConversationTimelinePayloads.MaidSent.TYPE.id()) ? UUID.randomUUID() : null;
        latestMaidTextRequest = requestId;
        if (requestId != null) pendingMaidSends.put(requestId, bubble);
        ChatHistoryStorage.appendMessage(stableId, text, null, null, true, false, null, null, requestId);
        ChatHistoryStorage.setDraft(stableId, "");
        PacketDistributor.sendToServer(new C2SMaidChatPacket(stableId, text,
                HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled(),
                maidDraftQuote == null ? null : maidDraftQuote.id(), requestId));
        if (timelineNewer) requestTimeline(Direction.LATEST);
        maidDraftQuote = null;
        this.waitingResponse = true; // 进入"对方正在输入…"状态
        currentInput = "";
        cursorIndex = 0;
        inputScrollOffset = 0;
        scrollOffset = 0; // 发送后回到最新消息，确保新消息可见
    }

    // ==================== 布局常量 ====================

    private int phoneW() { return PhoneOverlay.getPhoneWidth(); }
    private int phoneH() { return PhoneOverlay.getPhoneHeight(); }

    /** 全局字体倍率 */
    private static float uiScale() { return PhoneText.scale(1.0f); }
    /** 缩放后默认字体的行高 */
    static int lh() { return Math.max(1, (int) (Minecraft.getInstance().font.lineHeight * PhoneText.scale(1.0f))); }
    /** 顶部导航栏高度：随字体倍率缩放 */
    static boolean modern() { return HuhuTalkClientSettings.isModernChat(); }

    static int avatarSize() {
        return modern() ? Math.clamp(PhoneText.px(20), 14, 24) : AVATAR;
    }

    private static int avatarEdge() { return modern() ? Math.clamp(PhoneText.px(9), 5, 12) : 2; }

    static int messageInset() {
        return modern() ? avatarSize() + avatarEdge() + Math.min(8, PhoneText.px(6)) : AVATAR + MARGIN;
    }

    private static int textPadX() { return PhoneText.px(modern() ? 8 : 4); }
    static int textPadY() { return PhoneText.px(modern() ? 5 : 2); }

    public static void drawStatusDetails(GuiGraphics g, int x, int y, int w, int h, String time,
                                         int first, int second, int third) {
        Font font = Minecraft.getInstance().font;
        float scale = PhoneText.scale(.83f);
        int ink = 0xFFFFFFFF;
        int cy = y + h / 2;
        ModernInk.draw(g, font, time, x + PhoneText.px(14), cy - PhoneText.height(font, scale) / 2f, ink, scale);
        int right = x + w;
        int battery = right - 18 - PhoneText.px(15);
        int bh = PhoneText.px(6), bw = PhoneText.px(12), top = cy - bh / 2;
        PhoneShapes.fillRoundedRect(g, battery, top, bw, bh, 2, ink);
        g.fill(battery + bw, top + bh / 3, battery + bw + 1, top + bh - bh / 3, ink);
        g.fill(battery + 1, top + 1, battery + bw - 1, top + bh - 1, 0xFF000000);
        g.fill(battery + 2, top + 2, battery + bw - 2, top + bh - 2, 0xFF34946D);
        for (int i = 0; i < 3; i++) {
            int color = i == 0 ? first : i == 1 ? second : third;
            int left = battery - PhoneText.px(7 + i * 3);
            g.fill(left, cy + bh / 2 - PhoneText.px(6 - i * 2), left + PhoneText.px(2), cy + bh / 2,
                    color == 0xFF00FF00 ? ink : color == 0xFFFFFF00 ? 0xFFB57410 : color);
        }
        // Match the overlay's existing rightmost 14-unit close target.
        if (!ModernInk.icon(g, 8, right - 8, cy, Math.min(10, h - 2), ink))
            PhoneText.drawCenteredIn(g, font, "×", right - 14, y, 12, h, ink, scale);
    }

    public static void drawModernNav(GuiGraphics g, Font font, int x, int y, int w, int h,
                              String title, String status, int portraitSpace, int actionWidth) {
        int center = y + h / 2;
        int accent = (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFAA365C : com.huhutalk.client.theme.ThemeManager.getActive().accent());
        g.fill(x, y, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFFFFCFD));
        g.fill(x, y + h - 1, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        float icon = Math.min(16, PhoneText.px(13));
        int back = x + Math.min(15, PhoneText.px(12));
        if (!ModernInk.icon(g, 5, back, center, icon, accent))
            PhoneText.drawCenteredIn(g, font, "←", x, y, 2 * (back - x), h, accent, uiScale());
        if (actionWidth > 0) {
            int gear = x + w - actionWidth / 2;
            if (!ModernInk.icon(g, 6, gear, center, icon, accent))
                PhoneText.drawCenteredIn(g, font, "⚙", x + w - actionWidth, y, actionWidth, h, accent, uiScale());
        }
        int left = x + PhoneText.px(27) + portraitSpace;
        int available = Math.max(1, x + w - actionWidth - 4 - left);
        float main = PhoneText.scale(1.12f);
        float small = PhoneText.scale(.76f);
        int titleH = PhoneText.height(font, main);
        int subH = status.isBlank() ? 0 : PhoneText.height(font, small) + PhoneText.px(2);
        int top = center - (titleH + subH) / 2;
        ModernInk.draw(g, font, PhoneText.truncate(font, title, available, main), left, top, 0xFF382635, main);
        if (subH != 0) ModernInk.draw(g, font, PhoneText.truncate(font, status, available, small),
                left, top + titleH + PhoneText.px(2), 0xFF806876, small);
    }

    static int modernNavHeight() {
        return Math.max(avatarSize() + PhoneText.px(12), lh() + PhoneText.px(20));
    }

    private int navH() { return modern() && !cameraActive ? modernNavHeight() : lh() + PhoneText.px(8); }

    private static int bottomGap() { return modern() ? PhoneText.px(10) : 4; }

    // The same advance is used for measuring, scrolling, focus, painting and picking.
    private int gapBefore(int index) {
        if (!modern()) return 4;
        if (index == 0) return bottomGap();
        var previous = messages.get(index - 1);
        var current = messages.get(index);
        return PhoneText.px(previous.isPlayer() == current.isPlayer()
                && previous.gameTime() == current.gameTime() ? 5 : 8);
    }

    /** 当前客户端世界游戏时间（tick）。无世界时返回 0 */
    private static long currentGameTime() {
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        return level != null ? level.getGameTime() : 0L;
    }

    /** 多久以前（复用车万女仆 HistoryChatWidget 的换算：24000 tick/天、1000 tick/小时） */
    private static String formatGameTime(long gameTime) {
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return "";
        long diff = level.getGameTime() - gameTime;
        if (diff < 0) return "";
        long days = diff / 24000L;
        long hours = (diff % 24000L) / 1000L;
        if (days > 0) return PhoneText.tr("gui.huhutalk.chat.time.days_ago", days);
        if (hours > 0) return PhoneText.tr("gui.huhutalk.chat.time.hours_ago", hours);
        return PhoneText.tr("gui.huhutalk.chat.time.just_now");
    }

    /** 气泡上方时间标签的高度（0.5 倍字号 + 间距） */
    private static int timeH() {
        if (modern()) return PhoneText.px(17);
        return (int) (Minecraft.getInstance().font.lineHeight * PhoneText.scale(0.5f)) + PhoneText.px(2);
    }

    // ==================== 输入区 / 拓展栏布局（动态高度） ====================
    /** 输入框左边距 = 发送按钮右边距 = 输入框与发送按钮的间距（三者相等） */
    private static final int FIELD_MARGIN = 8;
    /** 输入框内文字水平留白 */
    private static final int PAD_X = 10;
    /** 输入框内文字垂直留白（每侧） */
    private static final int PAD_Y = 4;
    private static int composerPadding() { return PhoneText.px(modern() ? 7 : PAD_Y); }

    /** 单行输入框高度（= 拓展栏高度 = 发送按钮高度） */
    private int singleLineH() {
        return lh() + composerPadding() * 2;
    }

    /** 发送按钮宽度：约占屏幕 1/4 */
    private int sendW() { return modern() ? Math.max(40, phoneW() / 5) : Math.max(40, phoneW() / 4); }

    /** 输入框内部文字可用宽度（用于换行/光标计算） */
    private int inputTextWidth() {
        return phoneW() - FIELD_MARGIN * 3 - sendW() - PAD_X * 2;
    }

    /** 输入框当前高度：按内容自动增高，最多 MAX_VISIBLE_INPUT_LINES 行，超出后内部滚动 */
    private int inputHeight() {
        Font font = Minecraft.getInstance().font;
        int lines = wrapToLines(font, currentInput, (int) (inputTextWidth() / uiScale())).size();
        lines = Math.max(1, Math.min(lines, MAX_VISIBLE_INPUT_LINES));
        return lines * (lh() + 1) + composerPadding() * 2;
    }

    /** 拓展功能栏高度（与单行输入框一致），贴屏幕底部 */
    private int extBarTop(int baseY) { return baseY + phoneH() - singleLineH(); }
    /** 输入框底：面板打开时被顶到面板上方，否则紧贴拓展栏 */
    private int inputBottom(int baseY) { return panelTop(baseY); }
    private int inputTop(int baseY) { return inputBottom(baseY) - inputHeight(); }
    private int inputLeft(int baseX) { return baseX + FIELD_MARGIN; }
    private int inputRight(int baseX) { return sendX(baseX) - FIELD_MARGIN; }
    private int sendX(int baseX) { return baseX + phoneW() - FIELD_MARGIN - sendW(); }
    private int sendH() { return singleLineH(); }
    /** 发送按钮垂直中心始终与输入框垂直中心对齐，高度固定 */
    private int sendY(int baseY) { return (inputTop(baseY) + inputBottom(baseY)) / 2 - sendH() / 2; }

    /** 上拉面板高度（打开时在拓展栏上方展开）。语音面板（左一图标）更高，好放"按住说话"大按钮。 */
    private int panelH() {
        return drawnPanelHeight;
    }

    private int targetPanelHeight() {
        if (extPanelIcon < 0) return 0;
        if (extPanelIcon == 0) return (int)(phoneH() * 0.26);
        // 表情面板（左二 🦊）：更高，好放三列可滚动表情网格
        if (extPanelIcon == 1) return (int)(phoneH() * 0.45);
        // 图片面板（🖼️）：高度 = 缩放后的图片边长 + 上下留白，保证图片完整可见
        if (extPanelIcon == 2) return galleryItemSize() + PhoneText.px(12);
        // 附加栏工具网格（第5个"+"）：按实际行列数取高，窄屏换行时工具和名称仍完整可见
        if (extPanelIcon == 4) return extraToolsPanelH();
        return (int)(phoneH() * 0.18);
    }
    private void setBottomPanel(int icon, boolean animate) {
        extPanelIcon = icon;
        panelStartHeight = drawnPanelHeight;
        panelTween = animate && HuhuTalkClientSettings.isUiAnimationEnabled()
                && panelStartHeight != targetPanelHeight() ? new AnimTween() : null;
        if (panelTween == null && groupTools == null) updateBottomPanel();
        PhoneScreenTarget.markDirty();
    }

    private void updateBottomPanel() {
        int height = targetPanelHeight();
        if (panelTween != null) {
            if (panelTween.finished() || !HuhuTalkClientSettings.isUiAnimationEnabled()) {
                panelTween = null;
            } else {
                float raw = panelTween.raw();
                float progress = height == 0 ? AnimEasing.easeIn(raw) : AnimEasing.easeOut(raw);
                height = Math.round(panelStartHeight + (height - panelStartHeight) * progress);
                PhoneScreenTarget.markDirty();
            }
        }
        // The history is laid out from its bottom edge plus scrollOffset.
        if (groupTools == null && scrollOffset > 0) scrollOffset += height - drawnPanelHeight;
        drawnPanelHeight = height;
        if (extPanelIcon >= 0 || height == 0) drawnPanelIcon = extPanelIcon;
    }

    private boolean panelAcceptsInput(int icon) {
        return extPanelIcon == icon && drawnPanelIcon == icon && drawnPanelHeight > 0;
    }

    /** 面板顶：直接位于拓展功能栏上方；打开时把输入框往上顶，而不是从输入框上方伸出 */
    private int panelTop(int baseY) { return extBarTop(baseY) - panelH(); }

    /** 语音大按钮直径 = 扩展栏(面板)高度的 5/6 */
    private int voiceBtnD() { return Math.max(1, (int)(panelH() * 5.0 / 6.0)); }
    /** 语音大按钮圆心（内容区相对坐标） */
    private int voiceBtnCy() { return (panelTop(0) + extBarTop(0)) / 2; }

    // ==================== 滚动相关 ====================

    private int getVisibleStartIdx(int totalLines) {
        int maxStart = Math.max(0, totalLines - MAX_VISIBLE_INPUT_LINES);
        return Math.max(0, Math.min(inputScrollOffset, maxStart));
    }

    private void ensureCursorVisible() {
        Font font = Minecraft.getInstance().font;
        int inputTextW = (int) (inputTextWidth() / uiScale());
        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        if (lines.isEmpty()) {
            inputScrollOffset = 0;
            return;
        }
        int cursorLine = cursorIndexToLineCol(lines, cursorIndex)[0];
        int visibleStart = getVisibleStartIdx(lines.size());
        int visibleEnd = visibleStart + MAX_VISIBLE_INPUT_LINES;

        if (cursorLine < visibleStart) {
            inputScrollOffset = cursorLine;
        } else if (cursorLine >= visibleEnd) {
            inputScrollOffset = Math.max(0, cursorLine - MAX_VISIBLE_INPUT_LINES + 1);
        }
        inputScrollOffset = Math.max(0, Math.min(inputScrollOffset,
                Math.max(0, lines.size() - MAX_VISIBLE_INPUT_LINES)));
    }

    public void scrollInput(int delta) {
        Font font = Minecraft.getInstance().font;
        int inputTextW = (int) (inputTextWidth() / uiScale());
        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        int maxStart = Math.max(0, lines.size() - MAX_VISIBLE_INPUT_LINES);
        inputScrollOffset = Math.max(0, Math.min(maxStart, inputScrollOffset - delta));
    }

    // ==================== 屏幕坐标判定 ====================

    public boolean isSendButtonHitScreen(double screenX, double screenY) {
        double relX = screenX - PhoneOverlay.getPhoneX();
        double relY = screenY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight();
        return relX >= sendX(0) && relX <= sendX(0) + sendW()
                && relY >= sendY(0) && relY <= sendY(0) + sendH();
    }

    public boolean isInputAreaHitScreen(double screenX, double screenY) {
        double relX = screenX - PhoneOverlay.getPhoneX();
        double relY = screenY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight();
        return relY >= inputTop(0) && relY <= inputBottom(0)
                && relX >= inputLeft(0) && relX <= inputRight(0);
    }

    public int getCursorIndexAtScreen(double screenX, double screenY) {
        double relX = screenX - PhoneOverlay.getPhoneX();
        double relY = screenY - PhoneOverlay.getPhoneY() - PhoneOverlay.getStatusBarHeight();
        Font font = Minecraft.getInstance().font;
        int textX = inputLeft(0) + PAD_X;
        int lineH = lh() + 1;
        int iTop = inputTop(0);
        int inputTextW = (int) (inputTextWidth() / uiScale());

        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        if (lines.isEmpty()) return 0;
        int startIdx = getVisibleStartIdx(lines.size());

        int rowInVisible = (int)((relY - (iTop + (modern() ? composerPadding() : PAD_Y))) / lineH);
        rowInVisible = Math.max(0, Math.min(lines.size() - startIdx - 1, rowInVisible));
        int globalLine = startIdx + rowInVisible;
        String line = lines.get(globalLine);

        int col = 0;
        int accumulatedX = 0;
        for (int i = 0; i < line.length(); i++) {
            int charW = font.width(String.valueOf(line.charAt(i)));
            if (relX - textX < accumulatedX + charW / 2.0) break;
            accumulatedX += charW;
            col = i + 1;
        }

        int cursor = 0;
        for (int i = 0; i < globalLine; i++) {
            cursor += lines.get(i).length();
        }
        cursor += col;
        return Math.max(0, Math.min(currentInput.length(), cursor));
    }

    // ==================== 渲染 ====================

    @Override
    public void render(GuiGraphics g, int baseX, int baseY, float partialTick) {
        if (groupTools != null) {
            if (cameraActive) renderCameraMode(g, Minecraft.getInstance().font, baseX, baseY, phoneW());
            return;
        }
        timeline.pending();
        if (playerId != null) refreshPlayerMessages();
        // 隔离演示页：请求"下一帧模型屏必须重绘"。
        // 为什么只在演示页做：模型屏（拿在手里那台）有一条"静止时 100ms 才重绘一次"的省电策略
        // （PhoneScreenTarget.update 里的 MAX_IDLE_MS），逐条消息动画不属于它认得的"活跃动画"，
        // 不标脏的话录出来的演示只有 ~10fps。必须在这里（render 内部）调用才形成自持的每帧环，
        // 见 PhoneOverlay#requestRedraw 的契约；普通玩家的聊天路径行为零变化。
        if (demoIsolated) {
            PhoneOverlay.requestRedraw();
        }
        // 每帧推进断句显示（任务2）
        advanceSplitting();
        // 每帧推进表情回复（1 秒延迟随机回复）
        advanceEmoteReply();
        // 鼠标按住说话：左键松开（无论是否在手机范围内）即停止并发送
        if (voiceActive && voiceSource == VoiceSource.MOUSE && !isLeftMouseDown()) {
            stopVoice(false);
        }
        // 19 秒自动结束后录音标志复位；识别/上传会话仍由 VoiceInput 继续。
        if (voiceActive && !isVoiceRecording()) {
            voiceActive = false;
        }
        // 合并本帧新到/新恢复的语音消息；仅 revision 变化时扫描，不重复 append 历史。
        if (!historicalMaid && refreshVoiceMessages()) scrollOffset = 0;
        // 生成/解码/播放状态在模型屏上也要及时刷新（静止时模型屏有 100ms 省电重绘）。
        if (hasActiveVoiceAnimation()) {
            PhoneOverlay.requestRedraw();
        }
        Font font = Minecraft.getInstance().font;
        int w = phoneW();

        // 相机模式：替代整个聊天界面渲染
        renderedVoiceHits = List.of();
        if (cameraActive) {
            renderCameraMode(g, font, baseX, baseY, w);
            return;
        }

        // 页面底色 #f0e4ea（比消息列表略深），覆盖黑色手机底层
        g.fill(baseX, baseY + navH(), baseX + w, baseY + phoneH(), chatBackground());

        // ==================== 顶部导航栏 ====================
        String playerError = playerId == null ? "" : PlayerConversationClient.error(playerId);
        String contactName = playerId == null ? maidName : NotificationManager.playerDisplayName(playerId, maidName);
        String titleText = !playerError.isEmpty() ? PhoneText.tr(playerError)
                : waitingResponse ? PhoneText.tr("gui.huhutalk.chat.typing") : contactName;
        String status = playerId == null ? MaidStatusCache.get(stableId) : "";
        if (modern()) {
            boolean portrait = w >= avatarSize() + PhoneText.px(96);
            int avatarX = baseX + PhoneText.px(27);
            drawModernNav(g, font, baseX, baseY, w, navH(), titleText,
                    waitingResponse || !playerError.isEmpty() ? "" : status,
                    portrait ? avatarSize() + PhoneText.px(7) : 0, 24);
            if (portrait) drawChatAvatar(g, avatarX, baseY + (navH() - avatarSize()) / 2, false);
        } else {
            g.fill(baseX, baseY, baseX + w, baseY + navH(), com.huhutalk.client.theme.ThemeManager.modern(0xFFDE7E7E));
            int navCenterY = baseY + navH() / 2;
            // 返回按钮：仅保留白色箭头图标，删除"返回"文字
            if (!ModernInk.icon(g, 5, baseX + PhoneText.px(10), navCenterY, PhoneText.px(11), -1))
                PhoneText.draw(g, font, "←", baseX + PhoneText.px(6), navCenterY - lh() / 2, 0xFFFFFFFF, PhoneText.scale(1.0f));
            // 返回按钮右侧靠左放置女仆名称 + 状态（保留字号比例，垂直居中；超宽截断避免压住设置钮）
            int nameX = baseX + PhoneText.px(22);
            int gearX = baseX + w - PhoneText.px(16);
            int titleRight = gearX;
            int titleMaxW = Math.max(0, titleRight - nameX - PhoneText.px(4));
            String displayTitle = PhoneText.truncate(font, titleText, titleMaxW, PhoneText.scale(1.0f));
            ModernInk.draw(g, font, displayTitle, nameX, navCenterY - lh() / 2, 0xFFFFFFFF, PhoneText.scale(1.0f));
            // 状态小字（半字号，紧跟名称之后，保留原比例；等待回复时不显示）
            if (!waitingResponse && !status.isEmpty()) {
                int statusX = nameX + PhoneText.width(font, displayTitle, PhoneText.scale(1.0f)) + PhoneText.px(8);
                int statusMaxW = Math.max(0, titleRight - PhoneText.px(4) - statusX);
                String shownStatus = PhoneText.truncate(font, status, statusMaxW, PhoneText.scale(STATUS_SCALE));
                ModernInk.draw(g, font, shownStatus, statusX, navCenterY - 3,
                        0xFF8A5B5B, PhoneText.scale(STATUS_SCALE));
            }
            // 右上角设置按钮（保留原有功能）
            if (!ModernInk.icon(g, 6, gearX + PhoneText.px(4), navCenterY, PhoneText.px(11), -1))
                PhoneText.draw(g, font, "⚙", gearX, navCenterY - lh() / 2, 0xFFFFFFFF, PhoneText.scale(1.0f));

        }

        // ==================== 消息区（面板打开时输入框上移，消息区同步上移） ====================
        updateBottomPanel();
        int msgTop = baseY + navH();
        int msgBottom = historyBottom(baseY);
        int viewH = Math.max(0, msgBottom - msgTop);

        int[] groupStart = computeGroupStart();
        int n = messages.size();
        int totalH = 0;
        for (int i = 0; i < n; i++) {
            boolean groupTop = groupStart[i] == i;
            totalH += bubbleHeight(font, messages.get(i), w, groupTop) + gapBefore(i);
        }
        int maxScroll = Math.max(0, totalH - viewH);
        if (centerFocus) {
            int bottom = msgBottom - bottomGap();
            int center = msgTop + viewH / 2;
            for (int index = n - 1; index >= 0; index--) {
                var bubble = messages.get(index);
                var bounds = bubbleBounds(font, 0, w, bottom, bubble);
                if (isFocused(bubble)) scrollOffset = center - bottom + bounds.height() / 2;
                bottom -= bubbleHeight(font, bubble, w, groupStart[index] == index) + gapBefore(index);
            }
            centerFocus = false;
        }
        scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));

        g.enableScissor(baseX, msgTop, baseX + w, msgBottom);
        List<VoiceHit> voiceHits = new ArrayList<>();
        pop.observe(n, n == 0 ? null : messages.get(n - 1),
                scrollOffset == 0 && !historicalMaid && !timelineNewer && PhoneOverlay.getCurrentPage() == this);
        int y = msgBottom - bottomGap() + scrollOffset;
        for (int i = n - 1; i >= 0 && y > msgTop; i--) {
            ChatMessage m = messages.get(i);
            boolean groupTop = groupStart[i] == i;
            int idxInGroup = i - groupStart[i];
            // 女仆头像按 1/4/7… 段位显示；玩家消息始终显示头像；表情消息始终显示头像
            boolean showAvatar = m.emote() != null || m.isPlayer() || (modern()
                    ? groupTop || messages.get(i - 1).isPlayer() : idxInGroup % 3 == 0);
            if (isFocused(m)) {
                var bounds = bubbleBounds(font, baseX, w, y, m);
                PhoneShapes.fillRoundedRect(g, bounds.left() - 2, bounds.top() - 2,
                        bounds.width() + 4, bounds.height() + 4, 4, FOCUS_COLOR);
            }
            int totalBubble;
            if (m.postId() != null) {
                var box = SpaceForwardBubble.bounds(baseX, y, w, m.isPlayer());
                forwardBubbles.draw(g, font, box, m.postId(), m.isPlayer(), box.top() < msgBottom);
                if (groupTop) drawBubbleTime(g, font, baseX, w, box.top(), m);
                totalBubble = box.height() + (groupTop ? timeH() : 0);
            } else {
                totalBubble = drawBubble(g, font, baseX, y, w, m, showAvatar, groupTop);
                if (m.voice() != null) {
                    var box = voiceBubbleMetrics(font, 0, y - baseY, w, m);
                    int top = Math.max(box.top(), msgTop - baseY);
                    int bottom = Math.min(box.top() + box.height(), msgBottom - baseY);
                    if (bottom > top) voiceHits.add(new VoiceHit(m, box.left(), top, box.width(), bottom - top));
                }
            }
            y -= totalBubble + gapBefore(i);
        }
        renderedVoiceHits = voiceHits;
        g.disableScissor();
        if (!timelineStatus.isEmpty()) {
            PhoneText.drawCenteredIn(g, font, timelineStatus, baseX, msgTop, w, lh() + 4,
                    0xFF503C51, PhoneText.scale(0.8f));
        }

        // ==================== 输入区衬底 + 顶部细阴影 ====================
        // 输入区整体与页面同色，顶部细阴影与消息列表分隔
        int iTop = inputTop(baseY);
        var quote = draftQuote();
        goalControls.render(g, font, baseX, historyBottom(baseY) + 2, w);
        if (quote != null) drawQuoteDock(g, font, baseX, iTop - quoteDockHeight(font), w, quote);
        if (modern()) {
            g.fill(baseX, iTop - 2, baseX + w, baseY + phoneH(), com.huhutalk.client.theme.ThemeManager.modern(0xFFFFFCFD));
            g.fill(baseX, iTop - 2, baseX + w, iTop - 1, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        } else PhoneLayout.topShadow(g, baseX, iTop - 2, w);

        renderExtensionPanel(g, font, baseX, baseY, w);

        // ==================== 输入框（胶囊形，随内容增高，最多 3 行） ====================
        int iBottom = inputBottom(baseY);
        int iW = inputRight(baseX) - inputLeft(baseX);
        int iH = iBottom - iTop;
        var inputLines = inputLines(font, currentInput, iW);
        drawComposer(g, font, inputLeft(baseX), iTop, iW, iH, currentInput,
                PhoneText.tr("gui.huhutalk.chat.input_placeholder"), inputLines, getVisibleStartIdx(inputLines.size()),
                inputActive, cursorIndex);

        // ==================== 发送按钮（胶囊形，高度固定，垂直中心对齐输入框） ====================
        int sW = sendW();
        int sH = sendH();
        int sX = sendX(baseX);
        int sY = sendY(baseY);
        drawSendButton(g, font, sX, sY, sW, sH, !currentInput.isBlank() || selectedImageKey != null || hasPendingTransfers());

        renderExtensionBar(g, font, baseX, baseY, w);
    }

    private void renderExtensionPanel(GuiGraphics g, Font font, int baseX, int baseY, int w) {
        // ==================== 上拉面板（位于拓展栏上方；打开时把输入框顶上去） ====================
        int icon = drawnPanelIcon;
        if (panelH() > 0) {
            int pTop = panelTop(baseY);
            int pBottom = extBarTop(baseY);
            g.fill(baseX, pTop, baseX + w, pBottom, modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF8F4F7) : 0xFFF5E9EF);
            // 面板底部用淡灰色细线与拓展功能栏分隔
            g.fill(baseX, pBottom - 1, baseX + w, pBottom, modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFE9DEE4) : 0xFFD9D2D6);
            g.enableScissor(baseX, pTop, baseX + w, pBottom);
            try {
                if (icon == 0) {
                    renderVoiceButton(g, font, baseX, pTop, pBottom, w);
                } else if (icon == 1) {
                    renderEmotePanel(g, font, baseX, pTop, pBottom, w);
                } else if (icon == 2) {
                    renderGalleryPanel(g, font, baseX, pTop, pBottom, w);
                } else if (icon == 4) {
                    renderToolsPanel(g, font, baseX, pTop, pBottom, w);
                } else {
                    int panelMidY = (pTop + pBottom) / 2;
                    String panelText = PhoneText.tr("gui.huhutalk.chat.panel_wip");
                    PhoneText.draw(g, font, panelText,
                            baseX + (w - font.width(panelText) * PhoneText.scale(1.0f)) / 2,
                            panelMidY - lh() / 2, 0xFF8A6A6A, PhoneText.scale(1.0f));
                }
            } finally {
                g.disableScissor();
            }
        }

    }

    private void renderExtensionBar(GuiGraphics g, Font font, int baseX, int baseY, int w) {
        // ==================== 拓展功能栏（高度=单行输入框，贴屏幕底部） ====================
        int extTop = extBarTop(baseY);
        int extCenterY = extTop + singleLineH() / 2;
        int iconCount = BOTTOM_ICONS.length;
        int iconSlotW = w / iconCount;
        int btnSize = modern() ? Math.min(PhoneText.px(14), iconSlotW - 4) : singleLineH() - PhoneText.px(6);
        int btnR = btnSize / 2;
        for (int i = 0; i < iconCount; i++) {
            int cx = baseX + i * iconSlotW + iconSlotW / 2;
            boolean selected = i == extPanelIcon;
            if (modern() && selected) {
                int height = singleLineH() - PhoneText.px(4);
                int width = Math.min(iconSlotW - 2, PhoneText.px(34));
                PhoneShapes.fillRoundedRect(g, cx - width / 2, extCenterY - height / 2, width, height,
                        height / 2, (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFAC365E : com.huhutalk.client.theme.ThemeManager.getActive().accent()));
            }
            int tint = modern() ? (selected ? 0xFFFFFFFF : 0xFF594152)
                    : (selected ? 0xFFB33E66 : 0xFF604D5C);
            if (!ModernInk.icon(g, i, cx, extCenterY, btnSize + PhoneText.px(1), tint)) {
                PhoneShapes.fillRoundedRect(g, cx - btnSize / 2, extCenterY - btnSize / 2, btnSize, btnSize, btnR, 0xFFFFF5F8);
                String icon = BOTTOM_ICONS[i];
                // 去掉默认字体阴影，避免 emoji 图标发糊
                PhoneText.draw(g, font, icon, cx - font.width(icon) * PhoneText.scale(1.0f) / 2,
                        extCenterY - lh() / 2 + 1, 0xFF6A5A5A, PhoneText.scale(1.0f));
            }
            // 图片栏（🖼️，index 2）有选中图时，图标右上角加一个小方形粉点（#de6f8d）示意有选中
            if (i == 2 && selectedImageKey != null) {
                int dot = PhoneText.px(5);
                PhoneShapes.fillRoundedRect(g, cx + btnSize / 2 - dot - PhoneText.px(1),
                        extCenterY - btnSize / 2 + PhoneText.px(1), dot, dot, 1, 0xFFDE6F8D);
            }
            // 附加栏（第5个"+"，index 4）有待随消息发送的物品时同样标粉点
            if (i == 4 && hasPendingTransfers()) {
                int dot = PhoneText.px(5);
                PhoneShapes.fillRoundedRect(g, cx + btnSize / 2 - dot - PhoneText.px(1),
                        extCenterY - btnSize / 2 + PhoneText.px(1), dot, dot, 1, 0xFFDE6F8D);
            }
        }
    }

    /** 计算某条消息气泡的高度（含上方时间标签，与 drawBubble 的换行/行高逻辑一致），用于滚动钳制 */
    /**
     * 相邻且 gameTime 相同的一批消息视为同一「时刻分组」（同一回复被拆成的短句）。
     * 返回数组：每个下标对应该消息所在分组的起始下标。
     */
    private int[] computeGroupStart() {
        int n = messages.size();
        int[] gs = new int[n];
        for (int i = 0; i < n; i++) {
            if (i > 0 && messages.get(i).gameTime() == messages.get(i - 1).gameTime()) {
                gs[i] = gs[i - 1];
            } else {
                gs[i] = i;
            }
        }
        return gs;
    }

    /**
     * 计算某条消息气泡的高度（与 drawBubble 换行/行高逻辑一致），用于滚动钳制。
     * groupTop = 该条是「同一时刻分组」的顶部时，需多预留 timeH 放居中时间标签。
     */
    private int bubbleHeight(Font font, ChatMessage m, int phoneW, boolean groupTop) {
        // 语音消息：与绘制/命中共享同一份几何
        if (m.voice() != null) {
            return voiceBubbleMetrics(font, 0, 0, phoneW, m).height() + (groupTop ? timeH() : 0);
        }
        // 物品气泡（M→P 传文件）：固定高度
        if (m.item() != null) {
            return itemBubbleSize() + (groupTop ? timeH() : 0);
        }
        if (m.image() != null || m.emote() != null) {
            return Math.max(avatarSize(), ChatImageLayout.rowHeight(m.emote() != null)) + (groupTop ? timeH() : 0);
        }
        if (m.postId() != null) return SpaceForwardBubble.height() + (groupTop ? timeH() : 0);
        return measureTextBubble(font, m, phoneW).bubbleHeight() + (groupTop ? timeH() : 0);
    }

    /**
     * 文本气泡的共享测量结果。滚动高度钳制和实际绘制都读这一份，避免引用 header 加入后
     * 「算高度」与「画气泡」各写一套换行/宽度逻辑而错位。
     */
    record TextBubbleMetrics(List<FormattedCharSequence> lines, int bubbleWidth,
                                     int bubbleHeight, int headerBlock) {
    }

    /**
     * 测出文本气泡的换行、宽度与总高度。
     * <p>普通短文本仍按内容收窄；带引用时固定为内容区可用宽度，让 header 有稳定的一行空间。
     * header 加入的高度同时计入这里，供滚动钳制使用。</p>
     */
    private TextBubbleMetrics measureTextBubble(Font font, ChatMessage m, int phoneW) {
        var playerText = playerTextRows.get(m);
        return measureTextBubble(font, m.text(), phoneW, m.quote() != null || sentQuotes.containsKey(m)
                || playerText != null && playerText.quote() != null);
    }

    static TextBubbleMetrics measureTextBubble(Font font, String text, int phoneW, boolean hasQuote) {
        int maxTextW = textBubbleWrapWidth(phoneW, hasQuote);
        List<FormattedCharSequence> lines = font.split(Component.literal(text), maxTextW);

        int bubbleW = textBubbleWidth(font, lines, phoneW, hasQuote);
        int headerBlock = hasQuote ? quoteHeaderBlockHeight(font) : 0;
        int bubbleH = textBubbleHeight(lines.size(), headerBlock);
        return new TextBubbleMetrics(lines, bubbleW, bubbleH, headerBlock);
    }

    /** 文本气泡外框最大宽度；引用气泡独占对侧头像留白，普通气泡保持原样。 */
    private static int textBubbleMaxWidth(int phoneW, boolean hasQuote) {
        if (modern()) {
            int budget = phoneW - messageInset() - (hasQuote ? avatarEdge() : messageInset());
            return Math.max(1, hasQuote ? budget : Math.min(budget, Math.round(phoneW * .72f)));
        }
        return hasQuote
                ? phoneW - AVATAR - MARGIN * 3
                : phoneW - AVATAR * 2 - MARGIN * 2;
    }

    /** 当前换行像素预算折算成 font.split 使用的字体像素宽度。 */
    private static int textBubbleWrapWidth(int phoneW, boolean hasQuote) {
        if (modern()) return Math.max(1, (int) ((textBubbleMaxWidth(phoneW, hasQuote)
                - 2 * textPadX()) / uiScale()));
        int textMaxPx = hasQuote
                ? Math.max(1, textBubbleMaxWidth(phoneW, true) - PhoneText.px(8))
                : Math.max(1, phoneW - AVATAR * 2 - MARGIN * 4);
        return Math.max(1, (int) (textMaxPx / uiScale()));
    }

    /** 按实际排版行计算气泡宽度：普通气泡按内容收窄，引用气泡固定内容区宽度。 */
    private static int textBubbleWidth(Font font, List<FormattedCharSequence> lines, int phoneW,
                                       boolean hasQuote) {
        int bubbleMaxW = textBubbleMaxWidth(phoneW, hasQuote);
        if (hasQuote) {
            return bubbleMaxW;
        }
        int longest = 0;
        for (FormattedCharSequence line : lines) {
            longest = Math.max(longest, font.width(line));
        }
        if (modern()) return Math.min(bubbleMaxW, Math.max(PhoneText.px(24),
                (int) Math.ceil(longest * uiScale()) + 2 * textPadX()));
        return Math.min((int) (longest * uiScale()) + PhoneText.px(8), bubbleMaxW);
    }

    /** 文本气泡高度（行数 × 行高 + 内边距 + 可选引用 header），测量与绘制共用。 */
    private static int textBubbleHeight(int lineCount, int headerBlock) {
        if (modern()) return Math.max(avatarSize(), headerBlock + lineCount * (lh() + 1)
                + Math.max(0, lineCount - 1) * PhoneText.px(1) + 2 * textPadY());
        return headerBlock + lineCount * (lh() + 1) + PhoneText.px(4);
    }

    /** 普通无引用单行文本气泡的高度，语音条外框严格复用。 */
    private static int singleLineTextBubbleHeight() {
        return textBubbleHeight(1, 0);
    }

    /** 普通无引用单行文本气泡能取到的最大宽度（含换行预算取整与内边距）。 */
    private static int singleLineTextBubbleMaxWidth(int phoneW) {
        int maxTextW = textBubbleWrapWidth(phoneW, false);
        return Math.max(1, Math.min((int) (maxTextW * uiScale()) + (modern() ? 2 * textPadX() : PhoneText.px(8)),
                textBubbleMaxWidth(phoneW, false)));
    }

    /** 普通无引用文本气泡按内容排版后的宽度，供语音条量最短宽度。 */
    private static int textBubbleContentWidth(Font font, String text, int phoneW) {
        int maxTextW = textBubbleWrapWidth(phoneW, false);
        List<FormattedCharSequence> lines = font.split(Component.literal(text), maxTextW);
        return textBubbleWidth(font, lines, phoneW, false);
    }

    /** 引用 header 占用的额外高度：顶部留白 + 一行 header + 分隔线上下间距。 */
    private static int quoteHeaderBlockHeight(Font font) {
        return PhoneText.height(font, PhoneText.scale(QUOTE_HEADER_SCALE))
                + PhoneText.px(2) * 2 + 1;
    }

    /**
     * 绘制一条消息气泡。
     * groupTop = 本消息是「同一时刻分组」的顶部，在其正上方屏幕中间显示发送时间；
     * showAvatar = 女仆头像是否在本气泡显示（同一被拆分消息按 1/4/7… 段位合并；玩家始终显示）。
     */
    private int drawBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                           boolean showAvatar, boolean groupTop) {
        // 语音消息：走专用语音条（纯 GuiGraphics 几何，不用贴图/Unicode 播放图标）
        if (m.voice() != null) {
            return drawVoiceBubble(g, font, baseX, yBottom, phoneW, m, showAvatar, groupTop);
        }
        // 物品气泡（M→P 传文件）：走专用物品气泡
        if (m.item() != null) {
            return drawItemBubble(g, font, baseX, yBottom, phoneW, m, showAvatar, groupTop);
        }
        // 表情消息：走纯图片气泡（始终带头像）
        if (m.image() != null || m.emote() != null) {
            return drawImageBubble(g, font, baseX, yBottom, phoneW, m, showAvatar, groupTop);
        }
        boolean isError = m.isError();
        boolean isPlayer = m.isPlayer();
        com.huhutalk.client.theme.ColorScheme scheme = com.huhutalk.client.theme.ThemeManager.getActive();
        // 女仆气泡：深灰蓝底白字；玩家气泡：亮蓝底白字；错误气泡：沿用主题浅红（仍圆角）
        int textColor = (isError && !isPlayer) ? scheme.errorText() : 0xFFFFFFFF;
        int bgColor = isError ? scheme.errorBubble()
                : chatTextFill(isPlayer);

        // 与 bubbleHeight 共用同一份换行/宽度/header 高度测量
        TextBubbleMetrics metrics = measureTextBubble(font, m, phoneW);
        int bubbleW = metrics.bubbleWidth();
        int bubbleH = metrics.bubbleHeight();
        int yTop = yBottom - bubbleH;
        boolean unknownInitiator = isVideoCallSummary(m) && originals.get(m).author().isBlank();
        int bubbleLeft = unknownInitiator ? baseX + (phoneW - bubbleW) / 2
                : textBubbleLeft(baseX, phoneW, bubbleW, isPlayer);
        boolean animated = !isError && pop.begin(g, m, isPlayer, bubbleLeft, yTop, bubbleW, bubbleH);
        try {
            drawTextBubbleBackground(g, bubbleLeft, yTop, metrics, bgColor);
            int ty = yTop + textPadY();
            var playerText = playerTextRows.get(m);
            if (playerText != null && playerText.quote() != null) {
                ty = drawConversationQuote(g, font, playerText.quote(), bubbleLeft, bubbleW, ty, isPlayer);
            }
            if (sentQuotes.containsKey(m)) ty = drawConversationQuote(g, font, sentQuotes.get(m), bubbleLeft, bubbleW, ty, isPlayer);
            if (!isPlayer && m.quote() != null) ty = drawQuoteHeader(g, font, m.quote(), bubbleLeft, bubbleW, ty);
            drawTextBubbleLines(g, font, bubbleLeft, ty, metrics, isError ? textColor : bubbleInk(isPlayer));
        } finally {
            if (animated) g.pose().popPose();
        }
        if (!unknownInitiator && (isPlayer || showAvatar)) {
            int avatarX = textAvatarLeft(baseX, phoneW, isPlayer);
            if (modern()) drawChatAvatar(g, avatarX, yTop, isPlayer);
            else GroupAvatar.drawRound(g, avatarX, yTop, AVATAR, () -> drawAvatarPlaceholder(g, avatarX, yTop, isPlayer));
        }
        if (isPlayer && m.pending()) {
            PhoneText.draw(g, font, "!", bubbleLeft - PhoneText.px(8), yTop + PhoneText.px(2),
                    0xFFFF3333, PhoneText.scale(1.0f));
        }
        // 同一时刻分组的顶部：在屏幕中间上方显示"xx天前"（保留 0.5 倍灰字字号与颜色）
        if (groupTop) drawBubbleTime(g, font, baseX, phoneW, yTop, m);
        return bubbleH + (groupTop ? timeH() : 0);
    }

    private void drawBubbleTime(GuiGraphics g, Font font, int baseX, int phoneW, int yTop, ChatMessage m) {
        String timeText = formatGameTime(m.gameTime());
        if (!timeText.isEmpty()) {
            float ts = PhoneText.scale(modern() ? 0.76f : 0.5f);
            if (modern()) {
                int tw = PhoneText.width(font, timeText, ts);
                int tx = baseX + (phoneW - tw) / 2;
                int ty = yTop - timeH();
                int line = Math.min(PhoneText.px(19), (phoneW - tw) / 2 - 9);
                if (line > 0) {
                    int mid = ty + PhoneText.height(font, ts) / 2;
                    g.fill(tx - 5 - line, mid, tx - 5, mid + 1, 0xFFE6DBE2);
                    g.fill(tx + tw + 5, mid, tx + tw + 5 + line, mid + 1, 0xFFE6DBE2);
                }
                ModernInk.draw(g, font, timeText, tx, ty, 0xFF816E7A, ts);
                return;
            }
            int centerX = baseX + phoneW / 2;
            PhoneText.draw(g, font, timeText,
                    centerX - font.width(timeText) * ts / 2f, yTop - timeH(), 0xFF9A8A90, ts);
        }
    }

    /**
     * 画引用 header 并返回正文起始 y：左侧作者+预览（像素截断），右侧归档原发送时间，
     * 下方一条细分隔线。只读引用字段，不触发领取/识图/跳转。
     */
    static int textBubbleLeft(int x, int w, int bubbleW, boolean own) {
        return own ? x + w - messageInset() - bubbleW : x + messageInset();
    }

    static int textAvatarLeft(int x, int w, boolean own) {
        return own ? x + w - avatarSize() - avatarEdge() : x + avatarEdge();
    }

    static int textBubbleColor(boolean own) {
        return own ? 0xFF5294BF : 0xFF525A6E;
    }

    static int chatTextFill(boolean own) {
        if (HuhuTalkClientSettings.isModernChat()) return own ? com.huhutalk.client.theme.ThemeManager.modern(0xFFAE395F) : 0xFFFFFFFF;
        return textBubbleColor(own);
    }

    static int chatBackground() {
        return HuhuTalkClientSettings.isModernChat() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F3F6) : CHAT_BACKGROUND;
    }

    static int bubbleInk(boolean own) {
        return !own && HuhuTalkClientSettings.isModernChat() ? 0xFF352B38 : 0xFFFFFFFF;
    }

    static void drawTextBubbleBackground(GuiGraphics g, int x, int y, TextBubbleMetrics metrics, int color) {
        int h = metrics.bubbleHeight();
        boolean modern = HuhuTalkClientSettings.isModernChat();
        int radius = modern
                ? Math.min(PhoneText.px(metrics.lines().size() == 1 && metrics.headerBlock() == 0 ? 5 : 9), h / 2)
                : Math.min(PhoneText.px(4), Math.max(2, h / 4));
        if (modern) PhoneShapes.fillRoundedRect(g, x, y + 1, metrics.bubbleWidth(), h, radius, 0x12362846);
        PhoneShapes.fillRoundedRect(g, x, y, metrics.bubbleWidth(), h, radius, color);
    }

    static void drawTextBubbleLines(GuiGraphics g, Font font, int x, int y, TextBubbleMetrics metrics, int color) {
        for (FormattedCharSequence line : metrics.lines()) {
            ModernInk.draw(g, font, line, x + textPadX(), y, color, PhoneText.scale(1.0f));
            y += lh() + 1 + (modern() ? PhoneText.px(1) : 0);
        }
    }

    static void drawSendButton(GuiGraphics g, Font font, int x, int y, int w, int h, boolean enabled) {
        drawSendButton(g, font, x, y, w, h, enabled, textBubbleColor(true));
    }

    static void drawSendButton(GuiGraphics g, Font font, int x, int y, int w, int h, boolean enabled, int activeFill) {
        if (modern()) {
            int ink = enabled ? 0xFFFFFFFF : 0xFF887380;
            PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, enabled ? activeFill : 0xFFEFE7ED);
            String text = PhoneText.tr("gui.huhutalk.chat.send");
            float size = PhoneText.scale(.9f);
            int arrow = Math.min(PhoneText.px(12), h - 4);
            int tw = PhoneText.width(font, text, size);
            int span = tw + arrow + PhoneText.px(2);
            boolean withArrow = span <= w - 6 && ModernInk.icon(g, 7, x + (w + span - arrow) / 2f, y + h / 2f, arrow, ink);
            if (tw > w - 4) size *= (w - 4f) / tw;
            ModernInk.draw(g, font, text, x + (w - (withArrow ? span : PhoneText.width(font, text, size))) / 2f,
                    y + (h - PhoneText.height(font, size)) / 2f, ink, size);
            return;
        }
        PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, enabled ? textBubbleColor(true) : INACTIVE_SEND_COLOR);
        String label = PhoneText.tr("gui.huhutalk.chat.send");
        float scale = PhoneText.scale(1.0f);
        ModernInk.draw(g, font, label, x + (w - PhoneText.width(font, label, scale)) / 2f,
                y + (h - PhoneText.height(font, scale)) / 2f, 0xFFFFFFFF, scale);
    }

    private int drawQuoteHeader(GuiGraphics g, Font font, PhoneMessageQuote quote,
                                int bubbleLeft, int bubbleW, int textTop) {
        float scale = PhoneText.scale(QUOTE_HEADER_SCALE);
        float timeScale = PhoneText.scale(QUOTE_TIME_SCALE);
        int padX = PhoneText.px(4);
        int innerW = Math.max(1, bubbleW - padX * 2);
        String time = formatQuoteTime(quote.recordedAtEpochMillis());
        int timeW = PhoneText.width(font, time, timeScale);
        int previewMaxW = Math.max(0, innerW - timeW - PhoneText.px(4));
        String header = quoteHeaderText(quote);
        String shownHeader = previewMaxW <= 0 ? "" : PhoneText.truncate(font, header, previewMaxW, scale);

        int headerH = PhoneText.height(font, scale);
        int timeH = PhoneText.height(font, timeScale);
        int timeY = textTop + Math.max(0, (headerH - timeH) / 2);
        if (!shownHeader.isEmpty()) {
            ModernInk.draw(g, font, shownHeader, bubbleLeft + padX, textTop, HuhuTalkClientSettings.isModernChat() ? 0xFF725265 : 0xFFE8E8EF, scale);
        }
        ModernInk.draw(g, font, time, bubbleLeft + bubbleW - padX - timeW, timeY,
                HuhuTalkClientSettings.isModernChat() ? 0xFF725265 : 0xFFC9CEDC, timeScale);

        int dividerY = textTop + headerH + PhoneText.px(2);
        g.fill(bubbleLeft + padX, dividerY, bubbleLeft + bubbleW - padX, dividerY + 1, HuhuTalkClientSettings.isModernChat() ? 0x33725265 : 0x55FFFFFF);
        return dividerY + 1 + PhoneText.px(2);
    }

    static int drawConversationQuote(GuiGraphics g, Font font, Quote quote, int left, int width, int top, boolean own) {
        int padding = PhoneText.px(4);
        float scale = PhoneText.scale(QUOTE_HEADER_SCALE);
        String label = quote.author() + ": " + quote.preview().replace('\n', ' ').replace('\r', ' ');
        String preview = PhoneText.truncate(font, label, Math.max(1, width - 2 * padding), scale);
        ModernInk.draw(g, font, preview, left + padding, top, !own && HuhuTalkClientSettings.isModernChat() ? 0xFF725265 : 0xFFE8E8EF, scale);
        int divider = top + PhoneText.height(font, scale) + PhoneText.px(2);
        g.fill(left + padding, divider, left + width - padding, divider + 1, !own && HuhuTalkClientSettings.isModernChat() ? 0x33725265 : 0x55FFFFFF);
        return top + quoteHeaderBlockHeight(font);
    }

    static int quoteDockHeight(Font font) {
        return PhoneText.height(font, PhoneText.scale(0.8f)) + PhoneText.px(8);
    }

    static void drawQuoteDock(GuiGraphics g, Font font, int x, int y, int width, Quote quote) {
        int height = quoteDockHeight(font);
        int pad = PhoneText.px(4);
        float scale = PhoneText.scale(0.8f);
        String label = quote.author() + ": " + quote.preview().replace('\n', ' ').replace('\r', ' ');
        g.fill(x, y, x + width, y + height, 0xFFF2DFE7);
        if (modern()) {
            String text = PhoneText.truncate(font, label, Math.max(1, width - height - 2 * pad), scale);
            ModernInk.draw(g, font, text, x + pad, y + (height - PhoneText.height(font, scale)) / 2f,
                    0xFF503C51, scale);
        } else {
            PhoneText.drawLeftIn(g, font, label, x, y, width - height, height, pad, 0xFF503C51, scale);
        }
        PhoneText.drawCenteredIn(g, font, "×", x + width - height, y, height, height, 0xFF503C51, scale);
    }

    private Quote draftQuote() {
        return playerId == null ? maidDraftQuote : PlayerConversationClient.quote(playerId);
    }

    private void setDraftQuote(Quote quote) {
        if (playerId == null) maidDraftQuote = quote;
        else PlayerConversationClient.quote(playerId, quote);
        PhoneOverlay.requestRedraw();
    }

    private int historyBottom(int baseY) {
        int quoteHeight = draftQuote() == null ? 0 : quoteDockHeight(Minecraft.getInstance().font);
        return inputTop(baseY) - quoteHeight - 2 - goalControls.height();
    }

    /** 引用 header 的左半部分；作者来自归档角色，文案来自当前语言。 */
    private static String quoteHeaderText(PhoneMessageQuote quote) {
        String author = PhoneText.tr(quote.role() == ArchiveRole.PLAYER
                ? "gui.huhutalk.chat.quote.player"
                : "gui.huhutalk.chat.quote.maid");
        return switch (quote.kind()) {
            case TEXT -> PhoneText.tr("gui.huhutalk.chat.quote.text", author, quote.preview());
            case IMAGE -> PhoneText.tr("gui.huhutalk.chat.quote.image", author);
            case ITEMS -> PhoneText.tr("gui.huhutalk.chat.quote.items", author, quote.preview());
        };
    }

    /** 归档原发送时间按客户端本地时区显示；0 = 旧档未知，绝不拿当前时间补造。 */
    private static String formatQuoteTime(long recordedAtEpochMillis) {
        if (recordedAtEpochMillis <= 0L) {
            return PhoneText.tr("gui.huhutalk.chat.quote.time_unknown");
        }
        return QUOTE_TIME_FORMAT.format(
                Instant.ofEpochMilli(recordedAtEpochMillis).atZone(ZoneId.systemDefault()));
    }

    // ==================== 语音气泡（生成状态 / 播放） ====================

    /** 语音条的共享几何：绘制、滚动高度、点击命中都读这一份，避免三套坐标偏移。 */
    private record VoiceBubbleMetrics(int left, int top, int width, int height) {
    }

    /**
     * 语音条宽度随真实时长线性增长：2 秒及以下取三个全宽汉字的普通文本气泡宽，
     * 15 秒及以上取普通单行文本气泡的最大宽度；高度严格等于普通无引用单行文本气泡。
     */
    private VoiceBubbleMetrics voiceBubbleMetrics(Font font, int baseX, int yBottom, int phoneW,
                                                  ChatMessage m) {
        int maxW = singleLineTextBubbleMaxWidth(phoneW);
        int minW = Math.min(maxW, Math.max(1,
                textBubbleContentWidth(font, VOICE_MIN_WIDTH_SAMPLE, phoneW)));
        VoiceMessageRef ref = m.voice();
        long durationMillis = ref == null ? 0L : Math.max(0L, ref.durationMillis());
        long clampedMillis = Math.max(2000L, Math.min(15000L, durationMillis));
        double grow = (clampedMillis - 2000L) / 13000.0;
        int bubbleW = minW + (int) Math.round((maxW - minW) * grow);
        bubbleW = Math.max(minW, Math.min(maxW, bubbleW));
        int bubbleH = singleLineTextBubbleHeight();
        int left = textBubbleLeft(baseX, phoneW, bubbleW, m.isPlayer());
        return new VoiceBubbleMetrics(left, yBottom - bubbleH, bubbleW, bubbleH);
    }

    private static long voiceSeconds(VoiceMessageRef ref) {
        if (ref == null) {
            return 1L;
        }
        return Math.max(1L, (ref.durationMillis() + 999L) / 1000L);
    }

    private String voiceStatusText(VoicePlaybackSession.State state, VoiceMessageRef ref) {
        return switch (state) {
            case LOADING -> PhoneText.tr("gui.huhutalk.chat.voice_loading");
            case FAILED -> PhoneText.tr("gui.huhutalk.chat.voice_play_failed");
            default -> PhoneText.tr("gui.huhutalk.chat.voice_seconds", voiceSeconds(ref));
        };
    }

    private boolean hasActiveVoiceAnimation() {
        for (ChatMessage message : messages) {
            if (message.voice() == null) {
                continue;
            }
            VoicePlaybackSession.State state = voicePlayer.stateFor(message.voice());
            if (state == VoicePlaybackSession.State.LOADING
                    || state == VoicePlaybackSession.State.PLAYING) {
                return true;
            }
        }
        return false;
    }

    /**
     * QQ 风格语音条：圆角深灰蓝（玩家侧亮蓝）、白色声纹、纯几何播放/暂停指示与向上取整秒数。
     * 玩家侧水平镜像（图标在右、时长在左），当前服务端只生成女仆侧。
     */
    private int drawVoiceBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW,
                                ChatMessage m, boolean showAvatar, boolean groupTop) {
        VoiceBubbleMetrics box = voiceBubbleMetrics(font, baseX, yBottom, phoneW, m);
        boolean isPlayer = m.isPlayer();
        int bgColor = isPlayer ? 0xFF5294BF : 0xFF525A6E;
        PhoneShapes.fillRoundedRect(g, box.left(), box.top(), box.width(), box.height(),
                Math.max(2, box.height() / 4), bgColor);

        VoicePlaybackSession.State state = voicePlayer.stateFor(m.voice());
        float textScale = PhoneText.scale(0.85f);
        // 紧凑高度下先按比例收横向留白；极窄时退到最小间距，优先保住播放图标与时长。
        int padX = Math.min(Math.max(1, PhoneText.px(6)), Math.max(1, box.width() / 6));
        int gap = Math.min(Math.max(1, PhoneText.px(4)), Math.max(1, box.width() / 12));
        int iconSize = Math.max(6, box.height() - PhoneText.px(10));
        if (padX * 2 + iconSize + gap + 1 > box.width()) {
            padX = 1;
            gap = 1;
            iconSize = Math.max(1, Math.min(iconSize, box.width() - 3));
        }
        // 文案与图标各占一端；极窄时继续收小横距与图标，先让时长/状态文案放得下。
        String fullStatus = voiceStatusText(state, m.voice());
        int fullStatusW = PhoneText.width(font, fullStatus, textScale);
        int textMaxW = Math.max(0, box.width() - padX * 2 - iconSize - gap);
        if (textMaxW < fullStatusW) {
            padX = 1;
            gap = 1;
            int slot = Math.max(0, box.width() - 2 - iconSize - gap);
            if (slot < fullStatusW) {
                iconSize = Math.max(3, Math.min(iconSize, box.width() - 2 - gap - fullStatusW));
            }
            textMaxW = Math.max(0, box.width() - padX * 2 - iconSize - gap);
        }
        iconSize = Math.max(1, Math.min(iconSize, Math.max(1, box.width() - 3)));
        textMaxW = Math.max(0, box.width() - padX * 2 - iconSize - gap);
        String status = PhoneText.truncate(font, fullStatus, textMaxW, textScale);
        int textW = PhoneText.width(font, status, textScale);
        int iconX = isPlayer
                ? box.left() + box.width() - padX - iconSize
                : box.left() + padX;
        int textX = isPlayer
                ? box.left() + padX
                : box.left() + box.width() - padX - textW;
        int textY = box.top() + (box.height() - PhoneText.height(font, textScale)) / 2;

        PhoneText.draw(g, font, status, textX, textY, 0xFFFFFFFF, textScale);
        drawVoiceGlyph(g, state, iconX, box.top() + (box.height() - iconSize) / 2,
                iconSize, 0xFFFFFFFF);

        int waveGap = Math.max(1, gap / 2);
        int waveLeft = isPlayer ? textX + textW + waveGap : iconX + iconSize + waveGap;
        int waveRight = isPlayer ? iconX - waveGap : textX - waveGap;
        drawVoiceWaveform(g, waveLeft, box.top(), waveRight - waveLeft, box.height(), isPlayer);

        if (showAvatar) {
            drawAvatarPlaceholder(g, textAvatarLeft(baseX, phoneW, isPlayer),
                    box.top(), isPlayer);
        }
        if (groupTop) {
            String timeText = formatGameTime(m.gameTime());
            if (!timeText.isEmpty()) {
                float ts = PhoneText.scale(0.5f);
                int centerX = baseX + phoneW / 2;
                PhoneText.draw(g, font, timeText,
                        centerX - font.width(timeText) * ts / 2f, box.top() - timeH(),
                        0xFF9A8A90, ts);
            }
        }
        return box.height() + (groupTop ? timeH() : 0);
    }

    /** 播放三角 / 暂停双条 / 加载三点 / 失败感叹号，全部由矩形拼出。 */
    private static void drawVoiceGlyph(GuiGraphics g, VoicePlaybackSession.State state,
                                       int x, int y, int size, int color) {
        if (state == VoicePlaybackSession.State.PLAYING) {
            int barW = Math.max(1, size / 3);
            int gap = Math.max(1, size / 5);
            int left = x + (size - (barW * 2 + gap)) / 2;
            g.fill(left, y, left + barW, y + size, color);
            g.fill(left + barW + gap, y, left + barW * 2 + gap, y + size, color);
            return;
        }
        if (state == VoicePlaybackSession.State.LOADING) {
            int dot = Math.max(1, size / 4);
            int gap = Math.max(1, size / 5);
            int total = dot * 3 + gap * 2;
            int left = x + (size - total) / 2;
            int top = y + (size - dot) / 2;
            for (int i = 0; i < 3; i++) {
                int dx = left + i * (dot + gap);
                g.fill(dx, top, dx + dot, top + dot, color);
            }
            return;
        }
        if (state == VoicePlaybackSession.State.FAILED) {
            int barW = Math.max(1, size / 4);
            int left = x + (size - barW) / 2;
            g.fill(left, y + 1, left + barW, y + size - Math.max(2, size / 3), color);
            g.fill(left, y + size - Math.max(1, size / 6), left + barW, y + size, color);
            return;
        }
        // IDLE / PAUSED：实心右向三角。
        for (int i = 0; i < size; i++) {
            int half = size / 2;
            int len = Math.max(1, half - Math.abs(i - half));
            g.fill(x, y + i, x + len, y + i + 1, color);
        }
    }

    /**
     * 密集白色声纹：柱数按可用宽度与字体缩放动态计算，窄气泡按可用宽度收窄/减柱。
     * 柱宽取最小可见像素 {@code PhoneText.px(1)}；所有柱共用同一底边，紧凑高度下缩小纵向
     * 内边距以保留高低变化；玩家侧左右镜像，总绘制不越界。
     */
    private static void drawVoiceWaveform(GuiGraphics g, int left, int top, int width, int height,
                                          boolean mirrored) {
        if (width <= 0) {
            return;
        }
        // 固定不规则高度序列（百分比），循环采样；镜像时反向取值即可左右对称。
        int[] factors = {40, 68, 92, 55, 100, 74, 48, 86, 62, 100, 44, 78};
        int barW = Math.max(1, PhoneText.px(1));
        int minGap = Math.max(1, PhoneText.px(2));
        // 按「柱宽 + 最小间隙」估算能放下的柱数，柱宽与间隙都随 PhoneText 缩放。
        int count = Math.max(1, (width + minGap) / (barW + minGap));
        if (barW > width) {
            barW = width;
            count = 1;
        }
        // 剩余宽度均分进间隙；柱数按最小间隙估算，所以间隙不会再小于 1 像素。
        int gap = count > 1 ? Math.max(1, (width - count * barW) / (count - 1)) : 0;
        int total = count * barW + (count - 1) * gap;
        int start = left + Math.max(0, (width - total) / 2);
        // 紧凑气泡高度只有一行文字左右：收紧上下留白，底边仍对齐，柱高保留明显起伏。
        int vPad = Math.max(0, Math.min(Math.max(1, PhoneText.px(2)), (height - 2) / 2));
        int maxH = Math.max(2, height - vPad * 2);
        int bottom = top + height - vPad;
        int color = 0xE6FFFFFF;
        for (int i = 0; i < count; i++) {
            int seq = i % factors.length;
            int factor = factors[mirrored ? factors.length - 1 - seq : seq];
            int barH = Math.max(2, maxH * factor / 100);
            int x = start + i * (barW + gap);
            int y = bottom - barH;
            g.fill(x, y, x + barW, bottom, color);
        }
    }

    // ==================== 物品气泡（M→P 传文件） ====================

    private int itemBubbleSize() { return ChatItemBubble.height(); }

    /**
     * 预览 SNBT -> 已还原 ItemStack 的渲染缓存。
     * <p>
     * {@link #previewToStack} 在<b>每一帧</b>每个物品气泡上都会被调用，而 SNBT 解析 +
     * 组件反序列化并不便宜（每个气泡每帧一次会明显拖慢聊天页）。
     * 同一个预览串在一整个会话里是稳定的，所以按串缓存；超过上限直接清空重建。
     * <p>只在客户端渲染线程访问，无需并发容器。
     */
    private static final java.util.Map<String, ItemStack> PREVIEW_STACK_CACHE = new java.util.HashMap<>();
    private static final int PREVIEW_STACK_CACHE_MAX = 256;

    /**
     * 由预览数据还原一个仅用于渲染图标的 ItemStack（未知物品返回 EMPTY）。
     * <p>
     * <b>优先走完整组件还原</b>：服务端推气泡时会把物品栈序列化成 SNBT 一起带过来，
     * 这样药水才能画出正确的模型与液色 —— 只按 registry id 重建的话，
     * {@code POTION_CONTENTS} 会丢，所有药水都会退化成同一个"水瓶"图标。
     * 老存档没有该字段（或用的是旧版服务端）时自动退回"ID + 数量"渲染。
     */
    private static ItemStack previewToStack(com.huhutalk.phone.ItemTransfer.Preview p) {
        if (p == null) {
            return ItemStack.EMPTY;
        }
        // 1) 有组件串：走缓存还原（返回副本，绝不让调用方改到缓存本体）
        String key = p.stackNbt;
        if (key != null && !key.isEmpty()) {
            ItemStack cached = PREVIEW_STACK_CACHE.get(key);
            if (cached == null) {
                if (PREVIEW_STACK_CACHE.size() >= PREVIEW_STACK_CACHE_MAX) {
                    PREVIEW_STACK_CACHE.clear();
                }
                cached = com.huhutalk.phone.ItemTransfer.Preview.decodeStack(key);
                PREVIEW_STACK_CACHE.put(key, cached);
            }
            if (!cached.isEmpty()) {
                ItemStack out = cached.copy();
                out.setCount(Math.max(1, p.count));
                return out;
            }
        }
        // 2) 兜底：只按物品 ID + 数量重建（旧存档 / 编码失败 / 未知物品）
        if (p.itemId == null || p.itemId.isEmpty()) {
            return ItemStack.EMPTY;
        }
        try {
            ResourceLocation rl = ResourceLocation.parse(p.itemId);
            Item it = BuiltInRegistries.ITEM.get(rl);
            ItemStack s = new ItemStack(it);
            s.setCount(Math.max(1, p.count));
            return s.isEmpty() ? ItemStack.EMPTY : s;
        } catch (Exception ex) {
            return ItemStack.EMPTY;
        }
    }

    /**
     * 物品/文件气泡：画预览图标(最多前3个)、额外文件数说明与状态行。
     * 左侧 = 女仆发来的（M→P，整块可点击领取）；右侧 = 我发出去的（P→M，只作发送留痕，不可领取）。
     */
    private ChatItemBubble.Metrics itemBubbleMetrics(Font font, int baseX, int phoneW, ChatMessage m) {
        boolean isPlayer = m.isPlayer();
        var payload = m.item();
        int count = payload.previews == null ? 0 : payload.previews.size();
        // used=true 的「特殊发送」（远程救援）：物品已被直接用掉，只展示效果文案，没有领取状态
        String lineB;
        if (isPlayer) {
            // 玩家侧（P→M）：这是"我发出去的文件"，没有领取概念 —— 只有"已发送"
            // （m.isPlayer() 为真的物品消息一律走这里，见 ChatPage 构造期的历史恢复）
            lineB = payload.total > 0
                    ? PhoneText.tr("gui.huhutalk.chat.sent_files", payload.total)
                    : PhoneText.tr("gui.huhutalk.chat.sent");
        } else if (payload.used) {
            // 效果文案是模组自有系统字段：每次显示按当前语言解析（新 SystemText 随语言切换，旧纯文本原样）。
            // 只动 effectText，不解析用户 message 或其它 payload 字段。
            lineB = (payload.effectText == null || payload.effectText.isEmpty())
                    ? PhoneText.tr("gui.huhutalk.chat.used") : PhoneText.system(payload.effectText);
        } else {
            lineB = payload.claimed() ? PhoneText.tr("gui.huhutalk.chat.received")
                    : (payload.pending > 0
                            ? PhoneText.tr("gui.huhutalk.chat.pending_files", payload.pending) : "");
        }
        return ChatItemBubble.measure(font, baseX, phoneW, isPlayer, count, payload.total, lineB, 0);
    }

    private int drawItemBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                               boolean showAvatar, boolean groupTop) {
        var metrics = itemBubbleMetrics(font, baseX, phoneW, m);
        int bubbleH = itemBubbleSize(), yTop = yBottom - bubbleH;
        boolean isPlayer = m.isPlayer();
        var payload = m.item();
        int bubbleColor = isPlayer ? 0xFF5294BF : (payload.used ? 0xFF4E6B5A : 0xFF525A6E);
        int stateColor = isPlayer ? 0xFFCFE8FF
                : (payload.used ? 0xFF9FE6B4 : (payload.claimed() ? 0xFF7FE08A : 0xFFFFE08A));
        ChatItemBubble.draw(g, font, metrics, yTop, isPlayer, bubbleColor, stateColor,
                i -> previewToStack(payload.previews.get(i)));

        if (showAvatar) {
            // 玩家侧头像在右（与玩家文字/图片气泡一致）
            drawAvatarPlaceholder(g, textAvatarLeft(baseX, phoneW, isPlayer), yTop, isPlayer);
        }
        if (groupTop) {
            String timeText = formatGameTime(m.gameTime());
            if (!timeText.isEmpty()) {
                float ts = PhoneText.scale(0.5f);
                int centerX = baseX + phoneW / 2;
                PhoneText.draw(g, font, timeText,
                        centerX - font.width(timeText) * ts / 2f, yTop - timeH(), 0xFF9A8A90, ts);
            }
        }
        return bubbleH + (groupTop ? timeH() : 0);
    }

    private void drawChatAvatar(GuiGraphics g, int x, int y, boolean own) {
        int size = avatarSize();
        // Flush the queued background before drawing the skin with immediate, scissored blits.
        g.flush();
        if (!own && demoOwner == null && playerId == null && MaidAvatarManager.getOrLoadTexture(stableId) == null) {
            PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, (size + 2) / 2, 0xFFFFFFFF);
            PhoneShapes.fillRoundedRect(g, x, y, size, size, size / 2, 0xFFF8D9E3);
            String label = maidName == null || maidName.isBlank() ? "?" : maidName.strip();
            String initial = label.substring(0, label.offsetByCodePoints(0, 1));
            Font font = Minecraft.getInstance().font;
            float scale = Math.min(PhoneText.scale(1f), size * .60f / Math.max(font.lineHeight, font.width(initial)));
            ModernInk.draw(g, font, initial, x + (size - font.width(initial) * scale) / 2,
                    y + (size - font.lineHeight * scale) / 2, 0xFF963A59, scale);
            return;
        }
        GroupAvatar.drawRound(g, x, y, size, () -> drawAvatarPlaceholder(g, x, y, own));
    }

    private void drawAvatarPlaceholder(GuiGraphics g, int x, int y, boolean isPlayer) {
        if (demoOwner != null) {
            demoOwner.avatar(g, demoOwner.source.subject(isPlayer ? demoLocalActor : demoPeerActor), x, y, avatarSize(), 0xFFB0BEC5);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (playerId != null) {
            UUID id = isPlayer && mc.player != null ? mc.player.getUUID() : playerId;
            PhoneImages.drawPlayerHead(g, id, x, y, avatarSize());
            return;
        }
        if (isPlayer) {
            // 玩家头像：皮肤纹理"头颅正面"8×8 区块（与消息列表页一致）
            if (mc.player instanceof AbstractClientPlayer acp) {
                ResourceLocation skin = acp.getSkin().texture();
                g.blit(skin, x, y, avatarSize(), avatarSize(), 8.0f, 8.0f, 8, 8, 64, 64);
            } else {
                g.fill(x, y, x + avatarSize(), y + avatarSize(), 0xFF8AAEE8);
            }
        } else {
            // 女仆头像：缓存的照片纹理（与消息列表页一致）；未加载时灰色占位
            ResourceLocation tex = MaidAvatarManager.getOrLoadTexture(stableId);
            if (tex != null) {
                int[] d = MaidAvatarManager.getTextureSize(stableId);
                int w = d != null ? d[0] : avatarSize();
                int h = d != null ? d[1] : avatarSize();
                g.blit(tex, x, y, avatarSize(), avatarSize(), 0.0f, 0.0f, w, h, w, h);
            } else {
                g.fill(x, y, x + avatarSize(), y + avatarSize(), 0xFFB0BEC5);
            }
        }
    }

    static List<String> inputLines(Font font, String text, int width) {
        return wrapToLines(font, text, Math.max(1, (int) ((width - PAD_X * 2) / uiScale())));
    }

    static int composerHeight(List<String> lines) {
        return Math.clamp(lines.size(), 1, MAX_VISIBLE_INPUT_LINES) * (lh() + 1) + composerPadding() * 2;
    }

    static void drawComposer(GuiGraphics g, Font font, int x, int y, int w, int h,
                             String text, String placeholder, List<String> lines, int start,
                             boolean active, int cursor) {
        if (modern()) {
            int radius = Math.min(h / 2, PhoneText.px(12));
            PhoneShapes.fillRoundedRect(g, x, y, w, h, radius, active ? (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFB23D66 : com.huhutalk.client.theme.ThemeManager.getActive().accent()) : 0xFFE7DCE3);
            PhoneShapes.fillRoundedRect(g, x + 1, y + 1, w - 2, h - 2, radius - 1,
                    active ? 0xFFFFFFFF : com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F3F6));
        } else PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, INPUT_BACKGROUND);
        int textX = x + PAD_X;
        boolean showCursor = active && System.currentTimeMillis() % 1000 < 500;
        if (text.isEmpty()) {
            int textY = y + (h - lh()) / 2;
            String visible = PhoneText.truncate(font, placeholder, Math.max(1, w - PAD_X * 2), uiScale());
            ModernInk.draw(g, font, visible, textX, textY, modern() ? 0xFF816F7C : 0xBF9E9E9E, uiScale());
            if (showCursor) drawComposerCursor(g, modern() ? textX - 2 : textX + (int) (font.width(visible) * uiScale()), textY);
            return;
        }
        int lineH = lh() + 1;
        int textY = y + composerPadding();
        for (int row = start; row < lines.size() && row < start + MAX_VISIBLE_INPUT_LINES; row++) {
            ModernInk.draw(g, font, lines.get(row), textX, textY + (row - start) * lineH, 0xFF4A3F44, uiScale());
        }
        if (showCursor) {
            int[] lineCol = cursorIndexToLineCol(lines, cursor);
            if (lineCol[0] >= start && lineCol[0] < start + MAX_VISIBLE_INPUT_LINES) {
                String prefix = lines.get(lineCol[0]).substring(0, lineCol[1]);
                drawComposerCursor(g, textX + (int) (font.width(prefix) * uiScale()), textY + (lineCol[0] - start) * lineH);
            }
        }
    }

    private static void drawComposerCursor(GuiGraphics g, int x, int y) {
        g.fill(x, y - 1, x + 1, y + lh(), 0xFF8A6A6A);
    }

    private static List<String> wrapToLines(Font font, String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            String test = current.toString() + c;
            if (font.width(test) > maxWidth && current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
            }
            current.append(c);
        }
        lines.add(current.toString());
        return lines;
    }

    static int[] cursorIndexToLineCol(List<String> lines, int cursorIndex) {
        int accumulated = 0;
        for (int i = 0; i < lines.size(); i++) {
            int lineLen = lines.get(i).length();
            if (cursorIndex <= accumulated + lineLen) {
                return new int[]{i, cursorIndex - accumulated};
            }
            accumulated += lineLen;
        }
        int lastIdx = lines.size() - 1;
        return new int[]{lastIdx, lines.get(lastIdx).length()};
    }

    static int composerCursorAt(Font font, List<String> lines, int start, double x, double y) {
        if (lines.isEmpty()) return 0;
        int row = Math.clamp((int) ((y - composerPadding()) / (lh() + 1)), 0, MAX_VISIBLE_INPUT_LINES - 1);
        int lineIndex = Math.min(start + row, lines.size() - 1);
        String line = lines.get(lineIndex);
        double textX = (x - PAD_X) / uiScale();
        int column = font.plainSubstrByWidth(line, (int) Math.max(0, textX)).length();
        return lineColToCursorIndex(lines, lineIndex, column);
    }

    private static int lineColToCursorIndex(List<String> lines, int targetLine, int targetCol) {
        int base = 0;
        for (int i = 0; i < targetLine; i++) {
            base += lines.get(i).length();
        }
        int maxCol = lines.get(targetLine).length();
        return base + Math.min(targetCol, maxCol);
    }

    public void moveCursorUp() {
        Font font = Minecraft.getInstance().font;
        int inputTextW = (int) (inputTextWidth() / uiScale());
        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        int[] lc = cursorIndexToLineCol(lines, cursorIndex);
        if (lc[0] > 0) {
            cursorIndex = lineColToCursorIndex(lines, lc[0] - 1, lc[1]);
        } else {
            cursorIndex = 0;
        }
        cursorIndex = Math.max(0, Math.min(currentInput.length(), cursorIndex));
        ensureCursorVisible();
    }

    public void moveCursorDown() {
        Font font = Minecraft.getInstance().font;
        int inputTextW = (int) (inputTextWidth() / uiScale());
        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        int[] lc = cursorIndexToLineCol(lines, cursorIndex);
        if (lc[0] < lines.size() - 1) {
            cursorIndex = lineColToCursorIndex(lines, lc[0] + 1, lc[1]);
        } else {
            cursorIndex = currentInput.length();
        }
        cursorIndex = Math.max(0, Math.min(currentInput.length(), cursorIndex));
        ensureCursorVisible();
    }

    /** 左键是否处于按下状态（用于"按住说话"的松手检测） */
    private static boolean isLeftMouseDown() {
        Minecraft mc = Minecraft.getInstance();
        return org.lwjgl.glfw.GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }

    // ==================== 附加栏工具（第5个"+"，传文件等） ====================

    private static final String[] EXTRA_TOOL_LABELS = {
            "gui.huhutalk.file_transfer.title",
            "gui.huhutalk.chat.voice_preview_title",
            "gui.huhutalk.chat.tool_audio_call",
            "gui.huhutalk.chat.tool_video_call"
    };
    static final int EXTRA_TOOL_FILE_TRANSFER = 0;
    static final int EXTRA_TOOL_VOICE_PREVIEW = 1;
    static final int EXTRA_TOOL_AUDIO_CALL = 2;
    static final int EXTRA_TOOL_VIDEO_CALL = 3;
    private static final int EXTRA_TOOL_CALL_MUTE = 4;
    private static final int[] MAID_EXTRA_TOOLS = {0, 1, 2, 3};
    private static final int[] PLAYER_EXTRA_TOOLS = {0, 2, 3};
    private static final int[] MAID_CONNECTED_TOOLS = {0, 1, 2, 3, 4};
    private static final int[] PLAYER_VOICE_CONNECTED_TOOLS = {0, 2, 4};
    private static final int[] PLAYER_VIDEO_CONNECTED_TOOLS = {0, 2, 3, 4};

    private int[] visibleExtraTools() {
        if (groupTools != null) return groupTools.groupExtraTools();
        if (callToolPhase() != CallToolPhase.CONNECTED) return playerId == null ? MAID_EXTRA_TOOLS : PLAYER_EXTRA_TOOLS;
        if (playerId == null) return MAID_CONNECTED_TOOLS;
        return canOpenVideo() ? PLAYER_VIDEO_CONNECTED_TOOLS : PLAYER_VOICE_CONNECTED_TOOLS;
    }

    private String extraToolLabel(int tool) {
        if (tool == EXTRA_TOOL_CALL_MUTE) {
            boolean muted = playerId == null ? VoiceCallClient.muted() : PlayerCallMediaClient.isMuted();
            return PhoneText.tr(muted ? "gui.huhutalk.call.unmute" : "gui.huhutalk.call.mute");
        }
        if (groupTools == null && (tool == EXTRA_TOOL_AUDIO_CALL || tool == EXTRA_TOOL_VIDEO_CALL)) {
            var phase = callToolPhase();
            if (phase == CallToolPhase.WAITING) return PhoneText.tr("gui.huhutalk.call.cancel_outgoing");
            if (phase == CallToolPhase.CONNECTED && tool == EXTRA_TOOL_AUDIO_CALL) return PhoneText.tr("gui.huhutalk.call.hangup");
        }
        return PhoneText.tr(EXTRA_TOOL_LABELS[tool]);
    }

    private CallIcon extraToolIcon(int tool) {
        return switch (tool) {
            case EXTRA_TOOL_FILE_TRANSFER -> CallIcon.FILE;
            case EXTRA_TOOL_VOICE_PREVIEW -> CallIcon.SPEAKER;
            case EXTRA_TOOL_AUDIO_CALL -> groupTools == null
                    && (callToolPhase() == CallToolPhase.WAITING || callToolPhase() == CallToolPhase.CONNECTED)
                    ? CallIcon.HANGUP : CallIcon.ANSWER;
            case EXTRA_TOOL_VIDEO_CALL -> groupTools == null && callToolPhase() == CallToolPhase.WAITING
                    ? CallIcon.HANGUP : CallIcon.VIDEO;
            case EXTRA_TOOL_CALL_MUTE -> (playerId == null ? VoiceCallClient.muted() : PlayerCallMediaClient.isMuted())
                    ? CallIcon.MIC_MUTED : CallIcon.MIC;
            default -> throw new IllegalArgumentException("Unknown chat tool: " + tool);
        };
    }

    /** 附加栏工具的圆角方框理想边长：跟随默认字体行高变化（约两倍行高），不写死像素。 */
    private static int toolTile() {
        return Math.max(10, Math.round(2 * lh()));
    }

    /**
     * 附加栏工具网格的私有布局快照。
     * <p>
     * <b>绘制、命中、面板高度全部共用同一份</b>：磁贴的实际矩形只由这里的 {@code tileS/cols}
     * 决定，不再让渲染与命中各算一套列宽/行高，窄屏换行时也不会点偏。
     */
    private record ExtraToolLayout(int padX, int padY, int gap, int labelH,
                                   int tileS, int cols, int rows, int statusH, int panelH) {
        int rowStep() { return tileS + labelH + PhoneText.px(2); }
        int gridX(int index) { return padX + (index % cols) * (tileS + gap); }
        int gridY(int index, int pTop) { return pTop + padY + (index / cols) * rowStep(); }
    }

    /**
     * 计算附加栏工具网格：先按可用宽度定列数，再同时受可用高度约束缩放磁贴。
     * <p>
     * 高度上限刻意扣掉当前输入框与顶部导航，保证面板顶部不会把聊天输入顶出可见区；
     * 磁贴的 x/y 由 {@link ExtraToolLayout} 统一给出，所以绘制和命中都不会越过面板可见区域。
     */
    private ExtraToolLayout extraToolLayout() {
        Font font = Minecraft.getInstance().font;
        int padX = PhoneText.px(8);
        int padY = PhoneText.px(6);
        int gap = PhoneText.px(6);
        int labelH = lh();
        int statusH = voiceToolStatusText().isEmpty() ? 0
                : PhoneText.height(font, PhoneText.scale(0.75f)) + PhoneText.px(4);
        int idealTile = toolTile();
        int availW = Math.max(1, phoneW() - padX * 2);
        int cols = Math.max(1, (availW + gap) / (idealTile + gap));
        int rows = Math.max(1, (visibleExtraTools().length + cols - 1) / cols);
        // 面板最多占到这里：当前输入框（含多行）和导航栏仍留在屏内，不会被无限挤压。
        int maxPanelH = Math.max(0, extBarTop(0) - inputHeight() - navH());
        int tileByW = Math.max(1, (availW - (cols - 1) * gap) / cols);
        int tileByH = Math.max(1,
                (maxPanelH - padY * 2 - statusH) / rows - labelH - PhoneText.px(2));
        int tileS = Math.max(1, Math.min(idealTile, Math.min(tileByW, tileByH)));
        int panelH = padY * 2 + rows * (tileS + labelH + PhoneText.px(2)) + statusH;
        return new ExtraToolLayout(padX, padY, gap, labelH, tileS, cols, rows, statusH, panelH);
    }

    /** 工具网格面板高度：与 {@link #extraToolLayout()} 的磁贴尺寸严格一致。 */
    private int extraToolsPanelH() {
        return extraToolLayout().panelH();
    }

    /** 绘制附加栏工具网格：app 风格圆角方块图标 + 名称（全部使用 {@link #extraToolLayout()} 的同一矩形）。 */
    private void renderToolsPanel(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        ExtraToolLayout layout = extraToolLayout();
        int tileS = layout.tileS();
        g.enableScissor(baseX, pTop, baseX + w, pBottom);
        int[] tools = visibleExtraTools();
        for (int i = 0; i < tools.length; i++) {
            int x = baseX + layout.gridX(i);
            int y = layout.gridY(i, pTop);
            // 防御：布局已把磁贴限制在面板内，这里再挡一次，绝不画到可见区域外。
            if (x < baseX || x + tileS > baseX + w || y < pTop || y + tileS > pBottom) {
                continue;
            }
            CallIcon icon = extraToolIcon(tools[i]);
            int background = switch (icon) {
                case HANGUP -> CallIcon.HANGUP_BACKGROUND;
                case ANSWER -> CallIcon.ANSWER_BACKGROUND;
                default -> 0xFFFFE7EF;
            };
            if (modern()) {
                int radius = Math.max(2, tileS / 3);
                PhoneShapes.fillRoundedRect(g, x, y + 1, tileS, tileS, radius, 0x1F542740);
                PhoneShapes.fillRoundedRect(g, x, y, tileS, tileS, radius, background == 0xFFFFE7EF ? 0xFFFFFFFF : background);
                g.flush();
                icon.drawCentered(g, x, y, tileS, tileS, tileS * 2 / 3);
            } else icon.drawButton(g, x, y, tileS, background);
            // 名称按单格实际宽度截断，绝不超过磁贴边界。
            String toolName = PhoneText.truncate(font, extraToolLabel(tools[i]), tileS,
                    PhoneText.scale(0.8f));
            if (modern()) ModernInk.draw(g, font, toolName,
                    x + (tileS - PhoneText.width(font, toolName, PhoneText.scale(.8f))) / 2f,
                    y + tileS + 1, 0xFF594152, PhoneText.scale(.8f));
            else PhoneText.draw(g, font, toolName,
                    x + (tileS - font.width(toolName) * PhoneText.scale(0.8f)) / 2f,
                    y + tileS + 1, 0xFF6A5A5A, PhoneText.scale(0.8f));
        }
        g.disableScissor();
        // 手动生成状态只在工具面板可见：生成中/已生成/失败都用玩家文案，不露错误码。
        String status = voiceToolStatusText();
        if (!status.isEmpty()) {
            float ts = PhoneText.scale(0.75f);
            String shown = PhoneText.truncate(font, status, w - layout.padX() * 2, ts);
            PhoneText.draw(g, font, shown, baseX + layout.padX(),
                    pBottom - layout.padY() - PhoneText.height(font, ts), 0xFF8A5B5B, ts);
        }
    }

    private String voiceToolStatusText() {
        if (demoIsolated) return "";
        CallToolPhase phase = callToolPhase();
        if (phase == CallToolPhase.WAITING) return PhoneText.tr("message.huhutalk.voice_call.dialing");
        if (phase == CallToolPhase.CONNECTED) return PhoneText.tr("gui.huhutalk.player_call.connected");
        if (playerId != null) return "";
        return switch (VoiceMessageClient.generationState()) {
            case GENERATING -> PhoneText.tr("gui.huhutalk.chat.voice_generating");
            case READY -> PhoneText.tr("gui.huhutalk.chat.voice_ready");
            case FAILED -> PhoneText.tr("gui.huhutalk.chat.voice_generate_failed");
            case IDLE -> "";
        };
    }

    /** 命中附加栏里的某个工具，返回 {@link #EXTRA_TOOLS} 下标；-1=未命中。 */
    private int hitExtraTool(double relX, double relY) {
        if (!panelAcceptsInput(4)) {
            return -1;
        }
        ExtraToolLayout layout = extraToolLayout();
        int pTop = panelTop(0);
        int pBottom = extBarTop(0);
        if (relY < pTop || relY >= pBottom) {
            return -1;
        }
        int tileS = layout.tileS();
        int[] tools = visibleExtraTools();
        for (int i = 0; i < tools.length; i++) {
            int x = layout.gridX(i);
            int y = layout.gridY(i, pTop);
            // 与 renderToolsPanel 使用完全相同的实际磁贴矩形（含可见边界）。
            if (x < 0 || x + tileS > phoneW() || y < pTop || y + tileS > pBottom) {
                continue;
            }
            if (relX >= x && relX < x + tileS && relY >= y && relY < y + tileS) {
                return tools[i];
            }
        }
        return -1;
    }

    /**
     * 打开选中的附加工具页面。
     * 音频/视频入口：先收起附加面板，再压入现有通话页；仅空闲时发起一次拨号。
     * 隔离演示页只消费点击，不打开真实通话页也不发包。
     */
    private void openExtraTool(int index) {
        if (groupTools != null) {
            groupTools.openGroupTool(index);
            return;
        }
        if (index == EXTRA_TOOL_FILE_TRANSFER) {
            openFileTransfer();
            return;
        }
        if (index == EXTRA_TOOL_VOICE_PREVIEW) {
            // 手动试听：固定测试句由服务端 SYNTHESIZE 生成；demo 页不发包、不写真实历史。
            // 面板保持打开，让生成中/已生成/失败状态在小字里可见。
            if (!demoIsolated) {
                VoiceMessageClient.generate(stableId);
            }
            PhoneOverlay.requestRedraw();
            return;
        }
        if (index == EXTRA_TOOL_AUDIO_CALL || index == EXTRA_TOOL_VIDEO_CALL || index == EXTRA_TOOL_CALL_MUTE) {
            handleCallTool(index);
        }
    }

    void openFileTransfer() {
        PhoneOverlay.pushPage(new FileTransferPage(this));
        setBottomPanel(-1, false);
    }

    void useGroupMemberTool(int tool) {
        showCallTools();
        openExtraTool(tool);
    }

    private void recordGroupVoice(VoiceSource source) {
        if (groupRecording || groupFinishing || !groupTools.canSendGroupMedia()) return;
        voiceSource = source;
        voiceFeedbackKey = null;
        groupRecording = groupRecorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                groupRecording = false;
                groupFinishing = false;
                groupTools.sendGroupMedia(MessageType.VOICE, "", wav);
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                groupRecording = false;
                groupFinishing = false;
                voiceFeedbackKey = "gui.huhutalk.chat.voice_recording_failed";
                PhoneOverlay.requestRedraw();
            }
        });
        if (groupRecording) HuhuTalkSounds.playVoiceHold();
        else voiceFeedbackKey = "gui.huhutalk.chat.voice_recording_failed";
        PhoneOverlay.requestRedraw();
    }

    private void playMaidMessageSound() {
        if (!NotificationManager.preferences(NotificationManager.ContactType.MAID, stableId).muted()) {
            HuhuTalkSounds.playMsgReceiveUi();
        }
    }

    private enum CallToolPhase { IDLE, WAITING, CONNECTED, BUSY }
    private CallEndSnapshot.Session maidDialSession;
    private boolean maidDialVideo;
    private long maidDialFirstFrame;
    private boolean openVideoOnConnect;

    public void dismissMaidDialing() {
        maidDialSession = null;
        maidDialFirstFrame = 0L;
    }

    private VoiceCallClient.OutgoingDial currentMaidDial() {
        if (maidDialSession == null) return null;
        if (PlayerIncomingCallUi.fullscreen() == null
                && PlayerIncomingCallUi.bubble() == null
                && !PhoneOverlay.isDemoFullscreenIncoming()) {
            var dial = VoiceCallClient.outgoingDial(stableId);
            if (dial != null && maidDialSession.equals(dial.session())) return dial;
        }
        dismissMaidDialing();
        PhoneOverlay.requestRedraw();
        return null;
    }

    public boolean renderMaidDialing(GuiGraphics g, int x, int y, int width, int height) {
        var dial = currentMaidDial();
        if (dial == null) return false;
        IncomingVideoCallScreen.renderDialing(g, stableId, maidName, maidDialVideo, x, y, width, height);
        if (maidDialFirstFrame == 0L) {
            maidDialFirstFrame = System.nanoTime();
        }
        return true;
    }

    public boolean clickMaidDialing(int width, int height, double x, double y, int button, int action) {
        var dial = currentMaidDial();
        if (dial == null) return false;
        if (maidDialFirstFrame == 0L && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            // The previous frame can still show the chat's cancel tool while dialing.
            return dial.acceptedAtNanos() != 0L;
        }
        if (IncomingVideoCallScreen.cancelClicked(width, height, x, y, button, action)) {
            dismissMaidDialing();
            VoiceCallClient.hangup();
            PhoneOverlay.requestRedraw();
        }
        return true;
    }
    private boolean openVoiceOnConnect;

    public ChatPage showCallTools() {
        setBottomPanel(4, false);
        return this;
    }

    private PlayerCallState playerCallForPeer() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.phase() != PlayerCallState.Phase.ENDED
                && (state.caller().uuid().equals(playerId) || state.recipient().uuid().equals(playerId)) ? state : null;
    }

    private CallToolPhase callToolPhase() {
        if (demoIsolated) return CallToolPhase.IDLE;
        if (playerId != null) {
            PlayerCallState state = playerCallForPeer();
            if (state != null) {
                if (state.phase() == PlayerCallState.Phase.CONNECTED) return CallToolPhase.CONNECTED;
                var local = Minecraft.getInstance().player;
                return local != null && state.caller().uuid().equals(local.getUUID())
                        ? CallToolPhase.WAITING : CallToolPhase.BUSY;
            }
            var pending = PlayerCallClient.pending();
            if (pending != null) {
                return pending.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL
                        && playerId.equals(pending.subject()) ? CallToolPhase.WAITING : CallToolPhase.BUSY;
            }
            var other = PlayerCallClient.snapshot();
            return other != null && other.phase() != PlayerCallState.Phase.ENDED ? CallToolPhase.BUSY : CallToolPhase.IDLE;
        }
        if (!MaidModPresence.isLoaded() || !VoiceCallClient.isActive()) return CallToolPhase.IDLE;
        if (!stableId.equals(VoiceCallClient.maidId())) return CallToolPhase.BUSY;
        return VoiceCallClient.phase() == null ? CallToolPhase.WAITING : CallToolPhase.CONNECTED;
    }

    void callFromProfile(boolean video) {
        // A second tap must never turn an outgoing call into cancel or hang up.
        if (callToolPhase() != CallToolPhase.IDLE) {
            showCallTools();
            return;
        }
        useGroupMemberTool(video ? EXTRA_TOOL_VIDEO_CALL : EXTRA_TOOL_AUDIO_CALL);
    }

    private void handleCallTool(int tool) {
        if (demoIsolated) return;
        boolean video = tool == EXTRA_TOOL_VIDEO_CALL;
        switch (callToolPhase()) {
            case BUSY -> { return; }
            case WAITING -> {
                if (tool == EXTRA_TOOL_CALL_MUTE) return;
                openVideoOnConnect = false;
                openVoiceOnConnect = false;
                if (playerId != null) PlayerCallClient.cancel();
                else VoiceCallClient.hangup();
            }
            case CONNECTED -> {
                if (tool == EXTRA_TOOL_CALL_MUTE) {
                    if (playerId == null) VoiceCallClient.toggleMute();
                    else PlayerCallMediaClient.setMuted(!PlayerCallMediaClient.isMuted());
                } else if (video) {
                    if (canOpenVideo()) openConnectedVideo();
                } else if (playerId == null) VoiceCallClient.hangup();
                else PlayerCallClient.hangup();
            }
            case IDLE -> {
                if (tool == EXTRA_TOOL_CALL_MUTE) return;
                if (playerId == null) {
                    if (MaidModPresence.isLoaded() && VoiceCallClient.dial(stableId, maidName)) {
                        var dial = VoiceCallClient.outgoingDial(stableId);
                        if (dial != null) {
                            maidDialSession = dial.session();
                            maidDialVideo = video;
                            maidDialFirstFrame = 0L;
                        }
                    }
                    break;
                }
                boolean requested = PlayerCallClient.dial(playerId,
                        video ? PlayerCallState.Kind.VIDEO : PlayerCallState.Kind.VOICE);
                openVideoOnConnect = requested && video;
                openVoiceOnConnect = requested && !video;
            }
        }
        PhoneOverlay.requestRedraw();
    }

    private boolean canOpenVideo() {
        var playerCall = playerId == null ? null : playerCallForPeer();
        return playerId == null || playerCall != null && playerCall.kind() == PlayerCallState.Kind.VIDEO;
    }

    private void openConnectedVideo() {
        openVideoOnConnect = false;
        PhoneOverlay.pushPage(playerId == null
                ? new VideoCallPage(stableId, maidName) : new VideoCallPage(playerId, maidName));
    }

    public void tickCallTools() {
        if (groupTools == null && playerId == null && !demoIsolated && !historicalMaid) {
            goalControls.tick(null, stableId);
        }
        var dial = currentMaidDial();
        if (dial != null && dial.acceptedAtNanos() != 0L && maidDialFirstFrame != 0L
                && System.nanoTime() - Math.max(maidDialFirstFrame, dial.sentAtNanos()) >= 1_000_000_000L) {
            dismissMaidDialing();
            PhoneOverlay.pushPage(new VideoCallPage(stableId, maidName, !maidDialVideo));
            return;
        }
        if (openVoiceOnConnect) {
            CallToolPhase phase = callToolPhase();
            if (phase != CallToolPhase.WAITING) openVoiceOnConnect = false;
            if (phase == CallToolPhase.CONNECTED && (playerId == null
                    || playerCallForPeer() != null && playerCallForPeer().kind() == PlayerCallState.Kind.VOICE)) {
                PhoneOverlay.pushPage(playerId == null
                        ? new VideoCallPage(stableId, maidName, true) : new VideoCallPage(playerId, maidName, true));
            }
        }
        if (!openVideoOnConnect) return;
        CallToolPhase phase = callToolPhase();
        if (phase == CallToolPhase.CONNECTED && canOpenVideo()) openConnectedVideo();
        else if (phase != CallToolPhase.WAITING) openVideoOnConnect = false;
    }

    /** 绘制语音面板里的圆形"按住说话"大按钮（#de7e7e 底白字，居中，直径 = 扩展栏高度 5/6） */
    private void renderVoiceButton(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        int d = voiceBtnD();
        int cx = baseX + w / 2;
        int cy = (pTop + pBottom) / 2;
        var playerVoiceState = playerId == null ? null : PlayerConversationClient.voiceState(playerId);
        boolean recording = groupTools == null ? voiceActive : groupRecording;
        boolean processing = groupTools != null ? groupFinishing : !recording && (playerId == null ? VoiceInput.isBusy()
                : playerVoiceState == PlayerConversationClient.VoiceState.PROCESSING || playerVoiceState == PlayerConversationClient.VoiceState.SENDING);
        if (playerId != null) {
            voiceFeedbackKey = playerVoiceState == PlayerConversationClient.VoiceState.FAILED
                    ? (PlayerConversationClient.voiceRetryable(playerId) ? "gui.huhutalk.chat.voice_upload_failed" : "gui.huhutalk.chat.voice_recording_failed")
                    : null;
            if (processing) PhoneOverlay.requestRedraw();
        }
        // 录音中高亮为更深的强调色，处理中显示为中性灰
        int color = recording ? 0xFFC2605A : processing ? 0xFF9A8A8A : 0xFFDE7E7E;
        if (modern()) {
            color = recording ? 0xFFB42F48 : processing ? 0xFF786975 : (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFAA365C : com.huhutalk.client.theme.ThemeManager.getActive().accent());
            int rim = PhoneText.px(3);
            PhoneShapes.fillRoundedRect(g, cx - d / 2 - rim, cy - d / 2 - rim, d + rim * 2,
                    d + rim * 2, d / 2 + rim, 0xFFF4DDE6);
        }
        PhoneShapes.fillRoundedRect(g, cx - d / 2, cy - d / 2, d, d, d / 2, color);
        String label = recording ? PhoneText.tr("gui.huhutalk.chat.voice_release")
                : processing ? PhoneText.tr("gui.huhutalk.chat.voice_processing")
                : playerId != null && playerVoiceState == PlayerConversationClient.VoiceState.FAILED && PlayerConversationClient.voiceRetryable(playerId)
                ? PhoneText.tr("gui.huhutalk.player_chat.retry") : PhoneText.tr("gui.huhutalk.chat.voice_hold");
        float ts = PhoneText.scale(0.9f);
        PhoneText.draw(g, font, label, cx - font.width(label) * ts / 2f,
                cy - Minecraft.getInstance().font.lineHeight * ts / 2f, 0xFFFFFFFF, ts);
        if (voiceFeedbackKey != null) {
            String feedback = PhoneText.tr(voiceFeedbackKey);
            if (playerId != null && PlayerConversationClient.voiceRetryable(playerId)) feedback += " " + PhoneText.tr("gui.huhutalk.player_chat.retry");
            String status = PhoneText.truncate(font, feedback,
                    w - PhoneText.px(12), PhoneText.scale(0.72f));
            PhoneText.draw(g, font, status, cx - font.width(status) * PhoneText.scale(0.72f) / 2f,
                    cy + d / 2 + PhoneText.px(4), 0xFF8A5B5B, PhoneText.scale(0.72f));
        }
    }

    // ==================== 拍照（📷）& 图片（🖼️） ====================

    /** 进入相机模式（替代聊天界面）。默认后摄；进入时清掉上一次的前摄残留。 */
    private String cameraShotKey() { return groupTools == null ? CAM_SHOT_KEY : groupCameraKey; }

    private void enterCameraMode() {
        if (voiceActive) {
            stopVoice(true);
        }
        voicePlayer.reset();
        grip.reset();
        cameraActive = true;
        orientation = com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT;
        cameraShot = null;
        frontCamera = false;
        selfieShotPending = false;
        selfieRequestSeq++;
        setBottomPanel(-1, false);
        PhoneOverlay.requestRedraw();
    }

    /** 退出相机模式，回到聊天界面。前摄标志一并重置回默认后摄；作废在途前摄请求。 */
    private void exitCameraMode() {
        cameraActive = false;
        cameraShot = null;
        frontCamera = false;
        selfieShotPending = false;
        selfieRequestSeq++;
        if (groupTools != null && PhoneOverlay.getCurrentPage() == this) {
            releaseGroupCameraTexture();
            PhoneOverlay.popPage();
        }
        PhoneOverlay.requestRedraw();
    }

    /**
     * 右键返回（全局右键回调）：相机模式下的语义与侧键 5 完全一致（见 {@link #cameraBackAction()}）——
     * 已拍成时先"取消这张、回取景中"，取景中才退出相机回聊天。
     * 返回 true 表示已消费，上层（PhoneOverlay）不应再 popPage。
     */
    public boolean onBackPressed() {
        if (cameraActive) {
            cameraBackAction();
            return true;
        }
        return false;
    }

    /** 相机取景框底（内容相对坐标，上方为取景区域，下方为控件条） */
    private int cameraViewBottom() {
        return phoneH() - PhoneText.px(44);
    }

    /**
     * 相机"这一张还没确认的照片"在图库/纹理里的固定 key。
     * <p>
     * 独立相机（{@code PhoneCameraPage}）刻意用另一个 key，两个相机不能共用：
     * 共用会让"独立相机拍一张"把聊天页正在等确认的那张覆盖掉。
     */
    private static final String CAM_SHOT_KEY = "__camshot__";

    /** 取景中：快门直径 = 手机宽度 × 此比例（≈ 上一版 0.30 的一半，实机反馈"太大"） */
    private static final float SHUTTER_W_RATIO = 0.15f;
    /** 快门直径下限（逻辑像素，随全局字体倍率缩放） */
    private static final int SHUTTER_MIN = 9;

    /**
     * <b>取景中</b>底部控件条的布局参数（渲染与命中共用同一份，避免两处各写一套导致脱节）。
     *
     * <h2>版面构成（自左向右）</h2>
     * <ul>
     *   <li><b>上一张预览</b>：固定贴左，显示"上一次拍到的那张"（没拍过就不画）。</li>
     *   <li><b>快门</b>：居中，直径 = 手机宽 × {@link #SHUTTER_W_RATIO}，圆内写玩家绑定的确认键名。</li>
     * </ul>
     * 已拍成页<b>不用</b>这套：它整块内容区铺照片，按钮走 {@link #shotBarLayout}。
     *
     * @return {barTop, barH, thumbX, thumbY, thumbSize, shutterX, shutterY, shutterD}
     */
    private int[] cameraBarLayout(int w) {
        int h = phoneH();
        int barTop = cameraViewBottom();
        int barH = Math.max(PhoneText.px(24), h - barTop);
        int edge = PhoneText.px(5);

        int thumbSize = Math.max(PhoneText.px(14), barH - 8);
        int thumbX = edge;
        int thumbY = barTop + (barH - thumbSize) / 2;

        int shutterD = Math.max(PhoneText.px(SHUTTER_MIN), Math.round(w * SHUTTER_W_RATIO));
        int shutterX = w / 2 - shutterD / 2;
        int shutterY = barTop + (barH - shutterD) / 2;

        return new int[]{barTop, barH, thumbX, thumbY, thumbSize, shutterX, shutterY, shutterD};
    }

    /**
     * 取景中底部控件条上「前/后摄切换按钮」的布局（渲染与命中共用）。
     * <p>
     * 优先贴控件条右缘，与居中的快门<b>刻意分开</b>；极窄 GUI 放不下时缩成简短提示并移到
     * 取景框右上角，绝不覆盖快门。
     * 相机全程没有光标，这颗按钮实际靠 V 键触达；命中区仍然与渲染对齐，将来放开光标即可复用。
     *
     * @return {x, y, w, h}，内容区相对坐标
     */
    private int[] cameraToggleLayout(int w) {
        int barTop = cameraViewBottom();
        int barH = Math.max(PhoneText.px(24), phoneH() - barTop);
        int edge = PhoneText.px(5);
        int h = Math.max(PhoneText.px(14), barH - 8);
        // 与居中快门留出间隙：先算快门右缘，切换胶囊只能落在它右边；极窄时移到取景框右上角，
        // 绝不与快门重叠（这是需求硬约束）。
        int shutterD = Math.max(PhoneText.px(SHUTTER_MIN), Math.round(w * SHUTTER_W_RATIO));
        int gap = PhoneText.px(3);
        int shutterRight = w / 2 + shutterD / 2;
        int maxBw = w - edge - shutterRight - gap;
        int minBw = PhoneText.px(18);
        if (maxBw >= minBw) {
            int want = Math.max(PhoneText.px(34), w / 3);
            int bw = Math.min(want, maxBw);
            return new int[]{w - edge - bw, barTop + (barH - h) / 2, bw, h};
        }
        // 极窄 GUI：控件条右侧真的放不下 → 缩成简短状态+V 提示，贴取景框右上角，彻底避开中央快门
        int bw = Math.min(Math.max(PhoneText.px(18), w / 4), Math.max(1, w - edge * 2));
        return new int[]{w - edge - bw, navH() + PhoneText.px(10), bw, h};
    }

    /**
     * 相机模式「主操作」——对应玩家绑定的<b>屏幕确认键</b>（默认鼠标侧键 4）。
     * <ul>
     *   <li>取景中 → 拍照；</li>
     *   <li>已拍成 → 确认发送（选中这张、回聊天，随后随文字一起发出）。</li>
     * </ul>
     * <p>
     * <b>为什么不走"合成坐标点击"</b>：早先的实现让 {@code PhoneOverlay} 把侧键翻译成一个屏幕坐标，
     * 再由页面做命中判定。那等于把"键位 → 意图"的映射埋进坐标算术里 ——
     * 排版一改，命中区就可能挪位或与邻区重叠，表现为"按了这个键却触发了那个动作"或"根本没反应"。
     * 现在改为**直接调用语义方法**：键位映射是显式的，与渲染排版彻底解耦。
     */
    @Override
    public void cameraPrimaryAction() {
        if (cameraShot != null) {
            confirmPhoto();
        } else {
            takePhoto();
        }
    }

    /**
     * 相机模式「返回/取消」——对应玩家绑定的<b>屏幕返回键</b>（默认鼠标侧键 5）。
     * <ul>
     *   <li><b>取景中</b> → 退出相机模式，回聊天；</li>
     *   <li><b>已拍成</b> → <b>取消这一张</b>（丢弃），留在相机里回到取景中重拍。</li>
     * </ul>
     * <p>
     * <b>为什么两个状态不能共用一个 {@code exitCameraMode()}</b>：已拍成页的这颗键语义是
     * "这张不要了，重新取景"，与真机相机的取消键一致；退出相机是<b>取景中</b>才干的事。
     * 早先两个状态都走 {@code exitCameraMode()}，于是"重拍"直接把人扔回了聊天页（实机反馈）。
     * <p>
     * 丢弃的那张仍会作为左侧「上一张」缩略图留着（{@code lastCamShotKey} 不动）——
     * 真机相机的左下角缩略图显示的正是刚拍/刚删的那张，且它是"我拍到过什么"的视觉记录。
     */
    @Override
    public void cameraBackAction() {
        if (cameraShot != null) {
            cameraShot = null;
            PhoneOverlay.requestRedraw();
            return;
        }
        exitCameraMode();
    }

    /**
     * 相机模式「保存到相册」——对应<b>长按</b>屏幕确认键。
     * <p>
     * 只在已拍成时有效（没有照片就无事发生），且保存后<b>留在已拍成页</b>：
     * 玩家接着可以确认发送，或返回重来，两个方向都还留着。
     */
    @Override
    public void cameraSaveAction() {
        savePhoto();
    }

    /**
     * 渲染相机界面。两个状态的版面差别很大，所以直接分派：
     * <ul>
     *   <li><b>取景中</b>：透明取景框（游戏透出）+ 四角边框 + 十字准星 + 底部控件条
     *       —— 见 {@link #renderViewfinder}；</li>
     *   <li><b>已拍成</b>：<b>全屏</b>铺刚拍的这张照片（不透明，盖掉取景框与背后的世界）
     *       + 底部「重拍 / 发送」两颗按钮 —— 见 {@link #renderShotPreview}。</li>
     * </ul>
     */
    private void renderCameraMode(GuiGraphics g, Font font, int baseX, int baseY, int w) {
        int h = phoneH();
        if (PhoneOverlay.isModelScreen() && PhoneOverlay.isLandscapeCameraPreview()) {
            if (modern()) {
                LandscapePhoneViewfinder.renderModern(g, font, baseX, baseY, w, h, frontCamera,
                        lastCamShotKey, grip.press() > 0.0F);
            } else {
                LandscapePhoneViewfinder.render(g, font, baseX, baseY, w, h, frontCamera, lastCamShotKey);
            }
            return;
        }
        int navH = navH();
        boolean shot = cameraShot != null;

        // 顶部导航（不透明，保证返回/标题可读）—— 两个状态共用
        g.fill(baseX, baseY, baseX + w, baseY + navH, 0xFFDE7E7E);
        // 顶栏左右两段文字：左「< 返回 <返回键名>」，右「拍照」；
        // **已拍成时右段改成「长按<确认键名>保存」**（保存只有长按这一个入口，
        // 所以只能把这条手势写在标题位上）。
        // 键名是玩家绑定的、可能很长，所以两段**共用同一个缩放**：宁可一起缩，也不让它们撞在一起。
        String backHint = PhoneText.tr("gui.huhutalk.camera.back_hint", cameraKeyHint(false));
        // 右段：已拍成 → 长按保存提示；取景中 → 后摄「拍照」/ 前摄「自拍」。
        // 前/后摄的切换键位提示由底部那颗切换按钮负责，标题不重复。
        String title = shot
                ? PhoneText.tr("gui.huhutalk.chat.camera.hold_save", cameraKeyHint(true))
                : PhoneText.tr(frontCamera ? "gui.huhutalk.camera.selfie" : "gui.huhutalk.camera.photo");
        float barTs = PhoneText.scale(0.85f);
        int barAvail = w - PhoneText.px(10) - PhoneText.px(6);      // 左右边距 + 两段之间的间隔
        int barRaw = font.width(backHint) + font.width(title);
        if (barRaw > 0) {
            barTs = Math.min(barTs, barAvail / (float) barRaw);
        }
        barTs = Math.max(barTs, 0.40f);
        float barTextY = baseY + navH / 2f - font.lineHeight * barTs / 2f;
        PhoneText.draw(g, font, backHint, baseX + PhoneText.px(4), barTextY, 0xFFFFFFFF, barTs);
        PhoneText.draw(g, font, title, baseX + w - PhoneText.px(6) - font.width(title) * barTs,
                barTextY, 0xFFFFFFFF, barTs);

        if (shot) {
            renderShotPreview(g, font, baseX, baseY, w, h, navH);
        } else {
            renderViewfinder(g, font, baseX, baseY, w, h, navH);
        }
    }

    /**
     * 取景中：透明取景框（游戏画面透出来）+ 四角边框 + 十字准星 + 底部控件条
     * （左「上一张」预览、中圆形快门）。
     */
    private void renderViewfinder(GuiGraphics g, Font font, int baseX, int baseY, int w, int h, int navH) {
        int viewTop = baseY + navH + PhoneText.px(8);
        int viewBottom = baseY + cameraViewBottom();
        int cx = baseX + w / 2;
        int cy = (viewTop + viewBottom) / 2;

        // 取景框：透明背景（游戏透出），仅画四角边框 + 十字准星
        int fr = PhoneText.px(2);      // 框线宽
        int corner = PhoneText.px(16); // 四角边长
        int l = baseX + PhoneText.px(8), r = baseX + w - PhoneText.px(8);

        // 前摄：先用核心镜像画面把取景框覆盖（不透明，左右镜像的自拍预览），再在其上叠四角框与准星。
        // 后摄保持"什么都不铺"，游戏画面从取景框透出来 —— 这是两套相机唯一的观感差异。
        if (frontCamera) {
            drawSelfiePreview(g, font, l, viewTop, r - l, viewBottom - viewTop);
        }

        g.fill(l, viewTop, l + corner, viewTop + fr, 0xCCFFFFFF);
        g.fill(r - corner, viewTop, r, viewTop + fr, 0xCCFFFFFF);
        g.fill(l, viewBottom - fr, l + corner, viewBottom, 0xCCFFFFFF);
        g.fill(r - corner, viewBottom - fr, r, viewBottom, 0xCCFFFFFF);
        g.fill(l, viewTop, l + fr, viewTop + corner, 0xCCFFFFFF);
        g.fill(r - fr, viewTop, r, viewTop + corner, 0xCCFFFFFF);
        g.fill(l, viewBottom - corner, l + fr, viewBottom, 0xCCFFFFFF);
        g.fill(r - fr, viewBottom - corner, r, viewBottom, 0xCCFFFFFF);
        g.fill(cx - 10, cy - 1, cx + 10, cy + 1, 0xAAFFFFFF);
        g.fill(cx - 1, cy - 10, cx + 1, cy + 10, 0xAAFFFFFF);

        // 底部控件条：半透明黑，衬托控件可读
        g.fill(baseX, viewBottom, baseX + w, baseY + h, 0x88000000);

        int[] L = cameraBarLayout(w);
        int thumbX = L[2], thumbY = L[3], thumbSize = L[4];
        int shutterX = L[5], shutterY = L[6], shutterD = L[7];

        // 左侧：上一张图片预览（"上一次拍到的那张"；没拍过时 lastCamShotKey 为 null，不画）
        if (lastCamShotKey != null) {
            ResourceLocation tex = PhotoLibrary.getOrLoadTexture(lastCamShotKey);
            // getTextureSize 永不返回 null（取不到时兜底 24×24），所以不判空
            int[] d = PhotoLibrary.getTextureSize(lastCamShotKey);
            if (tex != null) {
                int tx = baseX + thumbX;
                int ty = baseY + thumbY;
                PhoneShapes.fillRoundedRect(g, tx, ty, thumbSize, thumbSize, PhoneText.px(3), 0xCCFFFFFF);
                g.flush();
                g.blit(tex, tx, ty, thumbSize, thumbSize, 0.0f, 0.0f, d[0], d[1], d[0], d[1]);
            }
        }

        // 中间：圆形快门（白圈 + 粉芯），**圆内写玩家绑定的确认键名**。
        // 直径只有上一版的一半，所以键名要自适应字号：以圆的内接矩形为可用区
        // （宽 ≈ 0.86d、高 ≈ 0.52d），两个方向同时收缩取小；倍率随全局字体倍率走，
        // 玩家用 3 倍 GUI 时这些逻辑像素会整体放大，所以这个比例是可读的（用户拍板）。
        int sx = baseX + shutterX;
        int sy = baseY + shutterY;
        int ring = Math.max(2, shutterD / 10);
        PhoneShapes.fillRoundedRect(g, sx, sy, shutterD, shutterD, shutterD / 2, 0xFFFFFFFF);
        int inner = shutterD - ring * 2;
        PhoneShapes.fillRoundedRect(g, sx + ring, sy + ring, inner, inner, inner / 2, 0xFFDE7E7E);

        String key = cameraKeyHint(true);
        int keyW = Math.max(1, font.width(key));
        // 以**粉芯**（inner）为可用区而不是整个圆：白圈还要占 ring 像素，
        // 键名压到白圈上会糊在一起
        float ts = Math.min(inner * 0.86f / keyW, inner * 0.52f / Math.max(1f, font.lineHeight));
        ts = Math.max(0.20f, Math.min(ts, 0.70f));
        PhoneText.draw(g, font, key, sx + (shutterD - keyW * ts) / 2f,
                sy + (shutterD - font.lineHeight * ts) / 2f, 0xFFFFFFFF, ts);

        // 右侧：前/后摄切换按钮。相机没有光标，真正触达靠 V 键；
        // 按钮负责把"现在是前摄还是后摄 + 按哪个键切"这两件事说清楚。
        drawCameraToggle(g, font, baseX, baseY, w);
    }

    /**
     * 在取景框内画出核心的前摄离屏镜像画面。
     * <p>
     * 只镜像左右、固定 2:3：{@link SelfieCameraTarget#renderPreviewFit} 内部做等比 letterbox，
     * 所以无论手机多宽、GUI Scale 多大，400×600 的取景画面都不会被拉变形。
     * <p>
     * ⚠ 前摄取景矩形<b>永远 opaque 填黑</b>：准备中/失败时绝不把主视角画面或世界透出来冒充自拍，
     * 而是给一句短状态（用 {@link SelfieCameraTarget#isReady()} / {@link SelfieCameraTarget#isFailed()} 区分）。
     */
    private void drawSelfiePreview(GuiGraphics g, Font font, int x, int y, int w, int h) {
        if ((!frontCamera && !isRearLandscapeMode()) || w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + h, 0xFF000000);
        if (SelfieCameraTarget.isReady()) {
            SelfieCameraTarget.renderPreviewFit(g, x, y, w, h);
            return;
        }
        String hint = PhoneText.tr(SelfieCameraTarget.isFailed()
                ? (frontCamera ? "gui.huhutalk.camera.front_unavailable" : "gui.huhutalk.camera.rear_unavailable")
                : (frontCamera ? "gui.huhutalk.camera.front_preparing" : "gui.huhutalk.camera.rear_preparing"));
        float ts = Math.min(PhoneText.scale(0.8f), (w - PhoneText.px(8)) / Math.max(1f, (float) font.width(hint)));
        ts = Math.max(0.25f, ts);
        PhoneText.draw(g, font, hint, x + (w - font.width(hint) * ts) / 2f,
                y + (h - font.lineHeight * ts) / 2f, 0xFFCCCCCC, ts);
    }

    /**
     * 底部控件条（极窄时贴取景框右上角）的前/后摄切换按钮：圆角胶囊 + 简短状态 + 切换键名。
     * <p>
     * 单行自适应宽度（键名可能很长）；极窄 GUI 下缩到取景框右上角，绝不覆盖中央快门。
     * 相机没有光标，所以它<b>不可点</b>（命中区另见 {@link #handleCameraClick}），只作提示。
     */
    private void drawCameraToggle(GuiGraphics g, Font font, int baseX, int baseY, int w) {
        if (!supportsCameraFacingSwitch() || cameraShot != null) {
            return;
        }
        int[] tr = cameraToggleLayout(w);
        int tx = baseX + tr[0];
        int ty = baseY + tr[1];
        int tw = tr[2];
        int th = tr[3];
        if (tw <= 0 || th <= 0) {
            return;
        }
        PhoneShapes.fillRoundedRect(g, tx, ty, tw, th, th / 2, 0xCC000000);
        // 简短状态 + 切换键名，单行自适应：极窄 GUI 下按宽度缩小，不换行、不溢出、更不撞中央快门
        String label = PhoneText.tr(frontCamera ? "gui.huhutalk.camera.front" : "gui.huhutalk.camera.back",
                cameraFacingKeyHint());
        label += "  " + PhoneText.tr(orientation == com.huhutalk.api.phone.camera.PhotoOrientation.PORTRAIT ? "gui.huhutalk.camera.portrait" : "gui.huhutalk.camera.landscape", ClientModEvents.PHONE_CAMERA_ORIENTATION.getTranslatedKeyMessage().getString());
        float ts = Math.min(PhoneText.scale(0.8f),
                (tw - PhoneText.px(6)) / Math.max(1f, (float) font.width(label)));
        ts = Math.max(0.20f, ts);
        PhoneText.draw(g, font, label, tx + (tw - font.width(label) * ts) / 2f,
                ty + (th - font.lineHeight * ts) / 2f, 0xFFFFFFFF, ts);
    }

    /**
     * 已拍成：<b>全屏</b>铺刚拍的这张照片让玩家确认效果，底部给「重拍 / 发送」两颗按钮。
     *
     * <h2>为什么是"全屏铺"而不是"缩略图 + 确认胶囊"（旧版）</h2>
     * 旧版把照片缩成左下角 {@code THUMB_SHOT}(24px) 的一小块，右边再放一颗「按…确认」胶囊 ——
     * 玩家要确认的恰恰是<b>照片本身</b>，结果它最小。真机相机/QQ 的拍照成功页都是
     * <b>把刚拍的那张放大到满屏</b>让你决定"要还是不要"，这里改成一样的做法。
     * <p>
     * 这个状态<b>不能透明</b>（见 {@link #cameraScreenTransparent()}），
     * 也不能连拍 —— 照片已经占据整块内容区，取景框和快门都不在了。
     *
     * @param navH 顶栏高度；照片从顶栏下沿铺到内容区底沿
     */
    private void renderShotPreview(GuiGraphics g, Font font, int baseX, int baseY, int w, int h, int navH) {
        int top = baseY + navH;
        int bottom = baseY + h;

        // 照片铺满顶栏以下的整块内容区。用 cover（居中裁切）而不是拉伸：
        // 截图比例和手机屏比例几乎不会一致，拉伸会把画面压扁。
        ResourceLocation tex = PhotoLibrary.getOrLoadTexture(cameraShotKey());
        // getTextureSize 永不返回 null（取不到时兜底 24×24），所以不判空
        int[] dim = PhotoLibrary.getTextureSize(cameraShotKey());
        // 底色兜底：纹理万一没加载出来，也要挡住背后的世界（否则又变成"能看到背后的场景"）
        g.fill(baseX, top, baseX + w, bottom, 0xFF101010);
        if (tex != null) {
            PhoneImages.drawFit(g, tex, baseX, top, w, bottom - top, dim[0], dim[1]);
        }

        // 照片与按钮之间压一条暗带：按钮是压在照片上的，没有它，
        // 照片内容一花按钮就糊得看不清（这是全屏预览相对于缩略图版新引入的问题）。
        // ⚠ shotBarLayout 给的是**内容相对坐标**，画的时候要加 baseY。
        int[] L = shotBarLayout(w, h);
        int scrimTop = baseY + L[1] - PhoneText.px(6);
        g.fill(baseX, scrimTop, baseX + w, bottom, 0x66000000);

        // 左「重拍」（次要：白底红字） / 右「发送」（主操作：红底白字）
        drawActionPill(g, font, baseX + L[0], baseY + L[1], L[2], L[3],
                0xECFFFFFF, 0xFFDE7E7E, PhoneText.tr("gui.huhutalk.camera.retake", cameraKeyHint(false)));
        drawActionPill(g, font, baseX + L[4], baseY + L[5], L[6], L[7],
                0xFFDE7E7E, 0xFFFFFFFF, PhoneText.tr("gui.huhutalk.chat.camera.send", cameraKeyHint(true)));
    }

    /** 画一颗动作胶囊：底色 + 居中文字；文字字号自适应胶囊宽度（键名可能很长）。 */
    private void drawActionPill(GuiGraphics g, Font font, int x, int y, int w, int h,
                                int bgColor, int textColor, String label) {
        PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, bgColor);
        float ts = Math.min(PhoneText.scale(1.0f), (w - PhoneText.px(6)) / Math.max(1f, (float) font.width(label)));
        ts = Math.max(0.25f, ts);
        float tw = font.width(label) * ts;
        PhoneText.draw(g, font, label, x + (w - tw) / 2f,
                y + (h - font.lineHeight * ts) / 2f, textColor, ts);
    }

    /**
     * 已拍成页底部两颗按钮的布局（渲染与命中共用同一份，避免两处各写一套导致脱节）。
     *
     * @return {retakeX, retakeY, retakeW, retakeH, sendX, sendY, sendW, sendH}，内容区相对坐标
     */
    private int[] shotBarLayout(int w, int h) {
        int margin = PhoneText.px(8);
        int gap = PhoneText.px(6);
        int btnH = Math.max(PhoneText.px(20), Math.round(h * 0.085f));
        // 宽度直接对半分，**不给固定最小宽度**：给了最小宽度在小手机/大字体倍率下
        // 右按钮会顶出屏幕（w=60、uiScale=2 时能溢出 14px）。宁可按钮窄、字号跟着缩，
        // 也不能画到手机外面去 —— 字号由 drawActionPill 按胶囊宽度自适应。
        int btnW = Math.max(1, (w - margin * 2 - gap) / 2);
        int y = h - PhoneText.px(8) - btnH;
        return new int[]{margin, y, btnW, btnH, margin + btnW + gap, y, btnW, btnH};
    }

    /**
     * 取当前玩家绑定键位的显示名（例如 {@code 鼠标侧键 4} 或 {@code N}）。
     * <p>
     * 必须走 {@code getTranslatedKeyMessage()} 而不是硬编码字符串：玩家把键改绑到 N 之后，
     * 界面上的提示要立刻跟着变成"按 N 确认"，而不是继续写着侧键 4。
     * 这也正是"界面即文档"这层意思 —— 提示与实际手感永远一致。
     */
    private String cameraKeyHint(boolean confirmButton) {
        var mapping = confirmButton
                ? ClientModEvents.PHONE_CLICK
                : ClientModEvents.PHONE_BACK;
        return mapping.getTranslatedKeyMessage().getString();
    }

    /** 前/后摄切换键的显示名（默认 V，玩家可改绑；必须动态取而不是硬编码）。 */
    private String cameraFacingKeyHint() {
        return ClientModEvents.PHONE_CAMERA_FACING.getTranslatedKeyMessage().getString();
    }

    /**
     * 相机界面的鼠标点击处理。
     * <p>
     * <b>命中区必须与渲染的排版一致</b>：布局参数复用与渲染完全相同的
     * {@link #shotBarLayout} / {@link #cameraBarLayout}，两处一旦脱节就会出现
     * "点了个空"或"点到了隔壁按钮"。
     * <p>
     * ⚠ 当前相机界面是<b>独占输入</b>的（不画光标、Overlay 层就把点击吞掉了），
     * 所以这条通路实际走不到 —— 但保留它并让它与渲染对齐，是为了让将来
     * "允许在已拍成页用光标点按钮"（见 {@code PhoneCameraHost#cameraInputExclusive}）
     * 只需要把那个判据改一行，而不用重新补一套命中逻辑。
     */
    private boolean handleCameraClick(double relX, double relY, int w) {
        // 左上角返回（含 nav 条左侧那颗"返回 <键名>"）
        if (relY >= 0 && relY <= navH() && relX >= 0 && relX <= PhoneText.px(84)) {
            cameraBackAction();
            return true;
        }
        if (cameraShot != null) {
            // 已拍成：底部「重拍 / 发送」两颗按钮
            int[] L = shotBarLayout(w, phoneH());
            if (hit(relX, relY, L[0], L[1], L[2], L[3])) {
                cameraBackAction();      // 重拍 = 丢弃这张、回取景
                return true;
            }
            if (hit(relX, relY, L[4], L[5], L[6], L[7])) {
                cameraPrimaryAction();   // 发送 = 选中这张、回聊天
                return true;
            }
            return true;
        }
        int[] L = cameraBarLayout(w);
        int barTop = L[0];
        int thumbX = L[2], thumbY = L[3], thumbSize = L[4];
        int shutterX = L[5], shutterY = L[6], shutterD = L[7];

        // 左侧预览：点它 = 取消/返回（与侧键 5 同义，鼠标用户也有出路）
        if (lastCamShotKey != null && hit(relX, relY, thumbX, thumbY, thumbSize, thumbSize)) {
            cameraBackAction();
            return true;
        }
        // 前/后摄切换按钮（相机无光标，实际靠 V 键触达；命中区仍与渲染对齐）
        if (supportsCameraFacingSwitch()) {
            int[] tr = cameraToggleLayout(w);
            if (tr[2] > 0 && hit(relX, relY, tr[0], tr[1], tr[2], tr[3])) {
                cameraToggleFacing();
                return true;
            }
        }
        // 取景中：中间圆形快门
        if (relY >= barTop && hit(relX, relY, shutterX, shutterY, shutterD, shutterD)) {
            cameraPrimaryAction();
            return true;
        }
        return true;
    }

    /**
     * 拍照。后摄走原路（抓主渲染目标）；前摄取景改走核心的
     * {@link SelfieCameraTarget#requestCapture} —— 抓的是"玩家本人 + 其身后场景"
     * 那张竖屏离屏画面，而不是主画面。
     */
    private void takePhoto() {
        if (!selfieShotPending) grip.shutter();
        if (frontCamera || isRearLandscapeMode()) {
            takeSelfiePhoto();
            return;
        }
        // 后摄：抓图时机由 PhoneOverlay.requestWorldCapture 决定（RenderLevelStageEvent.AFTER_LEVEL）：
        // 抓到的就是玩家眼里那片干净的世界 —— 没有 HUD / 物品栏 / 手臂 / 手机本体
        long request = ++selfieRequestSeq;
        PhoneOverlay.requestWorldCapture(png -> {
            if (request != selfieRequestSeq || !cameraActive || cameraShot != null) return;
            if (png != null) {
                cameraShot = png;
                PhotoLibrary.registerCapturedBytes(cameraShotKey(), png);
                // 记下这一张，供"取景中也能看到上一张"的预览使用
                lastCamShotKey = cameraShotKey();
                // 立即标脏：确认页要马上出现，不能被模型屏的 100ms 空闲缓存拖一拍
                PhoneOverlay.requestRedraw();
            }
        });
    }

    /**
     * 前摄拍照：向核心登记一次前摄抓图请求。
     *
     * <h2>防重复 & 作废旧请求</h2>
     * 从按下快门到回调之间有一帧左右延迟，期间 {@link #cameraShot} 还是 null，
     * 连按会排队多次抓图。{@link #selfieShotPending} 挡住重复请求；
     * {@link #selfieRequestSeq} 则在切后摄 / 退出相机 / 再次按下时自增，
     * 回调只有序号匹配、且页面仍处于前摄取景时才落照片 —— <b>退出后绝不把旧照片复活</b>。
     */
    private void takeSelfiePhoto() {
        if (selfieShotPending) {
            return;
        }
        SelfieCameraTarget.setOrientation(orientation);
        SelfieCameraTarget.setRearPhoto(isRearLandscapeMode());
        selfieShotPending = true;
        long request = ++selfieRequestSeq;
        boolean shotFront = frontCamera;
        SelfieCameraTarget.requestCapture(png -> {
            if (request != selfieRequestSeq
                    || !cameraActive || frontCamera != shotFront || cameraShot != null) {
                // 请求已被更新 / 页面已退出 / 已切后摄 / 已有照片：本次结果一律丢弃
                return;
            }
            selfieShotPending = false;
            if (png == null) {
                // 核心出图失败（第三人称、无世界等）：什么都不做，允许玩家再按一次
                return;
            }
            cameraShot = png;
            PhotoLibrary.registerCapturedBytes(cameraShotKey(), png);
            lastCamShotKey = cameraShotKey();
            // 立即标脏：确认页要马上出现，不能被模型屏的 100ms 空闲缓存拖一拍
            PhoneOverlay.requestRedraw();
        });
    }


    /** 确认：进入选中（待发送），不持久化 → 返回聊天 */
    private void confirmPhoto() {
        if (cameraShot != null) {
            selectedImageKey = cameraShotKey();
            selectedImageBytes = cameraShot;
        }
        exitCameraMode();
    }

    /**
     * 保存到相册：<b>留在已拍成页</b>，不退出相机。落盘成功后弹手机屏内气泡「保存成功」。
     * <p>
     * 与 {@link #confirmPhoto()} 刻意区分：保存只是"把这张存下来"，玩家接下来仍可选择
     * 轻点侧键 4 确认发送、或点侧键 5 重拍。若保存也直接退回聊天页，玩家就失去了选择，
     * 也让"确认"与"保存"两个意图在结果上不可区分。
     * <p>
     * 反馈刻意用 {@link PhoneOverlay#showBubble} 而不是原版 toast：气泡画在手机 UI 内部，
     * 会随整个 Overlay 一起进模型屏的离屏纹理，玩家是<b>在自己手里那台手机上</b>看到"保存成功"的。
     */
    private void savePhoto() {
        if (cameraShot != null && PhotoLibrary.saveToGallery(cameraShot) != null) {
            PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.chat.photo_saved"));
        }
    }

    // ==================== 图片面板（🖼️） ====================

    /** 图片栏显示的条目：当前选中（可能是未保存的临时照）排最前，其后是图库已保存照片 */
    private List<String> galleryDisplayItems() {
        List<String> gallery = PhotoLibrary.listGallery();
        List<String> out = new ArrayList<>();
        if (selectedImageKey != null && !gallery.contains(selectedImageKey)) {
            out.add(selectedImageKey); // 相机"确认但不保存"的临时照
        }
        out.addAll(gallery);
        return out;
    }

    /** 图片边长：随全局字体倍率缩放（GALLERY_ITEM 为基准；与面板高度联动，保证图片完整可见） */
    private int galleryItemSize() {
        return PhoneText.px(GALLERY_ITEM);
    }

    /** 图片栏内容总宽（用于滚动钳制） */
    private int galleryContentWidth() {
        return Math.max(0, galleryDisplayItems().size() * (galleryItemSize() + PhoneText.px(8)) - PhoneText.px(8) + PhoneText.px(24));
    }

    /** 图片栏可滚动范围 */
    private int galleryMaxScroll() {
        int viewW = phoneW() - PhoneText.px(20);
        return Math.max(0, galleryContentWidth() - viewW);
    }

    private int clampGalleryScroll(int offset) {
        return Math.max(0, Math.min(offset, galleryMaxScroll()));
    }

    /** 渲染图片面板：横向画廊（**最新的一张在最左**），每张右上角选中圆标（灰/粉） */
    private void renderGalleryPanel(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        List<String> items = galleryDisplayItems();
        if (pTop >= pBottom) return;
        galleryScrollOffset = clampGalleryScroll(galleryScrollOffset);
        // During the slide, bound the whole tile (including badges) to the visible strip.
        int itemY = pTop + PhoneText.px(6);
        int itemSize = galleryItemSize();
        if (itemY >= pBottom) return;
        int gap = PhoneText.px(8);
        int startX = baseX + PhoneText.px(12) - galleryScrollOffset;

        if (items.isEmpty()) {
            String emptyText = PhoneText.tr("gui.huhutalk.chat.gallery_empty");
            PhoneText.draw(g, font, emptyText,
                    baseX + (w - font.width(emptyText) * PhoneText.scale(1.0f)) / 2,
                    itemY, 0xFF8A6A6A, PhoneText.scale(1.0f));
            return;
        }
        int indSize = Math.max(1, itemSize / 4); // 选中标边长 = 图片高度的 1/4
        for (int i = 0; i < items.size(); i++) {
            String key = items.get(i);
            int x = startX + i * (itemSize + gap);
            if (x + itemSize <= baseX || x >= baseX + w) {
                continue;
            }
            // 选中描边
            boolean selected = selectedImageKey != null && selectedImageKey.equals(key);
            int border = selected ? 0xFFDE7E7E : 0xFFFFFFFF;
            PhoneShapes.fillRoundedRect(g, x, itemY, itemSize, itemSize, PhoneText.px(4), border);
            ResourceLocation tex = PhotoLibrary.getOrLoadTexture(key);
            if (tex != null) {
                drawPanelThumbnail(g, tex, x, itemY, itemSize, baseX, pTop, baseX + w, pBottom);
            } else {
                g.fill(x + PhoneText.px(2), itemY + PhoneText.px(2), x + itemSize - PhoneText.px(2),
                        itemY + itemSize - PhoneText.px(2), 0xFFB0BEC5);
            }
            // 右上角选中小方块：边长 = 图片高度的 1/4，未选灰(25%) / 选中粉 #de7e7e
            int indX = x + itemSize - indSize - PhoneText.px(2);
            int indY = itemY + PhoneText.px(2);
            g.fill(indX, indY, indX + indSize, indY + indSize, selected ? 0xFFDE7E7E : 0x40000000);
            // 左下角删除小红叉（仅已持久化的图库照片；临时 __camshot__ 不显示）：红底 + 白 X
            if (!key.startsWith(CAM_SHOT_KEY)) {
                int delX = x + PhoneText.px(2);
                int delY = itemY + itemSize - indSize - PhoneText.px(2);
                g.fill(delX, delY, delX + indSize, delY + indSize, 0xFFE53935);
                drawX(g, delX + Math.max(1, indSize / 5), delY + Math.max(1, indSize / 5),
                        indSize - Math.max(2, indSize / 5) * 2, 0xFFFFFFFF);
            }
        }
    }

    /** 在一小方块区域（x,y,size）内画白色 X 线（用于删除叉） */
    private static void drawX(GuiGraphics g, int x, int y, int size, int color) {
        if (size <= 0) return;
        for (int i = 0; i < size; i++) {
            g.fill(x + i, y + i, x + i + 1, y + i + 1, color);
            g.fill(x + size - i - 1, y + i, x + size - i, y + i + 1, color);
        }
    }

    /** 是否点击到图片栏某张图的右上角选中小方块 */
    private boolean hitGalleryDot(double relX, double relY) {
        List<String> items = galleryDisplayItems();
        if (items.isEmpty()) {
            return false;
        }
        int pTop = panelTop(0), pBottom = extBarTop(0);
        if (relY < pTop || relY >= pBottom) {
            return false;
        }
        int itemSize = galleryItemSize();
        int gap = PhoneText.px(8);
        int startX = PhoneText.px(12) - galleryScrollOffset;
        int indSize = Math.max(1, itemSize / 4);
        for (int i = 0; i < items.size(); i++) {
            String key = items.get(i);
            int x = startX + i * (itemSize + gap);
            int indX = x + itemSize - indSize - PhoneText.px(2);
            int indY = pTop + PhoneText.px(6) + PhoneText.px(2);
            if (relX >= indX && relX <= indX + indSize && relY >= indY && relY <= indY + indSize) {
                toggleGallerySelect(key);
                return true;
            }
        }
        return false;
    }

    /** 是否点击到某张图库照片的左下角删除叉；命中则删除持久化图片 */
    private boolean hitGalleryDelete(double relX, double relY) {
        List<String> items = galleryDisplayItems();
        if (items.isEmpty()) {
            return false;
        }
        int pTop = panelTop(0), pBottom = extBarTop(0);
        if (relY < pTop || relY >= pBottom) {
            return false;
        }
        int itemSize = galleryItemSize();
        int gap = PhoneText.px(8);
        int startX = PhoneText.px(12) - galleryScrollOffset;
        int delSize = Math.max(1, itemSize / 4);
        for (int i = 0; i < items.size(); i++) {
            String key = items.get(i);
            if (key.startsWith(CAM_SHOT_KEY)) {
                continue; // 临时照无删除
            }
            int x = startX + i * (itemSize + gap);
            int delX = x + PhoneText.px(2);
            int delY = pTop + PhoneText.px(6) + itemSize - delSize - PhoneText.px(2);
            if (relX >= delX && relX <= delX + delSize && relY >= delY && relY <= delY + delSize) {
                deleteGalleryImage(key);
                return true;
            }
        }
        return false;
    }

    /** 删除一张已持久化的图库照片；若删的是当前选中图则一并清空选中 */
    private void deleteGalleryImage(String key) {
        PhotoLibrary.deleteGallery(key);
        if (selectedImageKey != null && selectedImageKey.equals(key)) {
            selectedImageKey = null;
            selectedImageBytes = null;
        }
    }

    /** 命中图片主体的 key（点图片本身也算选中，便于新手）；未命中返回 null */
    private String hitGalleryItem(double relX, double relY) {
        List<String> items = galleryDisplayItems();
        if (items.isEmpty()) {
            return null;
        }
        int pTop = panelTop(0);
        int itemSize = galleryItemSize();
        int gap = PhoneText.px(8);
        int startX = PhoneText.px(12) - galleryScrollOffset;
        int itemY = pTop + PhoneText.px(6);
        for (int i = 0; i < items.size(); i++) {
            int x = startX + i * (itemSize + gap);
            if (relX >= x && relX <= x + itemSize && relY >= itemY && relY <= itemY + itemSize) {
                return items.get(i);
            }
        }
        return null;
    }

    /** 切换某张图的选中状态 */
    private void toggleGallerySelect(String key) {
        if (selectedImageKey != null && selectedImageKey.equals(key)) {
            selectedImageKey = null;
            selectedImageBytes = null;
        } else {
            selectedImageKey = key;
            selectedImageBytes = PhotoLibrary.readBytes(key);
        }
    }

    // ==================== 发送联动 ====================

    /** 发送"文字 + 一张图"：本地立即显示玩家消息+图气泡，压缩后写入 vision_tmp，通知服务端识图后让女仆回复 */
    private void sendImageChat() {
        String text = currentInput;
        String key = selectedImageKey;
        // 发送时按 key 现读字节（不依赖选中时预存的字节，读图失败可即时发现）
        byte[] img = key == null ? null : PhotoLibrary.readBytes(key);
        if (img == null) {
            LOGGER.error("[HuhuTalk] 发送图片失败：key={} 读图字节为空，退化为纯文字", key);
            sendCurrentMessage();
            return;
        }

        long gameTime = currentGameTime();
        if (text != null && !text.isBlank()) {
            messages.add(new ChatMessage(text, true, false, false, gameTime, null, null));
            ChatHistoryStorage.appendMessage(stableId, text, true, false);
        }
        // 持久化图片到 chat_images，得到稳定 key（重进页面仍可渲染）；失败则退回原 key
        String chatKey = PhotoLibrary.persistChatImage(img);
        if (chatKey == null) {
            chatKey = key;
        }
        messages.add(new ChatMessage("", true, false, true, gameTime, null, chatKey));
        pendingImageKey = chatKey;
        // 图片写历史（含 image 引用），重进页面可恢复图片气泡
        ChatHistoryStorage.appendMessage(stableId, "", null, chatKey, true, false);

        // 降采样后把图片字节内联进包传输（不再依赖共享 vision_tmp 目录，专用服务器也能用）；
        // 超过包帧长上限则退化为纯文字
        byte[] toSend = PhotoLibrary.downscalePng(img, 512);
        if (toSend == null || toSend.length == 0 || toSend.length > C2SMaidImageChatPacket.MAX_IMAGE_BYTES) {
            LOGGER.error("[HuhuTalk] 发送图片失败：图片过大或处理失败，退化为纯文字");
            PacketDistributor.sendToServer(new C2SMaidChatPacket(stableId, text == null ? "" : text,
                    HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled()));
            this.waitingResponse = true;
            resetAfterSend();
            ChatHistoryStorage.setDraft(stableId, "");
            return;
        }
        LOGGER.info("[HuhuTalk] 发送图片聊天: stableId={}, text='{}', imgBytes={}",
                stableId, text, toSend.length);
        PacketDistributor.sendToServer(new C2SMaidImageChatPacket(stableId,
                text == null ? "" : text, toSend,
                HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled(),
                // 「女仆的样貌」按窗口取：stableId 是当前聊天窗口所属的女仆，
                // 于是不同女仆的窗口发同一张图，带过去的是各自的样貌（"女仆认出自己"的落点）
                HuhuTalkClientSettings.getMaidAppearance(stableId)));
        this.waitingResponse = true;
        // 清空输入框与草稿（否则重进页面草稿里还存着已发出去的这份文字）
        resetAfterSend();
        ChatHistoryStorage.setDraft(stableId, "");
    }

    /** 识图报错：把等待中的图片气泡标为错误（渲染红色感叹号），并清除等待态 */
    public void onVisionError() {
        if (pendingImageKey == null) {
            return;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage m = messages.get(i);
            if (m.image() != null && pendingImageKey.equals(m.image())) {
                messages.set(i, new ChatMessage(m.text(), m.isPlayer(), true, false, m.gameTime(), m.emote(),
                        m.image(), null, m.quote(), m.voice()));
                break;
            }
        }
        pendingImageKey = null;
    }

    /** 发送后复位输入框与选中图 */
    private void resetAfterSend() {
        currentInput = "";
        cursorIndex = 0;
        inputScrollOffset = 0;
        scrollOffset = 0;
        selectedImageKey = null;
        selectedImageBytes = null;
    }

    // ==================== 表情包（左二 🦊 按钮） ====================

    private List<Entry> getAllEmotes() {
        if (cachedEmotes == null) cachedEmotes = PlayerStickerCatalog.list(false);
        return cachedEmotes;
    }

    private static boolean isPlayerImageLoading(String key) {
        return key.startsWith("player_loading_");
    }

    /** 按表情资源路径查尺寸（供气泡绘制）；找不到时默认 24x24 */
    private int[] emoteDims(String path) {
        for (Entry e : getAllEmotes()) {
            if (e.loc().toString().equals(path)) {
                return new int[]{e.w(), e.h()};
            }
        }
        return new int[]{24, 24};
    }

    /** 表情面板网格布局参数：每格宽 / 格内绘制边长 / 行高 */
    private int[] emoteGridParams() {
        int cellW = phoneW() / EMOTE_COLS;
        int itemSize = (int)(cellW * 0.7);
        int rowH = itemSize + EMOTE_ITEM_PAD * 2;
        return new int[]{cellW, itemSize, rowH};
    }

    private int stickerEntryHeight() { return demoIsolated ? 0 : PhoneText.px(20); }

    /** 表情面板内容总高度（用于滚动钳制） */
    private int emoteContentHeight() {
        int[] p = emoteGridParams();
        int rows = (getAllEmotes().size() + EMOTE_COLS - 1) / EMOTE_COLS;
        return rows * p[2] + EMOTE_ITEM_PAD * 2;
    }

    private static void drawPanelThumbnail(GuiGraphics g, ResourceLocation texture, int x, int y, int side,
                                           int left, int top, int right, int bottom) {
        int inset = PhoneText.px(2);
        int size = side - 2 * inset;
        var clip = PanelThumbnail.clip(x + inset, y + inset, size, left, top, right, bottom);
        if (clip == null) return;
        // Rounded tile backgrounds are queued, texture draws are immediate. Use the full
        // destination size as the UV denominator so a clipped tile never rescales its image.
        g.flush();
        g.blit(texture, clip.x(), clip.y(), clip.width(), clip.height(), (float) clip.u(), (float) clip.v(),
                clip.width(), clip.height(), size, size);
    }

    /** 绘制表情面板：三列向下排列，鼠标在面板内时滚轮可上下滚动。 */
    private void renderEmotePanel(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        if (!demoIsolated) {
            float scale = PhoneText.scale(0.85f);
            String label = PhoneText.truncate(font, CustomStickerPage.label("open"), w, scale);
            if (modern()) {
                int inset = PhoneText.px(6);
                PhoneShapes.fillRoundedRect(g, baseX + inset, pTop + 2, w - inset * 2,
                        stickerEntryHeight() - 4, PhoneText.px(6), 0xFFF5E1EA);
            }
            PhoneText.drawCenteredIn(g, font, label, baseX, pTop, w, stickerEntryHeight(), 0xFF5A3150, scale);
            pTop += stickerEntryHeight();
            if (pTop >= pBottom) return;
        }
        List<Entry> emotes = getAllEmotes();
        if (emotes.isEmpty()) {
            String emptyText = PhoneText.tr("gui.huhutalk.chat.emote_empty");
            PhoneText.draw(g, font, emptyText,
                    baseX + (w - font.width(emptyText) * PhoneText.scale(1.0f)) / 2,
                    pTop + PhoneText.px(8), 0xFF8A6A6A, PhoneText.scale(1.0f));
            return;
        }
        int[] p = emoteGridParams();
        int viewH = Math.max(0, pBottom - pTop);
        int maxScroll = Math.max(0, emoteContentHeight() - viewH);
        emojiScrollOffset = Math.max(0, Math.min(emojiScrollOffset, maxScroll));

        g.enableScissor(baseX, pTop, baseX + w, pBottom);
        try {
            for (int i = 0; i < emotes.size(); i++) {
                Entry e = emotes.get(i);
                int row = i / EMOTE_COLS, col = i % EMOTE_COLS;
                int x = baseX + col * p[0] + (p[0] - p[1]) / 2;
                int y = pTop + EMOTE_ITEM_PAD + row * p[2] - emojiScrollOffset;
                if (y + p[1] <= pTop || y >= pBottom) {
                    continue;
                }
                PhoneShapes.fillRoundedRect(g, x, y, p[1], p[1], p[1] / 4, 0xFFFFFFFF);
                drawPanelThumbnail(g, e.loc(), x, y, p[1], baseX, pTop, baseX + w, pBottom);
            }
        } finally {
            g.disableScissor();
        }
    }

    /** 判断 (relX,relY) 落在哪个表情格子上；未命中或面板未开返回 null。坐标相对手机左上角。 */
    private Entry hitEmote(double relX, double relY) {
        if (!panelAcceptsInput(1)) {
            return null;
        }
        List<Entry> emotes = getAllEmotes();
        if (emotes.isEmpty()) {
            return null;
        }
        int[] p = emoteGridParams();
        int pTop = panelTop(0) + stickerEntryHeight(), pBottom = extBarTop(0);
        if (relY < pTop || relY >= pBottom) {
            return null;
        }
        int viewH = Math.max(0, pBottom - pTop);
        int maxScroll = Math.max(0, emoteContentHeight() - viewH);
        int soff = Math.max(0, Math.min(emojiScrollOffset, maxScroll));
        for (int i = 0; i < emotes.size(); i++) {
            int row = i / EMOTE_COLS, col = i % EMOTE_COLS;
            int x = col * p[0] + (p[0] - p[1]) / 2;
            int y = pTop + EMOTE_ITEM_PAD + row * p[2] - soff;
            if (relX >= x && relX <= x + p[1] && relY >= y && relY <= y + p[1]) {
                return emotes.get(i);
            }
        }
        return null;
    }

    /** 发送一张表情给女仆：本地立即显示玩家表情，1 秒后随机回复一张（不经过大模型）。 */
    private void sendEmote(ResourceLocation emote) {
        if (groupTools != null) {
            int limit = com.huhutalk.common.chat.PlayerImageMessageProtocol.MAX_IMAGE_BYTES;
            try (var stream = Minecraft.getInstance().getResourceManager().open(emote)) {
                groupTools.sendGroupMedia(MessageType.STICKER, "", stream.readNBytes(limit + 1));
            } catch (java.io.IOException e) {
                LOGGER.debug("Could not read sticker {}", emote, e);
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.player_chat.send_failed"));
            }
            return;
        }
        if (demoIsolated) {
            return; // 演示页不发送表情（会写历史 + 触发随机回复）
        }
        if (playerId != null) {
            int limit = com.huhutalk.common.chat.PlayerImageMessageProtocol.MAX_IMAGE_BYTES;
            try (var stream = Minecraft.getInstance().getResourceManager().open(emote)) {
                byte[] png = stream.readNBytes(limit + 1);
                if (png.length <= limit) {
                    PlayerConversationClient.sendSticker(playerId, png);
                    PhoneOverlay.requestRedraw();
                    return;
                }
            } catch (java.io.IOException e) {
                LOGGER.debug("Could not read sticker {}", emote, e);
            }
            PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.player_chat.send_failed"));
            return;
        }
        appendLocalSticker(emote.toString(), null);
    }

    private void sendCustomSticker(byte[] png) throws java.io.IOException {
        if (demoIsolated) return;
        if (groupTools != null) {
            if (!groupTools.canSendGroupMedia()) throw new java.io.IOException("Group media is unavailable");
            PhoneOverlay.popPage();
            groupTools.sendGroupMedia(MessageType.STICKER, "", png);
        } else if (playerId != null) {
            PhoneOverlay.popPage();
            PlayerConversationClient.sendSticker(playerId, png);
        } else {
            String historyKey = PhotoLibrary.persistChatImage(png);
            if (historyKey == null) throw new java.io.IOException("Could not save sticker to chat history");
            PhoneOverlay.popPage();
            appendLocalSticker(historyKey, historyKey);
        }
        PhoneOverlay.requestRedraw();
    }

    private void appendLocalSticker(String path, String image) {
        messages.add(new ChatMessage("", true, false, false, currentGameTime(), path, image));
        ChatHistoryStorage.appendMessage(stableId, "", path, image, true, false);
        ChatHistoryStorage.setDraft(stableId, "");
        currentInput = "";
        cursorIndex = 0;
        inputScrollOffset = 0;
        scrollOffset = 0;
        waitingResponse = true; // 1 秒回复等待期显示"对方正在输入…"
        pendingEmoteReplies.add(System.currentTimeMillis() + 1000L);
    }

    /** 每帧推进表情回复：到 1 秒后随机补一张女仆表情并结束等待。在 render 每帧调用。 */
    private void advanceEmoteReply() {
        if (demoIsolated || pendingEmoteReplies.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        while (!pendingEmoteReplies.isEmpty() && pendingEmoteReplies.get(0) <= now) {
            pendingEmoteReplies.remove(0);
            List<Entry> emotes = getAllEmotes();
            if (emotes.isEmpty()) {
                continue;
            }
            Entry reply = emotes.get(EMOTE_RANDOM.nextInt(emotes.size()));
            messages.add(new ChatMessage("", false, false, false, currentGameTime(), reply.loc().toString(), null));
            ChatHistoryStorage.appendMessage(stableId, "", reply.loc().toString(), false, false);
            scrollOffset = 0;
        }
        if (pendingEmoteReplies.isEmpty()) {
            waitingResponse = false;
        }
    }

    private record ChatImage(ResourceLocation texture, int[] size) {}

    private ChatImage chatImage(ChatMessage message) {
        String key = message.image();
        if (key == null) {
            return new ChatImage(ResourceLocation.tryParse(message.emote()), emoteDims(message.emote()));
        }
        var texture = isPlayerImageLoading(key) ? null : PhotoLibrary.getOrLoadTexture(key);
        return new ChatImage(texture, PhotoLibrary.getTextureSize(key));
    }

    private int drawImageBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                                boolean showAvatar, boolean groupTop) {
        boolean sticker = m.emote() != null;
        int rowHeight = Math.max(avatarSize(), ChatImageLayout.rowHeight(sticker));
        int top = yBottom - rowHeight;
        var image = chatImage(m);
        var box = ChatImageLayout.fit(baseX, top, phoneW, m.isPlayer(), sticker, image.size());
        if (image.texture() != null) {
            box.draw(g, image.texture(), image.size());
            if (m.pending()) {
                g.fill(box.left(), top, box.left() + box.width(), top + box.height(), 0x4D808080);
                PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.chat.image_compressing"),
                        box.left(), top, box.width(), box.height(), 0xFFFFFFFF, PhoneText.scale(0.5f));
            }
        } else if (!sticker) {
            PhoneText.drawCenteredIn(g, font, GroupChatPage.tr("loading"),
                    box.left(), top, box.width(), box.height(), 0xFF6D5963, PhoneText.scale(0.78f));
        }
        if (m.isError()) {
            PhoneText.draw(g, font, "!", box.left() - PhoneText.px(8), top + PhoneText.px(2),
                    0xFFFF3333, PhoneText.scale(1.0f));
        }
        if (m.isPlayer() || showAvatar) {
            drawAvatarPlaceholder(g, textAvatarLeft(baseX, phoneW, m.isPlayer()), top, m.isPlayer());
        }
        if (groupTop) {
            String timeText = formatGameTime(m.gameTime());
            if (!timeText.isEmpty()) {
                float scale = PhoneText.scale(0.5f);
                PhoneText.draw(g, font, timeText, baseX + phoneW / 2 - font.width(timeText) * scale / 2f,
                        top - timeH(), 0xFF9A8A90, scale);
            }
        }
        return rowHeight + (groupTop ? timeH() : 0);
    }

    // ==================== 语音气泡点击播放 ====================

    private record VoiceHit(ChatMessage message, int left, int top, int width, int height) {}

    private ChatMessage renderedVoiceAt(double x, double y) {
        for (VoiceHit bubble : renderedVoiceHits) {
            if (hit(x, y, bubble.left(), bubble.top(), bubble.width(), bubble.height())) return bubble.message();
        }
        return null;
    }

    private void toggleVoice(ChatMessage message) {
        voicePlayer.toggle(message.voice());
        PhoneOverlay.requestRedraw();
    }

    // ==================== 物品气泡点击领取（M→P） ====================

    /** 检测本次左键点是否落在某个"尚未接收"的物品气泡上，是则发领取包并返回 true。 */
    private boolean tryMessageActionAt(double relX, double relY, int w) {
        // 隔离演示页不发领取包
        if (demoIsolated) {
            return false;
        }
        double msgTop = navH();
        double msgBottom = historyBottom(0);
        if (relY < msgTop || relY > msgBottom || messages.isEmpty()) {
            return false;
        }
        Font font = Minecraft.getInstance().font;
        int[] gs = computeGroupStart();
        int n = messages.size();
        // 与渲染一致：自底部向上逐条回溯，把屏幕 Y 映射回某条消息
        double y = msgBottom - bottomGap() + scrollOffset;
        for (int i = n - 1; i >= 0; i--) {
            boolean groupTop = gs[i] == i;
            int totalBubble = bubbleHeight(font, messages.get(i), w, groupTop) + gapBefore(i);
            if (relY >= y - totalBubble && relY <= y) {
                ChatMessage m = messages.get(i);
                if (playerId == null && m.image() != null && !m.isPlayer()) {
                    var box = bubbleBounds(font, 0, w, (int) y, m);
                    if (hit(relX, relY, box.left(), box.top(), box.width(), box.height())
                            && ChatHistoryStorage.getMessages(stableId).stream().anyMatch(entry -> !entry.isPlayer()
                                    && entry.requestId() != null && m.image().equals(entry.image()))) {
                        PhoneOverlay.pushPage(new GalleryViewerPage(m.image(), false));
                        return true;
                    }
                }
                if (m.postId() != null) {
                    var box = SpaceForwardBubble.bounds(0, (int) y, w, m.isPlayer());
                    return forwardBubbles.openPost(box, m.postId(), relX, relY);
                }
                var p = m.item();
                // claimable() 已排除 used=true 的特殊发送：物品早被用掉了，点击不该发领取包。
                // 玩家侧文件气泡（P→M，"我发出去的"）也没有可领取的实体。
                if (p != null && !m.isPlayer() && p.claimable()) {
                    var metrics = itemBubbleMetrics(font, 0, w, m);
                    if (!hit(relX, relY, metrics.left(), (int) y - itemBubbleSize(),
                            metrics.width(), itemBubbleSize())) return false;
                    claimItemTransfer(p.transferId);
                    return true;
                }
                return false; // 点在非待领物品消息上：不吞事件
            }
            y -= totalBubble;
        }
        return false;
    }

    /** 发送领取请求：服务端尽力放入玩家背包，剩余可再点，满则整批丢地，随后回包刷新。 */
    private void claimItemTransfer(String transferId) {
        if (transferId == null || transferId.isEmpty()) {
            return;
        }
        if (playerId != null) PlayerConversationClient.claimItem(playerId, UUID.fromString(transferId));
        else PacketDistributor.sendToServer(new C2SClaimTransferPacket(stableId, transferId));
    }

    /**
     * 矩形命中判定（relX/relY 相对手机左上角）。
     *
     * <h2>⚠ 为什么本类<b>没有</b>改用公开的 {@code PhoneLayout.hit}</h2>
     * 两者的<b>边界语义不同</b>：本方法历史实现是<b>闭区间</b>
     * （{@code x <= rx + rw}、{@code y <= ry + rh}），而 {@code PhoneLayout.hit} 是<b>半开区间</b>
     * （{@code x < rx + rw}）。本页的命中区密集相邻（消息气泡 / 图库格子 / 表情格 / 工具瓦片 /
     * 相机构图按钮），边界像素归谁所有会实际影响点击行为，而聊天页没有自动化测试兜底 ——
     * 换语义属于"改行为"，不是"去重复"。
     * <p>
     * 所以这里保持原样。等作者实机确认"边界 1 像素的归属"可接受时，
     * 把方法体换成 {@code return PhoneLayout.hit(x, y, rx, ry, rw, rh);} 即可（参数顺序一致）。
     */
    private static boolean hit(double x, double y, int rx, int ry, int rw, int rh) {
        return x >= rx && x <= rx + rw && y >= ry && y <= ry + rh;
    }

    private ConversationArchive.Scope conversationScope() {
        return playerId == null ? new ConversationArchive.Scope(ConversationArchive.Kind.MAID, stableId)
                : new ConversationArchive.Scope(ConversationArchive.Kind.PLAYER, playerId.toString());
    }

    void openAt(String id, PlayerWindow window) {
        windowedPlayer = true;
        focusedId = id;
        centerFocus = true;
        applyPlayerWindow(window, Direction.AROUND);
    }

    void openAt(String id, MaidWindow window) {
        historicalMaid = true;
        focusedId = id;
        centerFocus = true;
        applyMaidWindow(window, Direction.AROUND);
    }

    void receiveTimeline(ConversationTimelinePayloads.Result result) {
        timeline.receive(result);
    }

    public void refreshVideoCallHistory(String maidId) {
        if (!demoIsolated && matchesMaid(maidId) && !historicalMaid && scrollOffset == 0
                && ConversationTimeline.available()) {
            requestTimeline(Direction.LATEST);
        }
    }

    private void requestTimeline(Direction direction) {
        var rows = playerId == null ? maidWindow : playerWindow;
        if (direction != Direction.LATEST && rows.isEmpty()) return;
        long sequence = switch (direction) {
            case OLDER -> rows.firstKey();
            case NEWER -> rows.lastKey();
            case AROUND, LATEST -> 0;
        };
        timeline.request(conversationScope(), direction, sequence, null, result -> {
            pop.reset();
            timelineStatus = result.status() == com.huhutalk.network.ConversationArchivePayloads.Status.OK
                    ? "" : ConversationArchivePage.tr(result.status().name().toLowerCase(java.util.Locale.ROOT));
            if (result.data() instanceof MaidWindow data && playerId == null) applyMaidWindow(data, direction);
            if (result.data() instanceof PlayerWindow data && playerId != null) applyPlayerWindow(data, direction);
        });
    }

    private void applyPlayerWindow(PlayerWindow data, Direction direction) {
        int previous = totalBubbleHeight();
        if (direction == Direction.LATEST) {
            playerWindow.clear();
            focusedId = null;
            scrollOffset = 0;
        }
        for (var row : data.window().rows()) {
            playerWindow.put(row.sequence(), row);
            if (row.item() != null) PlayerConversationClient.rememberWindowItem(playerId, row.item());
        }
        updateWindowEdges(data.window(), direction);
        liveSnapshot = null;
        refreshPlayerMessages();
        if (direction == Direction.NEWER) scrollOffset += totalBubbleHeight() - previous;
    }

    private void applyMaidWindow(MaidWindow data, Direction direction) {
        int previous = totalBubbleHeight();
        if (direction == Direction.LATEST) {
            historicalMaid = false;
            maidWindow.clear();
            focusedId = null;
            scrollOffset = 0;
        }
        for (var row : data.window().rows()) maidWindow.put(row.row().sequence(), row);
        updateWindowEdges(data.window(), direction);
        flushPendingSplitting();

        var positions = new java.util.HashMap<String, MaidRow>();
        for (var row : maidWindow.values()) {
            positions.put(row.row().id(), row);
            if (row.localId() != null) positions.put("transfer:" + row.localId(), row);
        }
        var local = new java.util.HashMap<Long, List<ChatMessage>>();
        var legacy = new ArrayList<ChatMessage>();
        var newer = new ArrayList<ChatMessage>();
        for (var bubble : messages) {
            Quote original = originals.get(bubble);
            String knownId = original == null ? maidLocalIdentity(bubble) : original.id();
            var entry = positions.get(knownId);
            if (entry != null && entry.own() == bubble.isPlayer()) {
                // Restore the native media bubble only when its exact server identity is known.
                if (bubble.voice() != null || bubble.image() != null || bubble.item() != null || bubble.postId() != null) {
                    originals.put(bubble, Quote.from(entry.row()));
                    local.computeIfAbsent(entry.row().sequence(), ignored -> new ArrayList<>()).add(bubble);
                }
            } else if (original == null) {
                legacy.add(bubble);
            } else if (!timelineNewer && (maidWindow.isEmpty() || original.sequence() > maidWindow.lastKey())) {
                newer.add(bubble);
            }
        }
        messages.clear();
        if (!historicalMaid) messages.addAll(legacy);
        for (var entry : maidWindow.values()) {
            var bubbles = local.get(entry.row().sequence());
            if (bubbles != null) messages.addAll(bubbles);
            else appendMaidRow(entry);
        }
        messages.addAll(newer);
        var visible = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<ChatMessage, Boolean>());
        visible.addAll(messages);
        originals.keySet().retainAll(visible);
        sentQuotes.keySet().retainAll(visible);
        knownMaidIds.keySet().retainAll(visible);
        if (direction == Direction.NEWER) scrollOffset += totalBubbleHeight() - previous;
    }

    private void appendMaidRow(MaidRow entry) {
        var row = entry.row();
        var original = Quote.from(row);
        long time = entry.time() == 0 ? 0
                : currentGameTime() - Math.max(0, (System.currentTimeMillis() - entry.time()) / 50);
        if (row.id().startsWith(ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX)) {
            var summary = new ChatMessage(PhoneText.tr("gui.huhutalk.call.history.duration", row.text()),
                    entry.own(), false, false, time, null, null);
            addOriginal(summary, original);
            return;
        }
        var lines = entry.own() ? List.of(row.text()) : messageSegments(row.text());
        for (int index = 0; index < lines.size(); index++) {
            var bubble = new ChatMessage(lines.get(index), entry.own(), false, false, time, null, null);
            addOriginal(bubble, original);
            if (index == 0 && entry.quoted() != null) sentQuotes.put(bubble, entry.quoted());
        }
        if (entry.emote() != null) {
            addOriginal(new ChatMessage("", entry.own(), false, false, time, entry.emote(), null), original);
        }
    }

    private void updateWindowEdges(ConversationArchive.Window<?> data, Direction direction) {
        if (direction != Direction.NEWER) timelineOlder = data.older();
        if (direction != Direction.OLDER) timelineNewer = data.newer();
    }

    private void addOriginal(ChatMessage message, Quote original) {
        messages.add(message);
        if (original != null) originals.put(message, original);
    }

    private boolean isVideoCallSummary(ChatMessage message) {
        var original = originals.get(message);
        return original != null && original.id().startsWith(ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX);
    }

    public static void receiveMaidSent(ConversationTimelinePayloads.MaidSent packet) {
        ChatHistoryStorage.acknowledgeMessage(packet.stableId(), packet.requestId(), packet.original());
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage page && page.matchesMaid(packet.stableId())) {
            var bubble = page.pendingMaidSends.remove(packet.requestId());
            if (bubble != null) page.originals.put(bubble, packet.original());
            if (packet.requestId().equals(page.latestMaidTextRequest)
                    && packet.original().id().startsWith(ConversationArchive.VIDEO_CALL_TEXT_PREFIX)) {
                page.waitingResponse = false;
            }
            PhoneOverlay.requestRedraw();
        }
    }

    private int totalBubbleHeight() {
        int height = 0;
        var font = Minecraft.getInstance().font;
        int[] groups = computeGroupStart();
        for (int index = 0; index < messages.size(); index++) {
            height += bubbleHeight(font, messages.get(index), phoneW(), groups[index] == index) + gapBefore(index);
        }
        return height;
    }

    private boolean isFocused(ChatMessage message) {
        var original = originals.get(message);
        return focusedId != null && original != null && focusedId.equals(original.id());
    }

    @Override
    public boolean beginPrimaryHold(double x, double y) {
        heldMessage = renderedVoiceAt(x, y);
        if (heldMessage != null) return true;
        if (!cameraActive && beginSideVoiceHold(x, y)) return true;
        heldMessage = messageAt(x, y);
        return heldMessage != null;
    }

    @Override
    public boolean updatePrimaryHold(double x, double y, boolean reachedThreshold) {
        if (sideVoiceHold) return true;
        if (heldMessage == null) return false;
        return heldMessage == (heldMessage.voice() == null ? messageAt(x, y) : renderedVoiceAt(x, y));
    }

    @Override
    public void endPrimaryHold(boolean cancelled, boolean longPress) {
        if (endSideVoiceHold(cancelled)) return;
        var message = heldMessage;
        heldMessage = null;
        if (cancelled || message == null) return;
        if (!longPress) {
            if (message.voice() != null) toggleVoice(message);
            return;
        }
        var original = originals.get(message);
        if (original != null) {
            setDraftQuote(original);
        } else if (playerId == null) {
            String localId = maidLocalIdentity(message);
            if (localId == null || localId.length() > ConversationArchive.ID_LIMIT || !ConversationTimeline.available()) {
                findOriginalInArchive();
            } else {
                timeline.request(conversationScope(), Direction.AROUND, 0, localId, result -> {
                    if (result.data() instanceof MaidWindow window) {
                        var row = window.window().rows().stream().filter(entry -> entry.own() == message.isPlayer()
                                && (entry.row().id().equals(localId) || entry.localId() != null
                                && localId.equals("transfer:" + entry.localId()))).findFirst();
                        if (row.isPresent()) {
                            var resolved = Quote.from(row.get().row());
                            originals.put(message, resolved);
                            setDraftQuote(resolved);
                            return;
                        }
                    }
                    findOriginalInArchive();
                });
            }
        }
    }

    private String maidLocalIdentity(ChatMessage message) {
        String known = knownMaidIds.get(message);
        if (known != null) return known;
        if (message.voice() != null) return message.voice().messageId();
        if (message.item() != null && !message.item().transferId.isBlank()) return "transfer:" + message.item().transferId;
        return null;
    }

    private void findOriginalInArchive() {
        PhoneOverlay.pushPage(ConversationArchivePage.findOriginal(conversationScope(), maidName, this::setDraftQuote));
    }

    private record BubbleBounds(int left, int top, int width, int height) {}

    private BubbleBounds bubbleBounds(Font font, int x, int width, int bottom, ChatMessage message) {
        if (message.voice() != null) {
            var box = voiceBubbleMetrics(font, x, bottom, width, message);
            return new BubbleBounds(box.left(), box.top(), box.width(), box.height());
        }
        if (message.item() != null) {
            var box = itemBubbleMetrics(font, x, width, message);
            return new BubbleBounds(box.left(), bottom - itemBubbleSize(), box.width(), itemBubbleSize());
        }
        if (message.emote() != null || message.image() != null) {
            boolean sticker = message.emote() != null;
            int top = bottom - Math.max(avatarSize(), ChatImageLayout.rowHeight(sticker));
            var box = ChatImageLayout.fit(x, top, width, message.isPlayer(), sticker, chatImage(message).size());
            return new BubbleBounds(box.left(), box.top(), box.width(), box.height());
        }
        if (message.postId() != null) {
            var box = SpaceForwardBubble.bounds(x, bottom, width, message.isPlayer());
            return new BubbleBounds(box.left(), box.top(), box.width(), box.height());
        }
        var box = measureTextBubble(font, message, width);
        return new BubbleBounds(textBubbleLeft(x, width, box.bubbleWidth(), message.isPlayer()),
                bottom - box.bubbleHeight(), box.bubbleWidth(), box.bubbleHeight());
    }

    private ChatMessage messageAt(double x, double y) {
        int bottom = historyBottom(0);
        if (demoIsolated || cameraActive || !ConversationArchivePage.available()
                || y < navH() || y >= bottom) return null;
        var font = Minecraft.getInstance().font;
        int[] groups = computeGroupStart();
        int top = bottom - bottomGap() + scrollOffset;
        for (int index = messages.size() - 1; index >= 0 && top > navH(); index--) {
            var message = messages.get(index);
            if (!isVideoCallSummary(message) && !message.isError() && (playerId == null || originals.containsKey(message))) {
                var box = bubbleBounds(font, 0, phoneW(), top, message);
                if (hit(x, y, box.left(), box.top(), box.width(), box.height())) return message;
            }
            top -= bubbleHeight(font, message, phoneW(), groups[index] == index) + gapBefore(index);
        }
        return null;
    }

    @Override
    public boolean mouseClicked(double relX, double relY, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        if (action != GLFW.GLFW_PRESS) return false;

        int baseX = 0, baseY = 0;
        int w = phoneW();

        // 相机模式：独立处理拍照 / 确认 / 保存 / 返回
        if (cameraActive) {
            return handleCameraClick(relX, relY, w);
        }

        if (relX >= 0 && relX <= 60 && relY >= 0 && relY <= navH()) {
            PhoneOverlay.popPage();
            return true;
        }

        if (relX >= w - 24 && relX <= w && relY >= 0 && relY <= navH()) {
            // 隔离演示页不得进入真实女仆资料，避免由此读取真实归档；仅消费点击。
            if (!demoIsolated) {
                var contact = playerId == null ? SpaceSubject.maid(stableId) : SpaceSubject.player(playerId);
                ContactSettingsPage.open(contact, maidName, this::setDraftQuote);
            }
            return true;
        }

        var voice = renderedVoiceAt(relX, relY);
        if (voice != null) {
            toggleVoice(voice);
            return true;
        }
        if (goalControls.click(relX, relY - historyBottom(0) - 2, w)) return true;
        var quote = draftQuote();
        if (quote != null && relY >= inputTop(0) - quoteDockHeight(Minecraft.getInstance().font) && relY < inputTop(0)) {
            if (relX >= w - quoteDockHeight(Minecraft.getInstance().font)) setDraftQuote(null);
            return true;
        }

        // 物品气泡（M→P 传文件）：点击"尚未接收"的物品消息即向服务端申请领取
        if (tryMessageActionAt(relX, relY, w)) {
            return true;
        }

        if (clickExtensions(relX, relY, w)) return true;

        if (relX >= sendX(baseX) && relX <= sendX(baseX) + sendW()
                && relY >= sendY(baseY) && relY <= sendY(baseY) + sendH()) {
            routeChatSend();
            return true;
        }

        if (relY >= inputTop(baseY) && relY <= inputBottom(baseY)
                && relX >= inputLeft(baseX) && relX <= inputRight(baseX)) {
            activateInput();
            return true;
        }
        return false;
    }

    private boolean clickExtensions(double relX, double relY, int w) {
        // 语音面板（左一图标）里的圆形"按住说话"按钮：左键按住开始录音（松手检测在 render）
        if (panelAcceptsInput(0) && relY >= panelTop(0) && relY < extBarTop(0)) {
            int d = voiceBtnD();
            int cy = voiceBtnCy();
            if (playerId != null && PlayerConversationClient.voiceState(playerId) == PlayerConversationClient.VoiceState.FAILED
                    && PlayerConversationClient.voiceRetryable(playerId) && relY >= cy + d / 2 + PhoneText.px(4)
                    && relY < cy + d / 2 + PhoneText.px(4) + lh()) {
                PlayerConversationClient.uploadVoice(playerId);
                PhoneOverlay.requestRedraw();
                return true;
            }
            if (hitVoiceButton(relX, relY, w)) {
                if (groupTools == null) startVoice(VoiceSource.MOUSE);
                else recordGroupVoice(VoiceSource.MOUSE);
                return true;
            }
        }

        // 表情面板（左二 🦊）：点击某张表情 → 发给女仆
        if (panelAcceptsInput(1)) {
            int top = panelTop(0);
            if (!demoIsolated && relX >= 0 && relX < w && relY >= top
                    && relY < Math.min(top + stickerEntryHeight(), extBarTop(0))) {
                PhoneOverlay.pushPage(new CustomStickerPage(false, this::sendCustomSticker));
                return true;
            }
            Entry hit = hitEmote(relX, relY);
            if (hit != null) {
                sendEmote(hit.loc());
                return true;
            }
        }

        // 图片面板（🖼️）：仅在面板区域内处理删除/选中/拖动；面板外的点击（如底栏）放行，避免吞掉其它按钮
        if (panelAcceptsInput(2)) {
            int gTop = panelTop(0), gBottom = extBarTop(0);
            if (relY >= gTop && relY < gBottom) {
                if (hitGalleryDelete(relX, relY)) {
                    return true;
                }
                if (hitGalleryDot(relX, relY)) {
                    return true;
                }
                String body = hitGalleryItem(relX, relY);
                if (body != null) {
                    toggleGallerySelect(body);
                    return true;
                }
                // 空白处按下：吞掉。横向翻页由 PhoneOverlay 的手势状态机喂进 mouseScrolled
                // （主轴已由 dragAxisHorizontal 切成横向），这里不再自持一套拖动状态。
                return true;
            }
        }

        // 附加栏(第5个"+"，index4)的工具面板：点工具图标则打开对应工具页/通话页
        if (panelAcceptsInput(4)) {
            int toolIndex = hitExtraTool(relX, relY);
            if (toolIndex >= 0) {
                openExtraTool(toolIndex);
                return true;
            }
        }

        // 拓展功能栏（贴屏幕底部）：点击任意按钮切换上拉面板 / 进入相机
        int extTop = extBarTop(0);
        if (relY >= extTop && relY <= phoneH()) {
            int iconCount = BOTTOM_ICONS.length;
            int iconSlotW = w / iconCount;
            int clickedIcon = (int)(relX / iconSlotW);
            if (clickedIcon >= 0 && clickedIcon < iconCount) {
                if (clickedIcon == 3) {
                    // 📷 相机：进入拍照界面（替代聊天）
                    enterCameraMode();
                    if (groupTools != null) PhoneOverlay.pushPage(this);
                    return true;
                }
                setBottomPanel(extPanelIcon == clickedIcon ? -1 : clickedIcon, true);
                return true;
            }
        }

        return false;
    }

    int extensionHeight() {
        return singleLineH() + panelH();
    }

    void updateGroupExtensions() {
        updateBottomPanel();
    }

    boolean dragGroupExtensions(double x, double fromBottom) {
        return dragAxisHorizontal(x, phoneH() + fromBottom);
    }

    void renderGroupExtensions(GuiGraphics g, Font font, int x, int bottom, int w) {
        int y = bottom - phoneH();
        renderExtensionPanel(g, font, x, y, w);
        renderExtensionBar(g, font, x, y, w);
    }

    boolean clickGroupExtensions(double x, double fromBottom) {
        return clickExtensions(x, phoneH() + fromBottom, phoneW());
    }

    private boolean hitVoiceButton(double x, double y, int width) {
        double dx = x - width / 2, dy = y - voiceBtnCy();
        double radius = voiceBtnD() / 2.0;
        return dx * dx + dy * dy <= radius * radius;
    }

    private boolean beginSideVoiceHold(double x, double y) {
        if (!panelAcceptsInput(0) || y < panelTop(0) || y >= extBarTop(0) || !hitVoiceButton(x, y, phoneW())) {
            return false;
        }
        sideVoiceHold = true;
        if (groupTools == null) startVoice(VoiceSource.SIDE_BUTTON);
        else recordGroupVoice(VoiceSource.SIDE_BUTTON);
        return true;
    }

    boolean beginGroupVoiceHold(double x, double fromBottom) {
        return beginSideVoiceHold(x, phoneH() + fromBottom);
    }

    @Override
    public boolean primaryHoldTracksRelease() {
        return sideVoiceHold;
    }

    boolean endSideVoiceHold(boolean cancelled) {
        if (!sideVoiceHold) return false;
        sideVoiceHold = false;
        if (voiceSource == VoiceSource.SIDE_BUTTON) {
            if (groupTools == null) {
                if (voiceActive) stopVoice(cancelled);
            } else if (groupRecording) {
                finishGroupVoice(cancelled);
            }
        }
        return true;
    }

    boolean scrollGroupExtensions(double x, double fromBottom, double delta) {
        double y = phoneH() + fromBottom;
        return y >= panelTop(0) && y < extBarTop(0) && mouseScrolled(x, y, delta);
    }

    void tickGroupExtensions() {
        if (groupRecording && voiceSource == VoiceSource.MOUSE && !isLeftMouseDown()) finishGroupVoice(false);
    }

    private void finishGroupVoice(boolean cancelled) {
        groupRecording = false;
        groupFinishing = !cancelled;
        if (cancelled) groupRecorder.cancel();
        else groupRecorder.finish();
        PhoneOverlay.requestRedraw();
    }

    void closeGroupExtensions() {
        sideVoiceHold = false;
        groupRecorder.cancel();
        groupRecording = false;
        groupFinishing = false;
        setBottomPanel(-1, false);
        if (!cameraActive) releaseGroupCameraTexture();
    }

    private void releaseGroupCameraTexture() {
        PhotoLibrary.releaseCaptured(groupCameraKey);
        if (groupCameraKey.equals(lastCamShotKey)) lastCamShotKey = null;
    }

    boolean hasGroupImage() {
        return selectedImageKey != null;
    }

    byte[] groupImage() {
        var bytes = selectedImageBytes == null ? PhotoLibrary.readBytes(selectedImageKey) : selectedImageBytes;
        return bytes == null ? null : PhotoLibrary.downscalePng(bytes, 512);
    }

    void clearGroupImage() {
        selectedImageKey = null;
        selectedImageBytes = null;
        releaseGroupCameraTexture();
    }

    void showSelectedGroupImage() {
        if (groupCameraKey.equals(selectedImageKey) && selectedImageBytes != null) {
            PhotoLibrary.registerCapturedBytes(groupCameraKey, selectedImageBytes);
        }
    }

    /**
     * 图库扩展栏是<b>横向画廊</b>：主轴取横向。
     * <p>
     * 不重写这个方法的话，Overlay 会按默认的纵向判据把"左右拖"当"上下滚" ——
     * 玩家横着拖半天，画廊纹丝不动，纵向的数字图标却被判定成滚动（实机反馈）。
     * 坐标相对手机内容区左上角（不含状态栏），与 {@link #mouseClicked} 一致。
     */
    @Override
    public boolean dragAxisHorizontal(double relX, double relY) {
        if (cameraActive || !panelAcceptsInput(2)) {
            return false;
        }
        return relY >= panelTop(0) && relY < extBarTop(0);
    }

    @Override
    public boolean mouseScrolled(double relX, double relY, double scrollDelta) {
        // 表情面板打开且鼠标在面板内：滚动表情网格，而非消息区
        if (panelAcceptsInput(1)) {
            int pTop = panelTop(0), pBottom = extBarTop(0);
            if (relY >= pTop && relY <= pBottom) {
                int viewH = Math.max(0, pBottom - pTop - stickerEntryHeight());
                int maxScroll = Math.max(0, emoteContentHeight() - viewH);
                // 内容跟手：网格用「上边距 - offset」定位，所以 offset 要**减**手势增量
                // （往下拖 = 内容跟着往下走 = 看到更早的表情）。原来写成加，方向正好反了。
                emojiScrollOffset = Math.max(0,
                        Math.min(emojiScrollOffset - (int)(scrollDelta * SCROLL_SPEED), maxScroll));
                return true;
            }
        }

        // 图片面板打开且鼠标在面板内：横向翻页（主轴已在 dragAxisHorizontal 里切成横向，
        // 喂进来的 scrollDelta 就是横向增量）
        if (panelAcceptsInput(2)) {
            int pTop = panelTop(0), pBottom = extBarTop(0);
            if (relY >= pTop && relY <= pBottom) {
                // 内容跟手：画廊用「左边距 - offset」定位，所以 offset 同样**减**手势增量
                // （往右拖 = 内容跟着往右走 = 看到更早的照片）
                galleryScrollOffset = clampGalleryScroll(galleryScrollOffset - (int)(scrollDelta * GALLERY_DRAG_SPEED));
                return true;
            }
        }

        if (groupTools != null) return panelH() > 0 && relY >= panelTop(0) && relY < extBarTop(0);
        if (panelH() > 0 && relY >= panelTop(0) && relY < extBarTop(0)) return true;
        Font font = Minecraft.getInstance().font;
        int w = phoneW();
        int msgTop = navH();
        int msgBottom = historyBottom(0);
        int viewH = Math.max(0, msgBottom - msgTop);
        int[] gs = computeGroupStart();
        int totalH = 0;
        for (int i = 0; i < messages.size(); i++) {
            totalH += bubbleHeight(font, messages.get(i), w, gs[i] == i) + gapBefore(i);
        }
        int maxScroll = Math.max(0, totalH - viewH);
        // 滚轮上滚（scrollDelta>0）→ 增加偏移看更早消息；下滚回到最新
        scrollOffset = Math.max(0, Math.min(scrollOffset + (int)(scrollDelta * SCROLL_SPEED), maxScroll));
        if (scrollDelta > 0 && timelineOlder && scrollOffset == maxScroll) requestTimeline(Direction.OLDER);
        if (scrollDelta < 0 && timelineNewer && scrollOffset == 0) requestTimeline(Direction.NEWER);
        return true;
    }

    private void activateInput() {
        inputActive = true;
        Minecraft.getInstance().setScreen(new PhoneInputScreen(this));
    }

    /**
     * 一条聊天消息。emote/image 为资源/图片 key；item 为物品气泡负载（M→P 传文件），null=无；
     * quote 为可选只读引用，只挂在该回复第一条断句的文本气泡上；voice 为语音条引用，null=非语音。
     * 为了少改动已有调用点，保留旧 9 参（quote）、8 参（item）和 7 参便捷构造。
     */
    private record ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                               String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                               PhoneMessageQuote quote, VoiceMessageRef voice, UUID postId) {
        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                            PhoneMessageQuote quote, VoiceMessageRef voice) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, voice, null);
        }
        /** 兼容旧的无 voice 字段的 9 参构造（voice 默认 null）。 */
        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                            PhoneMessageQuote quote) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, quote, null);
        }

        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, null);
        }

        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, null);
        }
    }
}
