package com.huhutalk.debug;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.SettingsRouteFixture;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.huhutalk.debug.DemoHostAcceptance.geometry;

/** Optional, read-only comparison of the actual group pickers. */
final class GroupPickerVisual {
    private final Minecraft mc;
    private final IPhonePage origin;
    private final String mode;
    private final UUID target;
    private final long started = System.nanoTime();
    private long at, stableAt;
    private List<?> previous = List.of();
    private String language;
    private boolean modern;
    private int step;
    private int routeStep;
    private final boolean route23 = "1".equals(System.getenv("HUHUTALK_ROUTE23"));
    private final List<IPhonePage> routePages = new ArrayList<>();
    private IPhonePage picker, destination, candidates;

    GroupPickerVisual(Minecraft mc, IPhonePage origin, String mode, UUID target) {
        this.mc = mc; this.origin = origin; this.mode = mode; this.target = target;
    }
    long elapsed() { return System.nanoTime() - started; }

    boolean frame(boolean settled) throws Exception {
        if (elapsed() >= 35_000_000_000L) throw new IllegalStateException("group picker timeout at " + step);
        if (!settled || (at != 0 && System.nanoTime() - at < 700_000_000L)) return false;
        if (route23 && routeStep < 21) return routeFrame();
        switch (step) {
            case 0 -> {
                require(mc.getSingleplayerServer() != null, "isolated local server required");
                if (language == null) {
                    language = mc.getLanguageManager().getSelected();
                    modern = HuhuTalkClientSettings.isModernChat();
                    language("zh_cn"); style(true);
                }
                var open = GroupChatPage.class.getDeclaredMethod("openSchedulingPicker");
                open.setAccessible(true); open.invoke(null);
                picker = PhoneOverlay.getCurrentPage();
                require(picker instanceof GroupChatPage && picker != origin, "scheduling picker did not open");
            }
            case 1 -> {
                requirePage(picker);
                var groups = groups();
                if (groups.isEmpty() || !groups.equals(previous) || field(picker, "pending") != null) {
                    previous = List.copyOf(groups); stableAt = System.nanoTime(); return false;
                }
                if (System.nanoTime() - stableAt < 700_000_000L) return false;
                require(groups.stream().anyMatch(g -> g.id().equals(target)), "fixture group missing: " + target);
                shot("groups"); style(false);
            }
            case 2 -> { requirePage(picker); shot("groups-classic"); style(true); }
            case 3 -> {
                requirePage(picker);
                input().value("__huhutalk_no_match_1222__");
                PhoneOverlay.requestRedraw();
            }
            case 4 -> {
                requirePage(picker);
                require(visibleGroups().isEmpty(), "unmatched search did not filter groups");
                int pad = geometry(picker, "pad"), header = geometry(picker, "headerHeight");
                int x = PhoneOverlay.getPhoneWidth() - pad - header / 2;
                int y = pad + input().preferredHeight(mc.font) / 2;
                if (SpaceVisualAcceptance.clickContent(picker, x, y, "clear group search") == null) return false;
                require(input().value().isEmpty(), "clear search did not clear input");
            }
            case 5 -> {
                requirePage(picker);
                require(visibleGroups().size() == groups().size(), "clearing search did not restore groups");
                var selected = groups().stream().filter(g -> g.id().equals(target)).findFirst().orElseThrow();
                input().value(selected.name());
                PhoneOverlay.requestRedraw();
            }
            case 6 -> {
                requirePage(picker);
                var groups = visibleGroups();
                int index = -1;
                for (int i = 0; i < groups.size(); i++) if (groups.get(i).id().equals(target)) index = i;
                require(index >= 0, "target group disappeared");
                if (!clickRow(picker, index)) return false;
                destination = PhoneOverlay.getCurrentPage();
                require(destination != picker, "group row did not navigate");
                Object selected = field(destination, "group");
                require(selected instanceof GroupChat.Group && ((GroupChat.Group) selected).id().equals(target),
                        "wrong group destination: " + target);
                String name = destination.getClass().getSimpleName();
                require(name.equals("GroupPlanPage") || (destination instanceof GroupChatPage
                        && "MEMBERS".equals(String.valueOf(field(destination, "view")))), "unexpected destination: " + name);
                require(destination instanceof GroupChatPage
                        && "MEMBERS".equals(String.valueOf(field(destination, "view"))), "modern management did not open MEMBERS");
                ChatCallUiAcceptanceDriver.put(AnchoredMenuAcceptance.MEMBER, mode + "/bgGroupId", target.toString());
            }
            case 7 -> {
                requirePage(destination); shot("group-settings"); PhoneOverlay.popPage(); destination = null;
                requirePage(picker); PhoneOverlay.popPage(); picker = null; requirePage(origin);
                var view = Class.forName(GroupChatPage.class.getName() + "$View");
                Object create = List.of(view.getEnumConstants()).stream().filter(v -> "CREATE".equals(v.toString())).findFirst().orElseThrow();
                var constructor = GroupChatPage.class.getDeclaredConstructor(view, GroupChat.Group.class);
                constructor.setAccessible(true);
                candidates = (IPhonePage) constructor.newInstance(create, null);
                PhoneOverlay.pushPage(candidates);
                previous = List.of(); stableAt = 0;
            }
            case 8 -> {
                requirePage(candidates);
                List<?> visible = (List<?>) method(candidates, "visibleCandidates").invoke(candidates);
                if (visible.size() < 2 || !visible.equals(previous) || field(candidates, "pending") != null) {
                    previous = List.copyOf(visible); stableAt = System.nanoTime(); return false;
                }
                if (System.nanoTime() - stableAt < 700_000_000L) return false;
                int top = geometry(candidates, "rowsTop"), height = geometry(candidates, "rowHeight");
                require(top + 2 * height <= geometry(candidates, "contentViewHeight"), "two candidate rows do not fit");
                if (!clickRow(candidates, 0)) return false;
                Set<?> selected = (Set<?>) field(candidates, "selected");
                var first = (GroupChat.Member) visible.get(0);
                var second = (GroupChat.Member) visible.get(1);
                require(selected.contains(first.actor()) && !selected.contains(second.actor()), "candidate selection failed");
            }
            case 9 -> { requirePage(candidates); shot("candidates-selected"); style(false); }
            case 10 -> { requirePage(candidates); shot("candidates-classic"); close(); return true; }
            default -> throw new IllegalStateException("invalid group picker step");
        }
        step++; at = System.nanoTime(); PhoneOverlay.requestRedraw(); return false;
    }

