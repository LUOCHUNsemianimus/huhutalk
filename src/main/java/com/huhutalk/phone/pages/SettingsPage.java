package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.client.settings.HuhuTalkClientSettings.CallMicrophone;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.settings.HuhuTalkClientSettings.VideoCallQuality;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.event.ClientModEvents;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SSOSPacket;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.CursorThemes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.neoforge.network.PacketDistributor;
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
 *   <li>行高统一为 {@code sh(28)}（{@link PhoneRow#rowHeight(int)}）。旧实现是 {@code sh(24)}，
 *       但 {@link PhoneRow} 的滑块行要求 ≥27px 轨道才不会切过标签（见 {@link #ROW_H}）；</li>
 *   <li>每字耗时 / 单句上限改用 <b>离散档位</b>（50ms / 100ms 一档，上限 3000 / 10000ms），
 *       旧实现是无限 +50 —— 档位表必须有上界，而默认值 500 / 2400 都落在网格上；</li>
 *   <li>显示类的屏幕比例 / 屏幕大小 / 字体倍率 / 屏幕亮度已迁到「设置」App 的
 *       {@link DisplayRenderSettingsPage}，本页显示分组只保留 HuhuTalk 图标风格。</li>
 * </ul>
 */
public class SettingsPage extends PhonePage {

    // ==================== 常量（基准像素，随全局字体倍率缩放） ====================

    /** 卡片左右边距 */
    static final int CARD_PAD = 10;
    /** 行内左右内边距（与 {@link PhoneRow} 的默认值一致，显式写出以免依赖默认值） */
    static final int ROW_PAD = 12;
    /**
     * 统一行高（基准像素）。
     * <p>
     * 旧实现就是所有行等高（{@code sh(24)}），所以「开关 / stepper / 滑块 / 按钮」四种控件
     * 混在一起看着是齐的。{@link PhoneRow} 默认按内容自动算，会得到 4 种不同行高
     * （开关 8px、按钮 8px、stepper 18px、滑块另起一行 13px），一页里"每行都不一样高"。
     * <p>
     * ⚠ 这里用 <b>28</b> 而不是旧值 24：滑块行的最小无碰撞高度是
     * {@code 上留白 5 + 标签 9 + 滑块控件 13 = 27}（控件贴底），
     * 取 24 会让 3px 的轨道正好横穿标签文字。28 留了 1px 余量。
     */
    static final int ROW_H = 28;
    /** 分组标题的左边距 */
    static final int TITLE_PAD = 12;
    /** 卡片圆角 */
    static final int CARD_R = 8;
    /** 内容区顶部留白 */
    static final int TOP_PAD = 8;
    /** SOS 胶囊高度 */
    private static final int SOS_H = 26;
    /** 分组标题 → 卡片顶 */
    static final int TITLE_GAP = 6;
    /** 卡片底 → 下一个分组标题 */
    static final int SECTION_GAP = 10;
    /** 卡片内分隔线距卡片左右边（与内容留白对齐） */
    static final int DIVIDER_PAD = 8;
    /** 分组标题缩放 */
    static final float GROUP_SCALE = 0.75f;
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
    /** 视频帧率档位：0 = 无限制，其余 60 / 30 / 15；默认 15。 */
    private static final int[] VIDEO_FPS_STEPS = {0, 60, 30, 15};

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
    /** 「群视频默认使用游戏视角」：只决定自己新群视频的初始朝向，通话中仍可翻转。 */
    private final PhoneSwitch groupDefaultRearSwitch = new PhoneSwitch();
    private final PhoneSwitch groupBestPerformance = new PhoneSwitch()
            .onChange(HuhuTalkClientSettings::setGroupVideoBestPerformance);
    private final PhoneSwitch privatePlayerShaders = videoShaderSwitch(false, false);
    private final PhoneSwitch privateMaidShaders = videoShaderSwitch(false, true);
    private final PhoneSwitch groupPlayerShaders = videoShaderSwitch(true, false);
    private final PhoneSwitch groupMaidShaders = videoShaderSwitch(true, true);

    private final PhoneStepper charTypingStepper = new PhoneStepper();
    private final PhoneStepper maxTypingStepper = new PhoneStepper();

    /**
     * 视频帧率下拉：选项顺序与 {@link #VIDEO_FPS_STEPS} 一致（无限制 / 60 / 30 / 15）。
     * 控件只建一次以保住开合动画状态，选项文案每帧按当前语言刷新。
     */
    private final PhoneDropdown videoFpsDropdown = new PhoneDropdown();

    /**
     * 群视频帧率下拉：与私聊下拉复用同一组件和档位表，但绑定
     * {@link HuhuTalkClientSettings#getGroupVideoCallFps()} 独立持久化。
     */
    private final PhoneDropdown groupVideoFpsDropdown = new PhoneDropdown();
    private final PhoneSwitch microphoneAuto = new PhoneSwitch();
    private final PhoneSlider microphoneThreshold = new PhoneSlider();
    private final PhoneSlider microphoneSilence = new PhoneSlider();

    /** 分组（标题 + 行）。构造时建好，之后每帧只重新 layout。 */
    private final List<Section> sections;
    private final java.util.Map<PhoneRow, Runnable> modernRowLayout = new java.util.IdentityHashMap<>();

    /** 一个分组：标题键 + 若干「标签 + 控件」行。 */
    private record Section(String titleKey, List<PhoneRow> rows) {
    }

    private int targetSection = -1;

    SettingsPage(int section) {
        this();
        targetSection = section;
    }

    public SettingsPage() {
        buildWidgets();
        sections = buildSections();
    }

    /**
     * 每次打开设置页都把两个服务端判定用的偏好同步一次。
     * <p>服务端只在会话内缓存它们（见 {@code RescueSettings} / {@code RemoteSupplySettings}），
     * 所以重连后必须重新告知；这里同时兜住"登录同步包因故没发出去"的极端情况 ——
     * 玩家只要开过设置页就一定同步过。
     */
    @Override
    public void onOpen() {
        if (targetSection >= 0 && targetSection < sections.size()) {
            setScrollOffset(0);
            setScrollOffset(layout().titleYs.get(targetSection));
            targetSection = -1;
        }
        ClientModEvents.pushPotionRescueSetting();
        ClientModEvents.pushRemoteSupplyReplySetting();
    }

    // ==================== 骨架钩子 ====================

    /**
     * 顶栏不写居中标题：本页是底部导航的顶层页，标题按内置页面惯例<b>左对齐</b>，
     * 所以交给 {@link #renderTopBarExtras} 画（骨架的 {@code title()} 是居中的）。
     */
    @Override
    protected String title() {
        return PhoneOverlay.isSettingsDrawer(this) ? PhoneText.tr(TITLE_KEY) : "";
    }

    /** 顶层 tab 页没有「返回上一页」这回事（切 tab 由底部导航负责）。 */
    @Override
    protected boolean showBackButton() {
        return PhoneOverlay.isSettingsDrawer(this);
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
        return PhoneOverlay.getBottomNavHeight() + PhoneText.px(BOTTOM_PAD);
    }

    /** 保持旧实现的滚动速度。 */
    @Override
    protected double scrollSpeed() {
        return SCROLL_SPEED;
    }

    @Override
    protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern() && !PhoneOverlay.isSettingsDrawer(this)) {
            int h = topBarHeight();
            g.fill(x, y, x + w, y + h, ModernInbox.paper());
            g.fill(x, y + h - 1, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFF1E8ED));
            renderTopBarExtras(g, x, y, w, h, y + (h - topBarLineHeight()) / 2);
        } else super.renderTopBar(g, x, y, w);
    }

    @Override
    protected void renderTopBarExtras(GuiGraphics graphics, int baseX, int baseY, int w, int barH, int textY) {
        if (!PhoneOverlay.isSettingsDrawer(this)) {
            PhoneText.draw(graphics, font(), PhoneText.tr(TITLE_KEY), baseX + PhoneText.px(10), textY,
                    ChatPage.modern() ? ModernInbox.ink() : colors().topBarText(), PhoneText.scale(1.0f));
        }
    }

    // ==================== 控件与分组构建 ====================

    private void buildWidgets() {
        microphoneAuto.on(HuhuTalkClientSettings.callMicrophone().automatic()).onChange(auto -> {
            var mic = HuhuTalkClientSettings.callMicrophone();
            HuhuTalkClientSettings.setCallMicrophone(new CallMicrophone(auto, mic.thresholdDbfs(), mic.silenceMillis()));
        });
        microphoneThreshold.onCommit(value -> {
            var mic = HuhuTalkClientSettings.callMicrophone();
            HuhuTalkClientSettings.setCallMicrophone(new CallMicrophone(mic.automatic(), microphoneThreshold(), mic.silenceMillis()));
        });
        microphoneSilence.onCommit(value -> {
            var mic = HuhuTalkClientSettings.callMicrophone();
            HuhuTalkClientSettings.setCallMicrophone(new CallMicrophone(mic.automatic(), mic.thresholdDbfs(), microphoneSilence()));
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
                    ClientModEvents.pushPotionRescueSetting();
                });
        supplyReplySwitch.on(HuhuTalkClientSettings.isRemoteSupplyReplyEnabled())
                .onChange(v -> {
                    HuhuTalkClientSettings.setRemoteSupplyReplyEnabled(v);
                    ClientModEvents.pushRemoteSupplyReplySetting();
                });

        messageAnimSwitch.on(HuhuTalkClientSettings.isMessageAnimationEnabled())
                .onChange(HuhuTalkClientSettings::setMessageAnimation);
        uiAnimSwitch.on(HuhuTalkClientSettings.isUiAnimationEnabled())
                .onChange(HuhuTalkClientSettings::setUiAnimation);
        groupDefaultRearSwitch.on(HuhuTalkClientSettings.isGroupVideoDefaultRear())
                .onChange(HuhuTalkClientSettings::setGroupVideoDefaultRear);

        charTypingStepper.steps(CHAR_TYPING_STEPS)
                .setValue(HuhuTalkClientSettings.getCharTypingMs())
                .onChange(v -> HuhuTalkClientSettings.setCharTypingMs(v.longValue()));
        maxTypingStepper.steps(MAX_TYPING_STEPS)
                .setValue(HuhuTalkClientSettings.getMaxTypingMs())
                .onChange(v -> HuhuTalkClientSettings.setMaxTypingMs(v.longValue()));

        // 视频帧率：直接选中即落盘；值与档位表一一对应，非法存量值由设置层回退到 15
        videoFpsDropdown.options(videoFpsOptions())
                .selected(videoFpsIndex(HuhuTalkClientSettings.getVideoCallFps()))
                .onChange(i -> HuhuTalkClientSettings.setVideoCallFps(VIDEO_FPS_STEPS[i]));
        // 群视频帧率：独立配置；首读沿用旧 videoCallFps 的迁移规则由设置层负责
        groupVideoFpsDropdown.options(videoFpsOptions())
                .selected(videoFpsIndex(HuhuTalkClientSettings.getGroupVideoCallFps()))
                .onChange(i -> HuhuTalkClientSettings.setGroupVideoCallFps(VIDEO_FPS_STEPS[i]));
    }

    private List<Section> buildSections() {
        List<Section> out = new ArrayList<>();

        out.add(new Section(GroupDialoguePaymentPage.PREFIX + "personal", List.of(
                row(GroupDialoguePaymentPage.PREFIX + "personal", capsule(
                        GroupDialoguePaymentPage.PREFIX + "open", () -> GroupDialoguePaymentPage.open(null))))));

        out.add(new Section("gui.huhutalk.space.privacy.section", List.of(
                row(SpacePrivacySettingsPage.TITLE_KEY, capsule(
                        "gui.huhutalk.space.privacy.open", SpacePrivacySettingsPage::open)))));

        out.add(new Section("gui.huhutalk.phone_settings.section.message", List.of(
                row("gui.huhutalk.phone_settings.row.dnd", dndSwitch),
                row("gui.huhutalk.phone_settings.row.whisper", whisperSwitch),
                row("gui.huhutalk.phone_settings.row.immersive", immersiveSwitch),
                row(() -> PhoneText.tr("gui.huhutalk.call.video.setting",
                                PhoneText.tr(videoQualityLabelKey())),
                        capsule("gui.huhutalk.phone_settings.button.switch",
                                SettingsPage::cycleVideoQuality)),
                // 极高性能只用于女仆前摄；后摄仍走真实世界视角，说明清楚不误导。
                PhoneRow.of(() -> PhoneText.tr("gui.huhutalk.call.video.rear_note"))
                        .pad(ROW_PAD).labelScale(0.8f),
                // 帧率下拉是 STACKED 行，固定 ROW_H 时控件贴底会压住标签下半部；
                // 这行恢复自动行高，复用 PhoneRow 原生的「标签 + GAP + 控件」间距。
                row("gui.huhutalk.call.video.fps", videoFpsDropdown).rowHeight(0))));

        out.add(new Section("gui.huhutalk.call.video.shaders", List.of(
                row("gui.huhutalk.call.video.shaders.private_player", privatePlayerShaders),
                row("gui.huhutalk.call.video.shaders.private_maid", privateMaidShaders),
                row("gui.huhutalk.call.video.shaders.group_player", groupPlayerShaders),
                row("gui.huhutalk.call.video.shaders.group_maid", groupMaidShaders),
                PhoneRow.of(() -> PhoneText.tr("gui.huhutalk.call.video.shaders.help"))
                        .pad(ROW_PAD).labelScale(0.8f))));

        out.add(new Section("gui.huhutalk.call.video.group_settings", List.of(
                row("gui.huhutalk.call.video.group_best_performance", groupBestPerformance),
                PhoneRow.of(() -> PhoneText.tr("gui.huhutalk.call.video.group_best_performance_note"))
                        .pad(ROW_PAD).labelScale(0.8f),
                row("gui.huhutalk.call.video.fps.group", groupVideoFpsDropdown).rowHeight(0),
                // 只描述自己的群视频初始来源与生效范围，避免被理解成改变他人画面或私聊。
                row("gui.huhutalk.phone_settings.row.group_default_rear", groupDefaultRearSwitch),
                PhoneRow.of(() -> PhoneText.tr("gui.huhutalk.call.video.group_default_rear_note"))
                        .pad(ROW_PAD).labelScale(0.8f))));

        out.add(new Section("gui.huhutalk.call.microphone.section", List.of(
                row("gui.huhutalk.call.microphone.auto", microphoneAuto),
                PhoneRow.of(() -> PhoneText.tr("gui.huhutalk.call.microphone.help",
                                com.huhutalk.event.ClientModEvents.QUICK_VOICE.getTranslatedKeyMessage().getString()))
                        .pad(ROW_PAD).labelScale(0.8f),
                row(() -> PhoneText.tr("gui.huhutalk.call.microphone.threshold", microphoneThreshold()), microphoneThreshold),
                row(() -> PhoneText.tr("gui.huhutalk.call.microphone.silence", microphoneSilence()), microphoneSilence),
                PhoneRow.of(this::microphoneLevelLabel).pad(ROW_PAD).labelScale(0.8f))));

        out.add(new Section("gui.huhutalk.phone_settings.section.rescue", List.of(
                row("gui.huhutalk.phone_settings.row.potion_rescue", potionRescueSwitch),
                row("gui.huhutalk.phone_settings.row.supply_reply", supplyReplySwitch))));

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
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.style",
                                PhoneText.tr(HuhuTalkClientSettings.isModernChat()
                                        ? "gui.huhutalk.style.modern" : "gui.huhutalk.style.pixel")),
                        capsule("gui.huhutalk.phone_settings.button.switch", () -> {
                            HuhuTalkClientSettings.setModernChat(!HuhuTalkClientSettings.isModernChat());
                            PhoneOverlay.requestRedraw();
                        })),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.cursor",
                                CursorThemes.label()),
                        capsule("gui.huhutalk.phone_settings.button.switch", CursorThemes::cycle)),
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.theme",
                                ThemeManager.displayNameOf(ThemeManager.getActive())),
                        capsule("gui.huhutalk.palette.choose", () -> { if (ChatPage.modern()) PhoneOverlay.pushPage(new ModernPalettePage()); else ThemeManager.cycleNext(); })),
                row(this::phoneCaseLabel,
                        capsule("gui.huhutalk.phone_settings.button.choose_case",
                                () -> PhoneOverlay.pushPage(new PhoneCasePickerPage()))))));

        // 显示类的其余四项（屏幕比例 / 屏幕大小 / 字体倍率 / 屏幕亮度）已迁到桌面
        // 「设置」App 的 DisplayRenderSettingsPage；本页只保留 HuhuTalk 图标风格。
        out.add(new Section("gui.huhutalk.phone_settings.section.display", List.of(
                row(() -> PhoneText.tr("gui.huhutalk.phone_settings.row.icon_style", iconStyleLabel()),
                        capsule("gui.huhutalk.phone_settings.button.switch", this::cycleIconStyle)))));

        return List.copyOf(out);
    }

    private static PhoneSwitch videoShaderSwitch(boolean group, boolean maid) {
        return new PhoneSwitch().on(HuhuTalkClientSettings.isVideoShadersEnabled(group, maid))
                .onChange(enabled -> HuhuTalkClientSettings.setVideoShadersEnabled(group, maid, enabled));
    }

    /** 静态标签行：{@code labelKey} 是语言键，渲染时解析，控件实例只建一次。 */
    private PhoneRow row(String labelKey, PhoneWidget widget) {
        return row(() -> PhoneText.tr(labelKey), widget);
    }

    /** 动态标签行（标签里带当前值）。 */
    private PhoneRow row(java.util.function.Supplier<String> label, PhoneWidget widget) {
        float[] scale = {1.0f};
        PhoneRow row = PhoneRow.of(() -> fitRowLabel(label.get(), widget, scale[0]), widget)
                .pad(ROW_PAD).rowHeight(ROW_H);
        modernRowLayout.put(row, () -> {
            scale[0] = ChatPage.modern() ? rowLabelScale(label.get(), widget) : 1.0f;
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
        int cardX = PhoneText.px(CARD_PAD);
        int cardW = width() - PhoneText.px(CARD_PAD) * 2;

        Layout out = new Layout();
        // 逻辑游标（未滚动），只在算高度用；写进 PhoneRow 的 y 要换算成内容坐标
        int y = sosY() + sosH() + PhoneText.px(SECTION_GAP);

        for (Section section : sections) {
            out.titleYs.add(scrollY(y));
            y += PhoneText.height(font, PhoneText.scale(GROUP_SCALE)) + PhoneText.px(TITLE_GAP);

            int cardTop = y;
            for (PhoneRow row : section.rows()) {
                Runnable update = modernRowLayout.get(row);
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
        return PhoneText.px(CARD_PAD);
    }

    private int sosW() {
        return width() - PhoneText.px(CARD_PAD) * 2;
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

        for (int i = 0; i < sections.size(); i++) {
            Section section = sections.get(i);
            PhoneText.draw(g, font, PhoneText.tr(section.titleKey()),
                    originX + PhoneText.px(TITLE_PAD), originY + L.titleYs.get(i),
                    ChatPage.modern() ? ModernInbox.rose() : c.textMuted(), PhoneText.scale(GROUP_SCALE));

            int[] card = L.cards.get(i);
            if (ChatPage.modern()) ModernProfile.card(g, originX + card[0], originY + card[1], card[2], card[3]);
            else PhoneShapes.fillRoundedRect(g, originX + card[0], originY + card[1],
                    card[2], card[3], PhoneText.px(CARD_R), c.cardBg());

            List<PhoneRow> rows = section.rows();
            for (int r = 0; r < rows.size(); r++) {
                PhoneRow row = rows.get(r);
                if (r < rows.size() - 1) {
                    int dy = originY + row.y() + row.height();
                    g.fill(originX + card[0] + PhoneText.px(DIVIDER_PAD), dy,
                            originX + card[0] + card[2] - PhoneText.px(DIVIDER_PAD), dy + 1,
                            ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF1E8ED) : c.divider());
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
    private int microphoneThreshold() {
        return (int) Math.round(-60 + 45 * microphoneThreshold.value());
    }

    private int microphoneSilence() {
        return (int) Math.round((200 + 2300 * microphoneSilence.value()) / 20) * 20;
    }

    private String microphoneLevelLabel() {
        if (GroupVideoClient.callId() == null && !VoiceCallClient.isActive()) {
            return PhoneText.tr("gui.huhutalk.call.microphone.level_idle");
        }
        int level = GroupVideoClient.callId() == null ? VoiceCallClient.microphoneLevel() : GroupVideoClient.microphoneLevel();
        return PhoneText.tr("gui.huhutalk.call.microphone.level", level);
    }

    private void syncFromSettings() {
        var mic = HuhuTalkClientSettings.callMicrophone();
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
        groupDefaultRearSwitch.setValue(HuhuTalkClientSettings.isGroupVideoDefaultRear());
        groupBestPerformance.setValue(HuhuTalkClientSettings.isGroupVideoBestPerformance());
        privatePlayerShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(false, false));
        privateMaidShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(false, true));
        groupPlayerShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(true, false));
        groupMaidShaders.setValue(HuhuTalkClientSettings.isVideoShadersEnabled(true, true));

        charTypingStepper.setValue(HuhuTalkClientSettings.getCharTypingMs());
        maxTypingStepper.setValue(HuhuTalkClientSettings.getMaxTypingMs());

        // 选项文案按当前语言刷新（切语言下一帧生效）；selected() 不触发 onChange，
        // 因此外部改了配置也能正确回显，不会反过来再写一次配置。
        videoFpsDropdown.options(videoFpsOptions())
                .selected(videoFpsIndex(HuhuTalkClientSettings.getVideoCallFps()));
        groupVideoFpsDropdown.options(videoFpsOptions())
                .selected(videoFpsIndex(HuhuTalkClientSettings.getGroupVideoCallFps()));
    }

    // ==================== 交互 ====================

    @Override
    protected boolean onContentClick(double localX, double localY, int button, int action) {
        layout(); // 命中前重新摆一遍，保证与刚才那次渲染用的是同一份布局

        if (action == GLFW.GLFW_PRESS
                && hit(sosX(), scrollY(sosY()), sosW(), sosH(), localX, localY)) {
            if (MaidModPresence.isLoaded()) {
                PacketDistributor.sendToServer(new C2SSOSPacket());
            }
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

    /** 循环切换默认图标、旧版高清标记、低清标记与狐狸表情。 */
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

    /** 当前私聊画质档位对应的语言键。 */
    private static String videoQualityLabelKey() {
        return switch (HuhuTalkClientSettings.getVideoCallQuality()) {
            case REALISTIC -> "gui.huhutalk.call.video.realistic";
            case ULTRA_PERFORMANCE -> "gui.huhutalk.call.video.ultra";
            default -> "gui.huhutalk.call.video.performance";
        };
    }

    /** 三档循环：性能 → 真实 → 极高性能 → 性能，每次切换立即落盘。 */
    private static void cycleVideoQuality() {
        VideoCallQuality next = switch (HuhuTalkClientSettings.getVideoCallQuality()) {
            case PERFORMANCE -> VideoCallQuality.REALISTIC;
            case REALISTIC -> VideoCallQuality.ULTRA_PERFORMANCE;
            case ULTRA_PERFORMANCE -> VideoCallQuality.PERFORMANCE;
        };
        HuhuTalkClientSettings.setVideoCallQuality(next);
    }

    /** 下拉选项文案：顺序与 {@link #VIDEO_FPS_STEPS} 一致（无限制 / 60 / 30 / 15）。 */
    private static String[] videoFpsOptions() {
        String[] out = new String[VIDEO_FPS_STEPS.length];
        for (int i = 0; i < VIDEO_FPS_STEPS.length; i++) {
            out[i] = videoFpsOptionLabel(VIDEO_FPS_STEPS[i]);
        }
        return out;
    }

    /** 单档文案；非法存量值已由设置层回退到 15，这里的 default 只是同一回退。 */
    private static String videoFpsOptionLabel(int fps) {
        return switch (fps) {
            case 0 -> PhoneText.tr("gui.huhutalk.call.video.fps.unlimited");
            case 60 -> PhoneText.tr("gui.huhutalk.call.video.fps.60");
            case 30 -> PhoneText.tr("gui.huhutalk.call.video.fps.30");
            default -> PhoneText.tr("gui.huhutalk.call.video.fps.15");
        };
    }

    /** 当前配置值在档位表里的下标；查不到时落到 15（与设置层回退一致）。 */
    private static int videoFpsIndex(int fps) {
        for (int i = 0; i < VIDEO_FPS_STEPS.length; i++) {
            if (VIDEO_FPS_STEPS[i] == fps) {
                return i;
            }
        }
        return VIDEO_FPS_STEPS.length - 1;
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
    private static CapsuleButton capsule(String textKey, Runnable action) {
        return new CapsuleButton(textKey, action, true);
    }

    static final class CapsuleButton extends PhoneWidget {

        /** 按钮文字相对字号（与旧实现 {@code BTN_TEXT_SCALE} 一致） */
        static final float TEXT_SCALE = 0.7f;
        /** 按钮高度占字行高的比例（与旧实现 {@code contH} 一致） */
        private static final float BOX_SCALE = 0.9f;
        /** 文字两侧留白 */
        private static final int PAD_PX = 10;

        private final String textKey;
        private final Runnable action;
        private final boolean settingsPage;

        CapsuleButton(String textKey, Runnable action) {
            this(textKey, action, false);
        }

        private CapsuleButton(String textKey, Runnable action, boolean settingsPage) {
            this.textKey = textKey;
            this.action = action;
            this.settingsPage = settingsPage;
        }

        private boolean modernSettings() {
            return settingsPage && ChatPage.modern();
        }

        @Override
        public int preferredWidth(Font font) {
            return PhoneText.width(font, PhoneText.tr(textKey.equals("gui.huhutalk.palette.choose") && !ChatPage.modern() ? "gui.huhutalk.phone_settings.button.switch" : textKey), PhoneText.scale(modernSettings() ? 0.85f : TEXT_SCALE))
                    + PhoneText.px(PAD_PX);
        }

        @Override
        public int preferredHeight(Font font) {
            return Math.max(1, PhoneText.height(font, PhoneText.scale(modernSettings() ? 1.4f : BOX_SCALE)));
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
            PhoneShapes.fillRoundedRect(g, x, y, w, h, h / 2, ChatPage.modern() ? ModernInbox.rose() : ThemeManager.getActive().accent());
            PhoneText.drawCenteredIn(g, Minecraft.getInstance().font, PhoneText.tr(textKey.equals("gui.huhutalk.palette.choose") && !ChatPage.modern() ? "gui.huhutalk.phone_settings.button.switch" : textKey), x, y, w, h,
                    0xFFFFFFFF, PhoneText.scale(modernSettings() ? 0.85f : TEXT_SCALE));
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
