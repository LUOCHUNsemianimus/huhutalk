package com.huhutalk.phone.pages;

import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.ChatDraftStore;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.NotificationManager.ContactType;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.chat.PlayerImageMessageClient;
import com.huhutalk.client.chat.PlayerItemTransferClient;
import com.huhutalk.client.chat.PlayerTextMessageClient;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.PlayerTimelineEntry;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.GroupChatPayloads;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import com.huhutalk.network.transport.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.UUID;
import java.util.List;
import java.util.Map;

/**
 * 消息列表页（底部导航「消息」tab 顶层页）。
 * <p>
 * 仅展示"产生过消息交互的女仆会话"，逻辑对齐手机 QQ 会话列表：
 * 数据源为 {@link ChatHistoryStorage#getConversationIds()}（有历史记录的女仆 stableId），
 * 名字经 {@link MaidListCache} 查询，找不到时回退显示 stableId。
 * <p>
 * 每个条目显示：头像（右下角在线状态方块 + 右上角未读红点）、女仆名、
 * 最后一条消息摘要（超宽截断加"…"，未送达时右侧标红"!"）。
 * 点击条目：清未读后进入 {@link ChatPage}（与该女仆的聊天界面）。
 *
 * <h2>改用公开骨架（批次 3）</h2>
 * 旧实现 368 行，其中列表滚动、裁剪、条目命中、顶栏高度、文字缩放、截断都各抄了一遍：
 * 手绘顶栏与玩家头颅、手写 {@code navH()} / {@code itemH()} / {@code avatarSize()}、
 * 手写 {@code drawScaledText} / {@code truncate} / {@code fillCircle}、
 * 手写 {@code enableScissor} 配对，以及最要命的 ——
 * <b>「第 i 行画在哪」在 {@code render} 里算一遍、在 {@code mouseClicked} 里再算一遍</b>
 * （{@code contentTop + i * itemH - scrollOffset} vs {@code navH + i * itemH - scrollOffset}），
 * 改一处忘另一处就是「点不准」。
 * <p>
 * 现在：顶栏 / 底色 / 裁剪 → {@link PhonePage}；列表的行位置、滚动、命中、可见性剔除 →
 * {@link PhoneList}（{@link PhoneList#itemY(int)} 与 {@link PhoneList#indexAt(double, double)}
 * 是唯一一对互逆映射，渲染与命中在结构上不可能不同步）。
 *
 * <h2>刻意保留的两处</h2>
 * <ul>
 *   <li>头像仍用 {@link PhoneImages#draw}（拉伸）。旧实现就是拉伸，
 *       换成 {@code drawCover}（不变形）会改变观感，留给作者决定；</li>
 *   <li>条目<b>没有悬停高亮</b>（旧实现也没有）。{@code renderItem} 收得到 {@code hovered}，
 *       想加就是一行 {@code g.fill(...)}。</li>
 * </ul>
 */
public class MessageListPage extends PhonePage {
    private DemoSpacePages demo;
    private com.huhutalk.client.space.DemoConversationSource demoConversations;
    private Map<String, com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation> demoEntries = Map.of();

    /** 未读红点背景 / 未送达红"!" */
    private static final int UNREAD_BG = 0xFFE53935;
    /** 在线状态小方块颜色：在线绿 / 其余灰 */
    private static final int STATUS_ONLINE = 0xFF6FD444;
    private static final int STATUS_OFFLINE = 0xFF9E9E9E;
    /** 头像占位色（纹理还没加载出来时） */
    private static final int AVATAR_PLACEHOLDER = 0xFFB0BEC5;
    /** 条目分隔线 */
    private static final int SEPARATOR = 0x22000000;
    /** 滚轮下滑底部余量：让被悬浮导航胶囊盖住的内容能滑出来 */

    /** 上行：联系人名称缩放（1.25 倍默认大小） */
    private static final float NAME_SCALE = 1.25f;
    /** 下行：最后一条消息预览缩放（0.75 倍默认大小） */
    private static final float SUMMARY_SCALE = 0.75f;
    /** 未读数字缩放 */
    private static final float UNREAD_SCALE = 0.3f;

