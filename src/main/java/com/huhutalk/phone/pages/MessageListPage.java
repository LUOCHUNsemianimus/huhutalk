package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.chat.GroupInboxClient;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.GroupChatPayloads.Summary;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
    private static final int SCROLL_PAD_PX = 30;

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
    private record Row(String maidId, PlayerConversationClient.Conversation player,
                       PlayerConversationClient.TimelineRow latest, Summary group, long activity, boolean pinned) {}
    private DemoSpacePages demoOwner;
    private com.huhutalk.client.space.DemoConversationSource demoSource;
    private List<com.huhutalk.api.phone.demo.DemoPhoneHost.Conversation> demoRows = List.of();
    private List<Row> conversationIds = List.of();
    private Map<String, String> nameMap = Map.of();
    private final AnchoredMenuMotion createMenu = new AnchoredMenuMotion();

    public boolean modernList() { return demoOwner == null && ChatPage.modern(); }

    private final ModernInbox inbox = new ModernInbox();
    private int lastItemHeight;

    @Override
    protected int pageBackground() {
        return modernList() ? ModernInbox.paper() : super.pageBackground();
    }

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!modernList()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        ModernInbox.header(g, x, y, w, topBarHeight(), PhoneText.tr("gui.huhutalk.nav.messages"), GroupChatPage.available());
    }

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
            if (modernList()) ModernInbox.row(g, x, y, w, h, row.pinned());
            if (demoOwner != null) {
                var conversation = demoRows.get(index);
                int avatar = avatarSize(font()), top = y + (itemH() - avatar) / 2;
                demoOwner.avatar(g, demoOwner.source.subject(conversation.peerActorId()), x + PhoneText.px(6), top, avatar, AVATAR_PLACEHOLDER);
                String preview = PhoneText.tr("gui.huhutalk.messages.no_content");
                if (!conversation.messages().isEmpty()) {
                    var m = conversation.messages().getLast();
                    preview = switch (m.type()) {
                        case TEXT -> m.content();
                        case EMOTE -> PhoneText.tr("gui.huhutalk.chat.preview.emote");
                        case IMAGE -> PhoneText.tr("gui.huhutalk.chat.preview.image");
                        case FILE -> PhoneText.tr(m.authorId().equals(conversation.localActorId())
                                ? "gui.huhutalk.chat.preview.file_sent" : "gui.huhutalk.chat.preview.file_pending");
                    };
                }
                renderConversationText(g, x, y, w, top, avatar, demoOwner.source.actor(conversation.peerActorId()).displayName(), preview);
            } else if (row.group() != null) renderGroup(g, x, y, w, row.group());
            else if (row.player() != null) renderPlayer(g, x, y, w, row.player(), row.latest(), row);
            else renderEntry(g, x, y, w, row.maidId(), row);
        }

        @Override
        protected void onItemClick(int index, Row row) {
            if (demoOwner != null) { demoOwner.openConversation(demoRows.get(index)); return; }
            if (row.group() != null) {
                PhoneOverlay.pushPage(GroupChatPage.chat(row.group().group()));
                return;
            }
            if (row.player() != null) {
                var player = row.player();
                PhoneOverlay.pushPage(new ChatPage(player.peer(), playerAccountName(player)));
                return;
            }
            String stableId = row.maidId();
            if (!MaidModPresence.isLoaded()) {
                return;
            }
            // 点击会话条目：清未读 → 直接进入与该女仆的聊天界面。
            // 列表行可保留 ID 占位，但进入聊天/通话链路时缺名用本地化通用名，不能把 UUID 当姓名。
            NotificationManager.clear(stableId);
            String name = nameMap.get(stableId);
            if (name == null || name.isBlank() || name.equals(stableId)) {
                name = PhoneText.tr("gui.huhutalk.call.unknown_name");
            }
            PhoneOverlay.pushPage(new ChatPage(stableId, name));
        }
    };

    public MessageListPage() {
        // 进入消息页即向服务端请求最新女仆列表（用于名字映射、检测新增会话）
        if (MaidModPresence.isLoaded()) {
            PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        }
        // 打开时对已加载且未缓存头像的女仆触发拍照（先验证离屏渲染）
        for (String stableId : ChatHistoryStorage.getConversationIds()) {
            triggerCaptureIfNeeded(stableId);
        }
    }

    MessageListPage(DemoSpacePages owner, com.huhutalk.client.space.DemoConversationSource source) {
        this.demoOwner = owner;
        this.demoSource = source;
    }

    @Override
    public void onOpen() {
        createMenu.reset();
        if (demoOwner != null) { refreshConversations(); return; }
        GroupAvatar.refreshStickers();
        GroupInboxClient.refresh();
        refreshConversations();
        for (Row row : conversationIds) {
            if (row.maidId() != null) triggerCaptureIfNeeded(row.maidId());
        }
    }

    @Override public void onClose() { createMenu.reset(); }

    // ==================== 数据 ====================

    /** 重新读取会话列表与名字表（渲染每帧一次；点击前再一次）。 */
    private void refreshConversations() {
        if (demoOwner != null) {
            demoRows = demoSource.conversations();
            conversationIds = demoRows.stream().map(c -> new Row(null, null, null, null, 0, false)).toList();
            return;
        }
        var rows = new ArrayList<Row>();
        var level = Minecraft.getInstance().level;
        long now = System.currentTimeMillis();
        for (String id : ChatHistoryStorage.getConversationIds()) {
            var messages = ChatHistoryStorage.getMessages(id);
            long activity = level == null || messages.isEmpty() ? 0
                    : now - Math.max(0, level.getGameTime() - messages.getLast().gameTime()) * 50;
            rows.add(new Row(id, null, null, null, activity,
                    NotificationManager.preferences(NotificationManager.ContactType.MAID, id).pinned()));
        }
        for (var player : PlayerConversationClient.conversations()) {
            var latest = PlayerConversationClient.latest(player.peer());
            rows.add(new Row(null, player, latest, null, playerActivity(latest),
                    NotificationManager.preferences(NotificationManager.ContactType.PLAYER, player.peer().toString()).pinned()));
        }
        for (var group : GroupInboxClient.rows()) {
            rows.add(new Row(null, null, null, group, group.activity(), false));
        }
        rows.sort(Comparator.comparing(Row::pinned).reversed()
                .thenComparing(Comparator.comparingLong(Row::activity).reversed()));
        conversationIds = rows;
        Map<String, String> map = new HashMap<>();
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            String name = info.name();
            map.put(info.stableId(), name == null || name.isBlank() ? info.stableId() : name);
        }
        nameMap = map;
        if (inbox.update(modernList())) list.setScrollOffset(0);
        if (inbox.filtering()) {
            rows.removeIf(row -> row.group() != null ? !inbox.matches(row.group().group().name())
                    : row.player() != null ? !inbox.matches(playerName(row.player())) && !inbox.matches(playerAccountName(row.player()))
                    : !inbox.matches(map.getOrDefault(row.maidId(), row.maidId())));
        }
    }

    private static long playerActivity(PlayerConversationClient.TimelineRow latest) {
        if (latest == null) return 0;
        if (latest.item() != null) return latest.item().timestampMillis();
        if (latest.voice() != null) return latest.voice().timestampMillis();
        if (latest.image() != null) return latest.image().createdAtMillis();
        return latest.text().timestampMillis();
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
        if (!MaidModPresence.isLoaded()) {
            return;
        }
        if (MaidAvatarManager.hasAvatar(stableId) || MaidAvatarManager.isCapturing(stableId)) {
            return;
        }
        MaidAvatarManager.captureIfLoaded(stableId);
    }

    /** 头像边长 = 上行名称文字高度(1.25x) + 下行预览文字高度(0.75x) */
    private int avatarSize(Font font) {
        if (modernList()) return ModernInbox.avatar();
        return (int) (font.lineHeight * (PhoneText.scale(NAME_SCALE) + PhoneText.scale(SUMMARY_SCALE)));
    }

    /** 会话条目行高度 = 头像高度 + 上下留白 */
    private int itemH() {
        return avatarSize(Minecraft.getInstance().font) + PhoneText.px(12);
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
        return demoOwner != null;
    }

    /** 顶栏显式锁成品牌色，与聊天 / 联系人 / 设置是同一台手机。 */
    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    /** 底部导航是悬浮层，内容滚到底时最后一行会被盖住 —— 留一段可滚动余量。 */
    @Override
    protected int bottomInset() {
        return PhoneOverlay.getBottomNavHeight() + PhoneText.px(SCROLL_PAD_PX);
    }

    // ==================== 顶栏：玩家头颅 + ID ====================

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (demoOwner != null) return false;
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS
                && GroupChatPage.available() && x >= width() - topBarHeight()) {
            if (GroupInboxClient.available()) createMenu.setOpen(!createMenu.open());
            else PhoneOverlay.pushPage(new GroupChatPage());
            return true;
        }
        if (button == org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT
                && action == org.lwjgl.glfw.GLFW.GLFW_PRESS
                && PlayerHeader.hitAvatar(x, y, topBarHeight())) {
            SelfProfilePage.open();
            return true;
        }
        return false;
    }

    @Override
    protected void renderTopBarExtras(GuiGraphics g, int baseX, int baseY, int w, int barH, int textY) {
        if (demoOwner != null) return;
        PlayerHeader.render(g, baseX, baseY, barH, textY, colors().topBarText());
        if (GroupChatPage.available()) {
            int linkWidth = topBarHeight();
            int x = baseX + w - linkWidth;
            g.fill(x, baseY, baseX + w, baseY + barH, topBarBackground());
            PhoneText.drawCenteredIn(g, font(), "+", x, baseY, linkWidth, barH,
                    colors().topBarText(), PhoneText.scale(1.35f));
        }
    }

    private int menuWidth() {
        return Math.min(width(), PhoneText.px(105));
    }

    private int menuRowHeight() {
        return PhoneText.height(font(), PhoneText.scale(0.95f)) + PhoneText.px(10);
    }

    // ==================== 列表 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        refreshConversations();
        if (lastItemHeight != itemH()) {
            lastItemHeight = itemH();
            list.invalidateLayout();
        }
        if (modernList()) inbox.search(g, originX, originY, w, h, conversationIds.isEmpty());
        if (conversationIds.isEmpty()) {
            if (!inbox.filtering()) {
                PhoneText.drawCenteredIn(g, font(), PhoneText.tr("gui.huhutalk.messages.empty"), originX, originY, w, h,
                        colors().textSecondary(), PhoneText.scale(1.0f));
            }
        } else {
            int offset = modernList() ? ModernInbox.searchHeight() : 0;
            list.setViewport(0, offset, w, h - offset);
            list.render(g, originX, originY);
        }
        if (createMenu.active()) {
            int rowH = menuRowHeight();
            int menuW = menuWidth();
            var layout = createMenu.frame(Math.max(0, w - topBarHeight() / 2f), -topBarHeight() / 2f,
                    w - menuW, 0, menuW, 2 * rowH, h);
            if (layout != null) {
                g.pose().pushPose();
                try {
                    layout.translate(g, originX, originY);
                    PhoneShapes.fillRoundedRect(g, 0, 0, menuW, 2 * rowH, PhoneText.px(3), colors().cardBg());
                    PhoneText.drawLeftIn(g, font(), GroupChatPage.tr("create"), 0, 0, menuW, rowH,
                            PhoneText.px(6), colors().textPrimary(), PhoneText.scale(0.95f));
                    PhoneText.drawLeftIn(g, font(), GroupChatPage.tr("nearby"), 0, rowH, menuW, rowH,
                            PhoneText.px(6), colors().textPrimary(), PhoneText.scale(0.95f));
                } finally {
                    g.pose().popPose();
                }
            }
        }
    }

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (createMenu.active()) {
            if (action == GLFW.GLFW_PRESS && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                int row = createMenu.rowAt(localX, localY, menuRowHeight(), width(), contentViewHeight());
                createMenu.setOpen(false);
                if (row >= 0) {
                    createMenu.reset();
                    PhoneOverlay.pushPage(GroupChatPage.creation(row == 1));
                }
            }
            return true;
        }
        if (modernList() && inbox.click(localX, localY, width(), button, action)) return true;
        return list.mouseClicked(localX, localY, button, action);
    }

    @Override
    public boolean mouseScrolled(double relX, double relY, double scrollDelta) {
        if (relY < contentTop() + (modernList() ? ModernInbox.searchHeight() : 0)) {
            return false; // 顶栏不滚
        }
        return list.mouseScrolled(scrollDelta);
    }

    private static String playerName(PlayerConversationClient.Conversation player) {
        return NotificationManager.playerDisplayName(player.peer(), playerAccountName(player));
    }

    private static String playerAccountName(PlayerConversationClient.Conversation player) {
        return player.name() == null || player.name().isBlank() ? PhoneText.tr("gui.huhutalk.call.unknown_name") : player.name();
    }

    private void renderPlayer(GuiGraphics g, int x, int y, int w, PlayerConversationClient.Conversation player,
                              PlayerConversationClient.TimelineRow latest, Row row) {
        Font font = font();
        int avatar = avatarSize(font), top = y + (itemH() - avatar) / 2;
        int avatarX = x + PhoneText.px(6);
        if (modernList()) ModernInbox.round(g, avatarX, top, avatar, () -> PhoneImages.drawPlayerHead(g, player.peer(), avatarX, top, avatar));
        else PhoneImages.drawPlayerHead(g, player.peer(), avatarX, top, avatar);
        if (!modernList()) renderUnread(g, font, avatarX, top, avatar, NotificationManager.getPlayerUnread(player.peer()));
        String preview;
        if (latest == null) preview = PhoneText.tr("gui.huhutalk.messages.no_content");
        else if (latest.item() != null) preview = PhoneText.tr("gui.huhutalk.chat.preview.file_pending");
        else if (latest.voice() != null) preview = PhoneText.tr("gui.huhutalk.player_chat.voice_message");
        else if (latest.image() != null) {
            preview = PhoneText.tr(latest.image().kind() == com.huhutalk.common.chat.PlayerImageMessage.Kind.STICKER
                    ? "gui.huhutalk.chat.preview.emote" : "gui.huhutalk.chat.preview.image");
        } else preview = com.huhutalk.client.chat.PlayerTextMessageClient.displayText(latest.text());
        if (modernList()) ModernInbox.conversation(g, x, y, w, itemH(), playerName(player), preview,
                row.activity(), NotificationManager.getPlayerUnread(player.peer()), row.pinned(), false);
        else renderConversationText(g, x, y, w, top, avatar, playerName(player), preview);
    }

    private void renderGroup(GuiGraphics g, int x, int y, int w, Summary group) {
        int avatar = avatarSize(font()), top = y + (itemH() - avatar) / 2, avatarX = x + PhoneText.px(6);
        if (modernList()) ModernInbox.round(g, avatarX, top, avatar, () -> GroupAvatar.draw(g, group.group(), avatarX, top, avatar));
        else GroupAvatar.draw(g, group.group(), avatarX, top, avatar);
        if (!modernList()) renderUnread(g, font(), avatarX, top, avatar, group.unread());
        var latest = group.latest();
        String preview = PhoneText.tr("gui.huhutalk.messages.no_content");
        if (latest != null) {
            var author = group.group().member(latest.sender());
            String sender = author == null ? GroupChatPage.tr("unknown") : author.name();
            String message = GroupChatPage.displayMessage(latest);
            preview = latest.type() == com.huhutalk.common.chat.GroupChat.MessageType.CALL_RECORD
                    ? message : sender + ": " + message.lines().findFirst().orElse("");
        }
        if (modernList()) ModernInbox.conversation(g, x, y, w, itemH(), group.group().name(), preview,
                latest == null ? 0 : group.activity(), group.unread(), false, false);
        else renderConversationText(g, x, y, w, top, avatar, group.group().name(), preview);
    }

    private void renderConversationText(GuiGraphics g, int x, int y, int w, int top, int avatar,
                                        String name, String preview) {
        Font font = font();
        int textX = x + avatar + PhoneText.px(12);
        int textW = Math.max(1, w - avatar - PhoneText.px(14));
        int nameH = PhoneText.height(font, PhoneText.scale(NAME_SCALE));
        PhoneText.drawLeftIn(g, font, name, textX, top, textW, nameH, 0, colors().textPrimary(), PhoneText.scale(NAME_SCALE));
        PhoneText.draw(g, font, PhoneText.truncate(font, preview, textW, PhoneText.scale(SUMMARY_SCALE)), textX,
                top + nameH, colors().textSecondary(), PhoneText.scale(SUMMARY_SCALE));
        g.fill(x + PhoneText.px(6), y + itemH() - 1, x + w - PhoneText.px(6), y + itemH(), SEPARATOR);
    }

    private static void renderUnread(GuiGraphics g, Font font, int avatarX, int top, int avatar, int unread) {
        if (unread <= 0) return;
        float dotR = Math.max(2.5f, avatar * 0.22f);
        int dotD = Math.max(2, Math.round(dotR * 2));
        int dotX = avatarX + avatar - dotD / 2, dotY = top - dotD / 2;
        PhoneShapes.fillRoundedRect(g, dotX, dotY, dotD, dotD, dotD / 2, UNREAD_BG);
        PhoneText.drawCenteredIn(g, font, unread > 99 ? "99+" : String.valueOf(unread),
                dotX, dotY, dotD, dotD, 0xFFFFFFFF, PhoneText.scale(UNREAD_SCALE));
    }

    /** 渲染单个会话条目。{@code (x, y)} 是条目左上角的<b>屏幕</b>坐标，{@code w} 是列宽。 */
    private void renderEntry(GuiGraphics g, int x, int y, int w, String stableId, Row row) {
        Font font = font();
        ColorScheme scheme = colors();
        int entryH = itemH();
        int avatar = avatarSize(font);
        int avatarX = x + PhoneText.px(6);
        int top = y + (entryH - avatar) / 2;

        // 头像：使用缓存的头像纹理，否则占位色块
        S2CMaidListPacket.MaidDisplayInfo info = getMaidInfo(stableId);
        ResourceLocation tex = MaidModPresence.isLoaded() ? MaidAvatarManager.getOrLoadTexture(stableId) : null;
        if (modernList()) {
            if (tex != null) {
                int[] dims = MaidAvatarManager.getTextureSize(stableId);
                ModernInbox.round(g, avatarX, top, avatar, () -> PhoneImages.draw(g, tex, avatarX, top,
                        avatar, avatar, dims == null ? avatar : dims[0], dims == null ? avatar : dims[1]));
            } else {
                ModernInbox.initial(g, avatarX, top, avatar, nameMap.get(stableId));
            }
        } else if (tex != null) {
            int[] d = MaidAvatarManager.getTextureSize(stableId);
            PhoneImages.draw(g, tex, avatarX, top, avatar, avatar,
                    d != null ? d[0] : avatar, d != null ? d[1] : avatar);
        } else {
            g.fill(avatarX, top, avatarX + avatar, top + avatar, AVATAR_PLACEHOLDER);
        }

        // 在线状态小方块：边长 = 原圆点直径的一半，居中于头像右下角；在线绿 / 其余灰
        MaidStatus maidStatus = info == null ? null : info.status();
        boolean online = maidStatus == MaidStatus.ONLINE;
        if (modernList()) {
            int dot = PhoneText.px(6);
            PhoneShapes.fillRoundedRect(g, avatarX + avatar - dot, top + avatar - dot, dot, dot, dot / 2,
                    online ? STATUS_ONLINE : STATUS_OFFLINE);
            String last = ChatHistoryStorage.getLastMessagePreview(stableId);
            ModernInbox.conversation(g, x, y, w, entryH, nameMap.getOrDefault(stableId, stableId),
                    last == null || last.isEmpty() ? PhoneText.tr("gui.huhutalk.messages.no_content") : last,
                    row.activity(), NotificationManager.getUnread(stableId), row.pinned(), ChatHistoryStorage.hasPendingMessages(stableId));
            return;
        }
        float dotR = Math.max(2.5f, avatar * 0.22f);
        int sq = Math.max(3, Math.round(dotR));
        int sqX = avatarX + avatar - sq / 2;
        int sqY = top + avatar - sq / 2;
        g.fill(sqX, sqY, sqX + sq, sqY + sq, online ? STATUS_ONLINE : STATUS_OFFLINE);

        renderUnread(g, font, avatarX, top, avatar, NotificationManager.getUnread(stableId));

        // 右侧文字区（头像右侧）。textMaxW 是屏幕像素，截断交给 PhoneText
        int textX = avatarX + avatar + PhoneText.px(6);
        int textMaxW = Math.max(1, w - avatar - PhoneText.px(14));
        int nameH = PhoneText.height(font, PhoneText.scale(NAME_SCALE));

        PhoneText.drawLeftIn(g, font, nameMap.getOrDefault(stableId, stableId),
                textX, top, textMaxW, nameH, 0, scheme.textPrimary(), PhoneText.scale(NAME_SCALE));

        // 下行：最后一条消息预览（0.75 倍）
        String last = ChatHistoryStorage.getLastMessagePreview(stableId);
        if (last == null || last.isEmpty()) {
            last = PhoneText.tr("gui.huhutalk.messages.no_content");
        }
        String preview = PhoneText.truncate(font, last, textMaxW, PhoneText.scale(SUMMARY_SCALE));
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
