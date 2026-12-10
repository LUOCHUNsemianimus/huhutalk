package com.huhutalk.debug;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceParticipationPayloads.Result;
import com.huhutalk.phone.PhoneOverlay;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static com.huhutalk.debug.GroupPhoneUiAcceptanceDriver.*;

/**
 * 「空间动态参与」主页面与指定名单子页的可复用驱动几何。
 *
 * <p>只读取页面自己产出的布局/控件矩形，再用真实触摸事件点击；不写入页面私有状态。
 * 主页面 {@code settingsLayout().rows()} 的 y 已含滚动偏移；名单行仍用逻辑坐标，
 * 需要在点击前换算成内容坐标。两者都先确保目标在可视区，滚动后由调用方重新取几何。
 */
final class GroupPhoneSpaceSettingsControls {
    /** 主页面下拉选项顺序，与 SpaceParticipationSettingsPage.MODE_ORDER 一致。 */
    private static final List<ParticipationMode> MODE_ORDER = List.of(
            ParticipationMode.OFF, ParticipationMode.SMART,
            ParticipationMode.SELECTED, ParticipationMode.ALL);

    private GroupPhoneSpaceSettingsControls() {
    }

    // ==================== 主页面 ====================

    static List<?> rows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "settingsLayout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    static PhoneDropdown modeMenu(PhonePage page) throws ReflectiveOperationException {
        return field(modeRow(rows(page)), "widget", PhoneDropdown.class);
    }

    static int modeOption(ParticipationMode mode) {
        int index = MODE_ORDER.indexOf(mode);
        require(index >= 0, "Unsupported participation mode: " + mode);
        return index;
    }

    /**
     * 展开下拉并点击目标模式。每次只前进一步：不在可视区时滚动并返回 false，
     * 调用方下一 tick 重新读取布局，直到选项本身可见后被真实点击。
     */
    static boolean chooseMode(PhonePage page, ParticipationMode mode) throws ReflectiveOperationException {
        var row = modeRow(rows(page));
        var menu = field(row, "widget", PhoneDropdown.class);
        if (!menu.expanded()) {
            if (!clickContentIfVisible(page, menu.x() + menu.width() / 2,
                    menu.y() + menu.height() / 2)) return false;
            menu.finishExpansion();
            return false;
        }
        int option = modeOption(mode);
        int y = menu.y() + menu.height() + option * menu.rowHeight() + menu.rowHeight() / 2;
        int x = menu.x() + menu.width() / 2;
        // 展开后行序不变；刷新一次几何，避免开关动画刚结束时用旧矩形。
        if (!clickContentIfVisible(page, x, y)) return false;
        if (mode == ParticipationMode.SELECTED) {
            var current = PhoneOverlay.getCurrentPage();
            require(current != null && current.getClass().getSimpleName().equals("SpaceParticipationRosterPage"),
                    "Participation dropdown did not open the roster");
        } else {
            var receipt = field(page, "snapshot", Result.class);
            require(field(page, "pending", Object.class) != null
                            || receipt != null && receipt.settings() != null && receipt.settings().mode() == mode,
                    "Participation dropdown did not submit " + mode + " at option " + option);
        }
        return true;
    }

    /**
     * 点击主页面「随机点赞」导航行：用真实导航类型加当前玩家文案定位，不依赖行号或固定位置。
     * 需要滚动时由 {@code clickContentIfVisible} 滚动并返回 false，调用方下一 tick
     * 重新读取布局矩形后再点。
     */
    static boolean clickLikeEntry(PhonePage page) throws ReflectiveOperationException {
        String expected = PhoneText.tr("gui.huhutalk.space.participation.random_like_entry");
        Object target = null;
        for (var row : rows(page)) {
            if (Boolean.TRUE.equals(field(row, "navigation", Boolean.class)) && expected.equals(rowLabel(row))) {
                target = row;
                break;
            }
        }
        require(target != null, "Participation settings has no random like entry");
        int x = field(target, "x", Integer.class) + field(target, "width", Integer.class) / 2;
        int y = field(target, "y", Integer.class) + field(target, "height", Integer.class) / 2;
        return clickContentIfVisible(page, x, y);
    }

    /** 点击主页面「互动节奏」导航行；跨场景入口迁离旧行号。 */
    static boolean clickTimingEntry(PhonePage page) throws ReflectiveOperationException {
        Object target = null;
        for (var row : rows(page)) {
            if (Boolean.TRUE.equals(field(row, "navigation", Boolean.class))) target = row;
        }
        require(target != null, "Participation settings has no timing entry");
        int x = field(target, "x", Integer.class) + field(target, "width", Integer.class) / 2;
        int y = field(target, "y", Integer.class) + field(target, "height", Integer.class) / 2;
        return clickContentIfVisible(page, x, y);
    }

    /** 点击主页面底部最后一个动作行（恢复智能安排）。 */
    static boolean clickRestore(PhonePage page) throws ReflectiveOperationException {
        Object target = null;
        for (var row : rows(page)) {
            if (Boolean.TRUE.equals(field(row, "actionRow", Boolean.class))) target = row;
        }
        require(target != null, "Participation settings has no restore action");
        int x = field(target, "x", Integer.class) + field(target, "width", Integer.class) / 2;
        int y = field(target, "y", Integer.class) + field(target, "height", Integer.class) / 2;
        return clickContentIfVisible(page, x, y);
    }

    private static Object modeRow(List<?> rows) throws ReflectiveOperationException {
        for (var row : rows) {
            if (field(row, "widget", PhoneWidget.class) instanceof PhoneDropdown) return row;
        }
        throw new IllegalStateException("Space participation dropdown missing");
    }

    /** 行标签由页面用当前语言解析；只读取渲染所用的同一份文案。 */
    private static String rowLabel(Object row) throws ReflectiveOperationException {
        Supplier<?> label = field(row, "label", Supplier.class);
        return (String) label.get();
    }

    private static boolean clickContentIfVisible(PhonePage page, int x, int contentY)
            throws ReflectiveOperationException {
        int view = layout(page, "contentViewHeight");
        if (contentY >= 0 && contentY < view) {
            clickContent(page, x, contentY);
            return true;
        }
        int offset = layout(page, "scrollOffset");
        scroll(page, 0, view, contentY < 0 ? 1 : -1);
        require(layout(page, "scrollOffset") != offset,
                "Cannot reveal participation control at " + contentY);
        return false;
    }

    // ==================== 指定名单子页 ====================

    static boolean rosterReady(PhonePage page) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(field(page, "loaded", Boolean.class))
                && field(page, "pending", Object.class) == null;
    }

    static Set<String> rosterSelection(PhonePage page) throws ReflectiveOperationException {
        return field(page, "selection", Set.class);
    }

    /** 名单页联系人 ID；用有类型的元素转换，避免原始 Map 元素按 Object 推断。 */
    static List<String> rosterContactIds(PhonePage page) throws ReflectiveOperationException {
        Map<?, ?> contacts = field(page, "contacts", Map.class);
        var ids = new ArrayList<String>();
        for (Object key : contacts.keySet()) ids.add((String) key);
        return List.copyOf(ids);
    }

    static Map<String, Boolean> rosterSwitchStates(PhonePage page) throws ReflectiveOperationException {
        var states = new LinkedHashMap<String, Boolean>();
        var switches = field(page, "switches", Map.class);
        for (var key : switches.keySet()) {
            states.put((String) key, ((PhoneSwitch) switches.get(key)).value());
        }
        return states;
    }

    static List<?> rosterRows(PhonePage page) throws ReflectiveOperationException {
        var layout = method(page.getClass(), "layout").invoke(page);
        return (List<?>) method(layout.getClass(), "rows").invoke(layout);
    }

    static String rosterEntryId(Object row) throws ReflectiveOperationException {
        var entry = method(row.getClass(), "entry").invoke(row);
        return (String) method(entry.getClass(), "id").invoke(entry);
    }

    /** 名单可点击滚动区上边界：顶部固定工具区/状态区之下，命中前必须用真实 clipTop。 */
    static int rosterClipTop(PhonePage page) throws ReflectiveOperationException {
        var rosterLayout = method(page.getClass(), "layout").invoke(page);
        return layout(rosterLayout, "clipTop");
    }

    /**
     * 点名单行的开关：只在名单 layout.clipTop 到 contentViewHeight 的可视区内点击；
     * 目标当前被固定工具区盖住（在其上方）时向上滚，在下方时向下滚。
     * 需要滚动时返回 false，调用方下一 tick 重新读取布局与滚动偏移后再点。
     */
    static boolean toggleRosterContact(PhonePage page, String id) throws ReflectiveOperationException {
        Object target = null;
        for (var row : rosterRows(page)) {
            if (id.equals(rosterEntryId(row))) {
                target = row;
                break;
            }
        }
        require(target != null, "Roster row is missing for " + id);
        int clipTop = rosterClipTop(page);
        int view = layout(page, "contentViewHeight");
        require(clipTop < view, "Roster list has no visible area: " + clipTop + ".." + view);
        int x = field(target, "switchX", Integer.class) + field(target, "switchW", Integer.class) / 2;
        int logicalY = field(target, "top", Integer.class) + field(target, "switchY", Integer.class)
                + field(target, "switchH", Integer.class) / 2;
        int contentY = logicalY - layout(page, "scrollOffset");
        if (contentY >= clipTop && contentY < view) {
            clickContent(page, x, contentY);
            return true;
        }
        int offset = layout(page, "scrollOffset");
        scroll(page, clipTop, view, contentY < clipTop ? 1 : -1);
        require(layout(page, "scrollOffset") != offset,
                "Cannot reveal roster switch at " + contentY + " inside [" + clipTop + ", " + view + ")");
        return false;
    }

    // ==================== 底部固定动作条（SpaceSettingsLayout 子页） ====================

    /**
     * 底部固定动作条的真实几何：直接调用生产布局的 {@code SpaceSettingsLayout.actions(width, view)}，
     * 与页面渲染/命中共用同一份矩形，不复制按钮位置与高度常量。
     */
    static Object fixedActions(PhonePage page) throws ReflectiveOperationException {
        var layoutType = Class.forName("com.huhutalk.phone.pages.SpaceSettingsLayout");
        return method(layoutType, "actions", int.class, int.class)
                .invoke(null, width(), layout(page, "contentViewHeight"));
    }

    /**
     * 点击底部固定动作条的取消/保存。动作条位于滚动视口之下（y ≥ contentViewHeight），
     * 不能用只接受视口内坐标的 {@code clickContent}，但仍是真实触摸链。
     */
    static void clickFixedAction(PhonePage page, boolean save) throws ReflectiveOperationException {
        var actions = fixedActions(page);
        int x = layout(actions, save ? "saveX" : "cancelX") + layout(actions, "buttonWidth") / 2;
        int y = layout(actions, "y") + layout(actions, "height") / 2;
        int view = layout(page, "contentViewHeight");
        require(y >= view, "Fixed action bar is inside the scrolling viewport: " + y + " < " + view);
        clickLocal(x, PhoneOverlay.getStatusBarHeight() + layout(page, "contentTop") + y);
    }

    /** 点击名单页顶部固定工具区的取消或保存按钮。 */
    static void clickRosterAction(PhonePage page, boolean save) throws ReflectiveOperationException {
        var actions = method(page.getClass(), "actionRects").invoke(page);
        var rect = method(actions.getClass(), save ? "save" : "cancel").invoke(actions);
        int x = layout(rect, "x") + layout(rect, "w") / 2;
        int y = layout(rect, "y") + layout(rect, "h") / 2;
        clickContent(page, x, y);
    }
}
