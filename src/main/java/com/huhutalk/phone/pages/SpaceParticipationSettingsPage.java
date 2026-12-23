package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceParticipationPayloads.Action;
import com.huhutalk.network.SpaceParticipationPayloads.Result;
import com.huhutalk.network.SpaceParticipationPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * 「空间动态参与」主页面。
 *
 * <p>设置视图复用 {@link SpaceSettingsLayout} 的分组标题、共享圆角卡片、卡内分隔线、
 * 组下说明和导航行；本页只负责把成功读回的 {@link Participation} 交给布局，并在原
 * ACTION/READ/SAVE/RESTORE 路径上提交。加载、保存、成功和失败都由同一份
 * {@link SpaceSettingsLayout.Layout} 驱动绘制、内容高度和命中，避免三处各算一遍。
 *
 * <p>指定名单编辑已拆到同包的 {@link SpaceParticipationRosterPage}：本页只把当前已确认的
 * 联系人和已保存选择复制过去。子页保存成功后返回本页，本页重新从服务端读回并显示成功提示；
 * 取消、返回或保存失败都不会改写父页的已保存模式。
 */
final class SpaceParticipationSettingsPage extends SpacePhonePage {
    static final String TITLE_KEY = "gui.huhutalk.space.participation.title";

    /** 下拉选项顺序：关闭、智能安排、我来选择、所有符合条件的好友女仆。 */
    private static final List<ParticipationMode> MODE_ORDER = List.of(
            ParticipationMode.OFF, ParticipationMode.SMART,
            ParticipationMode.SELECTED, ParticipationMode.ALL);

    private Result snapshot;
    private Status failure;
    /** 失败来自写入（SAVE/RESTORE）而不是读取，用于区分失败提示。 */
    private boolean failureOnWrite;
    private CompletableFuture<Result> pending;
    private boolean saving;
    /** 成功提示键后缀（saved/restored）；null 表示没有成功提示。 */
    private String success;
    /** 子页保存成功后的一次性提示；必须比父页 clear() 和返回后的自动 READ 生存更久，故独立于 success。 */
    private boolean rosterSavedHint;
    private boolean needsRead = true;

    /** 随机点赞摘要：独立于参与模式的读回，只接受明确 OK。 */
    private CompletableFuture<SpaceLikeSettingsPayloads.Result> likePending;
    private boolean likeAttempted;
    private SpaceLikeSettingsPayloads.Result likeSummary;
    private String likeError;
    /** 互动节奏摘要：同样独立读取，未结算或失败时不填默认值。 */
    private CompletableFuture<SpaceInteractionTimingPayloads.Result> timingPending;
    private boolean timingAttempted;
    private SpaceInteractionTimingPayloads.Result timingSummary;
    private String timingError;

    private final PhoneDropdown modeMenu = new PhoneDropdown().onChange(this::chooseMode);