    private void routePush(IPhonePage page) { routePages.add(page); }
    private void routePop() {
        IPhonePage page = routePages.getLast(); requirePage(page);
        PhoneOverlay.popPage(); routePages.removeLast();
    }
    private boolean routeSelect() throws Exception {
        requirePage(picker);
        var groups = visibleGroups();
        if (field(picker, "pending") != null || groups.isEmpty()) return false;
        int index = -1;
        for (int i = 0; i < groups.size(); i++) if (groups.get(i).id().equals(target)) index = i;
        require(index >= 0, "route target group missing: " + target);
        return clickRow(picker, index);
    }
    private boolean routeFrame() throws Exception {
        switch (routeStep) {
            case 0 -> {
                require(mc.getSingleplayerServer() != null, "isolated local server required");
                language = mc.getLanguageManager().getSelected(); modern = HuhuTalkClientSettings.isModernChat();
                language("zh_cn"); style(true);
                Object group = field(origin, "group");
                require(group instanceof GroupChat.Group && ((GroupChat.Group) group).id().equals(target), "origin group mismatch");
                routePush(SettingsRouteFixture.home(true));
            }
            case 1 -> { shot("route23-before-home"); routePop(); style(false); routePush(SettingsRouteFixture.home(true)); }
            case 2 -> { shot("route23-before-classic"); routePop(); style(true); }
            case 3 -> { requirePage(origin); routePush(SettingsRouteFixture.plan((GroupChat.Group) field(origin, "group"))); }
            case 4 -> {
                if (!SettingsRouteFixture.ready(PhoneOverlay.getCurrentPage())) return false;
                shot("route23-before-plan"); routePop(); style(true);
            }
            case 5 -> { requirePage(origin); routePush(SettingsRouteFixture.home(false)); }
            case 6 -> { shot("route23-after-home"); routePop(); style(false); routePush(SettingsRouteFixture.home(false)); }
            case 7 -> { shot("route23-after-classic"); SettingsRouteFixture.openHomeGroup(PhoneOverlay.getCurrentPage());
                picker = PhoneOverlay.getCurrentPage(); routePush(picker); }
            case 8 -> {
                if (!routeSelect()) return false;
                IPhonePage members = PhoneOverlay.getCurrentPage(); routePush(members);
                require(members instanceof GroupChatPage && "MEMBERS".equals(String.valueOf(field(members, "view")))
                        && ((GroupChat.Group) field(members, "group")).id().equals(target), "wrong management destination");
            }
            case 9 -> {
                IPhonePage members = PhoneOverlay.getCurrentPage();
                if (!(Boolean) field(members, "optionsLoaded")) return false;
                shot("route23-after-members-classic"); style(true);
            }
            case 10 -> { shot("route23-after-members"); SettingsRouteFixture.openMembersBudget(PhoneOverlay.getCurrentPage());
                routePush(PhoneOverlay.getCurrentPage()); }
            case 11 -> {
                IPhonePage budget = PhoneOverlay.getCurrentPage();
                if (!SettingsRouteFixture.ready(budget)) return false;
                SettingsRouteFixture.budget(budget, target); shot("route23-after-budget"); routePop();
            }
            case 12 -> { routePop(); }
            case 13 -> { routePop(); picker = null; }
            case 14 -> { routePop(); requirePage(origin); }
            case 15 -> { routePush(SettingsRouteFixture.search()); }
            case 16 -> { shot("route23-after-search"); SettingsRouteFixture.openSearchBudget(PhoneOverlay.getCurrentPage());
                picker = PhoneOverlay.getCurrentPage(); routePush(picker); }
            case 17 -> {
                if (!routeSelect()) return false;
                routePush(PhoneOverlay.getCurrentPage());
            }
            case 18 -> {
                IPhonePage budget = PhoneOverlay.getCurrentPage();
                if (!SettingsRouteFixture.ready(budget)) return false;
                SettingsRouteFixture.budget(budget, target); shot("route23-after-search-budget"); routePop();
            }
            case 19 -> { routePop(); picker = null; }
            case 20 -> { routePop(); requirePage(origin); }
            default -> throw new IllegalStateException("invalid route step");
        }
        routeStep++; at = System.nanoTime(); PhoneOverlay.requestRedraw(); return false;
    }

