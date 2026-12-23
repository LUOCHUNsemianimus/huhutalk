package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Result;
import com.huhutalk.network.SpaceLikeSettingsPayloads.Status;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 「随机点赞」子页。
 *
 * <p>布局复用 {@link SpaceSettingsLayout} 的组卡、说明、滚动裁剪与底部固定动作条；本页只承载
 * 草稿。读取/保存仍走 {@link SpaceClient#randomLikeSettings(boolean, boolean, int, int, int)}
 * 的独立 READ/SAVE 边界：草稿只由成功读回初始化，只有底部「保存」触发写入，取消与返回都丢弃
 * 未提交草稿。加载中或读取失败时参数不可见，也不用默认值冒充已保存设置。
 *
 * <p>范围选到「仅参与名单」时，用 {@link SpaceClient#participation} 的 READ 结果提示名单是否
 * 为空。该读取只是显示用的旁路：结果未知、失败或没有有效设置对象时按未知显示条件说明，不按
 * 空名单处理；它也不会限制本页的保存。
 */
final class SpaceLikeSettingsPage extends SpacePhonePage {
    private static final int MAX_DELAY_SECONDS = 60;
    /** 等待秒数档位：0–60 的整秒，步进控件一次一格。 */
    private static final double[] DELAY_STEPS = delaySteps();
    private static final int SCOPE_ALL = SpaceLikeSettingsPayloads.ALL;
    private static final int SCOPE_SELECTED = SpaceLikeSettingsPayloads.SELECTED;

    private static double[] delaySteps() {
        double[] steps = new double[MAX_DELAY_SECONDS + 1];
        for (int i = 0; i <= MAX_DELAY_SECONDS; i++) {
            steps[i] = i;
        }
        return steps;
    }

    /** 点赞设置的读取/保存请求；非 null 表示正在提交或读取。 */
    private CompletableFuture<Result> pending;
    /** 参与名单的旁路读取；只用于空名单提示。 */
    private CompletableFuture<SpaceParticipationPayloads.Result> rosterPending;
    /** 正在拖动/按住的那个控件；松开或页面清理时解除捕获。 */
    private PhoneWidget captured;

    private boolean attempted;
    private boolean loaded;
    /** 读取失败提示键；null 表示没有读取错误。 */
    private String readError;
    /** 保存过程/结果提示键；null 表示没有可显示的保存状态。 */
    private String status;

    private boolean enabled;
    private int probability;
    private int delay;
    private int scope = SCOPE_ALL;

    /** 是否已经尝试读取参与名单（失败后不每帧重试）。 */
    private boolean rosterAttempted;
    /** 已保存的参与名单；null = 未读取或不可信，按未知处理。 */
    private Participation roster;

    private final PhoneSwitch enabledSwitch = new PhoneSwitch().onChange(value -> {
        enabled = value;
        edited();
    });
    private final PhoneDropdown scopeMenu = new PhoneDropdown().onChange(index -> {
        scope = index == 0 ? SCOPE_ALL : SCOPE_SELECTED;
        edited();
    });
    private final PhoneSlider chance = new PhoneSlider().onChange(value -> {
        probability = (int) Math.round(value * 100);
        edited();
    });
    private final PhoneStepper delayStepper = new PhoneStepper().steps(DELAY_STEPS).onChange(value -> {
        delay = (int) Math.round(value);
        edited();
    });

    @Override protected String title() { return label("title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        var rosterRequest = rosterPending;
        rosterPending = null;
        if (rosterRequest != null) rosterRequest.cancel(false);
        releaseCapture();
        loaded = false;
        attempted = false;
        readError = null;
        status = null;
        enabled = false;
        probability = 0;
        delay = 0;
        scope = SCOPE_ALL;
        roster = null;
        rosterAttempted = false;
        enabledSwitch.setValue(false);
        chance.setValue(0);
        delayStepper.setValue(0);
        scopeMenu.setExpanded(false).finishExpansion();
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (!attempted && SpaceClient.likeSettingsAvailable()) read();
        // 名单只在本页真的需要「仅参与名单」提示时才读，避免无谓请求。
        if (loaded && scope == SCOPE_SELECTED && !rosterAttempted
                && SpaceClient.participationAvailable()) readRoster();
    }

    /** 参数只在加载成功后可见、可改；保存提交中也先禁用，防止重复提交。 */
    private boolean editable() {
        return loaded && pending == null;
    }

    private void edited() {
        if ("saved".equals(status)) status = null;
        dirty();
    }

    private void read() {
        if (!current() || pending != null || !SpaceClient.likeSettingsAvailable()) return;
        attempted = true;
        readError = null;
        // 读取请求带合法占位参数；save=false 时服务端只读不写。
        var request = SpaceClient.randomLikeSettings(false, enabled, probability, delay, scope);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                readError = "read_failed";
            } else if (result.status() == Status.OK) {
                loaded = true;
                enabled = result.enabled();
                probability = result.probability();
                delay = result.delaySeconds();
                scope = result.scope() == SCOPE_SELECTED ? SCOPE_SELECTED : SCOPE_ALL;
                readError = null;
                status = null;
            } else {
                readError = result.status() == Status.UNAVAILABLE ? "unavailable" : "read_failed";
            }
            dirty();
        });
        dirty();
    }

    private void save() {
        if (!loaded || pending != null || !current() || !SpaceClient.likeSettingsAvailable()) return;
        status = "saving";
        var request = SpaceClient.randomLikeSettings(true, enabled, probability, delay, scope);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                status = "save_failed";
            } else if (result.status() == Status.OK) {
                // 以成功读回为准刷新草稿，确认服务器真的保存了这组值。
                loaded = true;
                enabled = result.enabled();
                probability = result.probability();
                delay = result.delaySeconds();
                scope = result.scope() == SCOPE_SELECTED ? SCOPE_SELECTED : SCOPE_ALL;
                status = "saved";
            } else {
                status = "save_failed";
            }
            dirty();
        });
        dirty();
    }

    /**
     * 读取已保存的参与名单，仅用于范围提示。
     *
     * <p>只有明确的成功回执（含有效已保存设置的 TOO_MANY_CONTACTS）才记为已知；失败、异常或
     * 空设置对象都保持 {@link #roster} 为 null，由页面显示条件说明。
     */
    private void readRoster() {
        if (!current() || rosterPending != null || !SpaceClient.participationAvailable()) return;
        rosterAttempted = true;
        var request = SpaceClient.participation(SpaceParticipationPayloads.Action.READ,
                ParticipationMode.SMART, List.of());
        rosterPending = request;
        request.whenComplete((result, error) -> {
            if (rosterPending != request || !current()) return;
            rosterPending = null;
            boolean valid = error == null && result.settings() != null
                    && (result.status() == SpaceParticipationPayloads.Status.OK
                    || result.status() == SpaceParticipationPayloads.Status.TOO_MANY_CONTACTS);
            roster = valid ? result.settings() : null;
            dirty();
        });
        dirty();
    }

    private void toggleEnabled() {
        if (!editable()) return;
        enabled = !enabled;
        enabledSwitch.setValue(enabled);
        edited();
    }

    private void releaseCapture() {
        var control = captured;
        captured = null;
        if (control == null) return;
        control.mouseReleased(0, 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
    }

    /** 让控件状态跟当前草稿与提交状态一致；只在布局里同步，渲染与命中共用结果。 */
    private void syncControls() {
        enabledSwitch.setValue(enabled);
        boolean editable = editable();
        enabledSwitch.setEnabled(editable);
        scopeMenu.setEnabled(editable);
        chance.setEnabled(editable);
        // 步进控件只跟随草稿值，不在点击后重排；一次点击就是整秒增减。
        delayStepper.setValue(delay);
        delayStepper.setEnabled(editable);
        enabledSwitch.colors(editable ? colors().accent() : colors().textMuted(), colors().neutralBg());
        scopeMenu.colors(colors().cardBg(), editable ? colors().textPrimary() : colors().textMuted(),
                colors().cardBg(), colors().accentSoft());
        chance.colors(colors().neutralBg(), editable ? colors().accent() : colors().textMuted());
        delayStepper.arrowColor(editable ? colors().accent() : colors().textMuted());
    }

    private List<SpaceSettingsLayout.Group> groups() {
        List<SpaceSettingsLayout.Row> rows = new ArrayList<>();
        List<SpaceSettingsLayout.Row> notes = new ArrayList<>();
        if (!SpaceClient.likeSettingsAvailable()) {
            rows.add(SpaceSettingsLayout.note(label("unavailable")));
        } else if (!loaded) {
            rows.add(SpaceSettingsLayout.note(label(attempted && readError != null ? readError : "loading")));
            if (readError != null) {
                rows.add(SpaceSettingsLayout.action(label("retry"), this::read));
            }
        } else {
            syncControls();
            rows.add(SpaceSettingsLayout.control(label("toggle_label"), enabledSwitch, this::toggleEnabled));
            scopeMenu.options(label("all_short"), label("selected_short"))
                    .selected(scope == SCOPE_SELECTED ? 1 : 0);
            rows.add(SpaceSettingsLayout.control(label("scope_label"), scopeMenu));
            if (!chance.dragging()) chance.setValue(probability / 100.0);
            rows.add(SpaceSettingsLayout.control(label("probability_label"),
                    label("percent", probability), chance));
            // 等待秒数与显式增减控件在同一行：数值在控件左侧，0–60 整秒逐格调节。
            rows.add(SpaceSettingsLayout.control(label("delay_label"),
                    () -> label("delay_seconds", delay), delayStepper));
            if (status != null) {
                rows.add(SpaceSettingsLayout.note(label(status)));
            }
        }
        notes.add(SpaceSettingsLayout.note(label("help")));
        if (loaded && scope == SCOPE_SELECTED) {
            if (roster == null) {
                notes.add(SpaceSettingsLayout.note(label("scope_unknown")));
            } else if (roster.selected().isEmpty()) {
                notes.add(SpaceSettingsLayout.note(label("scope_empty")));
            } else {
                notes.add(SpaceSettingsLayout.note(label("scope_count", roster.selected().size())));
            }
        }
        return List.of(SpaceSettingsLayout.group(label("section"), rows, notes));
    }

    private SpaceSettingsLayout.Layout layout() {
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups());
    }

    @Override protected int contentHeight() {
        return layout().totalHeight();
    }

    /** 固定动作条占用的底部高度；滚动内容到这里为止，按钮热区独立。 */
    @Override protected int bottomInset() {
        return SpaceSettingsLayout.actionsHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        var layout = layout();
        int view = contentViewHeight();
        g.enableScissor(x, y, x + w, y + view);
        try {
            SpaceSettingsLayout.render(g, font(), layout, x, y, colors());
        } finally {
            g.disableScissor();
        }
        SpaceSettingsLayout.renderGroupActions(g, font(), x, y, width(), view, colors(),
                label("cancel"), label("save"), pending == null,
                editable() && SpaceClient.likeSettingsAvailable());
    }

    @Override protected void onContentMoved(double x, double y) {
        if (captured != null) captured.mouseDragged(x, y);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        // 拖动类控件（概率滑块）需要松开事件；即使指针已移出内容区也要结束捕获。
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_RELEASE) {
            if (captured == null) return false;
            var control = captured;
            captured = null;
            control.mouseReleased(x, y, button);
            dirty();
            return true;
        }
        if (!primary(button, action) || !current() || y < 0) return false;

        int view = contentViewHeight();
        if (y >= view) {
            // 固定动作条与滚动内容分开判定：这里只认取消/保存，不再落到任何行。
            if (pending != null) return true;
            var actions = SpaceSettingsLayout.actions(width(), view);
            int hit = actions.hit(x, y);
            if (hit == SpaceSettingsLayout.ACTION_CANCEL) {
                PhoneOverlay.popPage();
                return true;
            }
            if (hit == SpaceSettingsLayout.ACTION_SAVE) {
                if (editable() && SpaceClient.likeSettingsAvailable()) save();
                return true;
            }
            return true;
        }

        var layout = layout();
        for (var row : layout.rows()) {
            if (row.widget() != null) {
                if (row.widget().mousePressed(x, y, button)) {
                    // 命中控件本身：开关自己翻转一次，滑块开始拖动。
                    captured = row.widget();
                    dirty();
                    return true;
                }
                // 整行命中：开关行点空白处也只切换一次，不再额外转发给控件。
                if (row.action() != null && row.hit(x, y)) {
                    row.action().run();
                    dirty();
                    return true;
                }
            }
            if (row.action() != null && row.widget() == null && row.hit(x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        if (scopeMenu.expanded()) {
            scopeMenu.setExpanded(false);
            dirty();
            return true;
        }
        return false;
    }

    private static String label(String key, Object... args) { return tr("random_like." + key, args); }
}
