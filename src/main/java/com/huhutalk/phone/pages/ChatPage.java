package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.camera.PhotoOrientation;
import com.huhutalk.client.render.LandscapePhoneViewfinder;

import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.common.chat.ConversationArchive;
import com.huhutalk.common.chat.ConversationArchive.Direction;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import com.huhutalk.network.ConversationTimelinePayloads.MaidRow;
import com.huhutalk.network.ConversationTimelinePayloads.MaidWindow;
import com.huhutalk.network.ConversationTimelinePayloads.PlayerWindow;
import com.huhutalk.common.chat.ChatReplyUnits;

import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.chat.PlayerImageMessageClient;
import com.huhutalk.client.chat.PlayerItemTransferClient;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.common.chat.PlayerImageMessage;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.VoiceMessageClient;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.util.UUID;

import com.huhutalk.api.phone.camera.PhoneCameraHost;
import com.huhutalk.api.phone.camera.CameraGrip;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.ChatDraftStore;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.MaidStatusCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.render.SelfieCameraTarget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.core.chat.PhoneMessageQuote;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.C2SMaidChatPacket;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.network.MaidCallHistoryPayloads;
import com.huhutalk.network.C2SMaidChatWithItemsPacket;
import com.huhutalk.network.C2SMaidImageChatPacket;
import com.huhutalk.network.C2SClaimTransferPacket;
import com.huhutalk.network.C2SPhoneTypingDonePacket;
import com.huhutalk.network.C2SRequestMaidStatusPacket;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import com.huhutalk.api.phone.ui.PhoneLayout;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.phone.voice.VoiceInput;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.util.MessageSplitter;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import com.huhutalk.network.transport.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Comparator;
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
    private static final int AVATAR = 12;
    private static final int MARGIN = 6;
    static final int MAX_VISIBLE_INPUT_LINES = 3;
    /** 状态小字缩放（半字号，避免从标题栏凸出） */
    private static final float STATUS_SCALE = 0.5f;
    /** 引用 header 的相对字号；实际像素高度/宽度都经 PhoneText 缩放测量。 */
    private static final float QUOTE_HEADER_SCALE = 0.75f;
    /** 引用右上角原发送时间比预览小一档，作为次要文字；header 高度仍按预览字号计算。 */
    private static final float QUOTE_TIME_SCALE = 0.5f;
    /** 引用右上角原发送时间：月-日 时:分（客户端本地时区）。 */
    private static final DateTimeFormatter QUOTE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private static final String[] BOTTOM_ICONS = {"🎤", "🦊", "🖼️", "📷", "+"};
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("huhutalk.chat_page");

    private final String stableId;
    final PhoneGoalControls goalControls = new PhoneGoalControls();
    private final UUID playerPeer;
    private final ConversationTimeline timeline = new ConversationTimeline();
    private final java.util.TreeMap<Long, PlayerTimelineEntry> playerWindow = new java.util.TreeMap<>();
    private final java.util.TreeMap<Long, MaidRow> maidWindow = new java.util.TreeMap<>();
    private final java.util.Map<ChatMessage, Long> timelineRows = new java.util.IdentityHashMap<>();
    private boolean windowLoaded;
    private boolean windowDirty;
    private Direction retryWindow;
    private String anchorId;
    private long anchorSequence;
    static final int FOCUS_COLOR = 0xFFF5B647;

    private void highlightAnchor(GuiGraphics g, ChatMessage message, int x, int y, int width, int height) {
        if (anchorId != null && java.util.Objects.equals(timelineRows.get(message), anchorSequence)) {
            PhoneShapes.fillRoundedRect(g, x - 2, y - 2, width + 4, height + 4, 4, FOCUS_COLOR);
        }
    }
    private boolean centerAnchor;

    void openAt(String id, long sequence) {
        anchorId = id;
        anchorSequence = sequence;
    }

    private void loadWindow(Direction direction) {
        var rows = playerPeer == null ? maidWindow : playerWindow;
        long sequence = switch (direction) {
            case LATEST -> 0;
            case AROUND -> anchorSequence;
            case OLDER -> rows.isEmpty() ? 0 : rows.firstKey();
            case NEWER -> rows.isEmpty() ? 0 : rows.lastKey();
        };
        var scope = playerPeer == null
                ? new ConversationArchive.Scope(ConversationArchive.Kind.MAID, stableId)
                : new ConversationArchive.Scope(ConversationArchive.Kind.PLAYER, playerPeer.toString());
        timeline.request(scope, direction, sequence, direction == Direction.AROUND ? anchorId : null, result -> {
            if (PhoneOverlay.getCurrentPage() != this) return;
            retryWindow = direction;
            if (result.status() != Status.OK) return;
            // History loads establish a baseline, including the first asynchronous page.
            if (!windowLoaded || direction != Direction.LATEST) chatPop.reset();
            int previous = timelineHeight();
            if (playerPeer == null && result.data() instanceof MaidWindow data) {
                if (direction == Direction.LATEST || direction == Direction.AROUND) maidWindow.clear();
                for (var row : data.window().rows()) maidWindow.put(row.row().sequence(), row);
                timeline.update(data.window(), direction);
                applyMaidWindow();
            } else if (playerPeer != null && result.data() instanceof PlayerWindow data) {
                if (direction == Direction.LATEST || direction == Direction.AROUND) playerWindow.clear();
                for (var row : data.window().rows()) playerWindow.put(row.sequence(), row);
                timeline.update(data.window(), direction);
                windowDirty = true;
                windowLoaded = true;
                refreshPlayerMessages();
            } else {
                return;
            }
            windowLoaded = true;
            retryWindow = null;
            if (direction == Direction.LATEST) scrollOffset = 0;
            if (direction == Direction.NEWER) scrollOffset += timelineHeight() - previous;
            if (direction == Direction.AROUND) centerAnchor = true;
        });
    }

    private int timelineHeight() {
        int height = 0;
        var font = Minecraft.getInstance().font;
        int[] groups = computeGroupStart();
        for (int index = 0; index < messages.size(); index++) {
            height += bubbleHeight(font, messages.get(index), phoneW(), groups[index] == index) + gapBefore(index);
        }
        return height;
    }

    private void applyMaidWindow() {
        flushPendingSplitting();
        var positions = new java.util.HashMap<String, MaidRow>();
        for (var row : maidWindow.values()) {
            positions.put(row.row().id(), row);
            if (row.localId() != null) positions.put("transfer:" + row.localId(), row);
        }
        // Earlier Forge builds only acknowledged quoted messages. Resolve normal sends by
        // the exact request ID used by ArchiveService, including a window arriving before its ack.
        for (var pending : pendingText.entrySet()) {
            String id = ConversationArchive.VIDEO_CALL_TEXT_PREFIX + pending.getKey();
            var entry = positions.get(id);
            if (entry != null && entry.own()) archivedText.put(pending.getValue(), id);
        }
        var unconfirmed = new java.util.IdentityHashMap<ChatMessage, Boolean>();
        pendingText.values().forEach(message -> unconfirmed.put(message, true));
        var nativeMedia = new java.util.HashMap<Long, ChatMessage>();
        // The server transcript has no ordering information for inline stickers.
        // Reuse only this contact's already delivered units for visible, matching rows.
        var localReplies = new java.util.HashMap<String, List<ChatReplyUnits.Unit>>();
        for (var e : ChatHistoryStorage.getMessages(stableId)) {
            if (!e.replyUnit() || e.isPlayer() || e.isError() || e.pending() || e.archiveMessageId() == null) continue;
            var target = positions.get(e.archiveMessageId());
            if (target == null || target.own() || target.emote() != null || !e.archiveMessageId().equals(target.row().id())) continue;
            var units = localReplies.computeIfAbsent(e.archiveMessageId(), key -> new ArrayList<>());
            if (units.size() <= ChatReplyUnits.MAX_UNITS)
                units.add(e.emote() == null ? ChatReplyUnits.Unit.text(e.text()) : ChatReplyUnits.Unit.sticker(e.emote()));
        }
        var legacy = new ArrayList<ChatMessage>();
        var live = new ArrayList<ChatMessage>();
        for (var bubble : messages) {
            var voice = voiceRefs.get(bubble);
            var id = ConversationTimeline.maidIdentity(archivedText.get(bubble),
                    voice == null ? null : voice.messageId(), bubble.item() == null ? null : bubble.item().transferId);
            var row = positions.get(id);
            if (row != null && row.own() == bubble.isPlayer()) {
                if (voice != null || bubble.image() != null || bubble.item() != null
                        || forwardedPostIds.containsKey(bubble)) {
                    nativeMedia.putIfAbsent(row.row().sequence(), bubble);
                }
            } else if (!timelineRows.containsKey(bubble)) {
                if (id == null && !unconfirmed.containsKey(bubble)) legacy.add(bubble);
                else if (!timeline.newer) live.add(bubble);
            }
        }
        messages.clear();
        timelineRows.clear();
        for (var bubble : legacy) {
            messages.add(bubble);
        }
        for (var entry : maidWindow.values()) {
            var row = entry.row();
            var media = nativeMedia.get(row.sequence());
            if (media != null) {
                addWindowBubble(media, row);
                continue;
            }
            long time = currentGameTime() - Math.max(0, (System.currentTimeMillis() - entry.time()) / 50);
            boolean call = row.id().startsWith(ConversationArchive.VIDEO_CALL_SUMMARY_PREFIX);
            String text = call ? PhoneText.tr("gui.huhutalk.call.history.duration", row.text()) : row.text();
            var quoted = entry.quoted();
            var quote = quoted == null ? null : new PhoneMessageQuote(quoted.id(),
                    quoted.author().equals(maidName) ? ArchiveRole.MAID : ArchiveRole.PLAYER,
                    PhoneMessageQuote.Kind.TEXT, ConversationArchive.excerpt(
                            quoted.preview().replace('\n', ' ').replace('\r', ' '), PhoneMessageQuote.MAX_PREVIEW_CHARS), 0);
            var reply = localReplies.get(row.id());
            if (!call && reply != null && ChatReplyUnits.matchesStickerReply(reply, text)) {
                boolean stickerOnly = reply.stream().noneMatch(ChatReplyUnits.Unit::isText);
                for (var unit : reply) {
                    boolean acceptsQuote = unit.isText() || stickerOnly;
                    addWindowBubble(new ChatMessage(unit.isText() ? unit.value() : "", false, false, false, time,
                            unit.isText() ? null : unit.value(), null, null, acceptsQuote ? quote : null), row);
                    if (acceptsQuote) quote = null;
                }
                continue;
            }
            if (!text.isBlank()) {
                for (var line : entry.own() || call ? List.of(text) : MessageSplitter.split(text)) {
                    addWindowBubble(new ChatMessage(line, entry.own(), false, false, time, null, null, null, quote), row);
                    quote = null;
                }
            }
            if (entry.emote() != null) {
                addWindowBubble(new ChatMessage("", entry.own(), false, false, time, entry.emote(), null), row);
            }
        }
        messages.addAll(live);
        pendingText.values().removeIf(bubble -> positions.containsKey(archivedText.get(bubble)));
    }

    private boolean hasWindowOriginal(String id) {
        return id != null && maidWindow.values().stream().anyMatch(row -> row.row().id().equals(id));
    }

    private void addWindowBubble(ChatMessage bubble, ConversationArchive.Row row) {
        messages.add(bubble);
        timelineRows.put(bubble, row.sequence());
        archivedText.put(bubble, row.id());
    }

    private final Set<String> maidCallSummaryIds = new HashSet<>();
    private final Set<String> maidVoiceMessageIds = new HashSet<>();
    private List<PlayerTextMessage> playerMessages = List.of();
    private List<PlayerVoiceMessage> playerVoiceMessages = List.of();
    private final java.util.IdentityHashMap<ChatMessage, VoiceMessageRef> voiceRefs = new java.util.IdentityHashMap<>();
    private final PlayerVoiceRecorder playerVoiceRecorder;
    private final PhoneVoicePlayer playerVoice;
    private final List<VoiceHit> renderedVoiceHits = new ArrayList<>();

    private record VoiceHit(ChatMessage message, int left, int top, int right, int bottom) {}
    private java.util.concurrent.CompletableFuture<PlayerVoiceMessageClient.HistoryResult> playerVoiceHistory;
    private UUID playerVoiceUpload;
    private List<PlayerImageMessage> playerImages = List.of();
    private final java.util.Map<UUID, String> playerImageTextures = new java.util.HashMap<>();
    private final SpaceForwardBubble forwardBubbles = new SpaceForwardBubble();
    private final java.util.IdentityHashMap<ChatMessage, UUID> forwardedPostIds = new java.util.IdentityHashMap<>();
    private final java.util.IdentityHashMap<ChatMessage, UUID> playerImageIds = new java.util.IdentityHashMap<>();
    private java.util.concurrent.CompletableFuture<PlayerImageMessageClient.HistoryResult> playerImageHistory;
    private java.util.concurrent.CompletableFuture<byte[]> playerImageDownload;
    private UUID playerImageUpload;
    private String uploadGalleryKey;
    private final java.util.Map<Long, PlayerItemMessage> playerItems = new java.util.HashMap<>();
    private boolean playerItemsDirty;
    private UUID playerItemHistory;
    private UUID playerItemSend;
    private long playerItemSentAt;
    private List<Integer> playerItemSlots = List.of();
    private UUID playerItemClaim;
    private UUID playerHistoryRequest, playerSendRequest;
    private long playerHistoryCursor, playerSendDeadline;
    private final String maidName;
    private final List<ChatMessage> messages = new ArrayList<>();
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
    private UUID demoLocalActor;
    private UUID demoPeerActor;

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
    private boolean inputActive = false;
    private int cursorIndex = 0;
    private boolean bottomPanelOpen = false;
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
    private final ChatPop chatPop = new ChatPop();
    private int scrollOffset = 0;
    /** 滚轮滚动速度（像素/格） */
    private static final int SCROLL_SPEED = 12;

    // ==================== 表情包（左二 🦊 按钮） ====================
    /** 表情面板每行数量 */
    private static final int EMOTE_COLS = 3;
    /** 表情单元格边距（像素） */
    private static final int EMOTE_ITEM_PAD = 4;
    /** 表情面板纵向滚动偏移（像素），滚轮在面板内滚动 */
    private int emojiScrollOffset = 0;
    /** 已枚举的女仆表情缓存（首次打开时填充） */
    private List<EmoteEntry> cachedEmotes = null;
    /** 待回复的表情定时时间戳队列（System.currentTimeMillis）。每次发送表情入队一个，到点随机补一条回复 */
    private final List<Long> pendingEmoteReplies = new ArrayList<>();
    private static final Random EMOTE_RANDOM = new Random();

    /** 车万女仆(TLM)自带表情包路径前缀 */
    private static final String MAID_EMOJI_DIR = "textures/chat_bubble/maid_emoji";
    /** 一张女仆表情（资源位置 + 纹理宽高，尺寸从文件名 `-WxH.png` 解析，默认 24x24） */
    private record EmoteEntry(ResourceLocation loc, int w, int h) {}

    // ==================== 拍照 & 图片（📷 / 🖼️） ====================
    /** 相机模式：正在拍照界面（替代整个聊天界面渲染） */
    private boolean cameraActive = false;
    /**
     * 相机当前是否使用<b>前摄</b>（自拍）。默认 false = 后摄，与改造前完全一致。
     * <p>只在取景态可切（{@link #cameraToggleFacing()}）；拍成后的确认页保留该标志，
     * 于是"重拍"回到自拍取景时仍是前摄，而"退出相机"会把它重置回后摄。
     */
    private boolean frontCamera = false;
    private PhotoOrientation orientation = PhotoOrientation.PORTRAIT;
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
    private String pendingReplyEmote = null;
    /**
     * 本次断句回复的引用；只在第一条短句（splitIndex == 0）使用，尾表情和后续短句都不带。
     */
    private PhoneMessageQuote pendingReplyQuote = null;
    private String pendingReplyOriginalId;
    /** 本次回复的逐条显示是否已回执服务端（用于关闭手机来源窗口 → 动画放下段）。每次回复复位 */
    private boolean splitDoneNotified = false;

    // ==================== 语音（按住说话） ====================
    /** 语音输入来源：鼠标按住按钮 / F 快捷键 */
    public enum VoiceSource { MOUSE, KEY, SIDE }
    /** 是否正在录音（按住说话进行中） */
    private String voiceFeedbackKey;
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

    private boolean voiceActive = false;
    /** 当前录音来源 */
    private VoiceSource voiceSource = VoiceSource.KEY;

    public ChatPage(String stableId, String maidName) {
        this(stableId, maidName, false);
    }

    /**
     * @param demoIsolated true = <b>隔离演示页</b>：不读真实历史/草稿、不发包、不落盘、
     *                     物品不可领取；内容只由 {@code demoXxx} 方法注入。
     *                     附属模组 HuhuTalk-Demo 用它做"逐条消息放动画"的录制演示。
     */
    public ChatPage(String stableId, String maidName, boolean demoIsolated) {
        this(stableId, maidName, demoIsolated, null);
    }

    ChatPage(UUID peer, String name) {
        this("player:" + peer, name, false, peer);
    }

    private final GroupChatPage groupTools;
    private final String groupCameraKey;
    private int groupContentHeight;
    private int groupIconsHeight;
    private int groupPanelBudget;
    private List<GroupChatPage.GroupTool> groupExtraTools = List.of();

    ChatPage(GroupChatPage groupTools) {
        this("", "", true, null, java.util.Objects.requireNonNull(groupTools));
    }

    private ChatPage(String stableId, String maidName, boolean demoIsolated, UUID playerPeer) {
        this(stableId, maidName, demoIsolated, playerPeer, null);
    }

    private ChatPage(String stableId, String maidName, boolean demoIsolated, UUID playerPeer,
                     GroupChatPage groupTools) {
        this.groupTools = groupTools;
        this.groupCameraKey = groupTools == null ? null : CAM_SHOT_KEY + UUID.randomUUID();
        this.stableId = stableId;
        this.maidName = maidName;
        this.demoIsolated = demoIsolated;
        this.playerPeer = playerPeer;
        this.playerVoiceRecorder = playerPeer == null ? null : new PlayerVoiceRecorder();
        this.playerVoice = demoIsolated ? null : new PhoneVoicePlayer(this, playerPeer == null
                ? ref -> VoiceMessageClient.read(stableId, ref)
                : ref -> PlayerVoiceMessageClient.read(playerPeer, UUID.fromString(ref.messageId())));
        if (!demoIsolated && playerPeer == null) {
            for (ChatHistoryStorage.ChatMessageEntry e : ChatHistoryStorage.getMessages(stableId)) {
                if (e.forwardedPostId() != null) {
                    var bubble = new ChatMessage(PhoneText.tr("gui.huhutalk.space.forwarded_post"),
                            true, false, false, e.gameTime(), null, null);
                    messages.add(bubble);
                    forwardedPostIds.put(bubble, e.forwardedPostId());
                } else if (e.outingId() != null) {
                    messages.add(new ChatMessage(com.huhutalk.client.MaidOutingClient.display(e.text()),
                            false, false, false, e.gameTime(), null, null));
                } else if (e.voice() != null) {
                    appendMaidVoice(e);
                } else if (e.item() != null) {
                    // 物品气泡：M→P（女仆发来的文件）与 P→M（我发出去的文件）共用同一张表，
                    // 左右分侧与"能否领取"都由 isPlayer 决定，不能像以前那样写死 false
                    messages.add(new ChatMessage("", e.isPlayer(), false, false, e.gameTime(), null, null,
                            e.item(), e.quote()));
                } else if (e.image() != null) {
                    // 图片消息：直接整条恢复（图片已持久化在 chat_images，重进后仍可渲染）
                    messages.add(new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            null, e.image(), null, e.quote()));
                } else if (e.emote() != null) {
                    // 表情消息：直接整条恢复（不按逗号拆句），保留 emote 路径
                    messages.add(new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            e.emote(), null, null, e.quote()));
                    if (e.archiveMessageId() != null) archivedText.put(messages.get(messages.size() - 1), e.archiveMessageId());
                } else if (!e.isPlayer() && !e.isError() && !e.replyUnit()) {
                    // 历史中的女仆正常回复：按断句规则拆成多条气泡显示（与实时收到时一致），
                    // 避免重新进入世界后整段回复被合成一个大块。错误/玩家消息保持原样。
                    // 引用只属于归档的整段回复，因此恢复时也只挂在第一条断句上。
                    List<String> segments = MessageSplitter.split(com.huhutalk.common.chat.PrivateReply.history(e.text()));
                    for (int i = 0; i < segments.size(); i++) {
                        messages.add(new ChatMessage(segments.get(i), false, false, false, e.gameTime(),
                                null, null, null, i == 0 ? e.quote() : null));
                        if (e.archiveMessageId() != null) {
                            archivedText.put(messages.get(messages.size() - 1), e.archiveMessageId());
                        }
                    }
                } else {
                    var bubble = new ChatMessage(e.text(), e.isPlayer(), e.isError(), e.pending(), e.gameTime(),
                            null, null, null, e.quote());
                    messages.add(bubble);
                    if (e.archiveMessageId() != null) archivedText.put(bubble, e.archiveMessageId());
                    else if (e.requestId() != null) pendingText.put(e.requestId(), bubble);
                }
            }
            this.currentInput = ChatDraftStore.maid(stableId);
            this.cursorIndex = currentInput.length();
            NotificationManager.clear(stableId);
            // 按需请求一次该女仆的当前状态（打开聊天页立刻刷新状态小字）
            PacketDistributor.sendToServer(new C2SRequestMaidStatusPacket(List.of(stableId)));
        }
        for (int i = 0; i < TRANSFER_CELLS; i++) {
            transferQueue[i] = -1;
        }
    }

    @Override
    public void onOpen() {
        if (groupTools != null) return;
        if (playerPeer != null) NotificationManager.clearPlayerUnread(playerPeer);
        syncPlayerDraft();
        chatPop.reset();
        if (!demoIsolated && ConversationTimeline.available()) {
            if (!windowLoaded) loadWindow(anchorId == null ? Direction.LATEST : Direction.AROUND);
            if (playerPeer == null) {
                syncMaidVoiceHistory();
                if (windowLoaded && !timeline.newer && scrollOffset == 0) loadWindow(Direction.LATEST);
            }
            return;
        }
        if (playerPeer != null) {
            if (playerHistoryRequest == null) requestPlayerHistory();
            requestPlayerVoiceHistory(0);
            requestPlayerImageHistory(0);
            requestPlayerItemHistory(0);
        } else if (!demoIsolated) {
            syncMaidVoiceHistory();
            PacketDistributor.sendToServer(new MaidCallHistoryPayloads.Request(stableId));
        }
    }

    public static UUID visiblePlayerPeer() {
        if (!PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof ChatPage page) || page.demoIsolated || page.cameraActive) return null;
        return page.playerPeer;
    }

    public static void receiveMaidCallHistory(MaidCallHistoryPayloads.Result packet) {
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage page && !page.demoIsolated
                && page.playerPeer == null && page.stableId.equals(packet.maidId())) {
            page.appendMaidCallSummaries(packet.entries());
        }
    }

    private void appendMaidCallSummaries(List<MaidCallHistoryPayloads.Entry> entries) {
        for (int row = entries.size() - 1; row >= 0; row--) {
            var entry = entries.get(row);
            if (!maidCallSummaryIds.add(entry.id())) continue;
            String text = PhoneText.tr("gui.huhutalk.call.history.duration", entry.duration());
            var bubble = new ChatMessage(text, entry.own(), false, false, entry.gameTime(), null, null);
            int index = messages.size();
            while (index > 0 && messages.get(index - 1).gameTime() > entry.gameTime()) {
                index--;
            }
            messages.add(index, bubble);
            archivedText.put(bubble, entry.id());
        }
    }

    public void onReceiveSelfieImage(String image) {
        messages.add(new ChatMessage("", false, false, false, currentGameTime(), null, image));
        PhoneOverlay.requestRedraw();
    }

    public void onSelfieNotice(String text) {
        messages.add(new ChatMessage(text, false, true, false, currentGameTime(), null, null));
        PhoneOverlay.requestRedraw();
    }

    public void onMaidOuting(String text) {
        if (PhoneOverlay.isVisible()) HuhuTalkSounds.playMsgReceiveUi();
        messages.add(new ChatMessage(text, false, false, false, currentGameTime(), null, null));
        PhoneOverlay.requestRedraw();
    }

    public boolean matchesMaid(String maidId) {
        return playerPeer == null && !demoIsolated && stableId.equals(maidId);
    }

    public void syncMaidVoiceHistory() {
        for (var entry : ChatHistoryStorage.getMessages(stableId)) {
            if (entry.voice() != null) appendMaidVoice(entry);
        }
    }

    private void appendMaidVoice(ChatHistoryStorage.ChatMessageEntry entry) {
        var ref = entry.voice();
        if (!maidVoiceMessageIds.add(ref.messageId())) return;
        long seconds = Math.max(1, Math.round(ref.durationMillis() / 1000.0));
        String label = PhoneText.tr("gui.huhutalk.forge_players.voice_note", seconds);
        String text = entry.text().isBlank() ? label : label + "\n" + entry.text();
        var bubble = new ChatMessage(text, entry.isPlayer(), false, false, entry.gameTime(), null, null);
        voiceRefs.put(bubble, ref);
        int index = messages.size();
        while (index > 0 && messages.get(index - 1).gameTime() > entry.gameTime()) {
            index--;
        }
        messages.add(index, bubble);
    }

    static boolean modern() { return HuhuTalkClientSettings.isModernChat(); }

    @Override
    public void onClose() {
        panelTween = null;
        chatPop.reset();
        forwardBubbles.close();
        ModernInk.release();
        if (groupTools != null) {
            resetCameraState();
            releaseGroupCameraTexture();
            return;
        }
        timeline.clear();
        renderedVoiceHits.clear();
        goalControls.reset();
        if (playerVoice != null) playerVoice.reset();
        cancelVoice();
        if (playerPeer == null) return;
        PlayerVoiceMessageClient.cancelPeer(playerPeer);
        playerVoiceHistory = null;
        playerVoiceUpload = null;
        if (playerItemHistory != null) {
            PlayerItemTransferClient.cancel(playerItemHistory);
            playerItemHistory = null;
        }
        playerItemsDirty = true;
        PlayerImageMessageClient.cancelPeer(playerPeer);
        playerImageHistory = null;
        playerImageDownload = null;
        playerImageUpload = null;
        playerImages = List.of();
        playerImageIds.clear();
        forwardedPostIds.clear();
        playerImageTextures.values().forEach(PhotoLibrary::discardCaptured);
        playerImageTextures.clear();
        messages.clear();
        playerMessages = List.of();
        playerVoiceMessages = List.of();
        voiceRefs.clear();
    }

    private void requestPlayerItemHistory(long cursor) {
        if (playerItemHistory != null) return;
        UUID id = UUID.randomUUID();
        if (PlayerItemTransferClient.history(id, playerPeer, cursor)) playerItemHistory = id;
    }

    private void pollPlayerItems() {
        for (var event : PlayerItemTransferClient.drainEvents()) {
            if (!event.peer().equals(playerPeer)) continue;
            if (event.requestId() != null && event.requestId().equals(playerItemHistory)) {
                playerItemHistory = null;
                if (event.mayHaveMore()) requestPlayerItemHistory(event.nextCursor());
            }
            if (event.requestId() != null && event.requestId().equals(playerItemSend)) {
                playerItemSend = null;
                if (event.result() == S2CPlayerItemTransferPacket.Result.OK) {
                    if (queuedPlayerItemSlots().equals(playerItemSlots)) transferClearAll();
                    scrollOffset = 0;
                } else {
                    showItemResult(event.result());
                }
            }
            if (event.requestId() != null && event.requestId().equals(playerItemClaim)) {
                playerItemClaim = null;
                if (event.result() != S2CPlayerItemTransferPacket.Result.OK) showItemResult(event.result());
            }
            for (var item : event.messages()) {
                var previous = playerItems.get(item.sequence());
                if (previous != null && !previous.pending() && item.pending()) continue;
                playerItems.put(item.sequence(), item);
                playerItemsDirty |= !item.equals(previous);
            }
        }
    }

    private void showItemResult(S2CPlayerItemTransferPacket.Result result) {
        PhoneOverlay.showBubble(PhoneText.tr(result == S2CPlayerItemTransferPacket.Result.INVENTORY_FULL
                ? "gui.huhutalk.forge_players.item_full" : "gui.huhutalk.forge_players.item_failed"));
    }

    private List<Integer> queuedPlayerItemSlots() {
        return java.util.Arrays.stream(transferQueue).filter(slot -> slot >= 0).boxed().toList();
    }

    private void sendPlayerItems() {
        var slots = queuedPlayerItemSlots();
        if (slots.isEmpty()) return;
        long now = System.nanoTime();
        if (playerItemSend != null && now - playerItemSentAt < 8_000_000_000L) return;
        if (playerItemSend != null && !playerItemSlots.equals(slots)) {
            PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.forge_players.item_retry_original"));
            return;
        }
        UUID id = playerItemSend == null ? UUID.randomUUID() : playerItemSend;
        if (PlayerItemTransferClient.send(id, playerPeer, slots)) {
            playerItemSend = id;
            playerItemSlots = slots;
            playerItemSentAt = now;
        } else {
            showItemResult(S2CPlayerItemTransferPacket.Result.ERROR);
        }
    }

    private void requestPlayerImageHistory(long cursor) {
        var request = PlayerImageMessageClient.history(playerPeer, cursor, PlayerImageMessageProtocol.MAX_HISTORY);
        playerImageHistory = request;
        request.whenComplete((page, failure) -> {
            if (playerImageHistory != request) return;
            playerImageHistory = null;
            if (failure == null && !page.end() && page.nextCursor() > cursor) {
                requestPlayerImageHistory(page.nextCursor());
            }
            PhoneOverlay.requestRedraw();
        });
    }

    private void loadPlayerImage(UUID id) {
        if (playerImageDownload != null) return;
        var request = PlayerImageMessageClient.read(playerPeer, id);
        playerImageDownload = request;
        request.whenComplete((png, failure) -> {
            if (playerImageDownload != request) return;
            playerImageDownload = null;
            if (failure == null) {
                String key = PhotoLibrary.registerCaptured(png);
                if (key != null) {
                    playerImageTextures.put(id, key);
                    playerImages = List.of();
                }
            } else if (!request.isCancelled()) {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.forge_players.image_failed"));
            }
            PhoneOverlay.requestRedraw();
        });
    }

    private void requestPlayerVoiceHistory(long cursor) {
        var request = PlayerVoiceMessageClient.history(playerPeer, cursor, PlayerVoiceMessageProtocol.MAX_HISTORY);
        playerVoiceHistory = request;
        request.whenComplete((page, failure) -> {
            if (playerVoiceHistory != request) return;
            playerVoiceHistory = null;
            if (failure == null && !page.end() && page.nextCursor() > cursor) {
                requestPlayerVoiceHistory(page.nextCursor());
            }
            PhoneOverlay.requestRedraw();
        });
    }

    private void requestPlayerHistory() {
        UUID request = UUID.randomUUID();
        if (PlayerTextMessageClient.history(request, playerPeer, playerHistoryCursor, 100)) {
            playerHistoryRequest = request;
        }
    }

    private void refreshPlayerMessages() {
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        syncPlayerDraft();
        for (var event : PlayerTextMessageClient.drainEvents()) {
            if (event.requestId().equals(playerHistoryRequest)) {
                playerHistoryRequest = null;
                if (event.mayHaveMore()) {
                    playerHistoryCursor = event.nextCursor();
                    requestPlayerHistory();
                }
            }
            if (event.requestId().equals(playerSendRequest)) {
                playerSendRequest = null;
                if (event.status() == S2CPlayerTextPacket.Status.OK) {
                    if (submittedArchiveQuote == currentArchiveQuote()) archiveQuote = null;
                    scrollOffset = 0;
                } else mc.player.displayClientMessage(Component.translatable("gui.huhutalk.forge_players.send_failed"), true);
            }
        }
        if (playerSendRequest != null && System.nanoTime() - playerSendDeadline >= 0) {
            playerSendRequest = null;
            mc.player.displayClientMessage(Component.translatable("gui.huhutalk.forge_players.send_failed"), true);
        }
        for (var upload : PlayerVoiceMessageClient.drainResults()) {
            if (!upload.requestId().equals(playerVoiceUpload)) continue;
            playerVoiceUpload = null;
            if (upload.status() != PlayerVoiceMessageClient.Status.SUCCESS) {
                mc.player.displayClientMessage(Component.translatable("gui.huhutalk.chat.voice_upload_failed"), true);
            }
        }
        for (var upload : PlayerImageMessageClient.drainResults()) {
            if (!upload.requestId().equals(playerImageUpload)) continue;
            playerImageUpload = null;
            if (upload.status() == PlayerImageMessageClient.Status.SUCCESS) {
                if (java.util.Objects.equals(selectedImageKey, uploadGalleryKey)) {
                    selectedImageKey = null;
                    selectedImageBytes = null;
                }
                scrollOffset = 0;
            } else {
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.forge_players.image_failed"));
            }
        }
        pollPlayerItems();
        var photos = PlayerImageMessageClient.messages(playerPeer);
        var latest = PlayerTextMessageClient.messages(playerPeer);
        var voiceNotes = PlayerVoiceMessageClient.messages(playerPeer);
        if (!windowDirty && !playerItemsDirty && latest.equals(playerMessages) && voiceNotes.equals(playerVoiceMessages)
                && photos.equals(playerImages)) return;
        windowDirty = false;
        playerItemsDirty = false;
        playerImages = photos;
        playerImageIds.clear();
        forwardedPostIds.clear();
        playerMessages = latest;
        playerVoiceMessages = voiceNotes;
        messages.clear();
        timelineRows.clear();
        voiceRefs.clear();
        var ordered = new java.util.TreeMap<Long, ChatMessage>();
        long now = System.currentTimeMillis();
        long gameTime = currentGameTime();
        UUID self = mc.player.getUUID();
        for (var message : latest) {
            long ageTicks = Math.max(0, now - message.timestampMillis()) / 50;
            var bubble = new ChatMessage(PlayerTextMessageClient.displayText(message),
                    message.sender().equals(self), false, false, gameTime - ageTicks, null, null);
            if (message.postId() != null) forwardedPostIds.put(bubble, message.postId());
            ordered.put(message.sequence(), bubble);
        }
        for (var note : voiceNotes) {
            long ageTicks = Math.max(0, now - note.timestampMillis()) / 50;
            long seconds = Math.max(1, Math.round(note.durationMillis() / 1000.0));
            String label = PhoneText.tr("gui.huhutalk.forge_players.voice_note", seconds);
            var bubble = new ChatMessage(label, note.sender().equals(self), false, false,
                    gameTime - ageTicks, null, null);
            var ref = new VoiceMessageRef(note.messageId().toString(), note.contentHash(),
                    note.byteSize(), note.durationMillis(), "player");
            voiceRefs.put(bubble, ref);
            ordered.put(note.sequence(), bubble);
        }
        for (var photo : photos) {
            long ageTicks = Math.max(0, now - photo.createdAtMillis()) / 50;
            boolean own = photo.sender().equals(self);
            long time = gameTime - ageTicks;
            String key = playerImageTextures.get(photo.messageId());
            String fallback = PhoneText.tr(photo.kind() == PlayerImageMessage.Kind.STICKER
                    ? "gui.huhutalk.forge_players.open_sticker" : "gui.huhutalk.forge_players.open_image");
            String caption = photo.caption();
            String text = key == null && caption.isBlank() ? fallback : caption;
            var bubble = new ChatMessage(text, own, false, false, time, null, key);
            playerImageIds.put(bubble, photo.messageId());
            ordered.put(photo.sequence(), bubble);
        }
        for (var item : playerItems.values()) {
            long ageTicks = Math.max(0, now - item.timestampMillis()) / 50;
            ordered.put(item.sequence(), new ChatMessage("", item.sender().equals(self), false, false,
                    gameTime - ageTicks, null, null, item.payload()));
        }
        if (windowLoaded) {
            var live = new java.util.TreeMap<>(ordered);
            ordered.clear();
            for (var row : playerWindow.values()) {
                var bubble = live.get(row.sequence());
                if (bubble == null) bubble = playerWindowBubble(row, self, gameTime, now);
                ordered.put(row.sequence(), bubble);
                timelineRows.put(bubble, row.sequence());
            }
            if (!timeline.newer) {
                for (var entry : live.entrySet()) {
                    if (playerWindow.isEmpty() || entry.getKey() > playerWindow.lastKey()) {
                        ordered.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }
        messages.addAll(ordered.values());
    }

    private ChatMessage playerWindowBubble(PlayerTimelineEntry row, UUID self, long gameTime, long now) {
        boolean own = row.sender().equals(self);
        if (row.text() != null) {
            var text = row.text();
            var bubble = new ChatMessage(PlayerTextMessageClient.displayText(text), own, false, false,
                    gameTime - Math.max(0, now - text.timestampMillis()) / 50, null, null);
            if (text.postId() != null) forwardedPostIds.put(bubble, text.postId());
            return bubble;
        }
        if (row.voice() != null) {
            var note = row.voice();
            var bubble = new ChatMessage(PhoneText.tr("gui.huhutalk.forge_players.voice_note",
                    Math.max(1, Math.round(note.durationMillis() / 1000.0))), own, false, false,
                    gameTime - Math.max(0, now - note.timestampMillis()) / 50, null, null);
            voiceRefs.put(bubble, new VoiceMessageRef(row.id().toString(), note.contentHash(),
                    note.byteSize(), note.durationMillis(), "player"));
            return bubble;
        }
        if (row.image() != null) {
            var photo = row.image();
            String text = photo.caption().isBlank() ? PhoneText.tr(photo.kind() == PlayerImageMessage.Kind.STICKER
                    ? "gui.huhutalk.forge_players.open_sticker" : "gui.huhutalk.forge_players.open_image") : photo.caption();
            var bubble = new ChatMessage(text, own, false, false,
                    gameTime - Math.max(0, now - photo.createdAtMillis()) / 50, null, playerImageTextures.get(row.id()));
            playerImageIds.put(bubble, row.id());
            return bubble;
        }
        return new ChatMessage(row.archiveText(), own, false, false,
                gameTime - Math.max(0, now - row.item().timestampMillis()) / 50, null, null);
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
                        p.withPending(newPending), m.quote()));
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
    public boolean cameraScreenTransparent() {
        return cameraActive && cameraShot == null && !frontCamera && orientation == PhotoOrientation.PORTRAIT;
    }

    /**
     * 前摄取景状态：<b>取景中</b>且切换到了前摄。
     * <p>已拍成（确认页）不算前摄取景 —— 那时手机该"放下"，用常规地图姿态看照片；
     * 后摄则恒为 false，行为与改造前一致。
     */
    @Override
    public boolean isSelfieMode() {
        return cameraActive && cameraShot == null && frontCamera;
    }

    @Override
    public boolean isRearLandscapeMode() {
        return cameraActive && cameraShot == null && !frontCamera && orientation == PhotoOrientation.LANDSCAPE;
    }

    @Override
    public boolean supportsCameraOrientation() {
        return cameraActive && cameraShot == null;
    }

    @Override
    public PhotoOrientation cameraOrientation() {
        return orientation;
    }

    @Override
    public void cameraToggleOrientation() {
        if (!supportsCameraOrientation()) return;
        grip.turn(orientation);
        orientation = orientation.toggle();
        selfieRequestSeq++;
        selfieShotPending = false;
        PhoneOverlay.requestRedraw();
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
    private void setPending(int index, boolean pending) {
        var old = messages.get(index);
        if (old.pending() == pending) return;
        var replacement = new ChatMessage(old.text(), old.isPlayer(), old.isError(), pending, old.gameTime(),
                old.emote(), old.image(), old.item(), old.quote());
        messages.set(index, replacement);
        pendingText.replaceAll((key, bubble) -> bubble == old ? replacement : bubble);
        if (archivedText.containsKey(old)) archivedText.put(replacement, archivedText.remove(old));
        if (timelineRows.containsKey(old)) timelineRows.put(replacement, timelineRows.remove(old));
        if (voiceRefs.containsKey(old)) voiceRefs.put(replacement, voiceRefs.remove(old));
        if (forwardedPostIds.containsKey(old)) forwardedPostIds.put(replacement, forwardedPostIds.remove(old));
    }

    public void markLastSentPending() {
        if (demoIsolated) {
            return;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage m = messages.get(i);
            if (m.isPlayer()) {
                setPending(i, true);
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
                setPending(i, false);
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
        this.pendingReplyEmote = null;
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
        saveDraft(text);
    }

    private void saveDraft(String text) {
        if (demoIsolated) return;
        if (playerPeer == null) ChatDraftStore.editMaid(stableId, text);
        else ChatDraftStore.editPlayer(playerPeer, text);
    }

    private void syncPlayerDraft() {
        if (playerPeer == null || inputActive) return;
        String draft = ChatDraftStore.player(playerPeer).text();
        if (!currentInput.equals(draft)) {
            currentInput = draft;
            cursorIndex = draft.length();
            inputScrollOffset = 0;
        }
    }

    public void onInputFinished(String text, boolean send) {
        this.inputActive = false;
        this.currentInput = text;
        saveDraft(text);
        if (send) routeChatSend();
    }

    public void onInputClosed() {
        this.inputActive = false;
    }

    public void onPageHide() {
        cancelVoice();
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
        pendingReplyEmote = null;
        pendingReplyQuote = null;
        pendingEmoteReplies.clear();
        waitingResponse = false;
        scrollOffset = 0;
        transferClearAll();
    }

    /** 演示：注入一条"玩家发送"的文本气泡（右侧）。 */
    public void demoAddPlayerText(String text) {
        if (!demoIsolated || text == null || text.isBlank()) {
            return;
        }
        messages.add(new ChatMessage(text, true, false, false, currentGameTime(), null, null));
        scrollOffset = 0;
    }

    void loadDemoHistory(DemoSpacePages owner, com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation conversation) {
        if (!demoIsolated) throw new IllegalStateException("Demo history requires an isolated chat");
        demoOwner = owner;
        demoLocalActor = conversation.localActorId();
        demoPeerActor = conversation.peerActorId();
        demoClearMessages();
        long now = System.currentTimeMillis();
        long game = currentGameTime();
        for (var message : conversation.messages()) {
            boolean own = message.authorId().equals(demoLocalActor);
            long ticks = game - Math.max(0, (now - message.createdAtMillis()) / 50);
            switch (message.type()) {
                case TEXT -> messages.add(new ChatMessage(message.content(), own, false, false, ticks, null, null));
                case EMOTE -> messages.add(new ChatMessage("", own, false, false, ticks, message.content(), null));
                case IMAGE -> messages.add(new ChatMessage("", own, false, false, ticks, null, message.content()));
                case FILE -> messages.add(new ChatMessage("", own, false, false, ticks, null, null, message.item()));
            }
        }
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

    /** 开始录音（按住说话）。未配置 STT 或已在录音时不会重复开启。 */
    public void startVoice(VoiceSource source) {
        if (playerPeer != null) {
            startPlayerVoice(source);
            return;
        }
        if (demoIsolated) {
            return; // 演示页不录音（转文字会走真实发送）
        }
        if (voiceActive || !MaidModPresence.isLoaded()) return;
        if (VoiceInput.isBusy()) {
            notifyVoice("gui.huhutalk.chat.voice_processing");
            return;
        }
        if (!VoiceInput.isConfigured()) {
            notifyVoice("gui.huhutalk.chat.voice_not_configured");
            return;
        }
        if (playerVoice != null) playerVoice.reset();
        HuhuTalkSounds.playVoiceHold();
        boolean originalAudio = VoiceInput.supportsOriginalAudio();
        if (!originalAudio) notifyVoice("gui.huhutalk.chat.voice_remote_no_audio");
        boolean started = originalAudio && ServerFeatureClient.supportsMaidVoiceUpload()
                ? VoiceInput.startMessage(stableId, voiceListener)
                : VoiceInput.start(this::sendText);
        if (started) {
            voiceActive = true;
            voiceSource = source;
            voiceFeedbackKey = null;
            PhoneOverlay.requestRedraw();
        }
    }

    private void notifyVoice(String key) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.sendSystemMessage(Component.translatable(key));
        PhoneOverlay.requestRedraw();
    }

    private void startPlayerVoice(VoiceSource source) {
        if (voiceActive || playerVoiceUpload != null || !PlayerVoiceMessageClient.available(playerPeer)) return;
        voiceActive = playerVoiceRecorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                voiceActive = false;
                UUID request = UUID.randomUUID();
                if (PlayerVoiceMessageClient.upload(request, playerPeer, wav)) {
                    playerVoiceUpload = request;
                } else {
                    PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.chat.voice_upload_failed"));
                }
                PhoneOverlay.requestRedraw();
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                voiceActive = false;
                PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.chat.voice_recording_failed"));
            }
        });
        if (voiceActive) {
            voiceSource = source;
            HuhuTalkSounds.playVoiceHold();
            PhoneOverlay.requestRedraw();
        }
    }

    public boolean beginSideVoiceHold(double x, double y) {
        if (cameraActive || !panelAcceptsInput(0) || !hitsVoiceButton(x, y)) return false;
        startVoice(VoiceSource.SIDE);
        return true;
    }

    private boolean hitsVoiceButton(double x, double y) {
        double dx = x - phoneW() / 2;
        double dy = y - voiceBtnCy();
        double radius = voiceBtnD() / 2.0;
        return dx * dx + dy * dy <= radius * radius;
    }

    /** 停止录音并发送识别文字。cancel=true 丢弃本次结果（右键取消）。 */
    public void stopVoice(boolean cancel) {
        if (playerPeer != null) {
            voiceActive = false;
            if (cancel) playerVoiceRecorder.cancel();
            else playerVoiceRecorder.finish();
            PhoneOverlay.requestRedraw();
            return;
        }
        if (!MaidModPresence.isLoaded()) return;
        if (!cancel && !voiceActive && !VoiceInput.isRecording()) return;
        voiceActive = false;
        VoiceInput.stop(cancel);
    }

    /** 右键取消：停止录音并丢弃结果 */
    public void cancelVoice() {
        stopVoice(true);
    }

    /** 是否正在录音（供 PhoneOverlay 在右键时拦截为取消） */
    public boolean isVoiceRecording() {
        return playerPeer != null ? voiceActive
                : groupTools == null && MaidModPresence.isLoaded() && VoiceInput.isRecording();
    }

    /** 把一段文字作为"玩家发送"的消息加入聊天并发送给当前女仆（语音转文字结果走这里） */
    private void sendText(String text) {
        if (demoIsolated || text == null || text.isBlank()) return;
        // 保险：若上一条回复还在逐条读条，先一口气列完，再发本条
        flushPendingSplitting();
        messages.add(new ChatMessage(text, true, false, false, currentGameTime(), null, null));
        ChatHistoryStorage.appendMessage(stableId, text, true, false);
        ChatDraftStore.editMaid(stableId, "");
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

    public void onReceiveMessage(String text, boolean isError, String emote, PhoneMessageQuote quote,
                                 String originalId) {
        if (hasWindowOriginal(originalId)) return;
        // 新回复到来前，先把上一条仍在逐条播放的段落落定，避免重置队列时丢掉旧引用/尾段。
        flushPendingSplitting();
        // 收到女仆回复/提示 → 视为送达，清除未送达标记
        clearPending();
        // 回到最新消息（让新回复可见）
        scrollOffset = 0;
        String pendingEmoteLocal = (emote == null || emote.isEmpty()) ? null : emote;
        // 错误/提示消息：整段显示，不拆句
        if (isError) {
            // 发送失败音（受 DND 影响）：任何错误消息（发送失败、AI 错误、识图失败等）落屏时播放
            HuhuTalkSounds.playSendFail();
            messages.add(new ChatMessage(text, false, true, false, currentGameTime(), null, null));
            this.pendingReplyEmote = null;
            this.pendingReplyQuote = null;
            this.waitingResponse = false;
            this.splitting = false;
            this.splitQueue.clear();
            this.splitIndex = 0;
            return;
        }
        long groupTime = currentGameTime();
        // 正常女仆回复：按逗号断句，逐条显示；表情作为附件在同一时刻分组尾部出现
        List<String> segments = HuhuTalkClientSettings.isMessageAnimationEnabled()
                ? MessageSplitter.split(text) : List.of(text);
        if (segments.size() <= 1 && pendingEmoteLocal == null) {
            // 无逗号可拆且无附件 → 整段显示
            // 界面内接收音：未断句整段显示时响 1 次（受 DND 影响）
            HuhuTalkSounds.playMsgReceiveUi();
            var bubble = new ChatMessage(text, false, false, false, groupTime, null, null, null, quote);
            messages.add(bubble);
            if (originalId != null) archivedText.put(bubble, originalId);
            this.pendingReplyEmote = null;
            this.pendingReplyQuote = null;
            this.waitingResponse = false;
            this.splitting = false;
            this.splitQueue.clear();
            this.splitIndex = 0;
            this.splitGameTime = groupTime;
            // ⚠ 这条路径也必须回执：整段一次落屏 = 已经播完，没有理由让服务端空等 30 秒兜底
            this.splitDoneNotified = false;
            notifySplitDone();
            return;
        }
        scheduleReply(segments.stream().map(ChatReplyUnits.Unit::text).toList(),
                groupTime, pendingEmoteLocal, quote, originalId);
    }

    public void onReceiveUnits(List<ChatReplyUnits.Unit> units, PhoneMessageQuote quote) {
        onReceiveUnits(units, quote, null);
    }

    public void onReceiveUnits(List<ChatReplyUnits.Unit> units, PhoneMessageQuote quote, String originalId) {
        if (hasWindowOriginal(originalId)) return;
        flushPendingSplitting();
        clearPending();
        scrollOffset = 0;
        scheduleReply(units, currentGameTime(), null, quote, originalId);
    }

    private void scheduleReply(List<ChatReplyUnits.Unit> segments, long groupTime,
                               String pendingEmoteLocal, PhoneMessageQuote quote, String originalId) {
        // 进入断句模式：重置队列，每条短句按"自己字数 × 0.5s（封顶 2.4s）"逐条显示。
        // 长句打字慢、短句快；第一条也要等它自己的耗时，因此不提前立即显示。
        // 用「绝对落屏时间戳」排程而非"上次显示时间 + 耗时"：这样即使玩家收起了手机
        // （渲染循环不再驱动），时序依然按真实时间推进，重开手机时不会把积压的短句一次性倾倒出来。
        splitSchedule.clear();
        splitQueue.clear();
        splitQueue.addAll(segments);
        long scheduleAt = System.currentTimeMillis();
        for (var unit : segments) {
            scheduleAt += unit.isText() ? typingMillis(unit.value()) : 0;
            splitSchedule.add(scheduleAt);
        }
        splitIndex = 0;
        splitDoneNotified = false;
        splitGameTime = groupTime; // 该回复的所有短句 + 附件表情共享同一发送时间
        pendingReplyEmote = pendingEmoteLocal;
        pendingReplyQuote = quote;
        pendingReplyOriginalId = originalId;
        splitting = true;
        if (!HuhuTalkClientSettings.isMessageAnimationEnabled()
                || (segments.size() == 1 && pendingEmoteLocal == null)) {
            HuhuTalkSounds.playMsgReceiveUi();
            flushPendingSplitting();
            PhoneOverlay.requestRedraw();
            return;
        }
        waitingResponse = true; // 断句期间保持"对方正在输入…"
        // 登记本页：此后由客户端 tick 按真实时间推进，与"当前页是谁"解耦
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
        long now = System.currentTimeMillis();
        if (!HuhuTalkClientSettings.isMessageAnimationEnabled()) {
            flushPendingSplitting();
            PhoneOverlay.requestRedraw();
            return;
        }
        // 逐条追加：到点即落屏
        while (splitIndex < splitQueue.size() && now >= splitSchedule.get(splitIndex)) {
            appendSplitSegment();
            if (PhoneOverlay.getCurrentPage() == this) PhoneOverlay.requestRedraw();
            // 界面内接收音：随断句逐条出现响一次（受 DND 影响）
            HuhuTalkSounds.playMsgReceiveUi();
        }
        // 文本全部显示完 → 附带的表情作为同一分组尾部出现
        if (splitIndex >= splitQueue.size() && pendingReplyEmote != null) {
            appendReplyEmote();
        }
        // 全部显示完（含附件表情）→ 结束"正在输入…"并回执服务端
        if (splitIndex >= splitQueue.size() && pendingReplyEmote == null) {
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
        var unit = splitQueue.get(splitIndex++);
        boolean acceptsQuote = unit.isText() || (splitIndex == 1
                && splitQueue.stream().noneMatch(ChatReplyUnits.Unit::isText));
        PhoneMessageQuote quote = acceptsQuote ? pendingReplyQuote : null;
        var bubble = new ChatMessage(unit.isText() ? unit.value() : "", false, false, false, splitGameTime,
                unit.isText() ? null : unit.value(), null, null, quote);
        messages.add(bubble);
        if (pendingReplyOriginalId != null) archivedText.put(bubble, pendingReplyOriginalId);
        if (acceptsQuote) {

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

    /** 按字数计费的单句打字耗时：字数 × 设置里的「每字耗时」，封顶设置里的「单句上限」。 */
    private static long typingMillis(String segment) {
        int len = segment == null ? 0 : segment.length();
        return Math.min(len * HuhuTalkClientSettings.getCharTypingMs(), HuhuTalkClientSettings.getMaxTypingMs());
    }

    /**
     * 立即结束当前"断句逐条显示"状态，把尚未排完的剩余短句与待显示表情一口气全部列出。
     * 用于玩家在回复仍逐条播放时抢先发送下一条：先落定本条，再进入下一条的推理。
     */
    private void appendReplyEmote() {
        var bubble = new ChatMessage("", false, false, false, splitGameTime, pendingReplyEmote, null);
        messages.add(bubble);
        if (pendingReplyOriginalId != null) archivedText.put(bubble, pendingReplyOriginalId);
        pendingReplyEmote = null;
    }

    private void flushPendingSplitting() {
        if (!splitting && pendingReplyEmote == null) {
            return;
        }
        // 剩余未显示短句全部追加（共享同一分组时间）
        while (splitIndex < splitQueue.size()) {
            appendSplitSegment();
        }
        // 待显示表情作为该组尾部一次性列出
        if (pendingReplyEmote != null) {
            appendReplyEmote();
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
    public boolean isPlayerTransfer() { return playerPeer != null; }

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
    public boolean transferSet(int cell, int srcSlot) {
        if (cell < 0 || cell >= TRANSFER_CELLS) return false;
        if (transferSourceUsed(srcSlot)) return false;
        transferQueue[cell] = srcSlot;
        return true;
    }

    /** 把某背包源槽位放进队列的第一个空格。该源已在队列或队列满则失败。 */
    public boolean transferAdd(int srcSlot) {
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
        var quoted = currentArchiveQuote();
        if (playerPeer != null) {
            if (hasPendingTransfers()) {
                sendPlayerItems();
                return;
            }
            if (selectedImageKey != null) {
                sendPlayerImage(PhotoLibrary.readBytes(selectedImageKey), currentInput, PlayerImageMessage.Kind.IMAGE);
                return;
            }
            if (playerSendRequest == null && !currentInput.isBlank()) {
                UUID request = UUID.randomUUID();
                if (PlayerTextMessageClient.send(request, playerPeer, currentInput,
                        quoted == null ? null : UUID.fromString(quoted.id()))) {
                    submittedArchiveQuote = quoted;
                    playerSendRequest = request;
                    playerSendDeadline = System.nanoTime() + 10_000_000_000L;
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
        ChatDraftStore.editMaid(stableId, "");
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
        if (text != null && !text.isBlank() && currentInput.isEmpty()) {
            currentInput = text;
            cursorIndex = currentInput.length();
            ChatDraftStore.editMaid(stableId, text);
        }
        // 队列保留（粉点还在，可稍后再发）
        String notice = message == null || message.isEmpty()
                ? PhoneText.tr("gui.huhutalk.chat.item_send_failed") : message;
        messages.add(new ChatMessage(PhoneText.tr("gui.huhutalk.chat.notice", notice),
                false, true, false, currentGameTime(), null, null));
    }

    private final java.util.IdentityHashMap<ChatMessage, String> archivedText = new java.util.IdentityHashMap<>();
    private final java.util.LinkedHashMap<UUID, ChatMessage> pendingText = new java.util.LinkedHashMap<>();
    private UUID latestTextRequest;
    private ConversationArchive.Quote archiveQuote;
    private Object archiveQuoteConnection;
    private ConversationArchive.Quote submittedArchiveQuote;
    private UUID submittedArchiveRequest;

    private boolean archiveAvailable() {
        return !demoIsolated && ConversationArchivePage.available();
    }

    private ConversationArchive.Quote currentArchiveQuote() {
        return archiveAvailable() && archiveQuoteConnection == Minecraft.getInstance().getConnection()
                ? archiveQuote : null;
    }

    private void openArchive() {
        var scope = playerPeer == null
                ? new ConversationArchive.Scope(ConversationArchive.Kind.MAID, stableId)
                : new ConversationArchive.Scope(ConversationArchive.Kind.PLAYER, playerPeer.toString());
        var connection = Minecraft.getInstance().getConnection();
        PhoneOverlay.pushPage(new ConversationArchivePage(scope, maidName, quote -> {
            PhoneOverlay.popPage();
            if (PhoneOverlay.getCurrentPage() != this || !archiveAvailable()
                    || connection != Minecraft.getInstance().getConnection()) return;
            archiveQuote = quote;
            archiveQuoteConnection = Minecraft.getInstance().getConnection();
            draftQuote = null;
            draftQuoteCallId = null;
        }));
    }

    private PhoneMessageQuote draftQuote;
    private String draftQuoteCallId;
    private final List<QuoteButton> quoteButtons = new ArrayList<>();

    private record QuoteButton(ChatMessage message, int x, int y) {}

    private String quoteCallId() {
        return playerPeer == null && !demoIsolated ? MaidCallPage.connectedVideoCallId(stableId) : null;
    }

    public static void receiveMaidSent(com.huhutalk.network.S2CMaidChatSentPacket packet) {
        if (!ChatHistoryStorage.acknowledgeMaidText(packet.stableId(), packet.requestId(),
                packet.messageId(), packet.originalText())) return;
        if (PhoneOverlay.getCurrentPage() instanceof ChatPage page && page.matchesMaid(packet.stableId())) {
            if (packet.requestId().equals(page.submittedArchiveRequest)) {
                if (page.submittedArchiveQuote == page.currentArchiveQuote()) page.archiveQuote = null;
                page.submittedArchiveRequest = null;
            }
            ChatMessage message = page.pendingText.remove(packet.requestId());
            if (message != null) page.archivedText.put(message, packet.messageId());
            if (packet.requestId().equals(page.latestTextRequest)
                    && packet.stableId().equals(VoiceCallClient.maidId())
                    && VoiceCallClient.connectedCallId() != null) page.waitingResponse = false;
            PhoneOverlay.requestRedraw();
        }
    }

    private void sendCurrentMessage() {
        var archived = currentArchiveQuote();
        if (currentInput.isBlank()) return;
        String text = currentInput;
        // 保险：若上一条回复还在逐条读条，先一口气列完，再发本条
        flushPendingSplitting();
        String callId = quoteCallId();
        PhoneMessageQuote quote = callId != null && callId.equals(draftQuoteCallId) ? draftQuote : null;
        draftQuote = null;
        draftQuoteCallId = null;
        UUID requestId = UUID.randomUUID();
        latestTextRequest = requestId;
        if (archived != null) {
            submittedArchiveRequest = requestId;
            submittedArchiveQuote = archived;
        }
        var bubble = new ChatMessage(text, true, false, false, currentGameTime(), null, null, null, quote);
        messages.add(bubble);
        pendingText.put(requestId, bubble);
        if (pendingText.size() > 256) pendingText.remove(pendingText.keySet().iterator().next());
        ChatHistoryStorage.appendMaidText(stableId, text, requestId, quote);
        ChatDraftStore.editMaid(stableId, "");
        PacketDistributor.sendToServer(new C2SMaidChatPacket(stableId, text,
                HuhuTalkClientSettings.isMaidWhisperEnabled(), HuhuTalkClientSettings.isImmersiveChatEnabled(),
                requestId, archived != null ? archived.id() : quote == null ? null : quote.messageId()));
        this.waitingResponse = !stableId.equals(VoiceCallClient.maidId())
                || VoiceCallClient.connectedCallId() == null;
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
    public static void drawStatusDetails(GuiGraphics g, int x, int y, int w, int h, String time,
                                         int first, int second, int third) {
        Font font = Minecraft.getInstance().font;
        int ink = 0xFFFFFFFF;
        int cy = y + h / 2;
        int right = x + w;
        int unit = Math.max(1, Math.min(2, Math.min(Math.max(1, h / 6), Math.max(1, (w - 18) / 40))));
        int bw = 6 * unit, bh = Math.min(Math.max(1, h - 2), 3 * unit);
        int battery = right - 17 - bw;
        int top = cy - bh / 2;
        int signalsLeft = battery - 10 * unit;
        int timeLeft = x + Math.min(4, Math.max(0, w / 20));
        float scale = Math.min(PhoneText.scale(.83f), Math.min((float) Math.max(0, signalsLeft - timeLeft - 2) / Math.max(1, font.width(time)),
                (float) Math.max(0, h - 2) / font.lineHeight));
        if (scale > 0) ModernInk.draw(g, font, time, timeLeft, cy - PhoneText.height(font, scale) / 2f, ink, scale);
        PhoneShapes.fillRoundedRect(g, battery, top, bw, bh, 1, ink);
        if (bw > 3 && bh > 3) g.fill(battery + 1, top + 1, battery + bw - 1, top + bh - 1, 0xFF34946D);
        for (int i = 0; i < 3; i++) {
            int color = i == 0 ? first : i == 1 ? second : third;
            int left = signalsLeft + i * 3 * unit;
            int barHeight = Math.min(bh, (i + 1) * unit);
            g.fill(left, cy + bh / 2 - barHeight, left + unit, cy + bh / 2,
                    color == 0xFF00FF00 ? ink : color == 0xFFFFFF00 ? 0xFFB57410 : color);
        }
        // Match the overlay's existing rightmost 14-unit close target.
        if (!ModernInk.icon(g, 8, right - 8, cy, Math.min(10, h - 2), ink))
            PhoneText.drawCenteredIn(g, font, "×", right - 14, y, 12, h, ink, scale);
    }

    /** 缩放后默认字体的行高 */
    private static int lh() { return Math.max(1, (int) (Minecraft.getInstance().font.lineHeight * PhoneText.scale(1.0f))); }
    /** 顶部导航栏高度：随字体倍率缩放 */
    private int desiredNavH() { return modern() && !cameraActive ? Math.max(avatarSize() + PhoneText.px(12), lh() + PhoneText.px(20)) : lh() + PhoneText.px(8); }
    private ChatViewport viewport() {
        return new ChatViewport(phoneH() - archiveQuoteDock().height(), desiredNavH(), lh(), PhoneText.px(modern() ? 7 : PAD_Y), goalControls.height(), MAX_VISIBLE_INPUT_LINES, !modern());
    }
    private int navH() { return !cameraActive ? viewport().nav : desiredNavH(); }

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

    // ==================== 输入区 / 拓展栏布局（动态高度） ====================
    /** 输入框左边距 = 发送按钮右边距 = 输入框与发送按钮的间距（三者相等） */
    private static final int FIELD_MARGIN = 8;
    /** 输入框内文字水平留白 */
    private static final int PAD_X = 10;
    /** 输入框内文字垂直留白（每侧） */
    private static final int PAD_Y = 4;

    private int composerPadding() { return !cameraActive ? viewport().padding : PhoneText.px(modern() ? 7 : PAD_Y); }

    /** 单行输入框高度（= 拓展栏高度 = 发送按钮高度） */
    private int singleLineH() {
        if (groupTools != null) return groupIconsHeight;
        return !cameraActive ? viewport().row : lh() + composerPadding() * 2;
    }

    /** 发送按钮宽度：约占屏幕 1/4 */
    private int sendW() {
        int available = Math.max(1, phoneW() - FIELD_MARGIN * 3 - PAD_X * 2 - 20);
        return Math.min(available, Math.max(40, phoneW() / (modern() ? 5 : 4)));
    }

    /** 输入框内部文字可用宽度（用于换行/光标计算） */
    private int inputTextWidth() {
        return Math.max(1, phoneW() - FIELD_MARGIN * 3 - sendW() - PAD_X * 2);
    }

    private int visibleInputLines() {
        if (!cameraActive) return viewport().lines;
        int available = phoneH() - navH() - singleLineH() - goalControls.height() - 2 - composerPadding() * 2;
        return Math.max(1, Math.min(MAX_VISIBLE_INPUT_LINES, available / (lh() + 1)));
    }

    /** 输入框当前高度：按内容自动增高，超出可用行数后内部滚动 */
    private int inputHeight() {
        Font font = Minecraft.getInstance().font;
        int lines = wrapToLines(font, currentInput, (int) (inputTextWidth() / uiScale())).size();
        lines = Math.max(1, Math.min(lines, visibleInputLines()));
        return lines * (lh() + 1) + composerPadding() * 2;
    }

    /** 拓展功能栏高度（与单行输入框一致），贴屏幕底部 */
    private int extBarTop(int baseY) { return baseY + phoneH() - singleLineH(); }

    private int playerSettingsLeft(int width) {
        return playerCallLeft(width) - PhoneText.px(20);
    }

    private int playerCallLeft(int width) {
        String label = PhoneText.tr("gui.huhutalk.player_call.title");
        int labelWidth = (int) Math.ceil(Minecraft.getInstance().font.width(label) * PhoneText.scale(0.85f));
        return width - labelWidth - PhoneText.px(12);
    }
    /** 输入框底：面板打开时被顶到面板上方，否则紧贴拓展栏 */
    private int inputBottom(int baseY) { return panelTop(baseY); }
    void tickGoalControls() {
        if (playerPeer == null && !demoIsolated && !cameraActive) goalControls.tick(null, stableId);
    }

    private ChatQuoteDock archiveQuoteDock() {
        return ChatQuoteDock.fit(phoneW(), phoneH(), cameraActive ? null : currentArchiveQuote());
    }

    private int historyBottom(int baseY) {
        return inputTop(baseY) - archiveQuoteDock().height() - 2 - goalControls.height();
    }

    private int inputTop(int baseY) { return inputBottom(baseY) - inputHeight(); }
    private int inputLeft(int baseX) { return baseX + FIELD_MARGIN; }
    private int inputRight(int baseX) { return sendX(baseX) - FIELD_MARGIN; }
    private int sendX(int baseX) { return baseX + phoneW() - FIELD_MARGIN - sendW(); }
    private int sendH() { return singleLineH(); }
    /** 发送按钮垂直中心始终与输入框垂直中心对齐，高度固定 */
    private int sendY(int baseY) { return (inputTop(baseY) + inputBottom(baseY)) / 2 - sendH() / 2; }

    /** 上拉面板高度（打开时在拓展栏上方展开）。语音面板（左一图标）更高，好放"按住说话"大按钮。 */
    private int panelH() { return drawnPanelHeight; }

    private int targetPanelHeight() {
        if (!bottomPanelOpen) return 0;
        if (groupTools != null) {
            int desired = switch (extPanelIcon) {
                case 0 -> groupContentHeight / 4;
                case 1 -> getAllEmotes().isEmpty()
                        ? PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(1f)) + PhoneText.px(8)
                        : Math.min(emoteContentHeight(), (int) (groupContentHeight * .45));
                case 2 -> PhoneText.px(GALLERY_ITEM + 12);
                case 4 -> toolLayout().height;
                default -> 0;
            };
            return Math.min(Math.max(GroupChatComposerLayout.MIN_PANEL_HEIGHT, desired), groupPanelBudget);
        }
        int desired;
        if (extPanelIcon == 0) desired = (int) (phoneH() * 0.26);
        else if (extPanelIcon == 1) desired = (int) (phoneH() * 0.45);
        else if (extPanelIcon == 2) desired = galleryItemSize() + PhoneText.px(12);
        else if (extPanelIcon == 4) desired = toolLayout().height;
        else desired = (int) (phoneH() * 0.18);
        int available = extBarTop(0) - inputHeight() - navH() - goalControls.height() - 2
                - (!cameraActive ? viewport().messageReserve + archiveQuoteDock().height() : 0);
        return Math.min(desired, Math.max(0, available));
    }

    ChatPage showCallTools() {
        setBottomPanel(4, false);
        return this;
    }

    private void setBottomPanel(int icon, boolean animate) {
        if (icon == 4 && groupTools != null) groupExtraTools = groupTools.groupExtraTools();
        bottomPanelOpen = icon >= 0;
        extPanelIcon = icon;
        panelStartHeight = drawnPanelHeight;
        panelTween = animate && HuhuTalkClientSettings.isUiAnimationEnabled()
                && panelStartHeight != targetPanelHeight() ? new AnimTween() : null;
        if (panelTween == null && groupTools == null) updateBottomPanel();
        PhoneOverlay.requestRedraw();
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
                PhoneOverlay.requestRedraw();
            }
        }
        if (groupTools != null) height = Math.min(height, Math.max(0, groupPanelBudget));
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

    private boolean isCursorVisible() {
        return (System.currentTimeMillis() % 1000) < 500;
    }

    // ==================== 滚动相关 ====================

    private int getVisibleStartIdx(int totalLines) {
        int maxStart = Math.max(0, totalLines - visibleInputLines());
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
        int visibleEnd = visibleStart + visibleInputLines();

        if (cursorLine < visibleStart) {
            inputScrollOffset = cursorLine;
        } else if (cursorLine >= visibleEnd) {
            inputScrollOffset = Math.max(0, cursorLine - visibleInputLines() + 1);
        }
        inputScrollOffset = Math.max(0, Math.min(inputScrollOffset,
                Math.max(0, lines.size() - visibleInputLines())));
    }

    public void scrollInput(int delta) {
        Font font = Minecraft.getInstance().font;
        int inputTextW = (int) (inputTextWidth() / uiScale());
        List<String> lines = wrapToLines(font, currentInput, inputTextW);
        int maxStart = Math.max(0, lines.size() - visibleInputLines());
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

        int rowInVisible = (int)((relY - (iTop + composerPadding())) / lineH);
        rowInVisible = Math.max(0, Math.min(lines.size() - startIdx - 1, rowInVisible));
        int globalLine = startIdx + rowInVisible;
        String line = lines.get(globalLine);

        int col = 0;
        int accumulatedX = 0;
        for (int i = 0; i < line.length(); i++) {
            int charW = font.width(String.valueOf(line.charAt(i)));
            if (relX - textX < (accumulatedX + charW / 2.0) * uiScale()) break;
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
        updateBottomPanel();
        renderedVoiceHits.clear();
        timeline.tick();
        if (playerPeer != null) refreshPlayerMessages();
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
        if (voiceActive && playerPeer == null && !isVoiceRecording()) voiceActive = false;
        Font font = Minecraft.getInstance().font;
        int w = phoneW();

        // 相机模式：替代整个聊天界面渲染
        if (cameraActive) {
            renderCameraMode(g, font, baseX, baseY, w);
            return;
        }

        // 页面底色 #f0e4ea（比消息列表略深），覆盖黑色手机底层
        g.fill(baseX, baseY + navH(), baseX + w, baseY + phoneH(), chatBackground());

        // ==================== 顶部导航栏 ====================
        String titleText = waitingResponse ? PhoneText.tr("gui.huhutalk.chat.typing") : maidName;
        String status = playerPeer == null && !waitingResponse ? MaidStatusCache.get(stableId) : "";
        ChatNavLayout nav = chatNav(w);
        if (modern()) {
            drawModernNav(g, font, baseX, baseY, navH(), titleText, status, nav);
            int avatar = avatarSize();
            if (nav.portraitWidth() > 0) {
                int x = baseX + nav.back;
                int y = baseY + (navH() - avatar) / 2;
                ModernInbox.round(g, x, y, avatar, () -> drawChatAvatar(g, x, y, false, avatar));
            }
        } else {
            g.fill(baseX, baseY, baseX + w, baseY + navH(), 0xFFDE7E7E);
            drawNavIcon(g, font, 5, "←", baseX, baseY, nav.back, navH(), 0xFFFFFFFF);
            drawNavIcon(g, font, 6, "⚙", baseX + w - nav.action, baseY, nav.action, navH(), 0xFFFFFFFF);
            float titleScale = Math.min(uiScale(), (float) navH() / font.lineHeight);
            int left = baseX + nav.titleLeft + 1;
            int available = Math.max(0, nav.titleWidth() - 2);
            String title = PhoneText.truncate(font, titleText, available, titleScale);
            PhoneText.draw(g, font, title, left, baseY + (navH() - PhoneText.height(font, titleScale)) / 2, 0xFFFFFFFF, titleScale);
            int statusX = left + PhoneText.width(font, title, titleScale) + PhoneText.px(4);
            float statusScale = Math.min(PhoneText.scale(STATUS_SCALE), (float) navH() / font.lineHeight);
            String shown = PhoneText.truncate(font, status, Math.max(0, baseX + nav.titleRight - 1 - statusX), statusScale);
            PhoneText.draw(g, font, shown, statusX, baseY + (navH() - PhoneText.height(font, statusScale)) / 2, 0xFF8A5B5B, statusScale);
        }
        if (nav.archive > 0) {
            int color = modern() ? 0xFF594152 : 0xFFFFFFFF;
            int cx = baseX + nav.titleRight + nav.archive / 2, cy = baseY + navH() / 2;
            int size = Math.min(Math.min(nav.archive - 2, navH() - 2), PhoneText.px(10));
            if (size >= 3) {
                int l = cx - size / 2, t = cy - size / 2;
                g.fill(l, t, l + size, t + 1, color);
                g.fill(l, t + size - 1, l + size, t + size, color);
                g.fill(l, t, l + 1, t + size, color);
                g.fill(l + size - 1, t, l + size, t + size, color);
                g.fill(l + 2, cy, l + size - 1, cy + 1, color);
            }
        }

        // ==================== 消息区（面板打开时输入框上移，消息区同步上移） ====================
        int statusHeight = historyStatusHeight();
        if (statusHeight > 0) {
            String key = retryWindow == Direction.AROUND ? "unavailable" : retryWindow != null ? "retry" : "legacy";
            PhoneText.drawCenteredIn(g, font, retryWindow == Direction.AROUND ? ConversationArchivePage.tr(key) : PhoneText.tr("gui.huhutalk.timeline." + key),
                    baseX, baseY + navH(), w, statusHeight, 0xFFEEEEEE, PhoneText.scale(0.8f));
        }
        int msgTop = baseY + navH() + statusHeight;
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
        if (centerAnchor) {
            int fromBottom = bottomGap();
            for (int index = n - 1; index >= 0; index--) {
                var bubble = messages.get(index);
                int height = bubbleHeight(font, bubble, w, false);
                if (java.util.Objects.equals(timelineRows.get(bubble), anchorSequence)) {
                    scrollOffset = fromBottom + height / 2 - viewH / 2;
                    break;
                }
                fromBottom += height + (groupStart[index] == index ? timeH() : 0) + gapBefore(index);
            }
            centerAnchor = false;
        }
        scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));

        chatPop.observe(n, n == 0 ? null : messages.get(n - 1),
                scrollOffset == 0 && !timeline.newer && retryWindow == null
                        && PhoneOverlay.getCurrentPage() == this);
        g.enableScissor(baseX, msgTop, baseX + w, msgBottom);
        quoteButtons.clear();
        String quoteCallId = quoteCallId();
        int y = msgBottom - bottomGap() + scrollOffset;
        for (int i = n - 1; i >= 0 && y > msgTop; i--) {
            ChatMessage m = messages.get(i);
            boolean groupTop = groupStart[i] == i;
            int idxInGroup = i - groupStart[i];
            boolean showAvatar = m.emote() != null || m.isPlayer() || (modern()
                    ? groupTop || messages.get(i - 1).isPlayer() : idxInGroup % 3 == 0);
            int totalBubble = drawBubble(g, font, baseX, y, w, m, showAvatar, groupTop, msgTop, msgBottom, baseY);
            if (quoteCallId != null && archivedText.containsKey(m)) {
                int buttonX = baseX + PhoneText.px(6);
                int buttonY = y - lh() - PhoneText.px(4);
                if (buttonY >= msgTop && buttonY + lh() + 4 <= msgBottom) {
                    boolean selected = quoteCallId.equals(draftQuoteCallId)
                            && draftQuote != null && draftQuote.messageId().equals(archivedText.get(m));
                    g.fill(buttonX, buttonY, buttonX + lh() + 4, buttonY + lh() + 4,
                            selected ? 0xFFEDB8CC : 0xFFE8DCE1);
                    PhoneText.draw(g, font, selected ? "×" : "↩", buttonX + 2, buttonY + 2,
                            0xFF4A3F44, uiScale());
                    quoteButtons.add(new QuoteButton(m, buttonX - baseX, buttonY - baseY));
                }
            }
            y -= totalBubble + gapBefore(i);
        }
        g.disableScissor();

        // ==================== 输入区衬底 + 顶部细阴影 ====================
        // 输入区整体与页面同色，顶部细阴影与消息列表分隔
        int iTop = inputTop(baseY);
        goalControls.render(g, font, baseX, msgBottom + 2, w);
        var quoteDock = archiveQuoteDock();
        PhoneLayout.topShadow(g, baseX, iTop - quoteDock.height() - 2, w);
        quoteDock.render(g, font, baseX, iTop, currentArchiveQuote());

        // ==================== 上拉面板（位于拓展栏上方；打开时把输入框顶上去） ====================
        renderExtensionPanel(g, font, baseX, baseY, w);

        // ==================== 输入框（胶囊形，随内容增高，最多 3 行） ====================
        int iBottom = inputBottom(baseY);
        int iW = inputRight(baseX) - inputLeft(baseX);
        int iH = iBottom - iTop;
        drawComposerFrame(g, inputLeft(baseX), iTop, iW, iH, inputActive);

        int textX = inputLeft(baseX) + PAD_X;
        int lineH = lh() + 1;

        if (currentInput.isEmpty()) {
            // 占位符（垂直居中）：灰色，75% 不透明度，无阴影；量与画共用同一份当前语言译文
            String placeholder = PhoneText.truncate(font, PhoneText.tr("gui.huhutalk.chat.input_placeholder"), inputTextWidth(), uiScale());
            int phY = iTop + (iH - lh()) / 2;
            ModernInk.draw(g, font, placeholder, textX, phY, modern() ? 0xFF816F7C : 0xBF9E9E9E, uiScale());
            if (inputActive && isCursorVisible()) {
                int cx = modern() ? textX - 2 : textX;
                g.fill(cx, phY - 1, cx + 1, phY + lh(), 0xFF8A6A6A);
            }
        } else {
            List<String> lines = wrapToLines(font, currentInput, (int) (inputTextWidth() / uiScale()));
            int startIdx = getVisibleStartIdx(lines.size());
            int drawY = iTop + composerPadding();

            for (int i = startIdx; i < lines.size() && i < startIdx + visibleInputLines(); i++) {
                ModernInk.draw(g, font, lines.get(i), textX, drawY, 0xFF4A3F44, uiScale());
                drawY += lineH;
            }

            if (inputActive && isCursorVisible()) {
                int[] lineCol = cursorIndexToLineCol(lines, cursorIndex);
                int globalLine = lineCol[0];
                int col = lineCol[1];
                if (globalLine >= startIdx && globalLine < startIdx + visibleInputLines()) {
                    String targetLine = lines.get(globalLine);
                    int safeCol = Math.min(col, targetLine.length());
                    int cursorDrawX = textX + (int) (font.width(targetLine.substring(0, safeCol)) * PhoneText.scale(1.0f));
                    int cursorDrawY = iTop + composerPadding() + (globalLine - startIdx) * lineH;
                    g.fill(cursorDrawX, cursorDrawY - 1, cursorDrawX + 1,
                            cursorDrawY + lh(), 0xFF8A6A6A);
                }
            }
        }

        // ==================== 发送按钮（胶囊形，高度固定，垂直中心对齐输入框） ====================
        int sW = sendW();
        int sH = sendH();
        int sX = sendX(baseX);
        int sY = sendY(baseY);
        drawSendButton(g, font, sX, sY, sW, sH,
                !currentInput.isBlank() || selectedImageKey != null || hasPendingTransfers(), textBubbleColor(true));

        // ==================== 拓展功能栏（高度=单行输入框，贴屏幕底部） ====================
        renderExtensionBar(g, font, baseX, baseY, w);
    }

    static void drawComposerFrame(GuiGraphics g, int x, int y, int w, int h, boolean focused) {
        if (!modern()) {
            PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, 0xFFFFF5F8);
            return;
        }
        int radius = Math.min(h / 2, PhoneText.px(12));
        int accent = "pearl_pink".equals(HuhuTalkClientSettings.getModernPaletteId())
                ? 0xFFB23D66 : ThemeManager.getActive().accent();
        PhoneShapes.fillRoundedRect(g, x, y, w, h, radius, focused ? accent : ThemeManager.modern(0xFFE7DCE3));
        if (w > 2 && h > 2) {
            PhoneShapes.fillRoundedRect(g, x + 1, y + 1, w - 2, h - 2, Math.max(0, radius - 1),
                    focused ? 0xFFFFFFFF : ThemeManager.modern(0xFFF7F3F6));
        }
    }

    private static void drawClassicSendButton(GuiGraphics g, Font font, int x, int y, int w, int h, boolean enabled) {
        PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, enabled ? chatTextFill(true) : 0xFFD6D0D3);
        String label = PhoneText.tr("gui.huhutalk.chat.send");
        float scale = Math.min(uiScale(), Math.min((float) Math.max(1, w - 4) / Math.max(1, font.width(label)),
                (float) Math.max(1, h - 2) / font.lineHeight));
        PhoneText.draw(g, font, label, x + (w - PhoneText.width(font, label, scale)) / 2,
                y + (h - PhoneText.height(font, scale)) / 2, 0xFFFFFFFF, scale);
    }

    static void drawGroupSendButton(GuiGraphics g, Font font, int x, int y, int w, int h, boolean enabled) {
        drawSendButton(g, font, x, y, w, h, enabled, chatTextFill(true));
    }

    private static void drawSendButton(GuiGraphics g, Font font, int x, int y, int w, int h,
                                       boolean enabled, int activeFill) {
        if (!modern()) {
            drawClassicSendButton(g, font, x, y, w, h, enabled);
            return;
        }
        int ink = enabled ? 0xFFFFFFFF : 0xFF887380;
        PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, enabled ? activeFill : 0xFFEFE7ED);
        String label = PhoneText.tr("gui.huhutalk.chat.send");
        float scale = Math.min(PhoneText.scale(.9f), (float) Math.max(1, h - 2) / font.lineHeight);
        int labelWidth = PhoneText.width(font, label, scale);
        int arrow = Math.min(PhoneText.px(12), h - 4);
        int span = labelWidth + arrow + PhoneText.px(2);
        boolean withArrow = arrow > 0 && span <= w - 6
                && ModernInk.icon(g, 7, x + (w + span - arrow) / 2f, y + h / 2f, arrow, ink);
        scale = Math.min(scale, (float) Math.max(1, w - 4) / Math.max(1, font.width(label)));
        ModernInk.draw(g, font, label, x + (w - (withArrow ? span : PhoneText.width(font, label, scale))) / 2f,
                y + (h - PhoneText.height(font, scale)) / 2f, ink, scale);
    }

    boolean groupPanelOpen() { return bottomPanelOpen || drawnPanelHeight > 0; }

    int preferredGroupBar(int contentHeight) {
        return Math.min(Math.max(1, contentHeight / 5), lh() + 2 * PhoneText.px(modern() ? 7 : PAD_Y) + 1);
    }

    static int groupBarHeight(int budget, int preferred, boolean expanded) {
        if (expanded) {
            int target = Math.max(GroupChatComposerLayout.COMPACT_BAR_HEIGHT,
                    budget - GroupChatComposerLayout.MIN_PANEL_HEIGHT);
            preferred = Math.min(preferred, target);
        }
        return Math.min(budget, preferred);
    }

    int layoutGroupExtensions(int contentHeight, int budget) {
        groupContentHeight = contentHeight;
        groupIconsHeight = groupBarHeight(budget, preferredGroupBar(contentHeight), groupPanelOpen());
        groupPanelBudget = budget - groupIconsHeight;
        if (bottomPanelOpen && extPanelIcon == 4) groupExtraTools = groupTools.groupExtraTools();
        updateBottomPanel();
        return phoneH() - panelTop(0);
    }

    void renderGroupExtensions(GuiGraphics g, Font font, int x, int bottom, int w) {
        int y = bottom - phoneH();
        renderExtensionPanel(g, font, x, y, w);
        renderExtensionBar(g, font, x, y, w);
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
        if (singleLineH() == 0) return;
        int extTop = extBarTop(baseY);
        int extCenterY = extTop + singleLineH() / 2;
        int iconCount = BOTTOM_ICONS.length;
        int iconSlotW = w / iconCount;
        int btnSize = Math.max(1, Math.min(Math.min(iconSlotW - 2, singleLineH() - 2), modern() ? PhoneText.px(14) : singleLineH() - PhoneText.px(6)));
        int btnR = btnSize / 2;
        for (int i = 0; i < iconCount; i++) {
            int cx = baseX + i * iconSlotW + iconSlotW / 2;
            boolean selected = bottomPanelOpen && i == extPanelIcon;
            if (modern() && selected) {
                int height = singleLineH() - PhoneText.px(4);
                int width = Math.min(iconSlotW - 2, PhoneText.px(34));
                PhoneShapes.fillRoundedRect(g, cx - width / 2, extCenterY - height / 2, width, height,
                        height / 2, HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFAC365E : com.huhutalk.client.theme.ThemeManager.getActive().accent());
            }
            int tint = modern() ? (selected ? 0xFFFFFFFF : 0xFF594152)
                    : (selected ? 0xFFB33E66 : 0xFF604D5C);
            if (!ModernInk.icon(g, i, cx, extCenterY, Math.min(iconSlotW, btnSize + PhoneText.px(1)), tint)) {
                PhoneShapes.fillRoundedRect(g, cx - btnSize / 2, extCenterY - btnSize / 2, btnSize, btnSize, btnR, 0xFFFFF5F8);
                String icon = BOTTOM_ICONS[i];
                float iconScale = Math.min(uiScale(), (float) btnSize / Math.max(1, font.width(icon)));
                PhoneText.draw(g, font, icon, cx - font.width(icon) * iconScale / 2,
                        extCenterY - font.lineHeight * iconScale / 2, 0xFF6A5A5A, iconScale);
            }
            // 图片栏（🖼️，index 2）有选中图时，图标右上角加一个小方形粉点（#de6f8d）示意有选中
            if (i == 2 && selectedImageKey != null) {
                int dot = Math.min(btnSize, PhoneText.px(5));
                int margin = Math.min(PhoneText.px(1), btnSize - dot);
                PhoneShapes.fillRoundedRect(g, cx - btnSize / 2 + btnSize - dot - margin,
                        extCenterY - btnSize / 2 + margin, dot, dot, 1, 0xFFDE6F8D);
            }
            // 附加栏（第5个"+"，index 4）有待随消息发送的物品时同样标粉点
            if (i == 4 && groupTools == null && hasPendingTransfers()) {
                int dot = Math.min(btnSize, PhoneText.px(5));
                int margin = Math.min(PhoneText.px(1), btnSize - dot);
                PhoneShapes.fillRoundedRect(g, cx - btnSize / 2 + btnSize - dot - margin,
                        extCenterY - btnSize / 2 + margin, dot, dot, 1, 0xFFDE6F8D);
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
    private int forwardQuoteHeight(Font font, ChatMessage message) {
        return message.quote() == null ? 0 : quoteHeaderBlockHeight(font) + textPadY();
    }

    private SpaceForwardBubble.Bounds forwardBounds(Font font, int x, int bottom, int width, ChatMessage message) {
        int height = SpaceForwardBubble.height(font);
        return SpaceForwardBubble.bounds(x, bottom - height, width, messageInset(), height, message.isPlayer());
    }

    private int bubbleHeight(Font font, ChatMessage m, int phoneW, boolean groupTop) {
        if (forwardedPostIds.containsKey(m)) {
            return SpaceForwardBubble.height(font) + forwardQuoteHeight(font, m) + (groupTop ? timeH() : 0);
        }
        // 物品气泡（M→P 传文件）：固定高度
        if (m.item() != null) {
            return itemBubbleSize() + (groupTop ? timeH() : 0);
        }
        if (m.emote() != null || m.image() != null) {
            return imageRowHeight(font, m) + (groupTop ? timeH() : 0);
        }
        return measureTextBubble(font, m, phoneW).bubbleHeight() + (groupTop ? timeH() : 0);
    }

    /**
     * 文本气泡的共享测量结果。滚动高度钳制和实际绘制都读这一份，避免引用 header 加入后
     * 「算高度」与「画气泡」各写一套换行/宽度逻辑而错位。
     */
    record TextBubbleMetrics(List<FormattedCharSequence> lines, int bubbleWidth,
                                     int bubbleHeight, int headerBlock, int inset, int pad, int avatar, int edge) {
    }

    private static int avatarSize() { return modern() ? net.minecraft.util.Mth.clamp(PhoneText.px(20), 14, 24) : AVATAR; }
    private static int avatarEdge() { return modern() ? net.minecraft.util.Mth.clamp(PhoneText.px(9), 5, 12) : 2; }
    private static int messageInset() { return modern() ? avatarSize() + avatarEdge() + Math.min(8, PhoneText.px(6)) : AVATAR + MARGIN; }
    private static int textPadX() { return PhoneText.px(modern() ? 8 : 4); }
    static int textPadY() { return PhoneText.px(modern() ? 5 : 2); }
    static int textBubbleLeft(int x, int width, int bubbleWidth, boolean own, int inset) {
        return own ? x + width - inset - bubbleWidth : x + inset;
    }

    /**
     * 测出文本气泡的换行、宽度与总高度。
     * <p>普通短文本仍按内容收窄；带引用时固定为内容区可用宽度，让 header 有稳定的一行空间。
     * header 加入的高度同时计入这里，供滚动钳制使用。</p>
     */
    private TextBubbleMetrics measureTextBubble(Font font, ChatMessage m, int phoneW) {
        return measureTextBubble(font, m.text(), phoneW, m.quote() != null,
                playerVoice != null ? voiceRefs.get(m) : null);
    }

    static TextBubbleMetrics measureTextBubble(Font font, String text, int phoneW, boolean hasQuote) {
        return measureTextBubble(font, text, phoneW, hasQuote, null);
    }

    private static TextBubbleMetrics measureTextBubble(Font font, String text, int phoneW, boolean hasQuote,
                                                       VoiceMessageRef voice) {
        int glyph = Math.max(1, (int) Math.ceil(font.width("国") * uiScale()));
        var geometry = modern() ? ChatBubbleLayout.modern(phoneW, avatarSize(), avatarEdge(),
                Math.min(8, PhoneText.px(6)), textPadX(), glyph, hasQuote) : null;
        int inset = modern() ? geometry.inset() : messageInset();
        int pad = modern() ? geometry.pad() : textPadX();
        int bubbleMaxW = modern() ? geometry.maxWidth()
                : Math.max(1, hasQuote ? phoneW - AVATAR - MARGIN * 3 : phoneW - AVATAR * 2 - MARGIN * 2);
        int textMaxPx = modern() ? bubbleMaxW - 2 * pad
                : hasQuote ? bubbleMaxW - PhoneText.px(8) : phoneW - AVATAR * 2 - MARGIN * 4;
        int maxTextW = Math.max(1, (int) (Math.max(1, textMaxPx) / uiScale()));
        List<FormattedCharSequence> lines = voice == null
                ? font.split(Component.literal(text), maxTextW) : List.of();
        int longest = voice == null ? 0 : Math.min(maxTextW, font.width("测测测"));
        for (FormattedCharSequence line : lines) longest = Math.max(longest, font.width(line));
        int bubbleW = hasQuote ? bubbleMaxW : modern()
                ? Math.min(bubbleMaxW, Math.max(PhoneText.px(24), (int) Math.ceil(longest * uiScale()) + 2 * pad))
                : Math.min((int) (longest * uiScale()) + PhoneText.px(8), bubbleMaxW);
        if (voice != null) {
            // As on NeoForge, duration interpolates from a three-glyph minimum to a full row.
            double progress = (Math.max(2000L, Math.min(15000L, voice.durationMillis())) - 2000L) / 13000.0;
            bubbleW += (int) Math.round((bubbleMaxW - bubbleW) * progress);
        }
        pad = Math.min(pad, Math.max(0, (bubbleW - 1) / 2));
        int headerBlock = hasQuote ? quoteHeaderBlockHeight(font) : 0;
        int lineCount = voice == null ? lines.size() : 1;
        int bubbleH = modern() ? Math.max(avatarSize(), headerBlock + lineCount * (lh() + 1)
                + Math.max(0, lineCount - 1) * PhoneText.px(1) + 2 * textPadY())
                : headerBlock + lineCount * (lh() + 1) + PhoneText.px(4);
        return new TextBubbleMetrics(lines, bubbleW, bubbleH, headerBlock, inset, pad,
                modern() ? geometry.avatar() : AVATAR, modern() ? geometry.edge() : 2);
    }

    /** 引用 header 占用的额外高度：顶部留白 + 一行 header + 分隔线上下间距。 */
    private static int quoteHeaderBlockHeight(Font font) {
        return PhoneText.height(font, PhoneText.scale(QUOTE_HEADER_SCALE))
                + PhoneText.px(2) * 2 + 1;
    }

    /**
     * 绘制一条消息气泡。
     * groupTop = 本消息是「同一时刻分组」的顶部，在其正上方屏幕中间显示发送时间；
     * 现代样式在同一组女仆消息的开头显示头像，经典样式每三段显示一次。
     */
    private int drawBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                           boolean showAvatar, boolean groupTop, int msgTop, int msgBottom, int baseY) {
        UUID forwarded = forwardedPostIds.get(m);
        if (forwarded != null) {
            boolean own = m.isPlayer();
            var card = forwardBounds(font, baseX, yBottom, phoneW, m);
            int quoteHeight = forwardQuoteHeight(font, m);
            int top = card.top() - quoteHeight;
            highlightAnchor(g, m, card.left(), top, card.width(), yBottom - top);
            if (quoteHeight > 0) {
                PhoneShapes.fillRoundedRect(g, card.left(), top, card.width(), quoteHeight,
                        PhoneText.px(4), chatTextFill(own));
                drawQuoteHeader(g, font, m.quote(), card.left(), card.width(), top + textPadY());
            }
            forwardBubbles.draw(g, font, card, forwarded, own, !demoIsolated
                    && PhoneOverlay.getCurrentPage() == this && PhoneOverlay.isPhoneEntered(), msgTop, msgBottom);
            if (own || showAvatar) {
                int edge = avatarEdge(), size = avatarSize();
                drawTextAvatar(g, own ? baseX + phoneW - size - edge : baseX + edge, top, own, size);
            }
            if (m.pending()) PhoneText.draw(g, font, "!", card.left() - PhoneText.px(8),
                    top + PhoneText.px(2), 0xFFFF3333, PhoneText.scale(1f));
            if (groupTop) drawBubbleTime(g, font, baseX, phoneW, top, m);
            return card.height() + quoteHeight + (groupTop ? timeH() : 0);
        }
        // 物品气泡（M→P 传文件）：走专用物品气泡
        if (m.item() != null) {
            return drawItemBubble(g, font, baseX, yBottom, phoneW, m, showAvatar, groupTop);
        }
        if (m.emote() != null || m.image() != null) {
            return drawImageBubble(g, font, baseX, yBottom, phoneW, m, showAvatar, groupTop);
        }
        boolean isError = m.isError();
        boolean isPlayer = m.isPlayer();
        com.huhutalk.client.theme.ColorScheme scheme = com.huhutalk.client.theme.ThemeManager.getActive();
        // 女仆气泡：深灰蓝底白字；玩家气泡：亮蓝底白字；错误气泡：沿用主题浅红（仍圆角）
        int textColor = (isError && !isPlayer) ? scheme.errorText() : 0xFFFFFFFF;
        int bgColor = isError ? scheme.errorBubble()
                : (isPlayer ? 0xFF5294BF : 0xFF525A6E);

        // 与 bubbleHeight 共用同一份换行/宽度/header 高度测量
        TextBubbleMetrics metrics = measureTextBubble(font, m, phoneW);
        int bubbleW = metrics.bubbleWidth();
        int bubbleH = metrics.bubbleHeight();
        int yTop = yBottom - bubbleH;
        int bubbleLeft = textBubbleLeft(baseX, phoneW, bubbleW, isPlayer, metrics.inset());
        highlightAnchor(g, m, bubbleLeft, yTop, bubbleW, bubbleH);
        var voice = voiceRefs.get(m);
        if (modern() && !isError && voice == null) {
            bgColor = chatTextFill(isPlayer);
            textColor = bubbleInk(isPlayer);
        }
        if (playerVoice != null && voice != null) {
            int top = Math.max(yTop, msgTop);
            int bottom = Math.min(yBottom, msgBottom);
            int left = Math.max(0, bubbleLeft - baseX);
            int right = Math.min(phoneW, bubbleLeft + bubbleW - baseX);
            if (bottom > top && right > left) {
                renderedVoiceHits.add(new VoiceHit(m, left, top - baseY, right, bottom - baseY));
            }
            var state = playerVoice.stateFor(voice);
            if (state == VoicePlaybackSession.State.LOADING || state == VoicePlaybackSession.State.PLAYING) {
                PhoneOverlay.requestRedraw();
            }
            PhoneShapes.fillRoundedRect(g, bubbleLeft, yTop, bubbleW, bubbleH,
                    Math.max(2, bubbleH / 4), isPlayer ? 0xFF5294BF : 0xFF525A6E);
            int bodyTop = yTop;
            if (m.quote() != null) {
                bodyTop = drawQuoteHeader(g, font, m.quote(), bubbleLeft, bubbleW, yTop + textPadY());
            }
            ChatVoiceBubble.draw(g, font, voice, state, isPlayer, bubbleLeft, bodyTop, bubbleW, yBottom - bodyTop);
        } else {
            boolean animated = !isError && chatPop.begin(g, m, isPlayer, bubbleLeft, yTop, bubbleW, bubbleH);
            try {
                drawTextBubbleBackground(g, bubbleLeft, yTop, metrics, bgColor);
                int ty = yTop + textPadY();
                if (m.quote() != null) ty = drawQuoteHeader(g, font, m.quote(), bubbleLeft, bubbleW, ty);
                drawTextBubbleLines(g, font, bubbleLeft, ty, metrics, textColor);
            } finally {
                if (animated) g.pose().popPose();
            }
        }
        if (isPlayer || showAvatar) {
            int ax = isPlayer ? baseX + phoneW - metrics.avatar() - metrics.edge() : baseX + metrics.edge();
            drawTextAvatar(g, ax, yTop, isPlayer, metrics.avatar());
        }
        if (isPlayer && m.pending()) PhoneText.draw(g, font, "!", bubbleLeft - PhoneText.px(8),
                yTop + PhoneText.px(2), 0xFFFF3333, PhoneText.scale(1.0f));
        if (groupTop) drawBubbleTime(g, font, baseX, phoneW, yTop, m);
        return bubbleH + (groupTop ? timeH() : 0);
    }

    static int textBubbleColor(boolean own) {
        return own ? 0xFF5294BF : 0xFF525A6E;
    }

    static int chatTextFill(boolean own) {
        if (modern()) return own ? ThemeManager.modern(0xFFAE395F) : 0xFFFFFFFF;
        return textBubbleColor(own);
    }

    static int bubbleInk(boolean own) {
        return modern() && !own ? 0xFF352B38 : 0xFFFFFFFF;
    }

    static int chatBackground() {
        return modern() ? ThemeManager.modern(0xFFF7F3F6) : 0xFFF0E4EA;
    }

    static void drawTextBubbleBackground(GuiGraphics g, int left, int top, TextBubbleMetrics metrics, int color) {
        int bubbleH = metrics.bubbleHeight();
        int bubbleW = metrics.bubbleWidth();
        int radius = modern() ? Math.min(PhoneText.px(metrics.lines().size() == 1 && metrics.headerBlock() == 0 ? 5 : 9), bubbleH / 2)
                : Math.min(PhoneText.px(4), Math.max(2, bubbleH / 4));
        if (modern()) PhoneShapes.fillRoundedRect(g, left, top + 1, bubbleW, bubbleH, radius, 0x12362846);
        PhoneShapes.fillRoundedRect(g, left, top, bubbleW, bubbleH, radius, color);
    }

    static void drawTextBubbleLines(GuiGraphics g, Font font, int left, int top, TextBubbleMetrics metrics, int color) {
        int lineHeight = lh() + 1 + (modern() ? PhoneText.px(1) : 0);
        for (FormattedCharSequence line : metrics.lines()) {
            float scale = ChatBubbleLayout.lineScale(uiScale(), font.width(line),
                    metrics.bubbleWidth() - 2 * metrics.pad());
            ModernInk.draw(g, font, line, left + metrics.pad(), top, color, scale);
            top += lineHeight;
        }
    }

    static int drawConversationQuote(GuiGraphics g, Font font, ConversationArchive.Quote quote,
                                     int left, int width, int top, boolean own) {
        int padding = Math.min(PhoneText.px(4), Math.max(0, (width - 1) / 2));
        float scale = PhoneText.scale(QUOTE_HEADER_SCALE);
        String label = quote.author() + ": " + quote.preview().replace('\n', ' ').replace('\r', ' ');
        String preview = truncateQuoteText(font, label, width - 2 * padding, scale);
        boolean darkInk = modern() && !own;
        ModernInk.draw(g, font, preview, left + padding, top, darkInk ? 0xFF725265 : 0xFFE8E8EF, scale);
        int divider = top + PhoneText.height(font, scale) + PhoneText.px(2);
        g.fill(left + padding, divider, left + width - padding, divider + 1, darkInk ? 0x33725265 : 0x55FFFFFF);
        return top + quoteHeaderBlockHeight(font);
    }

    private void drawBubbleTime(GuiGraphics g, Font font, int baseX, int phoneW, int yTop, ChatMessage m) {
        String time = formatGameTime(m.gameTime());
        if (time.isEmpty()) return;
        float scale = PhoneText.scale(modern() ? .76f : .5f);
        if (!modern()) {
            PhoneText.draw(g, font, time, baseX + phoneW / 2f - font.width(time) * scale / 2f, yTop - timeH(), 0xFF9A8A90, scale);
            return;
        }
        int tw = PhoneText.width(font, time, scale), tx = baseX + (phoneW - tw) / 2, ty = yTop - timeH();
        int line = Math.min(PhoneText.px(19), (phoneW - tw) / 2 - 9);
        if (line > 0) {
            int mid = ty + PhoneText.height(font, scale) / 2;
            g.fill(tx - 5 - line, mid, tx - 5, mid + 1, 0xFFE6DBE2);
            g.fill(tx + tw + 5, mid, tx + tw + 5 + line, mid + 1, 0xFFE6DBE2);
        }
        ModernInk.draw(g, font, time, tx, ty, 0xFF816E7A, scale);
    }

    private void drawTextAvatar(GuiGraphics g, int x, int y, boolean own, int size) {
        if (size <= 0) return;
        if (!modern()) {
            drawChatAvatar(g, x, y, own, size);
            return;
        }
        if (!own && demoOwner == null && playerPeer == null && MaidAvatarManager.getOrLoadTexture(stableId) == null) {
            PhoneShapes.fillRoundedRect(g, x - 1, y - 1, size + 2, size + 2, (size + 2) / 2, 0xFFFFFFFF);
            ModernInbox.initial(g, x, y, size, maidName);
            return;
        }
        ModernInbox.round(g, x, y, size, () -> drawChatAvatar(g, x, y, own, size));
    }

    /**
     * 画引用 header 并返回正文起始 y：左侧作者+预览（像素截断），右侧归档原发送时间，
     * 下方一条细分隔线。只读引用字段，不触发领取/识图/跳转。
     */
    private int drawQuoteHeader(GuiGraphics g, Font font, PhoneMessageQuote quote,
                                int bubbleLeft, int bubbleW, int textTop) {
        float scale = PhoneText.scale(QUOTE_HEADER_SCALE);
        float timeScale = PhoneText.scale(QUOTE_TIME_SCALE);
        int padX = Math.min(PhoneText.px(4), Math.max(0, (bubbleW - 1) / 2));
        int innerW = Math.max(1, bubbleW - padX * 2);
        String time = formatQuoteTime(quote.recordedAtEpochMillis());
        time = truncateQuoteText(font, time, innerW, timeScale);
        int timeW = PhoneText.width(font, time, timeScale);
        int previewMaxW = Math.max(0, innerW - timeW - PhoneText.px(4));
        String header = quoteHeaderText(quote);
        String shownHeader = truncateQuoteText(font, header, previewMaxW, scale);

        int headerH = PhoneText.height(font, scale);
        int timeH = PhoneText.height(font, timeScale);
        int timeY = textTop + Math.max(0, (headerH - timeH) / 2);
        if (!shownHeader.isEmpty()) {
            ModernInk.draw(g, font, shownHeader, bubbleLeft + padX, textTop, (modern() ? 0xFF725265 : 0xFFE8E8EF), scale);
        }
        ModernInk.draw(g, font, time, bubbleLeft + bubbleW - padX - timeW, timeY,
                (modern() ? 0xFF725265 : 0xFFC9CEDC), timeScale);

        int dividerY = textTop + headerH + PhoneText.px(2);
        g.fill(bubbleLeft + padX, dividerY, bubbleLeft + bubbleW - padX, dividerY + 1, modern() ? 0x33725265 : 0x55FFFFFF);
        return dividerY + 1 + PhoneText.px(2);
    }

    private static String truncateQuoteText(Font font, String text, int width, float scale) {
        String result = PhoneText.truncate(font, text, width, scale);
        return PhoneText.width(font, result, scale) <= width ? result : "";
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

    // ==================== 物品气泡（M→P 传文件） ====================

    private int itemBubbleSize() {
        return ChatItemBubble.height(Minecraft.getInstance().font);
    }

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
            ResourceLocation rl = new net.minecraft.resources.ResourceLocation(p.itemId);
            Item it = BuiltInRegistries.ITEM.get(rl);
            ItemStack s = new ItemStack(it);
            s.setCount(Math.max(1, p.count));
            return s.isEmpty() ? ItemStack.EMPTY : s;
        } catch (Exception ex) {
            return ItemStack.EMPTY;
        }
    }

    private ChatItemBubble.Metrics itemBubbleMetrics(Font font, int x, int width, ChatMessage message) {
        var payload = message.item();
        boolean isPlayer = message.isPlayer();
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
        int count = payload.previews == null ? 0 : payload.previews.size();
        return ChatItemBubble.measure(font, x, width, isPlayer, messageInset(), count, payload.total, lineB, 0);
    }

    private int drawItemBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                               boolean showAvatar, boolean groupTop) {
        var payload = m.item();
        boolean isPlayer = m.isPlayer();
        var metrics = itemBubbleMetrics(font, baseX, phoneW, m);
        int bubbleH = itemBubbleSize();
        int yTop = yBottom - bubbleH;
        highlightAnchor(g, m, metrics.left(), yTop, metrics.width(), bubbleH);
        int bubbleColor = isPlayer ? 0xFF5294BF : payload.used ? 0xFF4E6B5A : 0xFF525A6E;
        int stateColor = isPlayer ? 0xFFCFE8FF
                : (payload.used ? 0xFF9FE6B4 : (payload.claimed() ? 0xFF7FE08A : 0xFFFFE08A));
        ChatItemBubble.draw(g, font, metrics, yTop, bubbleColor,
                isPlayer ? 0xFFE4EEF8 : 0xFFD8DCE6, stateColor, i -> previewToStack(payload.previews.get(i)));

        if (showAvatar) {
            int size = avatarSize(), edge = avatarEdge();
            int avatarX = isPlayer ? baseX + phoneW - size - edge : baseX + edge;
            drawTextAvatar(g, avatarX, yTop, isPlayer, size);
        }
        if (groupTop) drawBubbleTime(g, font, baseX, phoneW, yTop, m);
        return bubbleH + (groupTop ? timeH() : 0);
    }

    private void drawChatAvatar(GuiGraphics g, int x, int y, boolean isPlayer, int size) {
        if (demoOwner != null) {
            var actor = demoOwner.source.subject(isPlayer ? demoLocalActor : demoPeerActor);
            demoOwner.avatar(g, actor, x, y, size, 0xFFB0BEC5);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (playerPeer != null) {
            java.util.UUID id = isPlayer && mc.player != null ? mc.player.getUUID() : playerPeer;
            PhoneImages.drawPlayerHead(g, id, x, y, size);
            return;
        }
        if (isPlayer) {
            // 玩家头像：皮肤纹理"头颅正面"8×8 区块（与消息列表页一致）
            if (mc.player != null) {
                ResourceLocation skin = mc.player.getSkinTextureLocation();
                PhoneImages.drawSkinHead(g, skin, x, y, size);
            } else {
                g.fill(x, y, x + size, y + size, 0xFF8AAEE8);
            }
        } else {
            // 女仆头像：缓存的照片纹理（与消息列表页一致）；未加载时灰色占位
            ResourceLocation tex = MaidAvatarManager.getOrLoadTexture(stableId);
            if (tex != null) {
                int[] d = MaidAvatarManager.getTextureSize(stableId);
                int w = d != null ? d[0] : size;
                int h = d != null ? d[1] : size;
                PhoneImages.withAvatarState(g, () -> PhoneImages.draw(g, tex, x, y, size, size, w, h));
            } else {
                g.fill(x, y, x + size, y + size, 0xFFB0BEC5);
            }
        }
    }

    static List<String> wrapToLines(Font font, String text, int maxWidth) {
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

    static int lineColToCursorIndex(List<String> lines, int targetLine, int targetCol) {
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

    /**
     * 附加栏内的工具（图标 emoji + <b>语言键</b>）。目前第一个工具是"传文件"，后续可继续追加。
     * <p>名称在显示时用 {@link PhoneText#tr} 解析，绝不缓存静态译文：切语言下一帧即生效。
     */
    private static final String[][] EXTRA_TOOLS = {
            {"📃", "gui.huhutalk.file_transfer.title"},
            {"☎", "gui.huhutalk.player_call.voice"},
            {"▣", "gui.huhutalk.chat.tool_video_call"}
    };

    private ChatToolsLayout toolLayout() {
        if (groupTools != null) {
            return new ChatToolsLayout(phoneW(), groupPanelBudget, Math.max(10, lh() * 2),
                    PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(.8f)),
                    PhoneText.px(6), groupExtraTools.size(), true);
        }
        int available = Math.max(0, extBarTop(0) - inputHeight() - navH() - goalControls.height() - 2
                - (!cameraActive ? viewport().messageReserve : 0));
        return new ChatToolsLayout(phoneW(), available, Math.max(10, lh() * 2),
                PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(.8f)), PhoneText.px(6));
    }

    private void renderToolsPanel(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        ChatToolsLayout layout = toolLayout();
        com.huhutalk.client.render.CallIcon[] icons = {com.huhutalk.client.render.CallIcon.FILE,
                com.huhutalk.client.render.CallIcon.ANSWER, com.huhutalk.client.render.CallIcon.VIDEO};
        g.enableScissor(baseX, pTop, baseX + w, pBottom);
        for (int i = 0; i < layout.count; i++) {
            int cell = layout.cellWidth(i), x = baseX + layout.x(i), y = pTop + layout.y(i);
            int tileX = x + (cell - layout.tile) / 2;
            if (!layout.visible(i)) continue;
            var icon = groupTools == null ? icons[i] : groupExtraTools.get(i).icon;
            if (layout.tile > 0) {
                int background = switch (icon) {
                    case HANGUP -> com.huhutalk.client.render.CallIcon.HANGUP_BACKGROUND;
                    case ANSWER -> com.huhutalk.client.render.CallIcon.ANSWER_BACKGROUND;
                    default -> modern() ? 0xFFFFFFFF : 0xFFFFE7EF;
                };
                if (modern()) {
                    int radius = Math.max(2, layout.tile / 3);
                    PhoneShapes.fillRoundedRect(g, tileX, y + 1, layout.tile, layout.tile, radius, 0x1F542740);
                    PhoneShapes.fillRoundedRect(g, tileX, y, layout.tile, layout.tile, radius, background);
                    g.flush();
                    icon.drawCentered(g, tileX, y, layout.tile, layout.tile, Math.max(1, layout.tile * 2 / 3));
                } else icon.drawButton(g, tileX, y, layout.tile, background);
            }
            if (layout.labelHeight > 0) {
                String label = groupTools == null ? PhoneText.tr(EXTRA_TOOLS[i][1]) : PhoneText.tr(groupExtraTools.get(i).labelKey);
                float scale = Math.min(PhoneText.scale(.8f), (float) Math.max(0, cell - 2) / Math.max(1, font.width(label)));
                if (groupTools != null) scale = Math.min(scale, (float) layout.labelHeight / font.lineHeight);
                if (modern()) {
                    scale = Math.min(PhoneText.scale(.8f), (float) layout.labelHeight / font.lineHeight);
                    String shown = PhoneText.truncate(font, label, Math.max(0, cell - 2), scale);
                    ModernInk.draw(g, font, shown, x + (cell - PhoneText.width(font, shown, scale)) / 2f,
                            y + layout.tile + 1, 0xFF594152, scale);
                } else if (groupTools != null || scale >= .35f) {
                    PhoneText.drawCenteredIn(g, font, label, x, y + layout.tile + 1,
                            cell, layout.labelHeight, 0xFF6A5A5A, scale);
                }
            }
        }
        g.disableScissor();
    }

    private int hitExtraTool(double x, double y) {
        if (!panelAcceptsInput(4)) return -1;
        var layout = toolLayout();
        return layout.hit(x, y - panelTop(0));
    }

    private void openExtraTool(int index) {
        setBottomPanel(-1, false);
        if (groupTools != null) groupTools.openGroupTool(groupExtraTools.get(index));
        else if (index == 0) PhoneOverlay.pushPage(new FileTransferPage(this));
        else if (!demoIsolated) {
            boolean video = index == 2;
            if (playerPeer == null) {
                MaidCallPage page = new MaidCallPage(stableId, maidName);
                PhoneOverlay.pushPage(page);
                page.dialFromChat(video);
            } else {
                PlayerCallPage page = new PlayerCallPage(playerPeer, maidName);
                PhoneOverlay.pushPage(page);
                page.dialFromChat(video);
            }
        }
    }

    /** 绘制语音面板里的圆形"按住说话"大按钮（#de7e7e 底白字，居中，直径 = 扩展栏高度 5/6） */
    private void renderVoiceButton(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        int d = voiceBtnD();
        int cx = baseX + w / 2;
        int cy = (pTop + pBottom) / 2;
        // 录音中高亮为更深的强调色
        boolean recording = groupTools == null ? voiceActive : groupTools.voiceRecording();
        boolean processing = groupTools != null ? groupTools.voiceProcessing()
                : playerPeer == null && !recording && MaidModPresence.isLoaded() && VoiceInput.isBusy();
        int color = recording ? 0xFFC2605A : processing ? 0xFF9A8A8A : 0xFFDE7E7E;
        if (modern()) {
            int accent = "pearl_pink".equals(HuhuTalkClientSettings.getModernPaletteId())
                    ? 0xFFAA365C : ThemeManager.getActive().accent();
            color = recording ? 0xFFB42F48 : processing ? 0xFF786975 : accent;
            if (groupTools == null) {
                int rim = PhoneText.px(3);
                PhoneShapes.fillRoundedRect(g, cx - d / 2 - rim, cy - d / 2 - rim,
                        d + 2 * rim, d + 2 * rim, d / 2 + rim, 0xFFF4DDE6);
            }
        }

        String label = recording ? PhoneText.tr("gui.huhutalk.chat.voice_release")
                : processing ? PhoneText.tr("gui.huhutalk.chat.voice_processing")
                : PhoneText.tr(groupTools != null ? "gui.huhutalk.chat.group_voice_hold"
                        : playerPeer == null && voiceFeedbackKey != null ? voiceFeedbackKey
                        : "gui.huhutalk.chat.voice_hold");
        float ts = PhoneText.scale(0.9f);
        if (groupTools != null) {
            var button = groupVoiceButton(w, pTop, pBottom);
            if (button.width() <= 4 || button.height() <= 2) return;
            PhoneShapes.fillRoundedRect(g, baseX + button.x(), button.y(), button.width(), button.height(),
                    button.height() / 2, color);
            ts = Math.min(ts, Math.min((float) (button.width() - 4) / Math.max(1, font.width(label)),
                    (float) (button.height() - 2) / font.lineHeight));
            ModernInk.draw(g, font, label, baseX + button.x() + (button.width() - PhoneText.width(font, label, ts)) / 2f,
                    button.y() + (button.height() - PhoneText.height(font, ts)) / 2f, 0xFFFFFFFF, ts);
            return;
        }
        PhoneShapes.fillRoundedRect(g, cx - d / 2, cy - d / 2, d, d, d / 2, color);
        ModernInk.draw(g, font, label, cx - font.width(label) * ts / 2f,
                cy - Minecraft.getInstance().font.lineHeight * ts / 2f, 0xFFFFFFFF, ts);
    }

    // ==================== 拍照（📷）& 图片（🖼️） ====================

    /** 进入相机模式（替代聊天界面）。默认后摄；进入时清掉上一次的前摄残留。 */
    private void enterCameraMode() {
        forwardBubbles.close();
        grip.reset();
        cameraActive = true;
        orientation = PhotoOrientation.PORTRAIT;
        cameraShot = null;
        frontCamera = false;
        selfieShotPending = false;
        selfieRequestSeq++;
        setBottomPanel(-1, false);
        PhoneOverlay.requestRedraw();
    }

    /** 退出相机模式，回到聊天界面。前摄标志一并重置回默认后摄；作废在途前摄请求。 */
    private void exitCameraMode() {
        resetCameraState();
        if (groupTools != null && PhoneOverlay.getCurrentPage() == this) {
            PhoneOverlay.popPage();
        }
        PhoneOverlay.requestRedraw();
    }

    private void resetCameraState() {
        cameraActive = false;
        cameraShot = null;
        frontCamera = false;
        selfieShotPending = false;
        selfieRequestSeq++;
    }

    @Override
    public void onPhoneHidden() {
        forwardBubbles.close();
        if (groupTools != null && cameraActive) exitCameraMode();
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

    private String cameraShotKey() {
        return groupTools == null ? CAM_SHOT_KEY : groupCameraKey;
    }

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
        int navH = navH();
        boolean shot = cameraShot != null;
        if (!shot && PhoneOverlay.isModelScreen() && PhoneOverlay.isLandscapeCameraPreview()) {
            if (modern()) {
                LandscapePhoneViewfinder.renderModern(g, font, baseX, baseY, w, h, frontCamera,
                        lastCamShotKey, grip.press() > 0.0F);
            } else {
                LandscapePhoneViewfinder.render(g, font, baseX, baseY, w, h, frontCamera, lastCamShotKey);
            }
            return;
        }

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
        if (frontCamera || isRearLandscapeMode()) {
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
        label += "  " + PhoneText.tr(orientation == PhotoOrientation.PORTRAIT
                ? "gui.huhutalk.camera.portrait" : "gui.huhutalk.camera.landscape",
                ClientModEvents.PHONE_CAMERA_ORIENTATION.getTranslatedKeyMessage().getString());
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
            PhoneImages.drawCover(g, tex, baseX, top, w, bottom - top, dim[0], dim[1]);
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
        PhoneOverlay.requestWorldCapture(png -> {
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
        selfieShotPending = true;
        long request = ++selfieRequestSeq;
        SelfieCameraTarget.requestCapture(png -> {
            if (request != selfieRequestSeq
                    || !cameraActive || (!frontCamera && !isRearLandscapeMode()) || cameraShot != null) {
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
            if (groupTools != null) {
                setBottomPanel(2, false);
                galleryScrollOffset = 0;
            }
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
        int size = PhoneText.px(GALLERY_ITEM);
        return groupTools == null ? size : Math.max(1, Math.min(size, panelH() - 2 * galleryInsetY()));
    }

    private int galleryInsetY() {
        return groupTools == null ? PhoneText.px(6) : Math.min(PhoneText.px(6), panelH() / 4);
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
        int viewH = Math.max(0, pBottom - pTop);
        galleryScrollOffset = clampGalleryScroll(galleryScrollOffset);
        int itemY = pTop + galleryInsetY();
        int itemSize = galleryItemSize();
        int gap = PhoneText.px(8);
        int startX = baseX + PhoneText.px(12) - galleryScrollOffset;

        g.enableScissor(baseX, pTop, baseX + w, pBottom);
        if (items.isEmpty()) {
            String emptyText = PhoneText.tr("gui.huhutalk.chat.gallery_empty");
            float scale = PhoneText.scale(1f);
            if (groupTools != null) {
                scale = Math.min(scale, Math.min((float) Math.max(1, w - 4) / Math.max(1, font.width(emptyText)),
                        (float) viewH / font.lineHeight));
            }
            PhoneText.drawCenteredIn(g, font, emptyText, baseX, pTop, w, viewH, 0xFF8A6A6A, scale);
            g.disableScissor();
            return;
        }
        int indSize = Math.max(1, itemSize / 4); // 选中标边长 = 图片高度的 1/4
        for (int i = 0; i < items.size(); i++) {
            String key = items.get(i);
            int x = startX + i * (itemSize + gap);
            if (x + itemSize < baseX || x > baseX + w) {
                continue;
            }
            // 选中描边
            boolean selected = selectedImageKey != null && selectedImageKey.equals(key);
            int border = selected ? 0xFFDE7E7E : 0xFFFFFFFF;
            PhoneShapes.fillRoundedRect(g, x, itemY, itemSize, itemSize, PhoneText.px(4), border);
            ResourceLocation tex = PhotoLibrary.getOrLoadTexture(key);
            if (tex != null) {
                int[] d = PhotoLibrary.getTextureSize(key);
                int inset = Math.min(PhoneText.px(2), (itemSize - 1) / 2);
                g.blit(tex, x + inset, itemY + inset, itemSize - inset * 2, itemSize - inset * 2,
                        0.0f, 0.0f, d[0], d[1], d[0], d[1]);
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
        g.disableScissor();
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
            int indY = pTop + galleryInsetY() + PhoneText.px(2);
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
            int delY = pTop + galleryInsetY() + itemSize - delSize - PhoneText.px(2);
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
        int itemY = pTop + galleryInsetY();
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
        if (groupTools != null && groupCameraKey.equals(selectedImageKey)) {
            clearGroupImage();
            if (groupCameraKey.equals(key)) return;
        }
        if (selectedImageKey != null && selectedImageKey.equals(key)) {
            selectedImageKey = null;
            selectedImageBytes = null;
        } else {
            selectedImageKey = key;
            selectedImageBytes = PhotoLibrary.readBytes(key);
        }
    }

    // ==================== 发送联动 ====================

    private void sendPlayerImage(byte[] png, String caption, PlayerImageMessage.Kind kind) {
        if (playerImageUpload != null) return;
        byte[] data = PhotoLibrary.downscalePng(png, 512);
        UUID request = UUID.randomUUID();
        if (data != null && PlayerImageMessageClient.upload(request, playerPeer, caption, data, kind)) {
            playerImageUpload = request;
            uploadGalleryKey = kind == PlayerImageMessage.Kind.IMAGE ? selectedImageKey : null;
        } else {
            PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.forge_players.image_failed"));
        }
    }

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
            ChatDraftStore.editMaid(stableId, "");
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
        ChatDraftStore.editMaid(stableId, "");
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
                        m.image(), null, m.quote()));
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

    /** 枚举车万女仆(TLM)表情包目录下所有 PNG 表情（跨命名空间/资源包），按资源名排序。 */
    private List<EmoteEntry> getAllEmotes() {
        if (cachedEmotes != null) {
            return cachedEmotes;
        }
        List<EmoteEntry> list = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc.getResourceManager() != null) {
            var found = mc.getResourceManager().listResources(
                    MAID_EMOJI_DIR, p -> p.getPath().endsWith(".png"));
            for (ResourceLocation rl : found.keySet()) {
                int[] sz = parseEmoteSize(rl);
                list.add(new EmoteEntry(rl, sz[0], sz[1]));
            }
        }
        list.sort(Comparator.comparing(e -> e.loc().toString()));
        cachedEmotes = list;
        return list;
    }

    /** 从文件名解析表情尺寸：`emoji_20-24x24.png` → 24x24；无尺寸后缀默认 24x24。与 TLM 的解析规则一致。 */
    private static int[] parseEmoteSize(ResourceLocation rl) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^.*?-(\\d+)x(\\d+)\\.png$").matcher(rl.getPath());
        if (m.matches()) {
            int w = Integer.parseInt(m.group(1));
            int h = Integer.parseInt(m.group(2));
            w = Math.max(8, Math.min(256, w));
            h = Math.max(8, Math.min(256, h));
            return new int[]{w, h};
        }
        return new int[]{24, 24};
    }

    /** 按表情资源路径查尺寸（供气泡绘制）；找不到时默认 24x24 */
    private int[] emoteDims(String path) {
        for (EmoteEntry e : getAllEmotes()) {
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
        if (groupTools != null) itemSize = Math.min(itemSize,
                Math.max(1, groupPanelBudget - 2 * EMOTE_ITEM_PAD));
        int rowH = itemSize + EMOTE_ITEM_PAD * 2;
        return new int[]{cellW, itemSize, rowH};
    }

    /** 表情面板内容总高度（用于滚动钳制） */
    private int emoteContentHeight() {
        int[] p = emoteGridParams();
        int rows = (getAllEmotes().size() + EMOTE_COLS - 1) / EMOTE_COLS;
        return rows * p[2] + EMOTE_ITEM_PAD * 2;
    }

    /** 绘制表情面板：三列向下排列，鼠标在面板内时滚轮可上下滚动。 */
    private void renderEmotePanel(GuiGraphics g, Font font, int baseX, int pTop, int pBottom, int w) {
        List<EmoteEntry> emotes = getAllEmotes();
        if (emotes.isEmpty()) {
            String emptyText = PhoneText.tr("gui.huhutalk.chat.emote_empty");
            if (groupTools != null) {
                float scale = Math.min(PhoneText.scale(1f), Math.min(
                        (float) Math.max(1, w - 4) / Math.max(1, font.width(emptyText)),
                        (float) (pBottom - pTop) / font.lineHeight));
                PhoneText.drawCenteredIn(g, font, emptyText, baseX, pTop, w, pBottom - pTop, 0xFF8A6A6A, scale);
                return;
            }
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
        for (int i = 0; i < emotes.size(); i++) {
            EmoteEntry e = emotes.get(i);
            int row = i / EMOTE_COLS, col = i % EMOTE_COLS;
            int x = baseX + col * p[0] + (p[0] - p[1]) / 2;
            int y = pTop + EMOTE_ITEM_PAD + row * p[2] - emojiScrollOffset;
            if (y + p[1] < pTop || y > pBottom) {
                continue;
            }
            PhoneShapes.fillRoundedRect(g, x, y, p[1], p[1], p[1] / 4, 0xFFFFFFFF);
            int inset = PhoneText.px(2);
            g.blit(e.loc(), x + inset, y + inset, p[1] - inset * 2, p[1] - inset * 2,
                    0.0f, 0.0f, e.w(), e.h(), e.w(), e.h());
        }
        g.disableScissor();
    }

    /** 判断 (relX,relY) 落在哪个表情格子上；未命中或面板未开返回 null。坐标相对手机左上角。 */
    private EmoteEntry hitEmote(double relX, double relY) {
        if (!panelAcceptsInput(1)) {
            return null;
        }
        List<EmoteEntry> emotes = getAllEmotes();
        if (emotes.isEmpty()) {
            return null;
        }
        int[] p = emoteGridParams();
        int pTop = panelTop(0), pBottom = extBarTop(0);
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
        if (playerPeer != null || groupTools != null) {
            var resource = Minecraft.getInstance().getResourceManager().getResource(emote);
            if (resource.isEmpty()) return;
            try (var input = resource.get().open()) {
                byte[] bytes = input.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
                if (bytes.length <= PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
                    if (groupTools == null) sendPlayerImage(bytes, "", PlayerImageMessage.Kind.STICKER);
                    else groupTools.sendMedia(com.huhutalk.common.chat.GroupChat.MessageType.STICKER, bytes);
                    return;
                }
            } catch (java.io.IOException ignored) {
                // Use the same localized feedback as a failed image upload.
            }
            PhoneOverlay.showBubble(PhoneText.tr("gui.huhutalk.forge_players.image_failed"));
            return;
        }
        if (demoIsolated) {
            return; // 演示页不发送表情（会写历史 + 触发随机回复）
        }
        String path = emote.toString();
        messages.add(new ChatMessage("", true, false, false, currentGameTime(), path, null));
        ChatHistoryStorage.appendMessage(stableId, "", path, true, false);
        ChatDraftStore.editMaid(stableId, "");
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
            List<EmoteEntry> emotes = getAllEmotes();
            if (emotes.isEmpty()) {
                continue;
            }
            EmoteEntry reply = emotes.get(EMOTE_RANDOM.nextInt(emotes.size()));
            messages.add(new ChatMessage("", false, false, false, currentGameTime(), reply.loc().toString(), null));
            ChatHistoryStorage.appendMessage(stableId, "", reply.loc().toString(), false, false);
            scrollOffset = 0;
        }
        if (pendingEmoteReplies.isEmpty()) {
            waitingResponse = false;
        }
    }

    private int imageRowHeight(Font font, ChatMessage message) {
        int quoteHeight = message.quote() == null ? 0 : quoteHeaderBlockHeight(font);
        return Math.max(avatarSize(), ChatImageLayout.rowHeight(message.emote() != null)) + quoteHeight;
    }

    private int drawImageBubble(GuiGraphics g, Font font, int baseX, int yBottom, int phoneW, ChatMessage m,
                                boolean showAvatar, boolean groupTop) {
        boolean sticker = m.emote() != null;
        ResourceLocation texture = sticker ? ResourceLocation.tryParse(m.emote()) : PhotoLibrary.getOrLoadTexture(m.image());
        int[] dims = sticker ? emoteDims(m.emote()) : PhotoLibrary.getTextureSize(m.image());
        int height = imageRowHeight(font, m);
        int top = yBottom - height;
        int quoteHeight = m.quote() == null ? 0 : quoteHeaderBlockHeight(font);
        int inset = messageInset();
        var box = ChatImageLayout.fit(baseX, top + quoteHeight, phoneW, m.isPlayer(), sticker, dims, inset, inset);
        highlightAnchor(g, m, box.left(), box.top(), box.width(), box.height());
        if (m.quote() != null) {
            int width = measureTextBubble(font, m, phoneW).bubbleWidth();
            int left = textBubbleLeft(baseX, phoneW, width, m.isPlayer(), inset);
            PhoneShapes.fillRoundedRect(g, left, top, width, quoteHeight, PhoneText.px(4), chatTextFill(m.isPlayer()));
            drawQuoteHeader(g, font, m.quote(), left, width, top + textPadY());
        }
        int right = box.left() + box.width(), bottom = box.top() + box.height();
        if (texture != null) {
            box.draw(g, texture, dims);
            if (m.pending()) {
                g.fill(box.left(), box.top(), right, bottom, 0x4D808080);
                PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.chat.image_compressing"),
                        box.left(), box.top(), box.width(), box.height(), 0xFFFFFFFF, PhoneText.scale(.5f));
            }
        } else if (!sticker) {
            PhoneText.drawCenteredIn(g, font, GroupChatPage.tr("loading"), box.left(), box.top(),
                    box.width(), box.height(), 0xFF6D5963, PhoneText.scale(.78f));
        }
        if (m.isError()) {
            PhoneText.draw(g, font, "!", box.left() - PhoneText.px(8), box.top() + PhoneText.px(2),
                    0xFFFF3333, PhoneText.scale(1f));
        }
        if (m.isPlayer() || showAvatar) {
            int size = avatarSize(), edge = avatarEdge();
            drawTextAvatar(g, m.isPlayer() ? baseX + phoneW - size - edge : baseX + edge, top, m.isPlayer(), size);
        }
        if (!sticker && playerPeer != null && !m.text().isBlank()) {
            float scale = PhoneText.scale(.82f);
            String caption = PhoneText.truncate(font, m.text(), Math.max(0, box.width() - 2), scale);
            int captionHeight = PhoneText.height(font, scale);
            if (!caption.isEmpty() && box.height() >= captionHeight + 2) {
                g.fill(box.left(), bottom - captionHeight - 2, right, bottom, 0xB0000000);
                ModernInk.draw(g, font, caption, box.left() + 1, bottom - captionHeight - 1, 0xFFFFFFFF, scale);
            }
        }
        if (groupTop) drawBubbleTime(g, font, baseX, phoneW, top, m);
        return height + (groupTop ? timeH() : 0);
    }

    // ==================== 物品气泡点击领取（M→P） ====================

    /** 检测本次左键点是否落在某个"尚未接收"的物品气泡上，是则发领取包并返回 true。 */
    private int historyStatusHeight() {
        boolean legacy = windowLoaded && playerPeer == null
                && messages.stream().anyMatch(bubble -> !timelineRows.containsKey(bubble) && !archivedText.containsKey(bubble));
        return retryWindow != null || legacy ? lh() + 4 : 0;
    }

    private boolean tryClaimItemAt(double relX, double relY, int w) {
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
                UUID imageId = playerImageIds.get(m);
                UUID postId = forwardedPostIds.get(m);
                if (postId != null) {
                    return relY >= msgTop + historyStatusHeight() && relY < msgBottom
                            && forwardBubbles.click(forwardBounds(font, 0, (int) y, w, m), postId, relX, relY);
                }
                if (imageId != null && m.image() == null) {
                    var metrics = measureTextBubble(font, m, w);
                    int width = metrics.bubbleWidth();
                    int left = textBubbleLeft(0, w, width, m.isPlayer(), metrics.inset());
                    if (relX >= left && relX <= left + width && relY >= y - metrics.bubbleHeight()) {
                        loadPlayerImage(imageId);
                        return true;
                    }
                    return false;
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
        if (playerPeer != null) {
            UUID id = UUID.randomUUID();
            if (PlayerItemTransferClient.claim(id, playerPeer, UUID.fromString(transferId))) playerItemClaim = id;
            return;
        }
        PacketDistributor.sendToServer(new C2SClaimTransferPacket(stableId, transferId));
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

    private VoiceMessageRef renderedVoiceAt(double x, double y) {
        if (cameraActive || y < navH() || y >= historyBottom(0)) return null;
        for (VoiceHit bubble : renderedVoiceHits) {
            if (x >= bubble.left() && x < bubble.right() && y >= bubble.top() && y < bubble.bottom()) {
                return voiceRefs.get(bubble.message());
            }
        }
        return null;
    }

    @Override
    public boolean onLongPress(double relX, double relY) {
        return renderedVoiceAt(relX, relY) != null;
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
        if (relY >= 0 && relY < navH()) {
            ChatNavLayout nav = chatNav(w);
            if (nav.backAt(relX)) {
                PhoneOverlay.popPage();
                return true;
            }
            if (nav.actionAt(relX)) {
                if (demoIsolated) return true;
                var connection = Minecraft.getInstance().getConnection();
                var contact = playerPeer == null ? com.huhutalk.common.space.SpaceSubject.maid(stableId)
                        : com.huhutalk.common.space.SpaceSubject.player(playerPeer);
                ContactSettingsPage.open(contact, maidName, quote -> {
                    if (PhoneOverlay.getCurrentPage() != this || !archiveAvailable()
                            || connection != Minecraft.getInstance().getConnection()) return;
                    archiveQuote = quote;
                    archiveQuoteConnection = connection;
                    draftQuote = null;
                    draftQuoteCallId = null;
                });
                return true;
            }
            if (nav.archiveAt(relX)) {
                openArchive();
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        if (retryWindow != null && relY >= navH() && relY < navH() + lh() + 4) {
            loadWindow(retryWindow);
            return true;
        }
        var quoteDock = archiveQuoteDock();
        int composerTop = inputTop(0);
        if (quoteDock.contains(relX, relY, composerTop)) {
            if (quoteDock.cancelAt(relX, relY, composerTop)) {
                archiveQuote = null;
                PhoneOverlay.requestRedraw();
            }
            return true;
        }
        if (goalControls.click(relX, relY - historyBottom(0) - 2, w)) return true;

        var voice = renderedVoiceAt(relX, relY);
        if (voice != null) {
            playerVoice.toggle(voice);
            return true;
        }

        // 物品气泡（M→P 传文件）：点击"尚未接收"的物品消息即向服务端申请领取
        if (tryClaimItemAt(relX, relY, w)) {
            return true;
        }

        // 语音面板（左一图标）里的圆形"按住说话"按钮：左键按住开始录音（松手检测在 render）
        if (panelAcceptsInput(0)) {
            int d = voiceBtnD();
            int cx = w / 2;
            int cy = voiceBtnCy();
            double dx = relX - cx, dy = relY - cy;
            double rr = d / 2.0;
            if (dx * dx + dy * dy <= rr * rr) {
                startVoice(VoiceSource.MOUSE);
                return true;
            }
        }

        if (clickEmotePanel(relX, relY)) return true;

        String quoteCallId = quoteCallId();
        if (quoteCallId != null) {
            for (var quoteButton : quoteButtons) {
                if (relX >= quoteButton.x() && relX < quoteButton.x() + lh() + 4
                        && relY >= quoteButton.y() && relY < quoteButton.y() + lh() + 4) {
                    var message = quoteButton.message();
                    String id = archivedText.get(message);
                    archiveQuote = null;
                    draftQuote = quoteCallId.equals(draftQuoteCallId)
                            && draftQuote != null && id.equals(draftQuote.messageId())
                            ? null : PhoneMessageQuote.playerText(id, message.text());
                    draftQuoteCallId = draftQuote == null ? null : quoteCallId;
                    PhoneOverlay.requestRedraw();
                    return true;
                }
            }
        }

        if (clickGalleryPanel(relX, relY)) return true;

        if (clickExtensionTools(relX, relY, w)) return true;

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

    private boolean clickGalleryPanel(double x, double y) {
        if (!panelAcceptsInput(2) || y < panelTop(0) || y >= extBarTop(0)) return false;
        if (hitGalleryDelete(x, y) || hitGalleryDot(x, y)) return true;
        String key = hitGalleryItem(x, y);
        if (key != null) toggleGallerySelect(key);
        return true;
    }

    boolean hasGroupImage() {
        return selectedImageKey != null;
    }

    byte[] groupImage() {
        return PhotoLibrary.downscalePng(selectedImageBytes, 512);
    }

    byte[] groupImageSelection() {
        return selectedImageBytes;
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

    private void releaseGroupCameraTexture() {
        PhotoLibrary.releaseCaptured(groupCameraKey);
        lastCamShotKey = null;
    }

    record GroupVoiceButton(int x, int y, int width, int height) {
        boolean contains(double px, double py) {
            return px >= x && px < x + width && py >= y && py < y + height;
        }
    }

    static GroupVoiceButton groupVoiceButton(int width, int top, int bottom) {
        int buttonWidth = Math.max(0, width - 8);
        int buttonHeight = Math.max(0, bottom - top - 4);
        return new GroupVoiceButton(4, top + 2, buttonWidth, buttonHeight);
    }

    boolean hitsGroupVoiceButton(double x, double fromBottom) {
        double y = phoneH() + fromBottom;
        return panelAcceptsInput(0) && y >= panelTop(0) && y < extBarTop(0)
                && groupVoiceButton(phoneW(), panelTop(0), extBarTop(0)).contains(x, y);
    }

    boolean clickGroupExtensions(double x, double fromBottom) {
        double y = phoneH() + fromBottom;
        return clickGalleryPanel(x, y) || clickEmotePanel(x, y) || clickExtensionTools(x, y, phoneW());
    }

    boolean scrollGroupExtensions(double x, double fromBottom, double delta) {
        return scrollExtensionPanel(phoneH() + fromBottom, delta);
    }

    boolean dragGroupExtensions(double x, double fromBottom) {
        return dragAxisHorizontal(x, phoneH() + fromBottom);
    }

    void closeGroupExtensions() {
        groupTools.cancelGroupVoice();
        setBottomPanel(-1, false);
        if (!cameraActive) releaseGroupCameraTexture();
    }

    private boolean clickEmotePanel(double relX, double relY) {
        // 表情面板（左二 🦊）：点击某张表情 → 发给女仆
        if (panelAcceptsInput(1)) {
            EmoteEntry hit = hitEmote(relX, relY);
            if (hit != null) {
                sendEmote(hit.loc());
                return true;
            }
        }
        return false;
    }

    private boolean clickExtensionTools(double relX, double relY, int w) {
        if (panelAcceptsInput(4) && relY >= panelTop(0) && relY < extBarTop(0)) {
            int tool = hitExtraTool(relX, relY);
            if (tool >= 0) openExtraTool(tool);
            return true;
        }

        // 拓展功能栏（贴屏幕底部）：点击任意按钮切换上拉面板 / 进入相机
        int extTop = extBarTop(0);
        if (relY >= extTop && relY <= phoneH() && relX >= 0 && relX < w) {
            int iconCount = BOTTOM_ICONS.length;
            int iconSlotW = w / iconCount;
            int clickedIcon = (int)(relX / iconSlotW);
            if (clickedIcon >= 0 && clickedIcon < iconCount) {
                if (groupTools != null && panelAcceptsInput(0)) {
                    groupTools.cancelGroupVoice();
                }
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

    private boolean scrollExtensionPanel(double relY, double scrollDelta) {
        // 表情面板打开且鼠标在面板内：滚动表情网格，而非消息区
        if (panelAcceptsInput(1)) {
            int pTop = panelTop(0), pBottom = extBarTop(0);
            if (relY >= pTop && relY <= pBottom) {
                int viewH = Math.max(0, pBottom - pTop);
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
        return false;
    }

    @Override
    public boolean mouseScrolled(double relX, double relY, double scrollDelta) {
        if (scrollExtensionPanel(relY, scrollDelta)) return true;
        if (archiveQuoteDock().contains(relX, relY, inputTop(0))) return false;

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
        if (windowLoaded && scrollDelta > 0 && timeline.older && scrollOffset == maxScroll) loadWindow(Direction.OLDER);
        if (windowLoaded && scrollDelta < 0 && timeline.newer && scrollOffset == 0) loadWindow(Direction.NEWER);
        return true;
    }

    private void activateInput() {
        inputActive = true;
        Minecraft.getInstance().setScreen(new PhoneInputScreen(this));
    }

    /**
     * 一条聊天消息。emote/image 为资源/图片 key；item 为物品气泡负载（M→P 传文件），null=无；
     * quote 为可选只读引用，只挂在该回复第一条断句的文本气泡上。
     * 为了少改动已有调用点，保留旧 8 参（item）和 7 参便捷构造。
     */
    private record ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                               String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item,
                               PhoneMessageQuote quote) {
        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image, com.huhutalk.phone.ItemTransfer.Payload item) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, item, null);
        }

        private ChatMessage(String text, boolean isPlayer, boolean isError, boolean pending, long gameTime,
                            String emote, String image) {
            this(text, isPlayer, isError, pending, gameTime, emote, image, null, null);
        }
    }

    public static void drawModernNav(GuiGraphics g, Font font, int x, int y, int w, int h,
                              String title, String status, int portraitSpace, int actionWidth) {
        drawModernNav(g, font, x, y, w, h, title, status, portraitSpace, actionWidth, 0);
    }

    public static void drawModernNav(GuiGraphics g, Font font, int x, int y, int w, int h,
                                     String title, String status, int portraitSpace, int actionWidth,
                                     int extrasWidth) {
        ChatNavLayout nav = new ChatNavLayout(w, PhoneText.px(27), actionWidth, actionWidth > 0,
                extrasWidth > actionWidth, portraitSpace);
        drawModernNav(g, font, x, y, h, title, status, nav);
    }

    static void drawModernNav(GuiGraphics g, Font font, int x, int y, int h,
                              String title, String status, ChatNavLayout nav) {
        int w = nav.width;
        int center = y + h / 2;
        int accent = (com.huhutalk.client.settings.HuhuTalkClientSettings.getModernPaletteId().equals("pearl_pink") ? 0xFFAA365C : com.huhutalk.client.theme.ThemeManager.getActive().accent());
        g.fill(x, y, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFFFFCFD));
        g.fill(x, y + h - 1, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        drawNavIcon(g, font, 5, "←", x, y, nav.back, h, accent);
        if (nav.action > 0) drawNavIcon(g, font, 6, "⚙", x + w - nav.action, y, nav.action, h, accent);
        int left = x + nav.titleLeft + 1;
        int available = nav.textWidth();
        float main = Math.min(PhoneText.scale(1.12f), (float) Math.max(0, h) / font.lineHeight);
        float small = Math.min(PhoneText.scale(.76f), (float) Math.max(0, h) / font.lineHeight);
        main = nav.titleScale(font.width(title), main);
        int titleH = PhoneText.height(font, main);
        int gap = PhoneText.px(2);
        int subH = status.isBlank() ? 0 : PhoneText.height(font, small);
        if (titleH + gap + subH > h) subH = 0;
        int top = center - (titleH + (subH > 0 ? gap + subH : 0)) / 2;
        ModernInk.draw(g, font, PhoneText.truncate(font, title, available, main), left, top, 0xFF382635, main);
        if (subH > 0) ModernInk.draw(g, font, PhoneText.truncate(font, status, available, small),
                left, top + titleH + gap, 0xFF806876, small);
    }

    private ChatNavLayout chatNav(int width) {
        int portrait = modern() && avatarSize() <= navH()
                ? ChatNavLayout.portraitSpace(width, avatarSize(), PhoneText.px(96), PhoneText.px(7)) : 0;
        return new ChatNavLayout(width, PhoneText.px(27), 24, true, archiveAvailable(), portrait);
    }

    private static void drawNavIcon(GuiGraphics g, Font font, int iconId, String fallback,
                                    int x, int y, int width, int height, int color) {
        int size = Math.min(Math.min(width, height), Math.min(16, PhoneText.px(13)));
        if (size <= 0) return;
        if (!ModernInk.icon(g, iconId, x + width / 2, y + height / 2, size, color)) {
            float scale = Math.min(uiScale(), Math.min((float) size / Math.max(1, font.width(fallback)), (float) size / font.lineHeight));
            PhoneText.drawCenteredIn(g, font, fallback, x, y, width, height, color, scale);
        }
    }
}