    private PhoneTextArea input() throws Exception { return (PhoneTextArea) field(picker, "input"); }
    @SuppressWarnings("unchecked")
    private List<GroupChat.Group> visibleGroups() throws Exception {
        return (List<GroupChat.Group>) method(picker, "visibleGroups").invoke(picker);
    }
    private List<GroupChat.Group> groups() throws Exception {
        var result = new ArrayList<GroupChat.Group>();
        for (Object value : ((Map<?, ?>) field(picker, "groups")).values()) result.add((GroupChat.Group) value);
        return result;
    }
    private boolean clickRow(IPhonePage page, int index) throws Exception {
        int top = geometry(page, "rowsTop"), height = geometry(page, "rowHeight");
        int logical = top + index * height + height / 2;
        int offset = geometry(page, "scrollOffset"), y = logical - offset;
        if (y < top || y >= geometry(page, "contentViewHeight")) {
            SpaceVisualAcceptance.scrollContent(page, logical - top - height / 2 - offset);
            require(geometry(page, "scrollOffset") != offset, "row cannot be made visible");
            at = System.nanoTime(); return false;
        }
        return SpaceVisualAcceptance.clickContent(page, PhoneOverlay.getPhoneWidth() / 2, logical, "group picker row") != null;
    }
    private static Object field(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try { var f = type.getDeclaredField(name); f.setAccessible(true); return f.get(target); }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
    private static java.lang.reflect.Method method(Object target, String name) throws Exception {
        var m = target.getClass().getDeclaredMethod(name); m.setAccessible(true); return m;
    }
    private void requirePage(IPhonePage page) { require(PhoneOverlay.getCurrentPage() == page, "unexpected group picker page"); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private void shot(String name) throws Exception { StyleProbe.shot("bg-" + mode + "-" + name); }
    private void language(String code) {
        var manager = mc.getLanguageManager();
        if (!code.equals(manager.getSelected())) { manager.setSelected(code); manager.onResourceManagerReload(mc.getResourceManager()); }
    }
    private void style(boolean value) throws Exception {
        var f = HuhuTalkClientSettings.class.getDeclaredField("modernChat"); f.setAccessible(true); f.setBoolean(null, value);
        PhoneOverlay.requestRedraw();
    }
    void close() {
        while (!routePages.isEmpty() && PhoneOverlay.getCurrentPage() == routePages.getLast()) {
            PhoneOverlay.popPage(); routePages.removeLast();
        }
        routePages.clear();
        if (destination != null && PhoneOverlay.getCurrentPage() == destination) PhoneOverlay.popPage();
        if (candidates != null && PhoneOverlay.getCurrentPage() == candidates) PhoneOverlay.popPage();
        if (picker != null && PhoneOverlay.getCurrentPage() == picker) PhoneOverlay.popPage();
        destination = candidates = picker = null;
        if (language != null) {
            try { style(modern); } catch (Exception e) { throw new IllegalStateException("restore group picker style", e); }
            finally { language(language); language = null; }
        }
    }
}
