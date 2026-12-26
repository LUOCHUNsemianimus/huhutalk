package com.huhutalk.phone.pages;

import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.network.C2SPotionRescueSettingPacket;
import com.huhutalk.network.C2SRemoteSupplyReplySettingPacket;
import com.huhutalk.network.C2SSOSPacket;
import com.huhutalk.phone.CursorThemes;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import com.huhutalk.network.transport.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局设置页（底部导航「设置」tab）。
 * <p>
 * 顶栏 #de7e7e、标题「HuhuTalk设置」左对齐；设置项为圆角卡片。
 * SOS 紧急呼叫胶囊置于页面顶部首位。
 * 分组：消息 / 救援 / 动画 / 配色 / 显示。</p>
 *
 * <h2>改用公开骨架（批次 2）</h2>
 * 旧实现 724 行，其中<b>真正的设置内容只有 16 行</b>，其余全是每个页面各抄一遍的样板：
 * 手绘顶栏与 SOS 胶囊、手写 {@code navH()} / {@code rowH()} / {@code textH} / {@code contH} /
 * {@code btnW}、手写 {@code drawScaledText} / {@code truncateUi}、
 * 手写开关（圆角胶囊 + 圆点）、手写滑块（轨道 + 把手）、手写 stepper（▲▼ + 命中）、
 * 手写裁剪配对、以及<b>渲染与命中各算一遍</b>的每一个行坐标
 * （{@code Layout} 里 5 个分组 × 每行的 y，在 {@code mouseClicked} 里靠
 * {@code hit(relX, ly, rectX, L.xxxRow[i], rectW, rowH())} 再写一遍）。
 * <p>
 * 现在：
 * <ul>
 *   <li>顶栏 / 底色 / 滚动 / 裁剪 / 主题取色 → {@link PhonePage}；</li>
 *   <li>每一行「标签 + 右侧控件」→ {@link PhoneRow}
 *       （行高、控件矩形、命中都是同一份计算的产物）；</li>
 *   <li>开关 → {@link PhoneSwitch}、增减 → {@link PhoneStepper}、滑块 → {@link PhoneSlider}；</li>
 *   <li>「切换 / 选壳」小胶囊 → 本文件内的 {@link CapsuleButton}（一个 {@link PhoneWidget}）。</li>
 * </ul>
 * <b>两个 {@code dragging} 布尔量消失了</b>：谁在被拖动由 {@link PhoneRow} 代管，
 * 落盘时机由 {@code PhoneSlider#onCommit} 承担。
 *
 * <h2>与旧实现的差异（刻意接受）</h2>
 * <ul>
 *   <li>页面底色 / 分组标题色 / 分隔线色改走主题色板（略有色差）；</li>
 *   <li>每字耗时 / 单句上限改用 <b>离散档位</b>（50ms / 100ms 一档，上限 3000 / 10000ms），
 *       旧实现是无限 +50 —— 档位表必须有上界，而默认值 500 / 2400 都落在网格上；</li>
 *   <li>显示类的屏幕比例 / 屏幕大小 / 字体倍率 / 屏幕亮度已迁到「设置」App 的
 *       {@link DisplayRenderSettingsPage}，本页显示分组只保留 HuhuTalk 图标风格。</li>
 * </ul>
 */
public class SettingsPage extends PhonePage {

    // ==================== 常量（基准像素，随全局字体倍率缩放） ====================

    /** 卡片左右边距 */
    private static final int CARD_PAD = 10;
    private static final int ROW_PAD = 12;
    private static final int ROW_H = 28;
    private final java.util.Map<PhoneRow, Runnable> modernRowLayout = new java.util.IdentityHashMap<>();
    /** 分组标题的左边距 */
    private static final int TITLE_PAD = 12;
    /** 卡片圆角 */
    private static final int CARD_R = 8;
    /** 内容区顶部留白 */
    private static final int TOP_PAD = 8;
    /** SOS 胶囊高度 */
    private static final int SOS_H = 26;
    /** 分组标题 → 卡片顶 */
    private static final int TITLE_GAP = 6;
    /** 卡片底 → 下一个分组标题 */
    private static final int SECTION_GAP = 10;
    /** 卡片内分隔线距卡片左右边（与内容留白对齐） */
    private static final int DIVIDER_PAD = 8;
    /** 分组标题缩放 */
    private static final float GROUP_SCALE = 0.75f;
    /** 滚动速度：1 单位滚轮 = 多少逻辑像素（保持旧实现的值） */
    static final int SCROLL_SPEED = 20;
    /** 底部留白：让最后一行能滑出悬浮的底部导航胶囊 */
    private static final int BOTTOM_PAD = 30;

    /** 顶栏标题键（左对齐，见 {@link #renderTopBarExtras}）；渲染时解析，切语言下一帧生效 */
    private static final String TITLE_KEY = "gui.huhutalk.phone_settings.title";

    /** 每字耗时档位：50ms 起、50ms 一档。上限只为给 stepper 一个有限档位表，远超实用范围 */
    private static final double[] CHAR_TYPING_STEPS = range(50, 3000, 50);
    /** 单句上限档位：100ms 起、100ms 一档 */
    private static final double[] MAX_TYPING_STEPS = range(100, 10000, 100);

    /** 生成等差数列，供 {@code PhoneStepper#steps} 使用。 */
    private static double[] range(double min, double max, double step) {
        int count = Math.max(1, (int) Math.floor((max - min) / step) + 1);
        double[] out = new double[count];
        for (int i = 0; i < count; i++) {
            out[i] = min + i * step;
        }
        return out;
    }

    // ==================== 控件 ====================
    //
    // 控件持有自己的状态，所以必须每页只建一次（字段级），不能每帧新建 —— 否则
    // 拖动中的捕获、stepper 的档位下标都会每帧丢失。

    private final PhoneSwitch dndSwitch = new PhoneSwitch();
    private final PhoneSwitch whisperSwitch = new PhoneSwitch();
    private final PhoneSwitch immersiveSwitch = new PhoneSwitch();
    private final PhoneSwitch potionRescueSwitch = new PhoneSwitch();
    private final PhoneSwitch supplyReplySwitch = new PhoneSwitch();
    private final PhoneSwitch messageAnimSwitch = new PhoneSwitch();
    private final PhoneSwitch uiAnimSwitch = new PhoneSwitch();

    private final PhoneStepper charTypingStepper = new PhoneStepper();
    private final PhoneStepper maxTypingStepper = new PhoneStepper();
    private final PhoneDropdown videoFps = new PhoneDropdown();
    private final PhoneDropdown groupVideoFps = new PhoneDropdown();
    private final PhoneSwitch groupPerformance = new PhoneSwitch();
    private final PhoneSwitch groupRear = new PhoneSwitch();
    private final PhoneSwitch privatePlayerShaders = shaderSwitch(false, false);
    private final PhoneSwitch privateMaidShaders = shaderSwitch(false, true);
    private final PhoneSwitch groupPlayerShaders = shaderSwitch(true, false);
    private final PhoneSwitch groupMaidShaders = shaderSwitch(true, true);
    private static final int[] FPS_VALUES = {0, 60, 30, 15};

    /** 分组（标题 + 行）。构造时建好，之后每帧只重新 layout。 */
    private final List<Section> sections;
    private final boolean microphoneOnly;
    private final SettingsGuide focus;
    private boolean positioned;

    /** 一个分组：标题键 + 若干「标签 + 控件」行。 */
    private record Section(String titleKey, List<PhoneRow> rows) {
    }

    public SettingsPage() {
        this(false);
    }

    public static SettingsPage drawer() {
        return new SettingsPage() {
            @Override public boolean slidesFromLeft() { return true; }
            @Override protected String title() { return PhoneText.tr(TITLE_KEY); }
            @Override protected boolean showBackButton() { return true; }
            @Override protected int bottomInset() { return PhoneText.px(BOTTOM_PAD); }
            @Override protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {}
        };
    }

    SettingsPage(boolean microphoneOnly) {
        this(microphoneOnly, null);
    }

    SettingsPage(SettingsGuide focus) {
        this(false, focus);
    }

    private SettingsPage(boolean microphoneOnly, SettingsGuide focus) {
        this.focus = focus;
        this.microphoneOnly = microphoneOnly;
        buildWidgets();
        var allSections = buildSections();
        sections = microphoneOnly ? allSections.stream().filter(s -> s.titleKey().equals(MIC + "section")).toList()
                : allSections;
    }

    /**
     * 每次打开设置页都把两个服务端判定用的偏好同步一次。
     * <p>服务端只在会话内缓存它们（见 {@code RescueSettings} / {@code RemoteSupplySettings}），
     * 所以重连后必须重新告知；这里同时兜住"登录同步包因故没发出去"的极端情况 ——
     * 玩家只要开过设置页就一定同步过。
     */
    @Override
    public void onOpen() {
        if (focus != null && !positioned) {
            // Optional maid sections shift the indexes. Match by key so returning keeps the user's scroll.
            String target = switch (focus.section) {
                case 2 -> "gui.huhutalk.phone_settings.section.message";
                case 3 -> "gui.huhutalk.call.video.shaders";
                case 4 -> "gui.huhutalk.call.video.group_settings";
                case 5 -> MIC + "section";
                case 6 -> "gui.huhutalk.phone_settings.section.rescue";
                case 7 -> "gui.huhutalk.phone_settings.section.animation";
                case 8 -> "gui.huhutalk.phone_settings.section.theme";
                case 9 -> "gui.huhutalk.phone_settings.section.display";
                default -> "";
            };
            for (int i = 0; i < sections.size(); i++) {
                if (sections.get(i).titleKey().equals(target)) {
                    setScrollOffset(0);
                    setScrollOffset(layout().titleYs.get(i));
                    break;
                }
            }
            positioned = true;
        }
        if (microphoneOnly || focus != null) return;
        PacketDistributor.sendToServer(
                new C2SPotionRescueSettingPacket(HuhuTalkClientSettings.isPotionRescueEnabled()));
        PacketDistributor.sendToServer(
                new C2SRemoteSupplyReplySettingPacket(HuhuTalkClientSettings.isRemoteSupplyReplyEnabled()));
    }

    // ==================== 骨架钩子 ====================

    /**
     * 顶栏不写居中标题：本页是底部导航的顶层页，标题按内置页面惯例<b>左对齐</b>，
     * 所以交给 {@link #renderTopBarExtras} 画（骨架的 {@code title()} 是居中的）。
     */
    @Override
    protected String title() {
        return focus != null ? PhoneText.tr(TITLE_KEY) : microphoneOnly ? PhoneText.tr(MIC + "section") : "";
    }

    /** 顶层 tab 页没有「返回上一页」这回事（切 tab 由底部导航负责）。 */
    @Override
    protected boolean showBackButton() {
        return microphoneOnly || focus != null;
    }

    @Override
    protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList();
    }

    /**
     * 顶栏显式锁成品牌色：以后新增配色方案时，本页仍与聊天 / 消息 / 联系人是同一台手机
     * （旧实现硬编码 {@code 0xFFDE7E7E}）。
     */
    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    /** 底部导航是悬浮层，内容滚到底时最后一行会被盖住 —— 留一段可滚动余量。 */
    @Override
    protected int bottomInset() {
        return settingsBottomInset(microphoneOnly, microphoneOnly ? 0 : PhoneOverlay.getBottomNavHeight());
    }

    static int settingsBottomInset(boolean microphoneOnly, int bottomNavHeight) {
        return microphoneOnly ? 0 : bottomNavHeight + PhoneText.px(BOTTOM_PAD);
    }

    /** 保持旧实现的滚动速度。 */
    @Override
    protected double scrollSpeed() {
        return SCROLL_SPEED;
    }

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (showBackButton() && usesModernTopBar()) {
            int h = topBarHeight();
            ChatPage.drawModernNav(g, font(), x, y, w, h, "", "", 0, 0);
            ChatNavLayout nav = new ChatNavLayout(w, PhoneText.px(27), 0, false, false, 0);
            drawFittedTitle(g, title(), x + nav.titleLeft + 1, y, Math.max(1, nav.titleWidth() - 2),
                    h, ModernInbox.ink(), PhoneText.scale(1.12f));
        } else if (ChatPage.modern() && !slidesFromLeft() && !showBackButton()) {
            int h = topBarHeight();
            g.fill(x, y, x + w, y + h, ModernInbox.paper());
            g.fill(x, y + h - 1, x + w, y + h, ThemeManager.modern(0xFFF1E8ED));
            renderTopBarExtras(g, x, y, w, h, y + (h - topBarLineHeight()) / 2);
        } else super.renderTopBar(g, x, y, w);
    }

    @Override
    protected void renderTopBarExtras(GuiGraphics graphics, int baseX, int baseY, int w, int barH, int textY) {
        if (microphoneOnly || focus != null) return;
        int left = Math.min(10, PhoneText.px(10));
        drawFittedTitle(graphics, PhoneText.tr(TITLE_KEY), baseX + left, baseY, Math.max(1, w - 2 * left),
                barH, ChatPage.modern() ? ModernInbox.ink() : colors().topBarText(), baseTopBarTextScale());
    }

    private void drawFittedTitle(GuiGraphics g, String title, int x, int y, int width, int height,
                                 int color, float requestedScale) {
        Font font = font();
        float scale = SettingsLabelLayout.fitScale(font.width(title), width, requestedScale);
        PhoneText.draw(g, font, title, x, y + (height - PhoneText.height(font, scale)) / 2f, color, scale);
    }

    // ==================== 控件与分组构建 ====================

    private static final String MIC = "gui.huhutalk.call.microphone.";
    private final PhoneSwitch microphoneAuto = new PhoneSwitch();
    private final PhoneSlider microphoneThreshold = new PhoneSlider();
    private final PhoneSlider microphoneSilence = new PhoneSlider();

    private void buildWidgets() {
        videoFps.options(fpsOptions()).selected(fpsIndex(HuhuTalkClientSettings.getVideoCallFps()))
                .onChange(i -> HuhuTalkClientSettings.setVideoCallFps(FPS_VALUES[i]));
        groupVideoFps.options(fpsOptions()).selected(fpsIndex(HuhuTalkClientSettings.getGroupVideoCallFps()))
                .onChange(i -> HuhuTalkClientSettings.setGroupVideoCallFps(FPS_VALUES[i]));
        groupPerformance.on(HuhuTalkClientSettings.isGroupVideoBestPerformance()).onChange(HuhuTalkClientSettings::setGroupVideoBestPerformance);
        groupRear.on(HuhuTalkClientSettings.isGroupVideoDefaultRear()).onChange(HuhuTalkClientSettings::setGroupVideoDefaultRear);
        microphoneAuto.on(HuhuTalkClientSettings.groupMicrophone().automatic()).onChange(auto -> {
            var mic = HuhuTalkClientSettings.groupMicrophone();
            HuhuTalkClientSettings.setGroupMicrophone(new HuhuTalkClientSettings.GroupMicrophone(
                    auto, mic.thresholdDbfs(), mic.silenceMillis()));
        });
        microphoneThreshold.onCommit(value -> {
            var mic = HuhuTalkClientSettings.groupMicrophone();
            HuhuTalkClientSettings.setGroupMicrophone(new HuhuTalkClientSettings.GroupMicrophone(
                    mic.automatic(), thresholdValue(), mic.silenceMillis()));
        });
        microphoneSilence.onCommit(value -> {
            var mic = HuhuTalkClientSettings.groupMicrophone();
            HuhuTalkClientSettings.setGroupMicrophone(new HuhuTalkClientSettings.GroupMicrophone(
                    mic.automatic(), mic.thresholdDbfs(), silenceValue()));
        });
        dndSwitch.on(HuhuTalkClientSettings.isDndEnabled())
                .onChange(HuhuTalkClientSettings::setDndEnabled);
        whisperSwitch.on(HuhuTalkClientSettings.isMaidWhisperEnabled())
                .onChange(HuhuTalkClientSettings::setMaidWhisperEnabled);
        immersiveSwitch.on(HuhuTalkClientSettings.isImmersiveChatEnabled())
                .onChange(HuhuTalkClientSettings::setImmersiveChatEnabled);

        // 救援的两个开关判定都在服务端（叙事注入 / 补给链路），所以拨动后必须立刻同步。
        // 药水复活开关只控制 AI 叙事，关闭后女仆仍会正常消耗药水把主人救回死亡点。
        potionRescueSwitch.on(HuhuTalkClientSettings.isPotionRescueEnabled())
                .onChange(v -> {
                    HuhuTalkClientSettings.setPotionRescueEnabled(v);
                    PacketDistributor.sendToServer(new C2SPotionRescueSettingPacket(v));
                });
        supplyReplySwitch.on(HuhuTalkClientSettings.isRemoteSupplyReplyEnabled())
                .onChange(v -> {
                    HuhuTalkClientSettings.setRemoteSupplyReplyEnabled(v);
                    PacketDistributor.sendToServer(new C2SRemoteSupplyReplySettingPacket(v));
                });

        messageAnimSwitch.on(HuhuTalkClientSettings.isMessageAnimationEnabled())
                .onChange(HuhuTalkClientSettings::setMessageAnimation);
        uiAnimSwitch.on(HuhuTalkClientSettings.isUiAnimationEnabled())
                .onChange(HuhuTalkClientSettings::setUiAnimation);

        charTypingStepper.steps(CHAR_TYPING_STEPS)
                .setValue(HuhuTalkClientSettings.getCharTypingMs())
                .onChange(v -> HuhuTalkClientSettings.setCharTypingMs(v.longValue()));
        maxTypingStepper.steps(MAX_TYPING_STEPS)
                .setValue(HuhuTalkClientSettings.getMaxTypingMs())
                .onChange(v -> HuhuTalkClientSettings.setMaxTypingMs(v.longValue()));
    }

    private List<Section> buildSections() {
        List<Section> out = new ArrayList<>();

        if (MaidModPresence.isLoaded()) out.add(new Section(GroupDialoguePaymentPage.PREFIX + "personal", List.of(
                row(GroupDialoguePaymentPage.PREFIX + "personal", new CapsuleButton(GroupDialoguePaymentPage.PREFIX + "open", () -> GroupDialoguePaymentPage.open(null))))));
        out.add(new Section("gui.huhutalk.space.privacy.section", List.of(
                row(SpacePrivacySettingsPage.TITLE_KEY, new CapsuleButton("gui.huhutalk.space.privacy.open", SpacePrivacySettingsPage::open)))));

        var messageRows = new ArrayList<PhoneRow>();
        messageRows.add(row("gui.huhutalk.phone_settings.row.dnd", dndSwitch)
                .adaptiveLabel(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.dnd_short")));
        if (MaidModPresence.isLoaded()) {
            messageRows.add(row("gui.huhutalk.phone_settings.row.whisper", whisperSwitch));
            messageRows.add(row("gui.huhutalk.phone_settings.row.immersive", immersiveSwitch));
        }
        messageRows.add(row(() -> PhoneText.tr("gui.huhutalk.call.video.setting", PhoneText.tr(videoQualityKey())),
                new CapsuleButton("gui.huhutalk.phone_settings.button.switch", SettingsPage::cycleVideoQuality))
                .adaptiveLabel(() -> PhoneText.tr("gui.huhutalk.call.video.setting_short", PhoneText.tr(videoQualityKey()))));
        messageRows.add(note("gui.huhutalk.call.video.rear_note"));
        messageRows.add(row("gui.huhutalk.call.video.fps", videoFps)
                .adaptiveLabel(() -> PhoneText.tr("gui.huhutalk.call.video.fps_short")));
        out.add(new Section("gui.huhutalk.phone_settings.section.message", messageRows));

        var shaderRows = new ArrayList<PhoneRow>();
        shaderRows.add(row("gui.huhutalk.call.video.shaders.private_player", privatePlayerShaders));
        if (MaidModPresence.isLoaded()) shaderRows.add(row("gui.huhutalk.call.video.shaders.private_maid", privateMaidShaders));
        shaderRows.add(row("gui.huhutalk.call.video.shaders.group_player", groupPlayerShaders));
        if (MaidModPresence.isLoaded()) shaderRows.add(row("gui.huhutalk.call.video.shaders.group_maid", groupMaidShaders));
        shaderRows.add(note("gui.huhutalk.call.video.shaders.help"));
        out.add(new Section("gui.huhutalk.call.video.shaders", shaderRows));
        out.add(new Section("gui.huhutalk.call.video.group_settings", List.of(
                row("gui.huhutalk.call.video.group_best_performance", groupPerformance),
                note("gui.huhutalk.call.video.group_best_performance_note"),
                row(() -> PhoneText.tr("gui.huhutalk.call.video.fps.group", SettingsGuide.GROUPFPS.format(HuhuTalkClientSettings.getGroupVideoCallFps())), groupVideoFps),
                row("gui.huhutalk.phone_settings.row.group_default_rear", groupRear),
                note("gui.huhutalk.call.video.group_default_rear_note"))));

        {
            var microphoneRows = new ArrayList<PhoneRow>(List.of(
                    row(() -> PhoneText.tr(MIC + "auto"), microphoneAuto)
                            .adaptiveLabel(() -> PhoneText.tr(MIC + "auto_short")),
                    PhoneRow.of(() -> PhoneText.tr(MIC + "help",
                                    ClientModEvents.QUICK_VOICE.getTranslatedKeyMessage().getString()))
                            .pad(ROW_PAD).labelScale(0.8f).adaptiveLabel(null),
                    row(() -> PhoneText.tr(MIC + "threshold", thresholdValue()), microphoneThreshold)
                            .adaptiveLabel(() -> PhoneText.tr(MIC + "threshold_short", thresholdValue())),
                    row(() -> PhoneText.tr(MIC + "silence", silenceValue()), microphoneSilence)
                            .adaptiveLabel(() -> PhoneText.tr(MIC + "silence_short", silenceValue())),
                    PhoneRow.of(this::microphoneLevelLabel).pad(ROW_PAD).labelScale(0.8f).adaptiveLabel(null)));
            if (MaidModPresence.isLoaded()) microphoneRows.add(
                    PhoneRow.of(() -> PhoneText.tr(MIC + (GroupVideoClient.recognitionConfigured() ? "configured" : "configure")), new CapsuleButton(MIC + "open", () -> com.github.tartaricacid.touhoulittlemaid.network.message.ai.OpenAIConfigMessage.sendToServer())).pad(ROW_PAD).adaptiveLabel(null));
            out.add(new Section(MIC + "section", microphoneRows));
        }

        if (MaidModPresence.isLoaded()) {
            out.add(new Section("gui.huhutalk.phone_settings.section.rescue", List.of(
                    row("gui.huhutalk.phone_settings.row.potion_rescue", potionRescueSwitch),
                    row("gui.huhutalk.phone_settings.row.supply_reply", supplyReplySwitch))));
        }

        out.add(new Section("gui.huhutalk.phone_settings.section.animation", List.of(
                row("gui.huhutalk.phone_settings.row.message_anim", messageAnimSwitch),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.char_typing",
                        (long) charTypingStepper.value()), charTypingStepper),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.max_typing",
                        (long) maxTypingStepper.value()), maxTypingStepper),
                row("gui.huhutalk.phone_settings.row.ui_anim", uiAnimSwitch))));

        // ⚠ 「桌面图标管理」落在**桌面设置 App**（{@link SettingsAppPage}）里，不在这里。
        //    分工：本页 = 手机本身的设置（屏幕/亮度/配色/动画…）；
        //    SettingsAppPage = 桌面 App 级的设置（AI 识图、桌面图标管理…）。
        //    新增条目时先问一句"玩家会在哪一页找它"，两边不要重复。
        out.add(new Section("gui.huhutalk.phone_settings.section.theme", List.of(
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.style", PhoneText.tr(HuhuTalkClientSettings.isModernChat() ? "gui.huhutalk.style.modern" : "gui.huhutalk.style.pixel")),
                        new CapsuleButton("gui.huhutalk.phone_settings.button.switch", () -> {
                            HuhuTalkClientSettings.setModernChat(!HuhuTalkClientSettings.isModernChat());
                            PhoneOverlay.requestRedraw();
                        })),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.cursor", CursorThemes.label()),
                        new CapsuleButton("gui.huhutalk.phone_settings.button.switch", CursorThemes::cycle)),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.theme",
                                ThemeManager.displayNameOf(ThemeManager.getActive())),
                        new CapsuleButton("gui.huhutalk.palette.choose", () -> {
                            if (HuhuTalkClientSettings.isModernChat()) PhoneOverlay.pushPage(new ModernPalettePage());
                            else ThemeManager.cycleNext();
                        })),
                row(this::phoneCaseLabel,
                        new CapsuleButton("gui.huhutalk.phone_settings.button.choose_case",
                                () -> PhoneOverlay.pushPage(new PhoneCasePickerPage()))))));

        // 显示类的其余四项（屏幕比例 / 屏幕大小 / 字体倍率 / 屏幕亮度）已迁到桌面
        // 「设置」App 的 DisplayRenderSettingsPage；本页只保留 HuhuTalk 图标风格。
        out.add(new Section("gui.huhutalk.phone_settings.section.display", List.of(
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.icon_style", iconStyleLabel()),
                        new CapsuleButton("gui.huhutalk.phone_settings.button.switch", this::cycleIconStyle)))));

        return List.copyOf(out);
    }

    private static PhoneSwitch shaderSwitch(boolean group, boolean maid) {
        return new PhoneSwitch().on(HuhuTalkClientSettings.isVideoShadersEnabled(group, maid))
                .onChange(value -> HuhuTalkClientSettings.setVideoShadersEnabled(group, maid, value));
    }

    private static String[] fpsOptions() {
        return new String[]{PhoneText.tr("gui.huhutalk.call.video.fps.unlimited"), PhoneText.tr("gui.huhutalk.call.video.fps.60"), PhoneText.tr("gui.huhutalk.call.video.fps.30"), PhoneText.tr("gui.huhutalk.call.video.fps.15")};
    }
    private static int fpsIndex(int value) {
        for (int i = 0; i < FPS_VALUES.length; i++) if (FPS_VALUES[i] == value) return i;
        return 3;
    }
    private static String videoQualityKey() {
        return switch (HuhuTalkClientSettings.getVideoCallQuality()) {
            case REALISTIC -> "gui.huhutalk.call.video.quality.realistic";
            case ULTRA_PERFORMANCE -> "gui.huhutalk.call.video.quality.ultra_performance";
            default -> "gui.huhutalk.call.video.quality.performance";
        };
    }
    private static void cycleVideoQuality() {
        var qualities = HuhuTalkClientSettings.VideoCallQuality.values();
        HuhuTalkClientSettings.setVideoCallQuality(qualities[(HuhuTalkClientSettings.getVideoCallQuality().ordinal() + 1) % qualities.length]);
    }

    /** 静态标签行：{@code labelKey} 是语言键，渲染时解析，控件实例只建一次。 */
    private PhoneRow row(String labelKey, PhoneWidget widget) {
        return row(() -> PhoneText.tr(labelKey), widget);
    }

    /** 动态标签行（标签里带当前值）。 */
    private PhoneRow row(java.util.function.Supplier<String> label, PhoneWidget widget) {
        float[] scale = {1.0f};
        PhoneRow row = PhoneRow.of(() -> sosW() <= 101 ? label.get() : fitRowLabel(label.get(), widget, scale[0]), widget)
                .pad(ROW_PAD).rowHeight(widget instanceof PhoneDropdown ? 0 : ROW_H).adaptiveLabel(null).compactOnly();
        modernRowLayout.put(row, () -> {
            scale[0] = sosW() > 101 && ChatPage.modern() ? rowLabelScale(label.get(), widget) : 1.0f;
            row.labelScale(scale[0]);
            if (widget == microphoneThreshold || widget == microphoneSilence) {
                row.rowHeight(ChatPage.modern() ? 0 : ROW_H);
            }
        });
        return row;
    }

    /**
     * 把标签截断到不与右侧控件重叠的可用宽度。
     * <p>
     * {@link PhoneRow} 的标签绘制并不感知控件宽度，英文标签（比中文长得多）会压到右侧
     * 开关 / stepper / 胶囊按钮上。这里复用 {@link PhoneText#truncate}，按控件的实际建议宽度
     * 预留出位置：{@code INLINE_RIGHT} 控件（开关、stepper、按钮）扣掉控件宽 + 间距，
     * {@code STACKED} 控件（滑块、下拉）标签独占一行，交给 PhoneRow 自己按整行宽截断。
     */
    private float rowLabelScale(String text, PhoneWidget widget) {
        if (widget.layoutHint() == PhoneWidget.LayoutHint.STACKED) return 1.0f;
        int available = width() - PhoneText.px(CARD_PAD * 2 + ROW_PAD * 2 + 6) - widget.preferredWidth(font());
        int textWidth = PhoneText.width(font(), text, PhoneText.scale(1.0f));
        return textWidth <= available || textWidth == 0 ? 1.0f
                : Math.max(0.68f, (float) Math.max(0, available) / textWidth);
    }

    private String fitRowLabel(String text, PhoneWidget widget, float scale) {
        if (widget == null || widget.layoutHint() == PhoneWidget.LayoutHint.STACKED) {
            return text;
        }
        Font font = font();
        int pw = widget.preferredWidth(font);
        if (pw <= 0) {
            return text;
        }
        int rowW = width() - PhoneText.px(CARD_PAD) * 2;
        int avail = rowW - PhoneText.px(ROW_PAD) * 2 - pw - PhoneText.px(6);
        if (ChatPage.modern() && PhoneText.width(font, text, PhoneText.scale(scale)) > avail) {
            int split = Math.max(text.lastIndexOf('：'), text.lastIndexOf(':'));
            if (split >= 0) {
                String suffix = text.substring(split);
                int suffixWidth = PhoneText.width(font, suffix, PhoneText.scale(scale));
                if (suffixWidth < avail) return PhoneText.truncate(font, text.substring(0, split),
                        avail - suffixWidth, PhoneText.scale(scale)) + suffix;
            }
        }
        return PhoneText.truncate(font, text, Math.max(0, avail), PhoneText.scale(scale));
    }

    private static PhoneRow note(String labelKey) {
        return PhoneRow.of(() -> PhoneText.tr(labelKey)).pad(ROW_PAD).labelScale(0.8f).adaptiveLabel(null);
    }

    // ==================== 布局 ====================

    /**
     * 每帧的布局结果。<b>渲染与命中都调 {@link #layout()} 拿它</b>，
     * 于是「行画在哪」与「点在哪算哪一行」在结构上不可能不同步。
     * <p>
     * 所有 y 都是<b>内容坐标（已含滚动）</b>：{@link PhonePage#renderContent} 的
     * {@code originY} 加上它即屏幕坐标；而点击回调拿到的 {@code localY} 恰好就是同一个值
     * （依据 {@code scrollY(logicalY(localY)) == localY}）。
     */
    private static final class Layout {
        /** 各分组标题的 y（内容坐标） */
        final List<Integer> titleYs = new ArrayList<>();
        /** 各分组卡片的矩形（内容坐标）：{x, y, w, h} */
        final List<int[]> cards = new ArrayList<>();
        /** 内容逻辑总高（不含滚动） */
        int totalH;
    }

    private Layout layout() {
        Font font = font();
        int cardX = sosX();
        int cardW = sosW();

        Layout out = new Layout();
        // 逻辑游标（未滚动），只在算高度用；写进 PhoneRow 的 y 要换算成内容坐标
        int y = focus == null && !microphoneOnly && MaidModPresence.isLoaded() ? sosY() + sosH() + PhoneText.px(SECTION_GAP) : sosY();

        for (Section section : sections) {
            out.titleYs.add(scrollY(y));
            y += PhoneText.height(font, PhoneText.scale(GROUP_SCALE)) + PhoneText.px(TITLE_GAP);

            int cardTop = y;
            for (PhoneRow row : section.rows()) {
                var update = modernRowLayout.get(row);
                if (update != null) update.run();
                row.layout(font, cardX, scrollY(y), cardW);
                y += row.height();
            }
            out.cards.add(new int[]{cardX, scrollY(cardTop), cardW, y - cardTop});
            y += PhoneText.px(SECTION_GAP);
        }
        out.totalH = y;
        return out;
    }

    @Override
    protected int contentHeight() {
        return layout().totalH;
    }

    // ==================== SOS 胶囊 ====================
    //
    // 它是「整条一行、底色是危险红」的胶囊，不符合 PhoneRow 的「左标签 + 右控件」形态，
    // 所以自绘。渲染与命中共用下面三个几何方法（而不是各写一遍算术）。

    private int sosX() {
        return settingsCardPad(width());
    }

    static int settingsCardPad(int width) {
        return width <= 101 ? Math.min(5, PhoneText.px(CARD_PAD)) : PhoneText.px(CARD_PAD);
    }

    private int sosW() {
        return width() - sosX() * 2;
    }

    private int sosH() {
        return PhoneText.px(SOS_H);
    }

    private int sosY() {
        return PhoneText.px(TOP_PAD);
    }

    // ==================== 渲染 ====================

    @Override
    protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float partialTick) {
        syncFromSettings();
        Layout L = layout();
        ColorScheme c = colors();
        Font font = font();

        if (focus == null && !microphoneOnly && MaidModPresence.isLoaded()) {
            // SOS 紧急呼叫胶囊（页面顶部首位）
            PhoneShapes.fillRoundedRect(g, originX + sosX(), originY + scrollY(sosY()),
                    sosW(), sosH(), sosH() / 2, ChatPage.modern() ? 0xFFFFE8EE : c.sosBg());
            String sos = PhoneText.tr("gui.huhutalk.phone_settings.sos");
            if (ChatPage.modern()) {
                int ix = originX + sosX() + PhoneText.px(ROW_PAD);
                int iy = originY + scrollY(sosY()) + sosH() / 2;
                PhoneText.draw(g, font, "🚨", ix, iy - PhoneText.height(font, PhoneText.scale(1.0f)) / 2,
                        0xFFA63058, PhoneText.scale(1.0f));
                sos = sos.replace("🚨", "").strip();
            }
            PhoneText.drawLeftIn(g, font, sos,
                    originX + sosX(), originY + scrollY(sosY()), sosW(), sosH(),
                    PhoneText.px(ROW_PAD + (ChatPage.modern() ? 15 : 0)), ChatPage.modern() ? 0xFFA63058 : c.sosText(), PhoneText.scale(1.0f));
        }

        for (int i = 0; i < sections.size(); i++) {
            Section section = sections.get(i);
            int titlePad = Math.min(PhoneText.px(TITLE_PAD), sosX() + 3);
            float groupScale = PhoneText.scale(GROUP_SCALE);
            drawFittedTitle(g, PhoneText.tr(section.titleKey()), originX + titlePad,
                    originY + L.titleYs.get(i), Math.max(1, w - 2 * titlePad),
                    PhoneText.height(font, groupScale), ChatPage.modern() ? ModernInbox.rose() : c.textMuted(), groupScale);

            int[] card = L.cards.get(i);
            if (ChatPage.modern()) ModernProfile.card(g, originX + card[0], originY + card[1], card[2], card[3]);
            else PhoneShapes.fillRoundedRect(g, originX + card[0], originY + card[1],
                    card[2], card[3], PhoneText.px(CARD_R), c.cardBg());

            List<PhoneRow> rows = section.rows();
            for (int r = 0; r < rows.size(); r++) {
                PhoneRow row = rows.get(r);
                if (r < rows.size() - 1) {
                    int dy = originY + row.y() + row.height();
                    int dividerPad = Math.min(PhoneText.px(DIVIDER_PAD), card[2] / 8);
                    g.fill(originX + card[0] + dividerPad, dy,
                            originX + card[0] + card[2] - dividerPad, dy + 1,
                            ChatPage.modern() ? ThemeManager.modern(0xFFF1E8ED) : c.divider());
                }
                row.render(g, originX, originY);
            }
        }
    }

    /**
     * 把控件状态对齐到配置值。
     * <p>
     * 旧实现每帧都直接从 {@code HuhuTalkClientSettings} 读值来画，所以"别处改了配置，设置页立刻反映"。
     * 控件持有自己的状态，于是每帧同步一次来保住这个性质
     * （{@code setValue} 不触发回调，不会反写配置）。
     * <p>
     * ⚠ 拖动中的滑块<b>不同步</b>：拖动值先写进配置再读回来会有取整往返，
     * 会造成把手抖动。松手（{@code onCommit}）之后下一帧自然对上。
     */
    private String microphoneLevelLabel() {
        boolean groupCall = GroupVideoClient.callId() != null;
        if (!groupCall && VoiceCallClient.connectedCallId() == null) {
            return PhoneText.tr(MIC + "level_idle");
        }
        int level = groupCall ? GroupVideoClient.microphoneLevel() : VoiceCallClient.microphoneLevel();
        return PhoneText.tr(MIC + "level", level);
    }

    private int thresholdValue() {
        return (int) Math.round(-60 + 45 * microphoneThreshold.value());
    }

    private int silenceValue() {
        return (int) Math.round((200 + 2300 * microphoneSilence.value()) / 20) * 20;
    }

    private void syncFromSettings() {
        videoFps.options(fpsOptions()).selected(fpsIndex(HuhuTalkClientSettings.getVideoCallFps()));
        groupVideoFps.options(fpsOptions()).selected(fpsIndex(HuhuTalkClientSettings.getGroupVideoCallFps()));
        groupPerformance.setValue(HuhuTalkClientSettings.isGroupVideoBestPerformance());
        groupRear.setValue(HuhuTalkClientSettings.isGroupVideoDefaultRear());
        privatePlayerShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(false, false));
        privateMaidShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(false, true));
        groupPlayerShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(true, false));
        groupMaidShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(true, true));
        var mic = HuhuTalkClientSettings.groupMicrophone();
        microphoneAuto.setValue(mic.automatic());
        if (!microphoneThreshold.dragging()) microphoneThreshold.setValue((mic.thresholdDbfs() + 60) / 45d);
        if (!microphoneSilence.dragging()) microphoneSilence.setValue((mic.silenceMillis() - 200) / 2300d);
        dndSwitch.setValue(HuhuTalkClientSettings.isDndEnabled());
        whisperSwitch.setValue(HuhuTalkClientSettings.isMaidWhisperEnabled());
        immersiveSwitch.setValue(HuhuTalkClientSettings.isImmersiveChatEnabled());
        potionRescueSwitch.setValue(HuhuTalkClientSettings.isPotionRescueEnabled());
        supplyReplySwitch.setValue(HuhuTalkClientSettings.isRemoteSupplyReplyEnabled());
        messageAnimSwitch.setValue(HuhuTalkClientSettings.isMessageAnimationEnabled());
        uiAnimSwitch.setValue(HuhuTalkClientSettings.isUiAnimationEnabled());

        charTypingStepper.setValue(HuhuTalkClientSettings.getCharTypingMs());
        maxTypingStepper.setValue(HuhuTalkClientSettings.getMaxTypingMs());
    }

    // ==================== 交互 ====================

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        layout(); // 命中前重新摆一遍，保证与刚才那次渲染用的是同一份布局

        if (MaidModPresence.isLoaded() && action == GLFW.GLFW_PRESS
                && focus == null && !microphoneOnly && hit(sosX(), scrollY(sosY()), sosW(), sosH(), localX, localY)) {
            PacketDistributor.sendToServer(new C2SSOSPacket());
            return true;
        }
        for (Section section : sections) {
            for (PhoneRow row : section.rows()) {
                if (action == GLFW.GLFW_PRESS && row.mousePressed(localX, localY, button)) {
                    return true;
                }
                if (action == GLFW.GLFW_RELEASE && row.mouseReleased(localX, localY, button)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected void onContentMoved(double localX, double localY) {
        layout();
        for (Section section : sections) {
            for (PhoneRow row : section.rows()) {
                row.mouseDragged(localX, localY); // 只有被按下的那个控件会收到
            }
        }
    }

    // ==================== 数据与文案 ====================

    /** 手机壳行：返回完整文案，宽度截断交给 {@link #fitRowLabel}（复用现有截断）。 */
    private String phoneCaseLabel() {
        String id = HuhuTalkClientSettings.getPhoneCaseBlock();
        return id.isBlank()
                ? PhoneText.tr("gui.huhutalk.phone_settings.row.phone_case_default")
                : PhoneText.tr("gui.huhutalk.phone_settings.row.phone_case", shortName(id));
    }

    private static String shortName(String id) {
        int idx = id.indexOf(':');
        return idx >= 0 ? id.substring(idx + 1) : id;
    }

    /** 图标风格显示名 */
    private static String iconStyleLabel() {
        return switch (HuhuTalkClientSettings.getHuhutalkIconStyle()) {
            case "symbol" -> PhoneText.tr("gui.huhutalk.phone_settings.icon_style.legacy");
            case "fox" -> PhoneText.tr("gui.huhutalk.phone_settings.icon_style.fox");
            case "classic_hd" -> PhoneText.tr("gui.huhutalk.phone_settings.icon_style.classic_hd");
            default -> PhoneText.tr("gui.huhutalk.phone_settings.icon_style.hd");
        };
    }

    /** 在四种 HuhuTalk 图标风格间循环 */
    private void cycleIconStyle() {
        String cur = HuhuTalkClientSettings.getHuhutalkIconStyle();
        String next = switch (cur) {
            case "symbol" -> "fox";
            case "fox" -> "symbol2";
            case "classic_hd" -> "symbol";
            default -> "classic_hd";
        };
        HuhuTalkClientSettings.setHuhutalkIconStyle(next);
    }

    // ==================== 行内小胶囊按钮 ====================

    /**
     * 行右侧的小胶囊按钮（「切换」/「选壳」）。
     * <p>
     * 它替代了旧实现里的 {@code btnW()} / {@code contH()} / {@code capsuleBtn()} /
     * {@code hitButton()} 四段算术 —— 宽度与高度由控件自报，矩形由 {@link PhoneRow} 摆，
     * 命中由 {@link PhoneWidget#hit} 判，三者是同一份数据。
     * <p>
     * 包内可见（而非 private）：{@link DisplayRenderSettingsPage} 的屏幕比例行复用同一套
     * 胶囊按钮，避免在新页再实现第二套按钮控件。
     */
    static final class CapsuleButton extends PhoneWidget {

        /** 按钮文字相对字号（与旧实现 {@code BTN_TEXT_SCALE} 一致） */
        static final float TEXT_SCALE = 0.7f;
        /** 按钮高度占字行高的比例（与旧实现 {@code contH} 一致） */
        private static final float BOX_SCALE = 0.9f;
        /** 文字两侧留白 */
        private static final int PAD_PX = 10;

        private final String textKey;
        private final Runnable action;

        CapsuleButton(String textKey, Runnable action) {
            this.textKey = textKey;
            this.action = action;
        }

        @Override
        public int preferredWidth(Font font) {
            boolean modernSettings = PhoneOverlay.getCurrentPage() instanceof SettingsPage && ChatPage.modern();
            String label = textKey.equals("gui.huhutalk.palette.choose") && !ChatPage.modern()
                    ? "gui.huhutalk.phone_settings.button.switch" : textKey;
            return PhoneText.width(font, PhoneText.tr(label), PhoneText.scale(modernSettings ? 0.85f : TEXT_SCALE))
                    + PhoneText.px(PAD_PX);
        }

        @Override
        public int preferredHeight(Font font) {
            boolean modernSettings = PhoneOverlay.getCurrentPage() instanceof SettingsPage && ChatPage.modern();
            return Math.max(1, PhoneText.height(font, PhoneText.scale(modernSettings ? 1.4f : BOX_SCALE)));
        }

        @Override
        public void render(GuiGraphics g, int originX, int originY) {
            int w = width();
            int h = height();
            if (w <= 0 || h <= 0) {
                return;
            }
            int x = originX + x();
            int y = originY + y();
            // 取主题强调色（与旧实现硬编码的 #de7e7e 同值），换配色方案时会跟着变
            boolean modernSettings = PhoneOverlay.getCurrentPage() instanceof SettingsPage && ChatPage.modern();
            PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2,
                    ChatPage.modern() ? ModernInbox.rose() : ThemeManager.getActive().accent());
            Font font = Minecraft.getInstance().font;
            String text = PhoneText.tr(textKey.equals("gui.huhutalk.palette.choose") && !ChatPage.modern()
                    ? "gui.huhutalk.phone_settings.button.switch" : textKey);
            float scale = SettingsLabelLayout.fitScale(font.width(text), Math.max(1, w - 2),
                    PhoneText.scale(modernSettings ? 0.85f : TEXT_SCALE));
            PhoneText.drawCenteredIn(g, font, text, x, y, w, h, 0xFFFFFFFF, scale);
        }

        @Override
        public boolean mousePressed(double px, double py, int button) {
            if (!enabled() || !isPrimaryPress(button) || !hit(px, py)) {
                return false;
            }
            action.run();
            return true;
        }
    }
}