    static void open() {
        PhoneOverlay.pushPage(new SpaceParticipationSettingsPage());
    }

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void notice(SpaceClient.Update update) {
        if (update == SpaceClient.Update.SESSION_CHANGED) super.notice(update);
    }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        snapshot = null;
        failure = null;
        failureOnWrite = false;
        saving = false;
        success = null;
        rosterSavedHint = false;
        needsRead = true;
        resetLikeSummary();
        resetTimingSummary();
        modeMenu.setExpanded(false).finishExpansion();
        setScrollOffset(0);
    }

    @Override void update(long now) {
        if (needsRead && SpaceClient.participationAvailable()) read();
        // 两个摘要各自按能力独立读取；参与读回失败不影响它们，反之亦然。
        if (!likeAttempted && SpaceClient.likeSettingsAvailable()) readLikeSummary();
        if (!timingAttempted && SpaceClient.timingAvailable()) readTimingSummary();
    }

    private void read() {
        if (!current() || pending != null || !SpaceClient.participationAvailable()) return;
        // 显式刷新同时重新取得两个子页摘要；子页返回时页面已经 clear，会走同一路径。
        resetLikeSummary();
        resetTimingSummary();
        readLikeSummary();
        readTimingSummary();
        exchange(Action.READ, ParticipationMode.SMART, List.of());
    }

    private void readLikeSummary() {
        if (!current() || likePending != null || !SpaceClient.likeSettingsAvailable()) return;
        likeAttempted = true;
        likeError = null;
        // 只读请求带合法占位参数；save=false 时服务端不会写入。
        var request = SpaceClient.randomLikeSettings(false, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
        likePending = request;
        request.whenComplete((result, error) -> {
            if (likePending != request || !current()) return;
            likePending = null;
            if (error != null) {
                likeSummary = null;
                likeError = "summary_read_failed";
            } else if (result.status() == SpaceLikeSettingsPayloads.Status.OK) {
                likeSummary = result;
                likeError = null;
            } else {
                likeSummary = null;
                likeError = result.status() == SpaceLikeSettingsPayloads.Status.UNAVAILABLE
                        ? "summary_unavailable" : "summary_read_failed";
            }
            dirty();
        });
        dirty();
    }

    private void readTimingSummary() {
        if (!current() || timingPending != null || !SpaceClient.timingAvailable()) return;
        timingAttempted = true;
        timingError = null;
        var request = SpaceClient.interactionTiming(false, 0, 0);
        timingPending = request;
        request.whenComplete((result, error) -> {
            if (timingPending != request || !current()) return;
            timingPending = null;
            if (error != null) {
                timingSummary = null;
                timingError = "summary_read_failed";
            } else if (result.status() == SpaceInteractionTimingPayloads.Status.OK) {
                timingSummary = result;
                timingError = null;
            } else {
                timingSummary = null;
                timingError = result.status() == SpaceInteractionTimingPayloads.Status.UNAVAILABLE
                        ? "summary_unavailable" : "summary_read_failed";
            }
            dirty();
        });
        dirty();
    }

    private void resetLikeSummary() {
        var previous = likePending;
        likePending = null;
        if (previous != null) previous.cancel(false);
        likeAttempted = false;
        likeSummary = null;
        likeError = null;
    }

    private void resetTimingSummary() {
        var previous = timingPending;
        timingPending = null;
        if (previous != null) previous.cancel(false);
        timingAttempted = false;
        timingSummary = null;
        timingError = null;
    }

    private void restore() {
        exchange(Action.RESTORE, ParticipationMode.SMART, List.of());
    }

    private void exchange(Action action, ParticipationMode mode, List<String> selected) {
        if (!current() || pending != null || !SpaceClient.participationAvailable()) return;
        needsRead = false;
        modeMenu.setExpanded(false).finishExpansion();
        setScrollOffset(0);
        failure = null;
        failureOnWrite = false;
        success = null;
        boolean write = action != Action.READ;
        saving = write;
        var request = SpaceClient.participation(action, mode, selected);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            saving = false;
            boolean rosterSaved = rosterSavedHint;
            rosterSavedHint = false;
            if (error != null) {
                failure = Status.FAILED;
                failureOnWrite = write;
                snapshot = null;
            } else {
                snapshot = result;
                if (result.status() != Status.OK) {
                    failure = result.status();
                    failureOnWrite = write;
                } else if (rosterSaved) {
                    // 子页写入成功后回本页：先完成这次真实读回，再报告刚发生的保存。
                    success = "roster_saved";
                } else {
                    success = action == Action.RESTORE ? "restored" : write ? "saved" : null;
                }
            }
            dirty();
        });
        dirty();
    }

    private void chooseMode(int index) {
        if (index < 0 || index >= MODE_ORDER.size()) return;
        choose(MODE_ORDER.get(index));
    }

    private void choose(ParticipationMode mode) {
        if (pending != null) return;
        if (mode == ParticipationMode.SELECTED) {
            if (snapshot == null || snapshot.settings() == null
                    || snapshot.status() == Status.TOO_MANY_CONTACTS) {
                // 读回不可用或名单溢出时不进入截断名单；下一次布局按已保存模式重设下拉。
                dirty();
                return;
            }
            editSelected();
            return;
        }
        exchange(Action.SAVE, mode, List.of());
    }

    /** 名单编辑交给子页：只复制当前已确认的联系人与已存选择，父页不再持有编辑草稿。 */
    private void editSelected() {
        if (!current() || pending != null || !SpaceClient.participationAvailable()) return;
        var viewed = snapshot;
        var saved = savedSettings();
        if (viewed == null || saved == null || viewed.status() == Status.TOO_MANY_CONTACTS) return;
        var contacts = viewed.contacts();
        if (contacts == null) contacts = List.of();
        PhoneOverlay.pushPage(new SpaceParticipationRosterPage(contacts, saved.selected(),
                () -> rosterSavedHint = true));
    }

    /** 只有成功读回、且 TOO_MANY_CONTACTS 仍带有效设置或写入被拒时读回的已保存值才可作为显示源。 */
    private Participation savedSettings() {
        if (snapshot == null || snapshot.settings() == null) return null;
        return switch (snapshot.status()) {
            case OK, TOO_MANY_CONTACTS, INVALID_SELECTION -> snapshot.settings();
            default -> null;
        };
    }

    private String statusText() {
        if (pending != null) return label(saving ? "saving" : "loading");
        if (failure != null) {
            return switch (failure) {
                case INVALID_SETTING -> label("invalid_setting");
                case INVALID_SELECTION -> label("invalid_selection");
                case TOO_MANY_CONTACTS -> label("too_many_contacts");
                case UNAVAILABLE -> label("unavailable");
                case FAILED -> label(failureOnWrite ? "save_failed" : "read_failed");
                case OK -> null;
            };
        }
        return success == null ? null : label(success);
    }

    private List<SpaceSettingsLayout.Group> groups() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        boolean available = SpaceClient.participationAvailable();
        Participation saved = available ? savedSettings() : null;

        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        var notes = new ArrayList<SpaceSettingsLayout.Row>();
        if (!available) {
            rows.add(SpaceSettingsLayout.note(label("unavailable")));
        } else if (saved != null) {
            syncMode(saved);
            rows.add(SpaceSettingsLayout.control(label("mode_label"), modeMenu));
            rows.add(SpaceSettingsLayout.note(label(modeDescriptionKey(saved.mode()))));
            if (saved.mode() == ParticipationMode.SELECTED) {
                // 名单溢出时仍显示真实已选人数和提示，但入口禁用，避免提交被截断的名单。
                rows.add(SpaceSettingsLayout.nav(label("edit_selected"),
                        () -> label("selected_count", saved.selected().size()), this::editSelected)
                        .enabled(pending == null && snapshot.status() != Status.TOO_MANY_CONTACTS));
            }
        } else {
            String status = statusText();
            rows.add(SpaceSettingsLayout.note(status != null ? status : label("loading")));
        }
        if (available) {
            notes.add(SpaceSettingsLayout.note(label("note_manual")));
            notes.add(SpaceSettingsLayout.note(label("note_eligible")));
            notes.add(SpaceSettingsLayout.note(label("note_server")));
            String status = statusText();
            if (saved != null && status != null) {
                notes.add(SpaceSettingsLayout.note(status));
            }
        }
        groups.add(SpaceSettingsLayout.group(label("section_auto"), rows, notes));

        // 两个子页入口保持原有可用性与路由；摘要只显示真实读回或明确未知状态。
        var others = new ArrayList<SpaceSettingsLayout.Row>();
        if (SpaceClient.likeSettingsAvailable()) {
            others.add(SpaceSettingsLayout.nav(label("random_like_entry"),
                    this::likeSummaryText, () -> PhoneOverlay.pushPage(new SpaceLikeSettingsPage())));
        }
        others.add(SpaceSettingsLayout.nav(label("timing_entry"),
                this::timingSummaryText, () -> PhoneOverlay.pushPage(new SpaceInteractionTimingPage())));
        groups.add(SpaceSettingsLayout.group(label("section_other"), others, List.of()));

        if (available) {
            var actions = new ArrayList<SpaceSettingsLayout.Row>();
            // 参与读/写结算前禁用刷新与恢复，避免与页面请求卫护互相打断。
            actions.add(SpaceSettingsLayout.action(label("reload"), this::read)
                    .enabled(pending == null));
            actions.add(SpaceSettingsLayout.action(label("restore"), this::restore)
                    .enabled(pending == null));
            groups.add(SpaceSettingsLayout.group(null, actions, List.of()));
        }
        return groups;
    }

    private String likeSummaryText() {
        if (!SpaceClient.likeSettingsAvailable()) return label("summary_unavailable");
        if (likeError != null) return label(likeError);
        if (likeSummary == null) return label("summary_loading");
        return likeSummary.enabled() ? label("summary_like_on", likeSummary.probability())
                : label("summary_like_off");
    }

    private String timingSummaryText() {
        if (!SpaceClient.timingAvailable()) return label("summary_unavailable");
        if (timingError != null) return label(timingError);
        if (timingSummary == null) return label("summary_loading");
        return label("summary_timing", timingSummary.firstSeconds(), timingSummary.intervalSeconds());
    }

    /** 控件状态跟当前已保存值与提交状态一致；渲染和命中共用下一次布局里的同一份 bounds。 */
    private void syncMode(Participation saved) {
        boolean editable = pending == null;
        modeMenu.options(MODE_ORDER.stream()
                        .map(mode -> label(modeOptionKey(mode)))
                        .toArray(String[]::new))
                .selected(modeIndex(saved.mode()));
        modeMenu.setEnabled(editable);
        modeMenu.colors(colors().cardBg(), editable ? colors().textPrimary() : colors().textMuted(),
                colors().cardBg(), colors().accentSoft());
    }

    private SpaceSettingsLayout.Layout settingsLayout() {
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups());
    }

    // ==================== PhonePage ====================

    @Override protected int contentHeight() {
        return settingsLayout().totalHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        var layout = settingsLayout();
        int view = contentViewHeight();
        g.enableScissor(x, y, x + w, y + view);
        try {
            SpaceSettingsLayout.render(g, font(), layout, x, y, colors());
        } finally {
            g.disableScissor();
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0) return false;
        return clickSettings(x, y, button);
    }

    private boolean clickSettings(double x, double y, int button) {
        if (y >= contentViewHeight()) return false;
        var layout = settingsLayout();
        for (var row : layout.rows()) {
            if (row.widget() != null && row.widget().mousePressed(x, y, button)) {
                dirty();
                return true;
            }
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                dirty();
                return true;
            }
        }
        if (modeMenu.expanded()) {
            modeMenu.setExpanded(false);
            dirty();
            return true;
        }
        return false;
    }

    private static String modeOptionKey(ParticipationMode mode) {
        return "mode_" + mode.name().toLowerCase(Locale.ROOT);
    }

    private static String modeDescriptionKey(ParticipationMode mode) {
        return "mode_desc_" + mode.name().toLowerCase(Locale.ROOT);
    }

    private static int modeIndex(ParticipationMode mode) {
        int index = MODE_ORDER.indexOf(mode);
        return index < 0 ? 0 : index;
    }

    private static String label(String key, Object... args) { return tr("participation." + key, args); }
}
