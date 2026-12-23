package com.huhutalk.phone.pages;

import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.client.NotificationManager;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneList;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.contact.PlayerContactProtocol.Entry;
import java.util.UUID;
import com.huhutalk.client.MaidGroupHelper;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.MaidStatusCache;
import com.huhutalk.client.SosBindCache;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SRequestMaidListPacket;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 联系人列表页（底部导航「联系人」tab 顶层页）。
 * <p>
 * 顶栏 #de7e7e，左侧依次：玩家头颅 + 玩家ID + 「联系人」。女仆条目按分组聚合；
 * 条目左为头像（女仆照片）、右为两行（名称 1.2x / 在线+工作状态 0.7x）；
 * 分组标题栏背景与页面一致、标题灰字 0.75x、右侧三角箭头；点击标题栏展开/收起（默认全展开）。
 *
 * <h2>改用公开骨架（批次 3）</h2>
 * 旧实现 381 行，重复的样板与消息列表页同源（手绘顶栏、{@code navH()} / {@code textH} /
 * {@code truncateScaled} / {@code drawScaledText}、手写 scissor 配对），
 * 另外还多一层：<b>它是「分组标题 + 条目」的混排行高</b>，
 * 于是"第 i 行画在哪"的算术在 {@code render} 与 {@code mouseClicked} 里各写一遍
 * （各自把 {@code rowHeight(row)} 累加一遍求 y），任何一行高度改动都会同时影响两处。
 * <p>
 * 现在用 {@link PhoneList} 的<b>可变行高</b>（{@code PhoneList#itemHeight(int)}）：
 * 各行的行高累成一份前缀和，渲染与命中都从同一份前缀和走 ——
 * {@link PhoneList#itemY(int)} 读它、{@link PhoneList#indexAt(double, double)} 对它二分。
 * 折叠/展开分组后调一次 {@link PhoneList#invalidateLayout()} 即可。
 *
 * <h2>刻意保留的细节</h2>
 * <ul>
 *   <li>条目分隔线是<b>左右各内缩 10px</b> 的短线，所以 {@code separatorColor()} 返回 0、
 *       由条目自己画（{@link PhoneList} 的分隔线是整行宽）；</li>
 *   <li>分隔线颜色仍是 {@code 0x22000000}（主题的 {@code divider} 在粉底上反而更抢眼）；</li>
 *   <li>头像仍是拉伸绘制（与旧实现逐像素一致）；</li>
 *   <li>分组标题行不画分隔线 —— 这正是 {@code separatorColor(int)} 存在的理由。</li>
 * </ul>
 */
public class ContactListPage extends PhonePage {

    private static final int GROUP_TITLE_COLOR = 0xFF9A8A90;
    private static final int TEXT_COLOR = 0xFF333333;
    private static final int TEXT_SUB = 0xFF888888;
    private static final int AVATAR_COLOR = 0xFFB0BEC5;
    private static final int SOS_BADGE = 0xFFE53935;
    /** 条目分隔线（左右内缩 10px） */
    private static final int SEPARATOR = 0x22000000;

    /** 分组标题行高（基准像素） */
    private static final int GROUP_HEADER_H = 18;
    /** 分组标题缩放 */
    private static final float GROUP_SCALE = 0.75f;
    /** 条目名称字号 */
    private static final float NAME_SCALE = 1.2f;
    /** 条目状态字号 */
    private static final float STATUS_SCALE = 0.7f;
    /** 好感度等级数字字号 */
    private static final float FAV_SCALE = 0.75f;
    /** 好感度心形背景相对字号（比数字醒目、仍在条目高度内） */
    private static final float FAV_BOX_SCALE = 1.6f;
    /** SOS 角标边长占头像的比例 */
    private static final float SOS_BADGE_RATIO = 0.5f;
    /** 底部滚动余量：让被悬浮导航胶囊盖住的内容能滑出来 */
    private static final int SCROLL_PAD_PX = 30;
    /** 心形贴图（64x64 ARGB，像素画，为清晰放大 2 倍） */
    private static final ResourceLocation HEART_TEX =
            ResourceLocation.fromNamespaceAndPath("huhutalk", "textures/heart.png");
    /** 心形贴图原始尺寸 */
    private static final int HEART_TEX_SIZE = 64;

    /** 一行：分组标题 或 女仆条目 */
    private record Row(boolean header, String group, S2CMaidListPacket.MaidDisplayInfo maid, Entry player) {
    }

    /**
     * 本帧的行序列。
     * <p>
     * ⚠ 必须缓存：{@link #buildRows()} 每次都重建一份（还要遍历全部女仆 + 排序），
     * 而 {@link PhoneList} 一帧里会问 {@code items()} 好几次；更要紧的是
     * {@code mouseClicked} 先 {@code indexAt(...)} 再 {@code items().get(index)}，
     * 两次之间列表若变了就会越界。
     */
    private static final String PLAYER_GROUP = "\u0000players";
    private static final String STRANGER_GROUP = "\u0000strangers";
    private List<Row> rows = List.of();
    /** 已收起的分组（其余默认展开） */
    private final Set<String> collapsedGroups = new HashSet<>();
    private final Set<String> searchCollapsed = new HashSet<>();

    private final ModernInbox inbox = new ModernInbox();

    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernInbox.paper() : super.pageBackground();
    }

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!ChatPage.modern()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        ModernInbox.header(g, x, y, w, topBarHeight(), PhoneText.tr("gui.huhutalk.contacts.title"), false);
    }

    private final PhoneList<Row> list = new PhoneList<>() {
        @Override
        protected List<Row> items() {
            return rows;
        }

        @Override
        protected int itemHeight() {
            return itemH();
        }

        /** 混排行高：分组标题一行、女仆条目一行。 */
        @Override
        protected int itemHeight(int index) {
            return isHeader(index) ? PhoneText.px(GROUP_HEADER_H) : itemH();
        }

        /** 分隔线由条目自己画（左右内缩），这里一律不画。 */
        @Override
        protected int separatorColor() {
            return 0;
        }

        @Override
        protected void renderItem(GuiGraphics g, int index, Row row,
                                  int x, int y, int w, int h, boolean hovered) {
            if (row.player() != null) {
                renderPlayerItem(g, x, y, w, row.player());
            } else if (row.header()) {
                renderGroupHeader(g, x, y, w, row.group());
            } else {
                renderMaidItem(g, x, y, w, row.maid());
            }
        }

        @Override
        protected void onItemClick(int index, Row row) {
            if (row.player() != null) {
                PhoneOverlay.pushPage(new ContactInfoPage(SpaceSubject.player(row.player().id()), row.player().name()));
                return;
            }
            if (row.group() == null && row.maid() == null) return;
            if (row.header()) {
                // 点击分组标题栏：展开/收起
                Set<String> collapsed = inbox.filtering() ? searchCollapsed : collapsedGroups;
                if (!collapsed.remove(row.group())) {
                    collapsed.add(row.group());
                }
                refreshRows(); // 行数变了，必须重建（并让行高前缀和失效）
                return;
            }
            if (MaidModPresence.isLoaded()) {
                PhoneOverlay.pushPage(new ContactInfoPage(SpaceSubject.maid(row.maid().stableId()), row.maid().name()));
            }
        }
    };

    public ContactListPage() {
        if (MaidModPresence.isLoaded()) {
            PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        }
    }

    @Override
    public void onOpen() {
        if (!MaidModPresence.isLoaded()) {
            return;
        }
        PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        // 为未加载头像的女仆触发拍照，保证条目头像能显示（与消息列表页一致）
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            triggerCaptureIfNeeded(info.stableId());
        }
    }

    private static void triggerCaptureIfNeeded(String stableId) {
        if (!MaidModPresence.isLoaded()) {
            return;
        }
        if (MaidAvatarManager.hasAvatar(stableId) || MaidAvatarManager.isCapturing(stableId)) {
            return;
        }
        MaidAvatarManager.captureIfLoaded(stableId);
    }

    // ==================== 骨架钩子 ====================

    /** 顶栏左上是「玩家头颅 + ID + 联系人」，不是居中标题，所以标题留空。 */
    @Override
    protected String title() {
        return "";
    }

    /** 顶层 tab 页没有「返回上一页」这回事（切 tab 由底部导航负责）。 */
    @Override
    protected boolean showBackButton() {
        return false;
    }

    /** 顶栏显式锁成品牌色，与聊天 / 消息 / 设置是同一台手机。 */
    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    /** 底部导航是悬浮层，内容滚到底时最后一行会被盖住 —— 留一段可滚动余量。 */
    @Override
    protected int bottomInset() {
        return PhoneOverlay.getBottomNavHeight() + PhoneText.px(SCROLL_PAD_PX);
    }

    // ==================== 顶栏：玩家头颅 + ID + 联系人 ====================

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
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
        int color = colors().topBarText();
        int x = PlayerHeader.render(g, baseX, baseY, barH, textY, color);
        PhoneText.draw(g, font(), PhoneText.tr("gui.huhutalk.contacts.title"),
                x + PhoneText.px(6), textY, color, PhoneText.scale(1.0f));
    }

    // ==================== 列表 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        refreshRows();

        if (ChatPage.modern()) inbox.search(g, originX, originY, w, h, rows.isEmpty());
        if (rows.isEmpty()) {
            if (inbox.filtering()) return;
            PhoneText.drawCenteredIn(g, font(), PhoneText.tr("gui.huhutalk.contacts.empty"), originX, originY, w, h,
                    colors().textSecondary(), PhoneText.scale(1.0f));
            return;
        }
        int offset = ChatPage.modern() ? ModernInbox.searchHeight() : 0;
        list.setViewport(0, offset, w, h - offset);
        list.render(g, originX, originY);
    }

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        refreshRows();
        if (ChatPage.modern() && inbox.click(localX, localY, width(), button, action)) return true;
        return list.mouseClicked(localX, localY, button, action);
    }

    @Override
    public boolean mouseScrolled(double relX, double relY, double scrollDelta) {
        if (relY < contentTop() + (ChatPage.modern() ? ModernInbox.searchHeight() : 0)) {
            return false; // 顶栏不滚
        }
        return list.mouseScrolled(scrollDelta);
    }

    // ==================== 行渲染 ====================

    private boolean isHeader(int index) {
        return index >= 0 && index < rows.size() && rows.get(index).header();
    }

    /** 分组标题行：底色与页面一致（不额外填充）、灰字 0.75x、右侧展开/收起三角箭头 */
    private void renderGroupHeader(GuiGraphics g, int x, int y, int w, String group) {
        Font font = font();
        int headerH = PhoneText.px(GROUP_HEADER_H);
        float groupScale = PhoneText.scale(GROUP_SCALE);
        // ⚠ 显示用译文；group 本身是稳定分组标识，收起状态与排序都用它
        String shown = PLAYER_GROUP.equals(group) ? PhoneText.tr("gui.huhutalk.contacts.players_group")
                : STRANGER_GROUP.equals(group) ? PhoneText.tr("gui.huhutalk.contacts.strangers_group") : MaidGroupHelper.displayGroup(group);
        if (ChatPage.modern()) {
            g.fill(x, y, x+w, y+headerH, 0xFFF8F2F6);
            ModernInbox.line(g, shown, x+PhoneText.px(9), y+headerH/2, w-PhoneText.px(34), .85f, ModernInbox.rose());
            boolean closed = (inbox.filtering() ? searchCollapsed : collapsedGroups).contains(group);
            ModernInbox.icon(g, closed ? 15 : 14, x+w-PhoneText.px(13), y+headerH/2, PhoneText.px(11),
                    ModernInbox.rose(), closed ? ">" : "v");
            return;
        }
        PhoneText.draw(g, font, shown,
                x + PhoneText.px(10),
                y + (headerH - PhoneText.height(font, groupScale)) / 2f,
                GROUP_TITLE_COLOR, groupScale);

        String arrow = collapsedGroups.contains(group) ? "▸" : "▾";
        float scale = PhoneText.scale(1.0f);
        PhoneText.draw(g, font, arrow,
                x + w - PhoneText.width(font, arrow, scale) - PhoneText.px(10),
                y + (headerH - PhoneText.height(font, scale)) / 2f + 1,
                GROUP_TITLE_COLOR, scale);
    }

    /** 女仆条目：左侧头像(照片)，右侧两行（名称 / 在线+工作状态），最右好感度心形 */
    private void renderMaidItem(GuiGraphics g, int x, int y, int w,
                                S2CMaidListPacket.MaidDisplayInfo info) {
        Font font = font();
        int entryH = itemH();
        int avatar = avatarSize();
        int avatarX = x + PhoneText.px(10);
        int avatarY = y + (entryH - avatar) / 2;

        ResourceLocation tex = MaidModPresence.isLoaded() ? MaidAvatarManager.getOrLoadTexture(info.stableId()) : null;
        if (ChatPage.modern()) {
            if (tex != null) {
                int[] dims = MaidAvatarManager.getTextureSize(info.stableId());
                ModernInbox.round(g, avatarX, avatarY, avatar, () -> PhoneImages.draw(g, tex, avatarX, avatarY,
                        avatar, avatar, dims == null ? avatar : dims[0], dims == null ? avatar : dims[1]));
            } else {
                ModernInbox.initial(g, avatarX, avatarY, avatar, info.name());
            }
        } else if (tex != null) {
            int[] d = MaidAvatarManager.getTextureSize(info.stableId());
            PhoneImages.draw(g, tex, avatarX, avatarY, avatar, avatar,
                    d != null ? d[0] : avatar, d != null ? d[1] : avatar);
        } else {
            g.fill(avatarX, avatarY, avatarX + avatar, avatarY + avatar, AVATAR_COLOR);
        }

        // SOS 角标：头像右上角小方块
        if (SosBindCache.isBound(info.stableId())) {
            int badge = Math.max(2, Math.round(avatar * SOS_BADGE_RATIO));
            g.fill(avatarX + avatar - badge, avatarY, avatarX + avatar, avatarY + badge, SOS_BADGE);
        }

        // 右侧两行（整体垂直居中）
        int centerY = y + entryH / 2;
        int favSize = favoriteSize(font);
        int favX = x + w - PhoneText.px(10) - favSize;
        int favY = centerY - favSize / 2;
        PhoneImages.draw(g, HEART_TEX, favX, favY, favSize, favSize, HEART_TEX_SIZE, HEART_TEX_SIZE);
        PhoneText.drawCenteredIn(g, font, String.valueOf(info.favorabilityLevel()),
                favX, favY, favSize, favSize, 0xFFFFFFFF, PhoneText.scale(FAV_SCALE));

        // 名称与下行共用好感度左侧的可用宽度；名称过长必须截断，否则会盖住心形。
        // 沿用聊天标题的 PhoneText.truncate：零/负宽度返回空串，不画溢出的省略号。
        String status = statusText(info.status());
        String work = MaidStatusCache.get(info.stableId());
        renderContactLabels(g, x, y, w, info.name(), work.isEmpty() ? status : status + " · " + work);
    }

    // ==================== 数据 ====================

    /** 头像边长 = 名称(1.2x) + 状态(0.7x) 文字高度之和（随倍率缩放） */
    private static int avatarSize() {
        if (ChatPage.modern()) return ModernInbox.avatar();
        Font font = Minecraft.getInstance().font;
        return (int) (font.lineHeight * (PhoneText.scale(NAME_SCALE) + PhoneText.scale(STATUS_SCALE)));
    }

    /** 女仆条目行高度 = 头像高度 + 上下留白 */
    private static int itemH() {
        return avatarSize() + PhoneText.px(12);
    }

    private void refreshRows() {
        if (inbox.update(ChatPage.modern())) {
            list.setScrollOffset(0);
            searchCollapsed.clear();
        }
        rows = buildRows();
        if (inbox.filtering()) {
            List<Row> matches = new ArrayList<>();
            Row header = null;
            for (Row row : rows) {
                if (row.header()) {
                    header = row;
                    continue;
                }
                boolean hit = row.player() != null ? inbox.matches(row.player().name())
                        || inbox.matches(NotificationManager.playerDisplayName(row.player().id(), row.player().name()))
                        : inbox.matches(row.maid().name());
                if (!hit) continue;
                if (header != null) {
                    matches.add(header);
                    header = null;
                }
                if (!matches.isEmpty() && matches.getLast().header() && searchCollapsed.contains(matches.getLast().group())) continue;
                matches.add(row);
            }
            rows = matches;
        }
        list.invalidateLayout(); // 行高与行数都可能变了
    }

    /** 将全量女仆列表按分组聚合成行序列；已收起的分组只保留标题行 */
    private List<Row> buildRows() {
        List<Row> out = new ArrayList<>();
        var mc = Minecraft.getInstance();
        Map<UUID, String> online = new LinkedHashMap<>();
        if (mc.getConnection() != null && mc.player != null) {
            for (var info : mc.getConnection().getOnlinePlayers()) {
                var profile = info.getProfile();
                if (!profile.getId().equals(mc.player.getUUID())) online.put(profile.getId(), profile.getName());
            }
        }
        List<Entry> history = new ArrayList<>();
        for (var conversation : PlayerConversationClient.conversations()) {
            if (!PlayerConversationClient.hasInteraction(conversation.peer())) continue;
            String name = online.getOrDefault(conversation.peer(), conversation.name());
            if (name == null || name.isEmpty()) name = conversation.peer().toString();
            history.add(new Entry(conversation.peer(), name));
        }
        history.sort(Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        out.add(new Row(true, PLAYER_GROUP, null, null));
        if ((inbox.filtering() || !collapsedGroups.contains(PLAYER_GROUP))) {
            for (Entry player : history) out.add(new Row(false, null, null, player));
        }
        out.add(new Row(true, STRANGER_GROUP, null, null));
        if (PlayerConversationClient.discoveryComplete() && (inbox.filtering() || !collapsedGroups.contains(STRANGER_GROUP))) {
            online.entrySet().stream().filter(e -> !PlayerConversationClient.hasInteraction(e.getKey()))
                    .sorted(Map.Entry.comparingByValue(String.CASE_INSENSITIVE_ORDER))
                    .forEach(e -> out.add(new Row(false, null, null, new Entry(e.getKey(), e.getValue()))));
        }
        if (!MaidModPresence.isLoaded()) return out;
        Map<String, List<S2CMaidListPacket.MaidDisplayInfo>> groups = new LinkedHashMap<>();
        for (String g : HuhuTalkClientSettings.getCustomGroupNames()) {
            groups.computeIfAbsent(g, k -> new ArrayList<>());
        }
        for (S2CMaidListPacket.MaidDisplayInfo info : MaidListCache.getList()) {
            String group = MaidGroupHelper.resolveGroup(info.stableId(), info.status());
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(info);
        }
        List<String> names = new ArrayList<>(groups.keySet());
        names.sort(Comparator.comparingInt(MaidGroupHelper::groupSortIndex));

        for (String group : names) {
            out.add(new Row(true, group, null, null));
            if ((inbox.filtering() || !collapsedGroups.contains(group))) {
                for (S2CMaidListPacket.MaidDisplayInfo info : groups.get(group)) {
                    out.add(new Row(false, null, info, null));
                }
            }
        }
        return out;
    }

    private void renderPlayerItem(GuiGraphics g, int x, int y, int w, Entry player) {
        int avatar = avatarSize(), ax = x + PhoneText.px(10), ay = y + (itemH() - avatar) / 2;
        if (ChatPage.modern()) ModernInbox.round(g, ax, ay, avatar, () -> PhoneImages.drawPlayerHead(g, player.id(), ax, ay, avatar));
        else PhoneImages.drawPlayerHead(g, player.id(), ax, ay, avatar);
        var connection = Minecraft.getInstance().getConnection();
        String status = PhoneText.tr(connection != null && connection.getPlayerInfo(player.id()) != null
                ? "gui.huhutalk.maid_status.online" : "gui.huhutalk.maid_status.offline");
        renderContactLabels(g, x, y, w, NotificationManager.playerDisplayName(player.id(), player.name()), status);
    }

    private static int favoriteSize(Font font) {
        return (int) (font.lineHeight * PhoneText.scale(FAV_BOX_SCALE));
    }

    private void renderContactLabels(GuiGraphics g, int x, int y, int w, String name, String status) {
        Font font = font();
        int height = itemH();
        int left = PhoneText.px(10) + avatarSize() + PhoneText.px(8);
        int reserved = favoriteSize(font) + PhoneText.px(10) + PhoneText.px(6);
        int maxW = Math.max(0, w - left - reserved);
        if (ChatPage.modern()) {
            ModernInbox.line(g, name, x+left, y+height/2-PhoneText.px(6), maxW, 1.04f, ModernInbox.ink());
            ModernInbox.line(g, status, x+left, y+height/2+PhoneText.px(6), maxW, .82f, ModernInbox.muted());
            ModernInbox.row(g, x, y, w, height, false);
            return;
        }
        float nameScale = PhoneText.scale(NAME_SCALE);
        float statusScale = PhoneText.scale(STATUS_SCALE);
        int nameH = PhoneText.height(font, nameScale);
        int statusH = PhoneText.height(font, statusScale);
        int nameY = y + height / 2 - (nameH + statusH) / 2;
        PhoneText.draw(g, font, PhoneText.truncate(font, name, maxW, nameScale), x + left, nameY, TEXT_COLOR, nameScale);
        PhoneText.draw(g, font, PhoneText.truncate(font, status, maxW, statusScale), x + left, nameY + nameH + 1, TEXT_SUB, statusScale);
        g.fill(x + PhoneText.px(10), y + height - 1, x + w - PhoneText.px(10), y + height, SEPARATOR);
    }

    static String statusText(MaidStatus status) {
        if (status == null) {
            return PhoneText.tr("gui.huhutalk.maid_status.offline");
        }
        return switch (status) {
            case ONLINE -> PhoneText.tr("gui.huhutalk.maid_status.online");
            case OFFLINE -> PhoneText.tr("gui.huhutalk.maid_status.offline");
            case DEAD -> PhoneText.tr("gui.huhutalk.maid_status.dead");
            case SHUTDOWN -> PhoneText.tr("gui.huhutalk.maid_status.shutdown");
            case IN_CHARM -> PhoneText.tr("gui.huhutalk.maid_status.in_charm");
        };
    }
}
