package com.huhutalk.phone.pages;

import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.common.vision.VisionProvider;
import com.huhutalk.common.vision.VisionProviders;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.theme.ColorScheme;
import net.minecraft.client.gui.Font;

/** 桌面设置入口及自主群聊设置，使用共享分区布局。 */
public class SettingsAppPage extends PhonePage {
    private static final int ROW_H = 32;
    private static final int CARD_PAD = 10;
    private static final int CARD_PAD_V = 6;
    private static final float GROUP_SCALE = 0.75f;
    private static final int TOP_PAD = 8;
    private static final int TITLE_GAP = 3;
    private static final int SECTION_GAP = 5;
    private static final int BOTTOM_PAD = 12;

    private record Entry(String labelKey, Supplier<String> value, Runnable open,
                         java.util.function.BooleanSupplier enabled) {
        Entry(String labelKey, Supplier<String> value, Runnable open) {
            this(labelKey, value, open, () -> true);
        }
    }

    /** 一个分组：一个标题键 + 一张卡片（若干行）。 */
    private record Section(String titleKey, List<Entry> entries) {
    }

    /**
     * 全部分组。<b>扩展点</b>：要加条目就在这里加一行。
     */
    private static final List<Section> SECTIONS = List.of(
            new Section("gui.huhutalk.space.privacy.section", List.of(
                    new Entry(SpacePrivacySettingsPage.TITLE_KEY, () -> "", SpacePrivacySettingsPage::open))),
            new Section("gui.huhutalk.settings.section.ai", List.of(
                    new Entry("gui.huhutalk.settings.autonomous", () -> "", () -> PhoneOverlay.pushPage(new SettingsAppPage(true))),
                    new Entry("gui.huhutalk.settings.vision_model",
                            SettingsAppPage::visionSummary,
                            () -> PhoneOverlay.pushPage(new VisionModelSettingsPage()), MaidModPresence::isLoaded),
                    new Entry("gui.huhutalk.settings.voice_platform",
                            () -> PhoneText.tr("gui.huhutalk.settings.voice_platform.summary"),
                            () -> PhoneOverlay.pushPage(new VoicePlatformSettingsPage())))),
            new Section("gui.huhutalk.settings.section.display_render", List.of(
                    new Entry("gui.huhutalk.settings.display_render",
                            HuhuTalkClientSettings::getPhoneAspect,
                            () -> PhoneOverlay.pushPage(new DisplayRenderSettingsPage())))),
            new Section("gui.huhutalk.settings.section.desktop", List.of(
                    new Entry("gui.huhutalk.settings.desktop_icons",
                            SettingsAppPage::desktopSummary,
                            () -> PhoneOverlay.pushPage(new DesktopIconPage())))),
            new Section(SocialSettingsPage.TITLE_KEY, List.of())
    ).stream().filter(section -> !section.entries().isEmpty()).toList();

    // Protocol support belongs to the current server, never cache it across connections.
    private final boolean autonomous;

