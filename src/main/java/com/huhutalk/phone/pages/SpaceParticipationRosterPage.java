package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.SpaceParticipationPayloads.Action;
import com.huhutalk.network.SpaceParticipationPayloads.Result;
import com.huhutalk.network.SpaceParticipationPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 「选择参与的女仆」子页。
 *
 * <p>父页进入前把当前已确认的 {@link Result} 里的联系人、已保存名单各复制一份，本页只持有
 * 这份独立草稿；{@code PhoneOverlay.pushPage} 会关闭并清理父页，因此本页不读取父页的
 * snapshot/selection。保存仍走 {@link SpaceClient#participation} 的 SELECTED 分支，资格
 * 判定留在服务端；原先已选但暂时不在联系人列表里的成员继续以勾选行显示，只有明确取消勾选
 * 才会从待保存名单移除。
 *
 * <p>布局、绘制、滚动与命中共用同一份 {@link RosterLayout}。顶部取消/保存和已选人数固定
 * 在滚动区之外；列表卡片、头像、姓名、状态和开关都随同一份行矩形滚动。
 */
final class SpaceParticipationRosterPage extends SpacePhonePage {
    /** 卡片左右外边距。 */
    private static final int CARD_SIDE_PX = 8;
    /** 行内左右留白。 */
    private static final int ROW_PAD_PX = 10;
    /** 行内上下留白。 */
    private static final int ROW_V_PAD_PX = 6;
    /** 头像与文字、文字与开关之间的间距。 */
    private static final int GAP_PX = 6;
    /** 卡片圆角。 */
    private static final int CARD_RADIUS_PX = 8;
    /** 卡内分隔线距卡片左右边。 */
    private static final int DIVIDER_PAD_PX = 10;
    /** 顶部动作按钮高度。 */
    private static final int BUTTON_H_PX = 26;
    /** 顶部动作按钮左右外边距。 */
    private static final int BUTTON_SIDE_PX = 8;
    /** 顶部取消与保存按钮之间的间距。 */
    private static final int BUTTON_GAP_PX = 8;
    /** 顶部内容留白。 */
    private static final int TOP_PAD_PX = 4;
    /** 窄屏下左右并排时给姓名保留的最小可读宽度。 */
    private static final int MIN_TEXT_PX = 24;

    private static final float COUNT_SCALE = 0.85f;
    private static final float STATUS_SCALE = 0.8f;
    private static final float NOTE_SCALE = 0.85f;
    private static final float BUTTON_SCALE = 0.9f;

    /** 下拉里固定列出的联系人；用有序映射同时去重并保留服务端顺序。 */
    private final Map<String, String> contacts = new LinkedHashMap<>();
    /** 打开本页时或恢复读取到的已保存名单，用于把暂时不可参与的行一直保留在列表里。 */
    private final LinkedHashSet<String> initialSelected = new LinkedHashSet<>();
    /** 当前草稿；只有明确切换勾选才会改动。 */
    private final LinkedHashSet<String> selection = new LinkedHashSet<>();
    /** 每个联系人自己的开关，避免多行共用同一个 bounds。 */
    private final Map<String, PhoneSwitch> switches = new LinkedHashMap<>();
    private final Runnable onSaved;

    private CompletableFuture<Result> pending;
    private boolean saving;
    private boolean loaded;
    /** 服务端明确回执为名单溢出时阻止再次提交截断名单。 */
    private boolean overflow;
    /** 失败/状态提示键后缀；null 表示当前没有错误。 */
    private String failure;
    /** 当前状态对应的恢复动作；null 表示没有可点的恢复入口。 */
    private Runnable retry;

    SpaceParticipationRosterPage(List<ParticipationContact> contacts, List<String> selected,
                                 Runnable onSaved) {
        if (contacts != null) {
            for (var contact : contacts) {
                if (contact != null && contact.id() != null) {
                    this.contacts.putIfAbsent(contact.id(), contact.name() == null ? "" : contact.name());
                }
            }
        }
        if (selected != null) initialSelected.addAll(selected);
        selection.addAll(initialSelected);
        loaded = true;
        this.onSaved = onSaved;
    }

    @Override protected String title() { return label("title"); }
    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override boolean survivesSessionChange() { return true; }

    @Override void clear() {
        var previous = pending;
        pending = null;
        if (previous != null) previous.cancel(false);
        contacts.clear();
        initialSelected.clear();
        selection.clear();
        switches.clear();
        loaded = false;
        saving = false;
        overflow = false;
        failure = null;
        retry = null;
        setScrollOffset(0);
    }

    /**
     * 会话切换后不再使用旧名单；保留页面本身是为了显示明确状态和「重试」恢复路径。
     * 旧草稿在 clear() 里被丢弃，重试会重新读取联系人后再建立草稿。
     */
    @Override void sessionChanged() {
        clear();
        failure = "read_failed";
        retry = this::reload;
    }

    @Override protected void onBack() {
        if (pending != null) return;
        super.onBack();
    }

    // ==================== 读取与保存 ====================

    /** 与父类 final 的 {@code available()} 区分：这里只判断参与名单接口是否可用。 */
    private boolean participationAvailable() {
        return SpaceClient.participationAvailable();
    }

    /** 草稿可改：已完成初始复制或恢复读取，且没有尚未结算的请求。 */
    private boolean editable() {
        return loaded && pending == null && participationAvailable();
    }

    /** 只有完整、未溢出且连接可用的草稿才能提交。空名单仍允许保存。 */
    private boolean canSave() {
        return editable() && !overflow && selection.size() <= Participation.MAX_CONTACTS;
    }

    private void reload() {
        if (!current() || pending != null || !participationAvailable()) return;
        saving = false;
        failure = null;
        retry = null;
        var request = SpaceClient.participation(Action.READ, ParticipationMode.SMART, List.of());
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            if (error != null) {
                loaded = false;
                clearDraftData();
                failure = "read_failed";
                retry = this::reload;
            } else if (result.status() == Status.TOO_MANY_CONTACTS) {
                // 溢出回执可能带截断联系人；不据此重建名单，也不允许继续提交。
                loaded = false;
                clearDraftData();
                overflow = true;
                failure = "too_many_contacts";
                retry = this::reload;
            } else if (result.status() == Status.OK && result.settings() != null) {
                apply(result.contacts(), result.settings().selected());
            } else {
                loaded = false;
                clearDraftData();
                failure = result.status() == Status.UNAVAILABLE ? "unavailable" : "read_failed";
                retry = this::reload;
            }
            dirty();
        });
        dirty();
    }

    private void save() {
        if (!canSave()) return;
        var submitted = List.copyOf(selection);
        saving = true;
        failure = null;
        retry = null;
        var request = SpaceClient.participation(Action.SAVE, ParticipationMode.SELECTED, submitted);
        pending = request;
        request.whenComplete((result, error) -> {
            if (pending != request || !current()) return;
            pending = null;
            saving = false;
            if (error != null) {
                // 失败保留草稿；重试仍提交同一份选择，不会按截断列表重建。
                failure = "save_failed";
                retry = this::save;
            } else if (result.status() == Status.OK) {
                var callback = onSaved;
                if (callback != null) callback.run();
                PhoneOverlay.popPage();
                return;
            } else if (result.status() == Status.TOO_MANY_CONTACTS) {
                // 服务端可能先写入再回执溢出：回复的已存选择与本次提交一致时承认保存成功，
                // 但仍标记溢出，之后不再允许按截断名单提交。
                overflow = true;
                retry = this::reload;
                if (sameSelection(submitted, result.settings())) {
                    failure = "saved_overflow";
                    var callback = onSaved;
                    if (callback != null) callback.run();
                } else {
                    failure = "too_many_contacts";
                }
            } else {
                failure = failureKey(result.status());
                // 资格数据过期时必须重新取得名单，而不是重发同一份被拒选择。
                retry = result.status() == Status.INVALID_SELECTION ? this::reload : this::save;
            }
            dirty();
        });
        dirty();
    }

    /** 写入后回执溢出时，只有服务端已存选择与本次提交完全一致才算保存成功。 */
    private static boolean sameSelection(List<String> submitted, Participation saved) {
        return saved != null && saved.mode() == ParticipationMode.SELECTED
                && new HashSet<>(submitted).equals(new HashSet<>(saved.selected()));
    }

    private void apply(List<ParticipationContact> contacts, List<String> selected) {
        clearDraftData();
        if (contacts != null) {
            for (var contact : contacts) {
                if (contact != null && contact.id() != null) {
                    this.contacts.putIfAbsent(contact.id(), contact.name() == null ? "" : contact.name());
                }
            }
        }
        if (selected != null) {
            initialSelected.addAll(selected);
            selection.addAll(selected);
        }
        loaded = true;
        saving = false;
        overflow = false;
        failure = null;
        retry = null;
    }

    private void clearDraftData() {
        contacts.clear();
        initialSelected.clear();
        selection.clear();
        switches.clear();
    }

    private void setSelected(String id, boolean selected) {
        if (!editable()) return;
        if (selected) {
            selection.add(id);
        } else {
            selection.remove(id);
        }
        var control = switches.get(id);
        if (control != null) control.setValue(selected);
        dirty();
    }

    private void toggle(String id) {
        setSelected(id, !selection.contains(id));
    }

    private PhoneSwitch switchFor(String id) {
        return switches.computeIfAbsent(id,
                key -> new PhoneSwitch().onChange(value -> setSelected(key, value)));
    }

    private static String failureKey(Status status) {
        return switch (status) {
            case UNAVAILABLE -> "unavailable";
            case TOO_MANY_CONTACTS -> "too_many_contacts";
            case INVALID_SELECTION -> "invalid_selection";
            case INVALID_SETTING -> "failed";
            case FAILED -> "save_failed";
            case OK -> "failed";
        };
    }

    // ==================== 布局 ====================

    /** 一条联系人行；available=false 表示原先已选、当前不在联系人列表里的成员。 */
    private record Entry(String id, String name, boolean available) {
    }

    /** 一条已定位的行；switch 坐标相对于行顶，绘制与命中共用。 */
    private record RowBox(Entry entry, List<FormattedCharSequence> nameLines,
                          List<FormattedCharSequence> statusLines, int top, int height,
                          int contentOffsetY, int switchX, int switchY,
                          int switchW, int switchH) {
    }

    private record RosterLayout(List<RowBox> rows, int cardX, int cardW, int clipTop,
                                List<FormattedCharSequence> hintLines, int hintTop,
                                int cardTop, int cardBottom,
                                List<FormattedCharSequence> noteLines, int noteTop,
                                int totalHeight) {
    }

    private record Rect(int x, int y, int w, int h) {
    }

    private record ActionRects(Rect cancel, Rect save) {
    }

    private List<Entry> entries() {
        var out = new ArrayList<Entry>();
        for (String id : initialSelected) {
            if (!contacts.containsKey(id)) out.add(new Entry(id, nameOf(id), false));
        }
        for (var contact : contacts.entrySet()) {
            out.add(new Entry(contact.getKey(), contact.getValue(), true));
        }
        return out;
    }

    private static String nameOf(String id) {
        for (var maid : MaidListCache.getList()) {
            if (maid != null && maid.stableId().equals(id)) {
                String name = maid.name();
                return name == null || name.isBlank() ? id : name;
            }
        }
        return id;
    }

    private String statusText(Entry entry) {
        boolean checked = selection.contains(entry.id());
        if (!entry.available()) {
            return label(checked ? "status_unavailable_selected" : "status_unavailable_unselected");
        }
        return label(checked ? "status_selected" : "status_unselected");
    }

    private boolean hasUnavailable() {
        for (String id : initialSelected) {
            if (!contacts.containsKey(id)) return true;
        }
        return false;
    }

    private int cardX() { return PhoneText.px(CARD_SIDE_PX); }

    private int cardW() { return Math.max(1, width() - 2 * cardX()); }

    private int switchWidth() { return PhoneSwitch.preferredHeightFor(font()) * 2; }

    private int switchHeight() { return PhoneSwitch.preferredHeightFor(font()); }

    /**
     * 头像占两行文字高度；极窄屏下先压缩头像，至少给姓名留出 {link #MIN_TEXT_PX}。
     */
    private int avatarSize() {
        int full = Math.max(1, 2 * lineHeight());
        int inner = Math.max(1, cardW() - 2 * PhoneText.px(ROW_PAD_PX));
        int allowed = inner - 2 * PhoneText.px(GAP_PX) - switchWidth() - PhoneText.px(MIN_TEXT_PX);
        if (allowed >= full) return full;
        int stackedAllowed = inner - PhoneText.px(GAP_PX) - PhoneText.px(MIN_TEXT_PX);
        return Math.max(1, Math.min(full, stackedAllowed));
    }

    private int countTop() { return PhoneText.px(TOP_PAD_PX); }

    private int countHeight() { return PhoneText.height(font(), PhoneText.scale(COUNT_SCALE)); }

    private int buttonTop() { return countTop() + countHeight() + PhoneText.px(4); }

    private int buttonHeight() { return PhoneText.px(BUTTON_H_PX); }

    private int toolbarHeight() { return buttonTop() + buttonHeight() + PhoneText.px(6); }

    private int statusTop() { return toolbarHeight(); }

    /** 状态文字可用宽度；右侧重试按钮会占位，绘制与换行都用这一份。 */
    private int statusTextWidth() {
        int maxW = Math.max(1, cardW() - 2 * PhoneText.px(ROW_PAD_PX));
        var retryRect = retryRect();
        if (retryRect != null) maxW = Math.max(1, maxW - retryRect.w() - PhoneText.px(GAP_PX));
        return maxW;
    }

    /** 长状态按可用宽度换行；高度、绘制和裁剪都从这份行列表来。 */
    private List<FormattedCharSequence> statusLines(String key) {
        float scale = PhoneText.scale(NOTE_SCALE);
        return font().split(Component.literal(label(key)),
                Math.max(1, (int) (statusTextWidth() / scale)));
    }

    private int statusHeight() {
        String key = statusKey();
        if (key == null) return 0;
        float scale = PhoneText.scale(NOTE_SCALE);
        return statusLines(key).size() * PhoneText.height(font(), scale) + PhoneText.px(6);
    }

    /** 固定工具区/状态区结束、滚动列表开始的内容坐标。 */
    private int contentClipTop() { return toolbarHeight() + statusHeight() + PhoneText.px(4); }

    private String statusKey() {
        if (!participationAvailable()) return "unavailable";
        if (pending != null) return saving ? "saving" : "loading";
        if (failure != null) return failure;
        if (overflow) return "too_many_contacts";
        if (loaded && selection.size() > Participation.MAX_CONTACTS) return "overflow";
        return null;
    }

    private RosterLayout layout() {
        int cardX = cardX();
        int cardW = cardW();
        int clipTop = contentClipTop();
        int avatar = avatarSize();
        int switchW = switchWidth();
        int switchH = switchHeight();
        int innerW = Math.max(1, cardW - 2 * PhoneText.px(ROW_PAD_PX));
        float nameScale = PhoneText.scale(1.0f);
        float statusScale = PhoneText.scale(STATUS_SCALE);
        float noteScale = PhoneText.scale(NOTE_SCALE);
        int minText = PhoneText.px(MIN_TEXT_PX);
        int preferredText = innerW - avatar - 2 * PhoneText.px(GAP_PX) - switchW;
        boolean stacked = preferredText < minText;
        int textW = stacked
                ? Math.max(1, innerW - avatar - PhoneText.px(GAP_PX))
                : Math.max(1, preferredText);

        List<FormattedCharSequence> hintLines = List.of();
        int hintTop = clipTop;
        int hintH = 0;
        // 空名单提示跟着滚动内容走；只要当前没有选中任何女仆就显示，避免只剩无勾选行时看不到后果。
        if (loaded && selection.isEmpty()) {
            hintLines = font().split(Component.literal(label("empty")),
                    Math.max(1, (int) ((cardW - 2 * PhoneText.px(ROW_PAD_PX)) / noteScale)));
            hintH = hintLines.size() * PhoneText.height(font(), noteScale);
        }
        int cardTop = clipTop + (hintH > 0 ? hintH + PhoneText.px(6) : 0);

        var rows = new ArrayList<RowBox>();
        int top = cardTop;
        int vpad = PhoneText.px(ROW_V_PAD_PX);
        if (loaded) {
            for (Entry entry : entries()) {
                var nameLines = font().split(Component.literal(entry.name()),
                        Math.max(1, (int) (textW / nameScale)));
                var rowStatusLines = font().split(Component.literal(statusText(entry)),
                        Math.max(1, (int) (textW / statusScale)));
                int nameH = nameLines.size() * PhoneText.height(font(), nameScale);
                int statusH = rowStatusLines.size() * PhoneText.height(font(), statusScale);
                int textH = nameH + PhoneText.px(1) + statusH;
                int contentH = Math.max(avatar, textH);
                int height;
                int contentOffsetY;
                int switchY;
                if (stacked) {
                    height = 2 * vpad + contentH + PhoneText.px(4) + switchH;
                    contentOffsetY = vpad;
                    switchY = vpad + contentH + PhoneText.px(4);
                } else {
                    height = Math.max(contentH, switchH) + 2 * vpad;
                    contentOffsetY = (height - contentH) / 2;
                    switchY = (height - switchH) / 2;
                }
                int switchX = cardX + cardW - PhoneText.px(ROW_PAD_PX) - switchW;
                rows.add(new RowBox(entry, nameLines, rowStatusLines, top, height, contentOffsetY,
                        switchX, switchY, switchW, switchH));
                top += height;
            }
        }
        int cardBottom = top;

        List<FormattedCharSequence> noteLines = List.of();
        int noteTop = cardBottom + PhoneText.px(6);
        int noteH = 0;
        if (loaded && hasUnavailable()) {
            noteLines = font().split(Component.literal(label("note_ineligible")),
                    Math.max(1, (int) ((cardW - 2 * PhoneText.px(ROW_PAD_PX)) / noteScale)));
            noteH = noteLines.size() * PhoneText.height(font(), noteScale);
        }
        int total = noteTop + noteH + PhoneText.px(8);
        return new RosterLayout(rows, cardX, cardW, clipTop, hintLines, hintTop,
                cardTop, cardBottom, noteLines, noteTop, total);
    }

    // ==================== 顶部固定工具区 ====================

    private ActionRects actionRects() {
        int side = PhoneText.px(BUTTON_SIDE_PX);
        int gap = PhoneText.px(BUTTON_GAP_PX);
        int w = Math.max(1, (width() - 2 * side - gap) / 2);
        int y = buttonTop();
        int h = buttonHeight();
        return new ActionRects(new Rect(side, y, w, h),
                new Rect(side + w + gap, y, w, h));
    }

    private Rect retryRect() {
        if (retry == null || pending != null || !participationAvailable()) return null;
        String text = label("retry");
        float scale = PhoneText.scale(NOTE_SCALE);
        int w = PhoneText.width(font(), text, scale) + 2 * PhoneText.px(6);
        int h = PhoneText.height(font(), scale) + 2 * PhoneText.px(2);
        int right = cardX() + cardW() - PhoneText.px(ROW_PAD_PX);
        return new Rect(right - w, statusTop() + PhoneText.px(1), w, h);
    }

    private void renderToolbar(GuiGraphics g, int originX, int originY) {
        String count = label("selected_count", loaded ? Integer.toString(selection.size()) : "—");
        float scale = PhoneText.scale(COUNT_SCALE);
        String shown = PhoneText.truncate(font(), count,
                Math.max(0, width() - 2 * PhoneText.px(ROW_PAD_PX)), scale);
        PhoneText.draw(g, font(), shown, originX + PhoneText.px(ROW_PAD_PX),
                originY + countTop(), colors().textSecondary(), scale);

        var actions = actionRects();
        drawAction(g, originX, originY, actions.cancel(), label("cancel"),
                pending == null, false);
        drawAction(g, originX, originY, actions.save(), label("save"), canSave(), true);

        int lineY = originY + toolbarHeight() - 1;
        g.fill(originX + PhoneText.px(BUTTON_SIDE_PX), lineY,
                originX + width() - PhoneText.px(BUTTON_SIDE_PX), lineY + 1, colors().divider());
    }

    private void drawAction(GuiGraphics g, int originX, int originY, Rect rect, String text,
                            boolean enabled, boolean primary) {
        int background;
        int textColor;
        if (primary) {
            background = enabled ? colors().accent() : colors().neutralBg();
            textColor = enabled ? colors().topBarText() : colors().neutralText();
        } else {
            background = colors().cardBg();
            textColor = enabled ? colors().textPrimary() : colors().textMuted();
        }
        PhoneShapes.fillRoundedRect(g, originX + rect.x(), originY + rect.y(),
                rect.w(), rect.h(), Math.max(1, rect.h() / 2), background);
        float scale = PhoneText.scale(BUTTON_SCALE);
        String shown = PhoneText.truncate(font(), text,
                Math.max(0, rect.w() - 2 * PhoneText.px(4)), scale);
        PhoneText.drawCenteredIn(g, font(), shown, originX + rect.x(), originY + rect.y(),
                rect.w(), rect.h(), textColor, scale);
    }

    private void renderStatus(GuiGraphics g, int originX, int originY, String key) {
        float scale = PhoneText.scale(NOTE_SCALE);
        int textX = originX + cardX() + PhoneText.px(ROW_PAD_PX);
        int textY = originY + statusTop() + PhoneText.px(1);
        int lineH = PhoneText.height(font(), scale);
        // 与 statusHeight() 共用同一份换行结果：状态区高度、绘制和下方滚动起点一致。
        for (var line : statusLines(key)) {
            PhoneText.draw(g, font(), line, textX, textY, colors().textSecondary(), scale);
            textY += lineH;
        }
        var retryRect = retryRect();
        if (retryRect != null) {
            PhoneShapes.fillRoundedRect(g, originX + retryRect.x(), originY + retryRect.y(),
                    retryRect.w(), retryRect.h(), Math.max(1, retryRect.h() / 2),
                    colors().accentSoft());
            String retryText = PhoneText.truncate(font(), label("retry"),
                    Math.max(0, retryRect.w() - 2 * PhoneText.px(4)), scale);
            PhoneText.drawCenteredIn(g, font(), retryText, originX + retryRect.x(),
                    originY + retryRect.y(), retryRect.w(), retryRect.h(),
                    colors().textPrimary(), scale);
        }
    }

    // ==================== PhonePage ====================

    @Override protected int contentHeight() {
        return layout().totalHeight();
    }

    @Override protected void renderContent(GuiGraphics g, int originX, int originY,
                                           int w, int h, float partialTick) {
        var layout = layout();
        renderToolbar(g, originX, originY);
        String status = statusKey();
        if (status != null) renderStatus(g, originX, originY, status);

        int view = contentViewHeight();
        int clipTop = layout.clipTop();
        if (clipTop >= view) return;
        g.enableScissor(originX, originY + clipTop, originX + w, originY + view);
        try {
            float noteScale = PhoneText.scale(NOTE_SCALE);
            int lineH = PhoneText.height(font(), noteScale);
            int hintY = originY + scrollY(layout.hintTop());
            for (var line : layout.hintLines()) {
                PhoneText.draw(g, font(), line, originX + layout.cardX() + PhoneText.px(ROW_PAD_PX),
                        hintY, colors().textSecondary(), noteScale);
                hintY += lineH;
            }

            if (layout.cardBottom() > layout.cardTop()) {
                PhoneShapes.fillRoundedRect(g, originX + layout.cardX(),
                        originY + scrollY(layout.cardTop()), layout.cardW(),
                        layout.cardBottom() - layout.cardTop(), PhoneText.px(CARD_RADIUS_PX),
                        colors().cardBg());
            }

            for (int i = 0; i < layout.rows().size(); i++) {
                var row = layout.rows().get(i);
                int rowTop = originY + scrollY(row.top());
                if (rowTop + row.height() <= originY + clipTop
                        || rowTop >= originY + view) continue;
                if (i < layout.rows().size() - 1) {
                    int dividerY = rowTop + row.height();
                    g.fill(originX + layout.cardX() + PhoneText.px(DIVIDER_PAD_PX), dividerY,
                            originX + layout.cardX() + layout.cardW() - PhoneText.px(DIVIDER_PAD_PX),
                            dividerY + 1, colors().divider());
                }
                renderRow(g, originX, originY, layout, row, rowTop);
            }

            int noteY = originY + scrollY(layout.noteTop());
            for (var line : layout.noteLines()) {
                if (noteY + lineH > originY + clipTop && noteY < originY + view) {
                    PhoneText.draw(g, font(), line,
                            originX + layout.cardX() + PhoneText.px(ROW_PAD_PX), noteY,
                            colors().textSecondary(), noteScale);
                }
                noteY += lineH;
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderRow(GuiGraphics g, int originX, int originY, RosterLayout layout,
                           RowBox row, int rowTop) {
        int avatar = avatarSize();
        int contentTop = rowTop + row.contentOffsetY();
        int nameH = row.nameLines().size() * PhoneText.height(font(), PhoneText.scale(1.0f));
        int statusH = row.statusLines().size()
                * PhoneText.height(font(), PhoneText.scale(STATUS_SCALE));
        int textH = nameH + PhoneText.px(1) + statusH;
        int contentH = Math.max(avatar, textH);

        int avatarX = originX + layout.cardX() + PhoneText.px(ROW_PAD_PX);
        int avatarY = contentTop + (contentH - avatar) / 2;
        SpaceDisplay.avatar(g, SpaceSubject.maid(row.entry().id()), avatarX, avatarY, avatar,
                colors().textMuted());

        int textX = avatarX + avatar + PhoneText.px(GAP_PX);
        int lineY = contentTop + (contentH - textH) / 2;
        float nameScale = PhoneText.scale(1.0f);
        for (var line : row.nameLines()) {
            PhoneText.draw(g, font(), line, textX, lineY, colors().textPrimary(), nameScale);
            lineY += PhoneText.height(font(), nameScale);
        }
        lineY += PhoneText.px(1);
        float statusScale = PhoneText.scale(STATUS_SCALE);
        int statusColor = row.entry().available() ? colors().textSecondary() : colors().textMuted();
        for (var line : row.statusLines()) {
            PhoneText.draw(g, font(), line, textX, lineY, statusColor, statusScale);
            lineY += PhoneText.height(font(), statusScale);
        }

        placeSwitch(row);
        switchFor(row.entry().id()).render(g, originX, originY);
    }

    /** 开关 bounds 以内容坐标落位；绘制与命中共用同一套行矩形与滚动换算。 */
    private void placeSwitch(RowBox row) {
        var control = switchFor(row.entry().id());
        boolean editable = editable();
        control.setEnabled(editable);
        control.colors(editable ? colors().accent() : colors().textMuted(), colors().neutralBg());
        control.setValue(selection.contains(row.entry().id()));
        int top = scrollY(row.top()) + row.switchY();
        control.bounds(row.switchX(), top, row.switchW(), row.switchH());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || y < 0) return false;

        int clipTop = contentClipTop();
        if (y < clipTop) {
            if (pending != null) return true;
            var actions = actionRects();
            if (hit(actions.cancel().x(), actions.cancel().y(),
                    actions.cancel().w(), actions.cancel().h(), x, y)) {
                PhoneOverlay.popPage();
                return true;
            }
            if (hit(actions.save().x(), actions.save().y(),
                    actions.save().w(), actions.save().h(), x, y)) {
                if (canSave()) save();
                return true;
            }
            var retryRect = retryRect();
            if (retryRect != null && hit(retryRect.x(), retryRect.y(),
                    retryRect.w(), retryRect.h(), x, y)) {
                retry.run();
                return true;
            }
            return true;
        }

        if (!editable()) return true;
        var layout = layout();
        int view = contentViewHeight();
        for (var row : layout.rows()) {
            int rowTop = scrollY(row.top());
            if (rowTop + row.height() <= clipTop || rowTop >= view) continue;
            placeSwitch(row);
            var control = switchFor(row.entry().id());
            if (control.mousePressed(x, y, button)) {
                dirty();
                return true;
            }
            if (hit(layout.cardX(), rowTop, layout.cardW(), row.height(), x, y)) {
                toggle(row.entry().id());
                return true;
            }
        }
        return false;
    }

    private static String label(String key, Object... args) {
        return tr("participation.roster." + key, args);
    }
}
