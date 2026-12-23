package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

/** Debug-only access to the real settings layouts and actions. */
public final class SettingsRouteFixture {
    private SettingsRouteFixture() {}
    private static Object field(Object object, String name) throws Exception {
        Field f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    private static Object call(Object object, String name) throws Exception {
        Method m = object.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(object);
    }
    private static String label(Row row) throws Exception {
        return (String) ((Supplier<?>) field(row, "label")).get();
    }
    public static IPhonePage home(boolean before) throws Exception {
        var page = new SettingsAppPage(); PhoneOverlay.pushPage(page);
        if (before) {
            @SuppressWarnings("unchecked") var groups = new ArrayList<Group>((List<Group>) field(page, "shortcuts"));
            var common = new ArrayList<Row>();
            for (var item : List.of(SettingsGuide.GROUP, SettingsGuide.BUDGET, SettingsGuide.STYLE,
                    SettingsGuide.DND, SettingsGuide.FPS, SettingsGuide.FONT))
                common.add(SettingsGuidePage.shortcut(item, item == SettingsGuide.GROUP ? "群聊调度" : item.label()));
            groups.set(groups.size() - 1, group(SettingsGuide.tr("common"), common, List.of()));
            Field f = SettingsAppPage.class.getDeclaredField("shortcuts"); f.setAccessible(true); f.set(page, groups);
        }
        return page;
    }
    public static IPhonePage plan(GroupChat.Group group) {
        var page = new GroupPlanPage(group); PhoneOverlay.pushPage(page); return page;
    }
    public static IPhonePage search() {
        var page = new SettingsGuidePage("每日额度"); PhoneOverlay.pushPage(page); return page;
    }
    public static void openHomeGroup(IPhonePage page) throws Exception {
        Layout layout = (Layout) call(page, "guideLayout");
        Row found = null; int groupCount = 0, budgetCount = 0;
        for (Row row : layout.rows()) {
            String label = label(row);
            if (label.equals("群聊管理")) { found = row; groupCount++; }
            if (label.equals("每日额度")) budgetCount++;
        }
        if (groupCount != 1 || budgetCount != 0 || found.action() == null || !found.enabled())
            throw new IllegalStateException("unexpected common settings rows");
        found.action().run();
    }
    public static void openSearchBudget(IPhonePage page) throws Exception {
        Layout layout = (Layout) call(page, "layout");
        for (Row row : layout.rows()) if (label(row).equals("每日额度")) {
            if (row.action() == null || !row.enabled()) throw new IllegalStateException("budget search disabled");
            row.action().run(); return;
        }
        throw new IllegalStateException("budget search result missing");
    }
    public static void openMembersBudget(IPhonePage page) throws Exception {
        for (Object section : (List<?>) call(page, "settingsSections")) {
            for (Object row : (List<?>) call(section, "rows")) {
                if ("群聊与额度管理".equals(call(row, "label"))) {
                    if (!((Boolean) call(row, "enabled"))) throw new IllegalStateException("budget row disabled");
                    ((Runnable) call(row, "activate")).run(); return;
                }
            }
        }
        throw new IllegalStateException("budget row missing");
    }
    public static boolean ready(IPhonePage page) throws Exception { return field(page, "snapshot") != null; }
    public static void budget(IPhonePage page, java.util.UUID target) throws Exception {
        if (!(page instanceof GroupBudgetPage) || !target.equals(field(page, "groupId"))
                || field(page, "simpleGroup") != null || field(page, "field") != null
                || field(page, "worldPreview") != null || field(page, "preset") != null
                || field(page, "suggested") != null || field(page, "target") != null
                || (Boolean) field(page, "review")) throw new IllegalStateException("unexpected budget page or draft");
    }
}