    private static List<Entry> socialEntries() {
        var entries = new ArrayList<Entry>();
        if (!AutonomyClient.supportsUnified()) entries.add(new Entry("gui.huhutalk.autonomy.rhythmTitle",
                () -> AutonomyClient.available() ? "" : AutonomyPage.tr("unavailableForge"),
                () -> AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD),
                AutonomyClient::available));
        entries.add(new Entry(SocialSettingsPage.WORLD_TITLE, () -> "",
                () -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.WORLD))));
        entries.add(new Entry(SpaceParticipationSettingsPage.TITLE_KEY, () -> "", SpaceParticipationSettingsPage::open));
        entries.add(new Entry("gui.huhutalk.settings.autonomous.group", () -> "", GroupChatPage::openSchedulingPicker));
        if (MaidModPresence.isLoaded()) entries.add(new Entry("gui.huhutalk.settings.autonomous.personal", () -> "", () -> GroupDialoguePaymentPage.open(null)));
        entries.add(new Entry(SocialSettingsPage.OWNER_TITLE, () -> "",
                () -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.OWNER))));
        if (MaidModPresence.isLoaded()) {
            entries.add(new Entry(MaidSocialSettingsPickerPage.TITLE_KEY, () -> "",
                    () -> PhoneOverlay.pushPage(new MaidSocialSettingsPickerPage())));
        }
        return entries;
    }

    public SettingsAppPage() {
        this(false);
    }

    private SettingsAppPage(boolean autonomous) {
        this.autonomous = autonomous;
        this.sections = autonomous
                ? List.of(new Section("gui.huhutalk.settings.section.ai", socialEntries())) : SECTIONS;
    }

    private final List<Section> sections;
    private List<SpaceSettingsLayout.Group> shortcuts = List.of();

    @Override public void onOpen() {
        if (!autonomous) shortcuts = SettingsGuidePage.home();
    }

    private SpaceSettingsLayout.Layout guideLayout() {
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), shortcuts);
    }

    /** 右侧摘要：当前识图走的平台 + 模型。 */
    private static String visionSummary() {
        String siteId = HuhuTalkClientSettings.getVisionSiteId();
        VisionProvider p = VisionProviders.byId(siteId);
        String name = PhoneText.visionProviderName(siteId,
                p != null ? p.displayName() : siteId);
        String model = HuhuTalkClientSettings.getEffectiveVisionModel();
        return model.isBlank() ? name : name + " · " + model;
    }

    /** 右侧摘要：桌面已占用几格（9 是槽位总数，与手机长宽比无关）。 */
    private static String desktopSummary() {
        return PhoneText.tr("gui.huhutalk.settings.desktop.summary",
                MainPage.desktopUsedCount(), MainPage.desktopSlotCount());
    }

    @Override
    protected String title() {
        return PhoneText.tr(autonomous ? "gui.huhutalk.settings.autonomous" : "gui.huhutalk.settings.title");
    }

    /**
     * 列表/设置形态的页面用略深一档的底色（与公开文档里给设置类页面的建议一致）。
     * 顶栏<b>显式锁成品牌色</b>，这样以后新增配色方案时，本页与聊天/消息/老设置页仍是一台手机。
     */
    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }

    private static int titleH(Font font) {
        return PhoneText.height(font, PhoneText.scale(GROUP_SCALE));
    }

    /** 一行的高度（像素）。 */
    private static int rowH() {
        return PhoneText.px(ROW_H);
    }

    /** 一张卡片的高度（像素）。 */
    private static int cardHeight(Section s) {
        return PhoneText.px(CARD_PAD_V) * 2 + s.entries().size() * rowH();
    }

    /** 每帧的布局结果。渲染与命中都调 {@link #layout(Font)} 拿它。 */
    private static final class Layout {
        /** 各分组标题的 y（逻辑坐标） */
        final List<Integer> titleYs = new ArrayList<>();
        /** 各分组卡片：{y, h}（逻辑坐标） */
        final List<int[]> cards = new ArrayList<>();
        /** 内容总高（逻辑像素） */
        int totalH;
    }

    private Layout layout(Font font) {
        Layout out = new Layout();
        int y = PhoneText.px(TOP_PAD) + (shortcuts.isEmpty() ? 0 : guideLayout().totalHeight());
        for (Section s : sections) {
            out.titleYs.add(y);
            y += titleH(font) + PhoneText.px(TITLE_GAP);
            int h = cardHeight(s);
            out.cards.add(new int[]{y, h});
            y += h + PhoneText.px(SECTION_GAP);
        }
        // 末尾那个 SECTION_GAP 是"卡片底 → 下一个标题"的间距，最后一张卡片后面不该留
        out.totalH = Math.max(0, y - PhoneText.px(SECTION_GAP) + PhoneText.px(BOTTOM_PAD));
        return out;
    }

    /** 第 {@code section} 组第 {@code index} 行的 y（逻辑坐标）。 */
    private static int rowY(Layout L, int section, int index) {
        return L.cards.get(section)[0] + PhoneText.px(CARD_PAD_V) + index * rowH();
    }

    @Override
    protected int contentHeight() {
        return layout(font()).totalH;
    }

    // ==================== 渲染 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        if (!shortcuts.isEmpty()) SpaceSettingsLayout.render(g,font(),guideLayout(),originX,originY,colors());
        Font font = font();
        ColorScheme c = colors();
        Layout L = layout(font);
        int cardX = originX + PhoneText.px(CARD_PAD);
        int cardW = w - PhoneText.px(CARD_PAD) * 2;
        int rowH = rowH();

        for (int si = 0; si < sections.size(); si++) {
            Section s = sections.get(si);
            PhoneText.draw(g, font, PhoneText.tr(s.titleKey()), originX + PhoneText.px(CARD_PAD + 2),
                    originY + scrollY(L.titleYs.get(si)), ChatPage.modern() ? ModernInbox.rose() : c.textMuted(), PhoneText.scale(GROUP_SCALE));

            int[] card = L.cards.get(si);
            int top = originY + scrollY(card[0]);
            if (ChatPage.modern()) ModernProfile.card(g, cardX, top, cardW, card[1]);
            else PhoneShapes.fillRoundedRect(g, cardX, top, cardW, card[1], PhoneText.px(8), c.cardBg());

            for (int i = 0; i < s.entries().size(); i++) {
                Entry e = s.entries().get(i);
                int ry = originY + scrollY(rowY(L, si, i));
                if (i > 0) {
                    g.fill(cardX + PhoneText.px(8), ry, cardX + cardW - PhoneText.px(8), ry + 1, ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF1E8ED) : c.divider());
                }
                // 左标题 / 右当前值 + 「›」。这里一次算清两列宽度：
                // 先用当前语言的**实际**译文量出各自需要多宽，再按"值优先、标题让位"分配，
                // 保证英文长标题与值不会互相压字。渲染与测量用的是同一份译文（同一次 tr()）。
                float ts = PhoneText.scale(1.0f);
                String label = PhoneText.tr(e.labelKey());
                boolean enabled = e.enabled().getAsBoolean();
                String value = !enabled && e.labelKey().equals("gui.huhutalk.settings.vision_model")
                        ? SettingsGuide.tr("needmaid") : e.value().get();
                int labelPad = PhoneText.px(12);
                int rightPad = PhoneText.px(12);
                int colGap = PhoneText.px(6);
                int chevronW = ChatPage.modern() ? PhoneText.px(11) : PhoneText.width(font, "›", ts);
                int valueRight = cardW - rightPad - chevronW - PhoneText.px(4);
                int columns = Math.max(0, valueRight - labelPad);
                // 值最多占 45% 宽度；若值本身很短，就只预留它实际需要的宽度，把空间让给标题
                int valueWant = Math.min(PhoneText.width(font, value, ts), columns * 45 / 100);
                int labelMax = Math.min(Math.max(0, columns - colGap - valueWant),
                        PhoneText.width(font, label, ts));
                int valueMax = Math.max(0, columns - colGap - labelMax);
                PhoneText.drawLeftIn(g, font, label, cardX, ry, labelPad + labelMax + PhoneText.px(4), rowH,
                        labelPad, enabled ? c.textPrimary() : c.textMuted(), ts);
                String shown = PhoneText.truncate(font, value, valueMax, ts);
                int vw = PhoneText.width(font, shown, ts);
                int textY = ry + (rowH - PhoneText.height(font, ts)) / 2;
                PhoneText.draw(g, font, shown, cardX + valueRight - vw, textY, ChatPage.modern() ? ModernInbox.muted() : c.textSecondary(), ts);
                if (!enabled) continue;
                if (ChatPage.modern()) ModernInbox.icon(g, 15, cardX + cardW - rightPad,
                        ry + rowH / 2, PhoneText.px(11), ModernInbox.rose(), "›");
                else PhoneText.draw(g, font, "›", cardX + cardW - rightPad - chevronW, textY, c.textMuted(), ts);
            }
        }
    }

    // ==================== 交互 ====================

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        if (localY < 0 || localY >= contentViewHeight()) return false;
        if (!shortcuts.isEmpty()) for (var row : guideLayout().rows()) {
            if (row.action() != null && row.hit(localX,localY)) {
                row.action().run();
                return true;
            }
        }
        Layout L = layout(font());
        int cardX = PhoneText.px(CARD_PAD);
        int cardW = width() - PhoneText.px(CARD_PAD) * 2;
        int rowH = rowH();
        int logical = logicalY(localY);
        for (int si = 0; si < sections.size(); si++) {
            List<Entry> entries = sections.get(si).entries();
            for (int i = 0; i < entries.size(); i++) {
                if (hit(cardX, rowY(L, si, i), cardW, rowH, localX, logical)) {
                    if (entries.get(i).enabled().getAsBoolean()) entries.get(i).open().run();
                    return true;
                }
            }
        }
        return false;
    }
}