    /**
     * 本帧的会话列表与名字表。
     * <p>
     * ⚠ 必须缓存、不能每帧直接问 {@link ChatHistoryStorage#getConversationIds()}：
     * 那个方法<b>每次调用都新建一份 List</b>，而 {@link PhoneList#mouseClicked} 会先调
     * {@code indexAt(...)}（读一次 items）再调 {@code items().get(index)}（再读一次）——
     * 两次之间若列表变了就会越界或点错行。缓存到一帧一份即稳。
     * <p>
     * 每帧刷新（与旧实现"删除会话后条目自动消失"一致），点击前也刷新一次。
     */
    private record Row(String maidOrDemo, UUID peer, GroupChatPayloads.Summary group,
                       String name, String preview, long activity, boolean pinned) {}

    private List<Row> conversationIds = List.of();
    private Map<String, String> nameMap = Map.of();

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override
        protected List<Row> items() {
            return conversationIds;
        }

        @Override
        protected int itemHeight() {
            return itemH();
        }

        @Override
        protected void renderItem(GuiGraphics g, int index, Row row,
                                  int x, int y, int w, int h, boolean hovered) {
            if (modernInbox()) ModernInbox.row(g, x, y, w, h, row.pinned());
            if (row.peer() != null || row.group() != null) renderRemote(g, x, y, w, h, row);
            else renderEntry(g, x, y, w, row);
        }

        @Override
        protected void onItemClick(int index, Row row) {
            String stableId = row.maidOrDemo();
            if (demo != null) {
                var entry = demoEntries.get(stableId);
                if (entry != null) demo.openConversation(entry);
                return;
            }
            if (row.peer() != null) {
                PhoneOverlay.pushPage(new ChatPage(row.peer(), row.name()));
                return;
            }
            if (row.group() != null) {
                PhoneOverlay.pushPage(GroupChatPage.openAt(row.group().group(), null));
                return;
            }
            // 点击会话条目：清未读 → 直接进入与该女仆的聊天界面
            NotificationManager.clear(stableId);
            String name = nameMap.getOrDefault(stableId, stableId);
            PhoneOverlay.pushPage(new ChatPage(stableId, name.equals(stableId)
                    ? PhoneText.tr("gui.huhutalk.call.unknown_name") : name));
        }
    };

    public MessageListPage() {
        // 进入消息页即向服务端请求最新女仆列表（用于名字映射、检测新增会话）
        if (MaidModPresence.isLoaded()) PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        // 打开时对已加载且未缓存头像的女仆触发拍照（先验证离屏渲染）
        if (MaidModPresence.isLoaded()) {
            for (String stableId : ChatHistoryStorage.getConversationIds()) {
                triggerCaptureIfNeeded(stableId);
            }
        }
    }

    MessageListPage(DemoSpacePages demo, com.huhutalk.client.space.DemoConversationSource conversations) {
        this.demo = demo;
        this.demoConversations = conversations;
    }

    @Override
    public void onOpen() {
        if (demo == null) com.huhutalk.client.chat.PlayerConversationClient.advance(this);
        if (demo == null) GroupInboxClient.refresh();
        refreshConversations();
        if (demo != null) return;
        for (Row row : conversationIds) {
            if (row.maidOrDemo() != null) triggerCaptureIfNeeded(row.maidOrDemo());
        }
    }

    // ==================== 数据 ====================

    /** 重新读取会话列表与名字表（渲染每帧一次；点击前再一次）。 */
    private void refreshConversations() {
        if (demo != null) {
            var entries = new java.util.LinkedHashMap<String, com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation>();
            for (var entry : demoConversations.conversations()) entries.put(entry.id().toString(), entry);
            demoEntries = entries;
            conversationIds = entries.keySet().stream().map(id -> new Row(id, null, null, "", "", 0, false)).toList();
            return;
        }
        Map<String, String> map = new HashMap<>();
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            String name = info.name();
            map.put(info.stableId(), name == null || name.isBlank() ? info.stableId() : name);
        }
        nameMap = map;
        var rows = new ArrayList<Row>();
        var level = Minecraft.getInstance().level;
        long now = System.currentTimeMillis();
        for (String id : MaidModPresence.isLoaded() ? ChatHistoryStorage.getConversationIds() : List.<String>of()) {
            var messages = ChatHistoryStorage.getMessages(id);
            long activity = level == null || messages.isEmpty() ? 0
                    : now - Math.max(0, level.getGameTime() - messages.get(messages.size() - 1).gameTime()) * 50;
            rows.add(new Row(id, null, null, map.getOrDefault(id, id), "", activity,
                    NotificationManager.isPinned(ContactType.MAID, id)));
        }
        var peers = new java.util.LinkedHashSet<>(PlayerTextMessageClient.knownPeers());
        peers.addAll(PlayerImageMessageClient.knownPeers());
        peers.addAll(PlayerVoiceMessageClient.knownPeers());
        peers.addAll(PlayerItemTransferClient.knownPeers());
        for (var conversation : com.huhutalk.client.chat.PlayerConversationClient.conversations()) peers.add(conversation.peer());
        for (UUID peer : peers) rows.add(playerRow(peer));
        for (var group : GroupInboxClient.rows()) {
            rows.add(new Row(null, null, group, group.group().name(),
                    groupPreview(group), group.latest() == null ? 0 : group.activity(), false));
        }
        rows.sort(Comparator.comparing(Row::pinned).reversed()
                .thenComparing(Comparator.comparingLong(Row::activity).reversed()));
        if (inbox.update(modernInbox())) list.setScrollOffset(0);
        if (inbox.filtering()) rows.removeIf(row -> !inbox.matches(displayName(row))
                && (row.peer() == null || !inbox.matches(playerAccountName(row.peer()))));
        conversationIds = rows;
    }

    private static String groupPreview(GroupChatPayloads.Summary group) {
        var latest = group.latest();
        if (latest == null) return "";
        if (latest.type() == GroupChat.MessageType.CALL_RECORD) {
            return PhoneText.tr("gui.huhutalk.call.history.duration", latest.text());
        }
        var author = group.group().member(latest.sender());
        String sender = author == null ? PhoneText.tr("gui.huhutalk.call.unknown_name") : author.name();
        String message = switch (latest.type()) {
            case TEXT, CALL_RECORD -> PhoneText.system(latest.text());
            case ITEM -> PhoneText.tr("gui.huhutalk.messages.item");
            case IMAGE -> PhoneText.tr("gui.huhutalk.chat.preview.image");
            case STICKER -> PhoneText.tr("gui.huhutalk.chat.preview.emote");
            case VOICE -> PhoneText.tr("gui.huhutalk.messages.voice");
            case SPACE_POST -> PhoneText.tr("gui.huhutalk.space.forwarded_post");
        };
        return PhoneText.tr("gui.huhutalk.messages.group_preview", sender, message.lines().findFirst().orElse(""));
    }

    private static Row playerRow(UUID peer) {
        var text = last(PlayerTextMessageClient.messages(peer));
        var image = last(PlayerImageMessageClient.messages(peer));
        var voice = last(PlayerVoiceMessageClient.messages(peer));
        var item = PlayerItemTransferClient.latest(peer);
        long sequence = 0;
        long activity = 0;
        PlayerTimelineEntry latest = null;
        if (text != null) {
            sequence = text.sequence();
            activity = text.timestampMillis();
            latest = new PlayerTimelineEntry(text, null, null, null);
        }
        if (image != null && image.sequence() > sequence) {
            sequence = image.sequence();
            activity = image.createdAtMillis();
            latest = new PlayerTimelineEntry(null, null, image, null);
        }
        if (voice != null && voice.sequence() > sequence) {
            sequence = voice.sequence();
            activity = voice.timestampMillis();
            latest = new PlayerTimelineEntry(null, voice, null, null);
        }
        if (item != null && item.sequence() > sequence) {
            activity = item.timestampMillis();
            latest = new PlayerTimelineEntry(null, null, null, item);
        }
        String name = playerAccountName(peer);
        var contact = new SpaceSubject(SpaceSubject.Kind.PLAYER, peer.toString());
        String preview = playerPreview(latest, peer);
        return new Row(null, peer, null, SpaceDisplay.name(contact, name.isBlank() ? peer.toString() : name),
                preview, activity, NotificationManager.isPinned(ContactType.PLAYER, peer.toString()));
    }

    private static String displayName(Row row) {
        return row.peer() == null ? row.name() : NotificationManager.playerDisplayName(row.peer(), row.name());
    }

    private static String playerPreview(PlayerTimelineEntry latest, UUID peer) {
        if (latest == null) return "";
        if (latest.text() != null) return PlayerTextMessageClient.displayText(latest.text());
        if (latest.voice() != null) return PhoneText.tr("gui.huhutalk.messages.voice");
        if (latest.image() != null) {
            return PhoneText.tr(latest.image().kind() == com.huhutalk.common.chat.PlayerImageMessage.Kind.STICKER
                    ? "gui.huhutalk.chat.preview.emote" : "gui.huhutalk.chat.preview.image");
        }
        return PhoneText.tr(latest.sender().equals(peer)
                ? "gui.huhutalk.chat.preview.file_pending" : "gui.huhutalk.chat.preview.file_sent");
    }

    private static String playerAccountName(UUID peer) {
        var connection = Minecraft.getInstance().getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(peer);
        String name = info == null ? PlayerTextMessageClient.knownPlayerName(peer) : info.getProfile().getName();
        if (name.isBlank()) {
            for (var conversation : com.huhutalk.client.chat.PlayerConversationClient.conversations()) {
                if (conversation.peer().equals(peer)) { name = conversation.name(); break; }
            }
        }
        return name;
    }

    private static <T> T last(List<T> messages) {
        return messages.isEmpty() ? null : messages.get(messages.size() - 1);
    }

    /** 从 MaidListCache 查询女仆完整条目（含 status / modelId）；查不到返回 null */
    private static S2CMaidListPacket.MaidDisplayInfo getMaidInfo(String stableId) {
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            if (stableId.equals(info.stableId())) {
                return info;
            }
        }
        return null;
    }

    /** 触发未缓存头像的女仆拍照（女仆必须在场且未在拍照中） */
    private static void triggerCaptureIfNeeded(String stableId) {
        if (MaidAvatarManager.hasAvatar(stableId) || MaidAvatarManager.isCapturing(stableId)) {
            return;
        }
        MaidAvatarManager.captureIfLoaded(stableId);
    }

    /** 头像边长 = 上行名称文字高度(1.25x) + 下行预览文字高度(0.75x) */
    private static int avatarSize(Font font) {
        return (int) (font.lineHeight * (PhoneText.scale(NAME_SCALE) + PhoneText.scale(SUMMARY_SCALE)));
    }

    /** 会话条目行高度 = 头像高度 + 上下留白 */
    private int itemH() {
        return (modernInbox() ? ModernInbox.avatar() : avatarSize(Minecraft.getInstance().font)) + PhoneText.px(12);
    }

    private final ModernInbox inbox = new ModernInbox();
    private final AnchoredMenuMotion createMenu = new AnchoredMenuMotion();
    private final AnchoredMenuMotion pinMenu = new AnchoredMenuMotion();
    private Row pinTarget;
    private int pinMenuTop;

    @Override
    public void onClose() {
        com.huhutalk.client.chat.PlayerConversationClient.close(this);
        createMenu.reset();
        pinMenu.reset();
        pinTarget = null;
    }

    @Override
    public boolean onLongPress(double x, double y) {
        if (demo != null || createMenu.active() || pinMenu.active()) return false;
        layoutList();
        double localY = y - contentTop();
        int index = list.indexAt(x, localY);
        if (index < 0) return false;
        Row row = conversationIds.get(index);
        if (row.group() != null) return false;
        pinTarget = row;
        pinMenuTop = Math.max(0, Math.min((int) localY, contentViewHeight() - menuRowHeight()));
        pinMenu.setOpen(true);
        return true;
    }

    private int menuRowHeight() {
        return PhoneText.height(font(), PhoneText.scale(0.95f)) + PhoneText.px(10);
    }

    private int menuWidth() {
        return Math.min(width(), PhoneText.px(105));
    }

    private void renderPinMenu(GuiGraphics g, int originX, int originY) {
        if (pinTarget == null || !pinMenu.active()) return;
        int w = menuWidth(), h = menuRowHeight(), left = width() - w;
        var layout = pinMenu.frame(left + w / 2f, pinMenuTop, left, pinMenuTop, w, h, contentViewHeight());
        if (layout == null) return;
        g.pose().pushPose();
        try {
            layout.translate(g, originX, originY);
            PhoneShapes.fillRoundedRect(g, 0, 0, w, h, PhoneText.px(3), colors().cardBg());
            PhoneText.drawLeftIn(g, font(), PhoneText.tr(pinTarget.pinned()
                            ? "gui.huhutalk.messages.unpin" : "gui.huhutalk.contact.pin"),
                    0, 0, w, h, PhoneText.px(6), colors().textPrimary(), PhoneText.scale(0.95f));
        } finally {
            g.pose().popPose();
        }
    }

    private boolean modernInbox() { return ChatPage.modern() && demo == null; }

    @Override
    protected int pageBackground() {
        return modernInbox() ? ModernInbox.paper() : super.pageBackground();
    }

    private int lastItemHeight;

    private void layoutList() {
        if (lastItemHeight != itemH()) {
            lastItemHeight = itemH();
            list.invalidateLayout();
        }
        int search = modernInbox() ? ModernInbox.searchHeight(width()) : 0;
        list.setViewport(0, search, width(), Math.max(0, contentViewHeight() - search));
    }

    // ==================== 骨架钩子 ====================

    /** 顶栏左上是「玩家头颅 + ID」，不是居中标题，所以标题留空。 */
    @Override
    protected String title() {
        return "";
    }

    /** 顶层 tab 页没有「返回上一页」这回事（切 tab 由底部导航负责）。 */
    @Override
    protected boolean showBackButton() {
        return demo != null;
    }

    /** 顶栏显式锁成品牌色，与聊天 / 联系人 / 设置是同一台手机。 */
    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    /** 底部导航是悬浮层，内容滚到底时最后一行会被盖住 —— 留一段可滚动余量。 */
    @Override
    protected int bottomInset() {
        return demo == null ? PhoneOverlay.getBottomNavHeight() + ModernInbox.bottomPadding(width(), PhoneText.px(30)) : 0;
    }

    // ==================== 顶栏：玩家头颅 + ID ====================

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (modernInbox()) {
            ModernInbox.header(g, x, y, w, topBarHeight(), PhoneText.tr("gui.huhutalk.nav.messages"), demo == null && GroupInboxClient.available());
        } else {
            super.renderTopBar(g, x, y, w);
        }
    }

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (demo == null && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS
                && x >= width() - topBarHeight() && GroupInboxClient.available()) {
            pinMenu.reset();
            pinTarget = null;
            createMenu.setOpen(!createMenu.open());
            return true;
        }
        if (demo == null && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS
                && PlayerHeader.hitAvatar(x, y, topBarHeight())) {
            SelfProfilePage.open();
            return true;
        }
        return false;
    }

    @Override
    protected void renderTopBarExtras(GuiGraphics g, int baseX, int baseY, int w, int barH, int textY) {
        if (demo == null) {
            PlayerHeader.render(g, baseX, baseY, barH, textY, colors().topBarText(),
                    baseX + w - (GroupInboxClient.available() ? barH : PhoneText.px(4)));
            if (GroupInboxClient.available()) PhoneText.drawCenteredIn(g, font(), "+", baseX + w - barH,
                    baseY, barH, barH, colors().topBarText(), PhoneText.scale(1.35f));
        }
    }

    // ==================== 列表 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        if (demo == null) com.huhutalk.client.chat.PlayerConversationClient.advance(this);
        refreshConversations();
        layoutList();
        if (modernInbox()) {
            inbox.search(g, originX, originY, w, contentViewHeight(), conversationIds.isEmpty());

        }

        if (conversationIds.isEmpty() && !inbox.filtering()) {
            // 空列表：内容区居中提示
            String emptyText = PhoneText.tr("gui.huhutalk.messages.empty");
            float emptyScale = PhoneText.scale(1.0f);
            int textWidth = font().width(emptyText);
            if (textWidth > 0) emptyScale = Math.min(emptyScale, Math.max(0, w - PhoneText.px(8)) / (float) textWidth);
            if (emptyScale > 0) PhoneText.drawCenteredIn(g, font(), emptyText, originX, originY, w, h,
                    colors().textSecondary(), emptyScale);
        } else list.render(g, originX, originY);
        renderPinMenu(g, originX, originY);
        if (createMenu.active()) {
            int rowH = menuRowHeight();
            int menuW = menuWidth();
            var layout = createMenu.frame(w - topBarHeight() / 2f, -topBarHeight() / 2f,
                    w - menuW, 0, menuW, 2 * rowH, contentViewHeight());
            if (layout != null) {
                g.pose().pushPose();
                try {
                    layout.translate(g, originX, originY);
                    PhoneShapes.fillRoundedRect(g, 0, 0, menuW, 2 * rowH, PhoneText.px(3), colors().cardBg());
                    PhoneText.drawLeftIn(g, font(), GroupChatPage.tr("create"), 0, 0, menuW, rowH,
                            PhoneText.px(6), colors().textPrimary(), PhoneText.scale(0.95f));
                    PhoneText.drawLeftIn(g, font(), GroupChatPage.tr("nearby"), 0, rowH, menuW, rowH,
                            PhoneText.px(6), colors().textPrimary(), PhoneText.scale(0.95f));
                } finally { g.pose().popPose(); }
            }
        }
    }

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (pinMenu.active()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS) {
                if (pinMenu.rowAt(localX, localY, menuRowHeight(), width(), contentViewHeight()) == 0) {
                    ContactType type = pinTarget.peer() == null ? ContactType.MAID : ContactType.PLAYER;
                    String id = pinTarget.peer() == null ? pinTarget.maidOrDemo() : pinTarget.peer().toString();
                    NotificationManager.setPinned(type, id, !NotificationManager.isPinned(type, id));
                }
                pinMenu.setOpen(false);
            }
            return true;
        }
        if (createMenu.active()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS) {
                int rowH = menuRowHeight();
                int row = createMenu.rowAt(localX, localY, rowH, width(), contentViewHeight());
                createMenu.setOpen(false);
                if (row >= 0 && row < 2) { createMenu.reset(); PhoneOverlay.pushPage(GroupChatPage.creation(row == 1)); }
            }
            return true;
        }
        layoutList();
        if (modernInbox() && inbox.click(localX, localY, width(), button, action)) return true;
        return list.mouseClicked(localX, localY, button, action);
    }

    @Override
    public boolean mouseScrolled(double relX, double relY, double scrollDelta) {
        if (pinMenu.active() || createMenu.active()) return true;
        int top = contentTop();
        if (relX < 0 || relX >= width() || relY < top + (modernInbox() ? ModernInbox.searchHeight(width()) : 0)
                || relY >= top + contentViewHeight()) return false;
        layoutList();
        return list.mouseScrolled(scrollDelta);
    }

    private static String draftPreview(String draft, String preview) {
        return draft.isBlank() ? preview : PhoneText.tr("gui.huhutalk.messages.draft", draft);
    }

    /** 渲染单个会话条目。{@code (x, y)} 是条目左上角的<b>屏幕</b>坐标，{@code w} 是列宽。 */
    private void renderRemote(GuiGraphics g, int x, int y, int w, int h, Row row) {
        int avatar = modernInbox() ? ModernInbox.avatar() : avatarSize(font());
        int left = x + PhoneText.px(6);
        int top = y + (h - avatar) / 2;
        int unread = row.group() == null ? NotificationManager.getPlayerUnread(row.peer()) : row.group().unread();
        if (row.peer() != null) {
            Runnable draw = () -> GroupAvatar.drawMemberPortrait(g, new SpaceSubject(SpaceSubject.Kind.PLAYER, row.peer().toString()),
                    left, top, avatar, colors().cardBg());
            if (modernInbox()) ModernInbox.round(g, left, top, avatar, draw);
            else draw.run();
        } else {
            Runnable draw = () -> GroupAvatar.draw(g, row.group().group(), left, top, avatar, colors().cardBg());
            if (modernInbox()) ModernInbox.round(g, left, top, avatar, draw);
            else draw.run();
        }
        if (!modernInbox() && unread > 0) {
            float dotR = Math.max(2.5f, avatar * 0.22f);
            int dotD = Math.max(2, Math.round(dotR * 2));
            int dotX = left + avatar - dotD / 2, dotY = top - dotD / 2;
            PhoneShapes.fillRoundedRect(g, dotX, dotY, dotD, dotD, dotD / 2, UNREAD_BG);
            PhoneText.drawCenteredIn(g, font(), unread > 99 ? "99+" : String.valueOf(unread), dotX, dotY, dotD, dotD,
                    0xFFFFFFFF, PhoneText.scale(UNREAD_SCALE));
        }
        String preview = row.preview().isBlank() ? PhoneText.tr("gui.huhutalk.messages.no_content") : row.preview();
        if (row.peer() != null) preview = draftPreview(ChatDraftStore.player(row.peer()).text(), preview);
        if (modernInbox()) {
            ModernInbox.conversation(g, x, y, w, h, displayName(row), preview, row.activity(), unread, row.pinned(), false);
        } else {
            int textX = left + avatar + PhoneText.px(6);
            int max = Math.max(1, x + w - textX - PhoneText.px(6));
            float scale = PhoneText.scale(NAME_SCALE);
            String display = displayName(row);
            String name = row.pinned() ? "◆ " + display : display;
            PhoneText.drawLeftIn(g, font(), name, textX, top, max, PhoneText.height(font(), scale), 0,
                    colors().textPrimary(), scale);
            scale = PhoneText.scale(SUMMARY_SCALE);
            PhoneText.draw(g, font(), PhoneText.truncate(font(), preview.replace('\n', ' '), max, scale), textX,
                    top + PhoneText.height(font(), PhoneText.scale(NAME_SCALE)), colors().textSecondary(), scale);
        }
    }

    private void renderEntry(GuiGraphics g, int x, int y, int w, Row row) {
        String stableId = row.maidOrDemo();
        Font font = font();
        ColorScheme scheme = colors();
        int entryH = itemH();
        int avatar = modernInbox() ? ModernInbox.avatar() : avatarSize(font);
        int avatarX = x + PhoneText.px(6);
        int top = y + (entryH - avatar) / 2;

        if (demo != null) {
            var entry = demoEntries.get(stableId);
            if (entry == null) return;
            var peer = demo.source.subject(entry.peerActorId());
            demo.avatar(g, peer, avatarX, top, avatar, AVATAR_PLACEHOLDER);
            int textX = avatarX + avatar + PhoneText.px(6);
            int textMaxW = Math.max(1, w - avatar - PhoneText.px(14));
            int nameH = PhoneText.height(font, PhoneText.scale(NAME_SCALE));
            PhoneText.drawLeftIn(g, font, demo.name(peer), textX, top, textMaxW, nameH, 0,
                    scheme.textPrimary(), PhoneText.scale(NAME_SCALE));
            var history = entry.messages();
            String last = PhoneText.tr("gui.huhutalk.messages.no_content");
            if (!history.isEmpty()) {
                var message = history.get(history.size() - 1);
                last = switch (message.type()) {
                    case TEXT -> java.util.Objects.toString(message.content(), "");
                    case EMOTE -> PhoneText.tr("gui.huhutalk.chat.preview.emote");
                    case IMAGE -> PhoneText.tr("gui.huhutalk.chat.preview.image");
                    case FILE -> PhoneText.tr(message.authorId().equals(entry.localActorId())
                            ? "gui.huhutalk.chat.preview.file_sent" : "gui.huhutalk.chat.preview.file_pending");
                };
            }
            PhoneText.draw(g, font, PhoneText.truncate(font, draftPreview(ChatDraftStore.maid(stableId), last).replace('\n', ' '), textMaxW, PhoneText.scale(SUMMARY_SCALE)),
                    textX, top + nameH, scheme.textSecondary(), PhoneText.scale(SUMMARY_SCALE));
            return;
        }

        // 头像：使用缓存的头像纹理，否则占位色块
        S2CMaidListPacket.MaidDisplayInfo info = getMaidInfo(stableId);
        ResourceLocation tex = MaidAvatarManager.getOrLoadTexture(stableId);
        if (modernInbox()) {
            String name = nameMap.getOrDefault(stableId, stableId);
            ModernInbox.maidAvatar(g, tex, stableId, name, avatarX, top, avatar);
            int dot = Math.max(3, PhoneText.px(5));
            PhoneShapes.fillRoundedRect(g, avatarX + avatar - dot, top + avatar - dot, dot, dot,
                    dot / 2, info != null && info.status() == MaidStatus.ONLINE ? STATUS_ONLINE : STATUS_OFFLINE);
            String preview = ChatHistoryStorage.getLastMessagePreview(stableId);
            if (preview == null || preview.isEmpty()) preview = PhoneText.tr("gui.huhutalk.messages.no_content");
            ModernInbox.conversation(g, x, y, w, entryH, name, draftPreview(ChatDraftStore.maid(stableId), preview), row.activity(),
                    NotificationManager.getUnread(stableId), row.pinned(), ChatHistoryStorage.hasPendingMessages(stableId));
            return;
        }
        if (tex != null) {
            int[] d = MaidAvatarManager.getTextureSize(stableId);
            PhoneImages.withAvatarState(g, () -> PhoneImages.draw(g, tex, avatarX, top, avatar, avatar,
                    d != null ? d[0] : avatar, d != null ? d[1] : avatar));
        } else {
            g.fill(avatarX, top, avatarX + avatar, top + avatar, AVATAR_PLACEHOLDER);
        }

        // 在线状态小方块：边长 = 原圆点直径的一半，居中于头像右下角；在线绿 / 其余灰
        MaidStatus maidStatus = info == null ? null : info.status();
        boolean online = maidStatus == MaidStatus.ONLINE;
        float dotR = Math.max(2.5f, avatar * 0.22f);
        int sq = Math.max(3, Math.round(dotR));
        int sqX = avatarX + avatar - sq / 2;
        int sqY = top + avatar - sq / 2;
        g.fill(sqX, sqY, sqX + sq, sqY + sq, online ? STATUS_ONLINE : STATUS_OFFLINE);

        // 未读红色小圆点：圆心在头像右上角（用公开的圆角矩形画圆：w = h = 2r、圆角 = r）
        int unread = NotificationManager.getUnread(stableId);
        if (unread > 0) {
            int dotD = Math.max(2, Math.round(dotR * 2));
            int dotX = avatarX + avatar - dotD / 2;
            int dotY = top - dotD / 2;
            PhoneShapes.fillRoundedRect(g, dotX, dotY, dotD, dotD, dotD / 2, UNREAD_BG);
            String num = unread > 99 ? "99+" : String.valueOf(unread);
            PhoneText.drawCenteredIn(g, font, num, dotX, dotY, dotD, dotD,
                    0xFFFFFFFF, PhoneText.scale(UNREAD_SCALE));
        }

        // 右侧文字区（头像右侧）。textMaxW 是屏幕像素，截断交给 PhoneText
        int textX = avatarX + avatar + PhoneText.px(6);
        int textMaxW = Math.max(1, w - avatar - PhoneText.px(14));
        int nameH = PhoneText.height(font, PhoneText.scale(NAME_SCALE));

        PhoneText.drawLeftIn(g, font, row.pinned() ? "◆ " + row.name() : row.name(),
                textX, top, textMaxW, nameH, 0, scheme.textPrimary(), PhoneText.scale(NAME_SCALE));

        // 下行：最后一条消息预览（0.75 倍）
        String last = ChatHistoryStorage.getLastMessagePreview(stableId);
        if (last == null || last.isEmpty()) {
            last = PhoneText.tr("gui.huhutalk.messages.no_content");
        }
        String preview = PhoneText.truncate(font, draftPreview(ChatDraftStore.maid(stableId), last).replace('\n', ' '), textMaxW, PhoneText.scale(SUMMARY_SCALE));
        int previewY = top + nameH;
        PhoneText.draw(g, font, preview, textX, previewY, scheme.textSecondary(),
                PhoneText.scale(SUMMARY_SCALE));

        // 未送达红"!"：标在预览右侧
        if (ChatHistoryStorage.hasPendingMessages(stableId)) {
            PhoneText.draw(g, font, "!",
                    textX + PhoneText.width(font, preview, PhoneText.scale(SUMMARY_SCALE)) + PhoneText.px(3),
                    previewY, UNREAD_BG, PhoneText.scale(SUMMARY_SCALE));
        }

        // 底部分隔线
        g.fill(x + PhoneText.px(6), y + entryH - 1, x + w - PhoneText.px(6), y + entryH, SEPARATOR);
    }
}
