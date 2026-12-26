package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.core.social.AutonomyService;
import com.huhutalk.core.social.SocialPolicyStore.Rhythm;
import com.huhutalk.core.social.AutonomyService.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

/** Shared server autonomy controls for both phone styles. */
public final class AutonomyPage extends PhonePage {
    private final UUID group;
    private Action requested, preview, submitted;
    private State original;
    private int groupMinutes, privateMinutes, spaceMinutes;
    private boolean initialized, waitingWrite, needRead = true;
    private long previewStart;
    private String writeMessage;
    private boolean previewDrawn, customExpanded;
    private Row rhythmBar;
    private SocialSettingsPage host;
    private boolean dirty, loadedMemory, confirmOnly;
    private final Row[] tracks = new Row[3];
    private int dragging = -1;
    private int dragLeft, dragWidth;

    static AutonomyPage inline(SocialSettingsPage parent) {
        var page = new AutonomyPage(AutonomyService.WORLD,null);
        page.host = parent;
        return page;
    }
    void expand() { customExpanded = true; }
    boolean busy() { return preview != null || waitingWrite || customExpanded; }
    boolean writing() { return waitingWrite; }
    void refreshInline() { needRead = true; initialized = false; dirty = loadedMemory = false; }
    boolean backInline() {
        if (waitingWrite) return true;
        if (preview != null) { cancel(); return true; }
        if (!customExpanded) return false;
        fold();
        return true;
    }
    private void fold() {
        dirty = loadedMemory = customExpanded = false;
        initialized = false;
        dragging = -1;
        PhoneOverlay.requestRedraw();
    }
    private void change(int i,int minutes) {
        if (i == 0) groupMinutes = minutes;
        else if (i == 1) privateMinutes = minutes;
        else spaceMinutes = minutes;
        dirty = true;
        PhoneOverlay.requestRedraw();
    }
    boolean dragStart(double x,double y) {
        if (host == null || preview != null || !host.canChangeRhythm() || !allowed(Action.INTERVALS,AutonomyClient.state())) return false;
        for (int i=0;i<3;i++) {
            var r = tracks[i];
            if (r == null || !r.hit(x,y)) continue;
            dragging = i; dragLeft = r.x()+PhoneText.px(12);
            dragWidth = Math.max(1,r.width()-2*PhoneText.px(12));
            dragMove(x); return true;
        }
        return false;
    }
    void dragMove(double x) {
        if (dragging >= 0 && host.canChangeRhythm() && preview == null)
            change(dragging, 5 + (int)Math.round(Math.clamp((x-dragLeft)/dragWidth,0,1)*235));
    }
    void dragEnd() { dragging = -1; }
    void inlineRender(GuiGraphics g,int x,int y) { renderContent(g,x,y,width(),contentViewHeight(),0); }
    int inlineHeight() { return layout().totalHeight(); }
    boolean inlineClick(double x,double y) {
        if (dragStart(x,y)) { dragEnd(); return true; }
        return onContentClick(x,y,0,1);
    }

    private AutonomyPage(UUID group, Action requested) { this.group = group; this.requested = requested; this.confirmOnly = requested != null && AutonomyClient.supportsUnified(); }
    public static void open(UUID group) {
        if (group == null || !AutonomyClient.available()) return;
        if (!AutonomyClient.supportsUnified()) PhoneOverlay.pushPage(new AutonomyPage(group,null));
        else if (AutonomyService.WORLD.equals(group)) SocialSettingsPage.openRhythm();
        else PhoneOverlay.pushPage(new GroupBudgetPage(group));
    }
    public static void openConfirm(UUID group, Action action) {
        if (group != null && action != null && action != Action.READ && action != Action.INTERVALS && AutonomyClient.available())
            PhoneOverlay.pushPage(new AutonomyPage(group, action));
    }
    static String tr(String key, Object... args) { return PhoneText.tr("gui.huhutalk.autonomy." + key, args); }
    @Override protected String title() { return tr(confirmOnly ? "review" : "title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override public void onOpen() { initialized = false; needRead = true; AutonomyClient.bind(group); }
    @Override public void onClose() { AutonomyClient.cancelPreview(); preview = null; }
    @Override public boolean onBackPressed() {
        if (confirmOnly && !waitingWrite) { cancel(); return false; }
        if (preview == null) { if (customExpanded) { customExpanded = false; PhoneOverlay.requestRedraw(); return true; } return false; }
        cancel(); return true;
    }
    private void cancel() {
        AutonomyClient.cancelPreview(); preview = null; original = null;
        if (host == null) setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    void updateState() { update(); }
    private void update() {
        if (!AutonomyClient.bind(group)) { cancel(); return; }
        boolean pending = AutonomyClient.pending();
        State s = AutonomyClient.state();
        if (preview != null && (s != original || System.nanoTime() - previewStart >= 175_000_000_000L)) { cancel(); needRead = true; }
        if (waitingWrite && !pending) {
            waitingWrite = false; needRead = false; initialized = false; customExpanded = false;
            Status result = AutonomyClient.writeStatus(group);
            dirty = loadedMemory = false;
            if (host != null && result == Status.OK) host.refreshAfterRhythm();
            writeMessage = result == null ? "write_unknown" : result == Status.OK ? (AutonomyService.rhythmAction(submitted) ? null : "write_ok") : "status_" + result.name();
        }
        if (preview == null && !pending && !waitingWrite && (needRead || s == null && writeMessage == null)) {
            if (AutonomyClient.refresh()) { needRead = false; initialized = false; }
            return;
        }
        if (!pending && s != null && s.status() == Status.OK && !initialized) {
            var m = s.minutes();
            if (m != null) { groupMinutes = m.group(); privateMinutes = m.privateChat(); spaceMinutes = m.space(); }
            initialized = true;
            if (host!=null && m!=null && m.rhythm()==null && host.activeRhythm()!=null) {
                groupMinutes=host.activeRhythm().groupMinutes;
                privateMinutes=host.activeRhythm().privateMinutes;
                spaceMinutes=host.activeRhythm().spaceMinutes;
            }
            if (requested != null) { Action a = requested; requested = null; start(a); }
        }
    }
    private boolean allowed(Action action, State s) {
        return !AutonomyClient.pending() && AutonomyService.eligible(action, s);
    }
    private void start(Action action) {
        State s = AutonomyClient.state();
        if (!allowed(action, s) || !AutonomyClient.beginPreview()) {
            if (confirmOnly) writeMessage = "status_STALE";
            return;
        }
        writeMessage = null; previewDrawn = false; original = s; preview = action; previewStart = System.nanoTime(); if (host == null) setScrollOffset(0); else host.showRhythm(); PhoneOverlay.requestRedraw();
    }
    private void confirm() {
        if (!previewDrawn) return;
        if (preview == null || original != AutonomyClient.state() || !allowed(preview, original)
                || System.nanoTime() - previewStart >= 175_000_000_000L) { cancel(); needRead = true; return; }
        Action action = preview; submitted = action; preview = null; original = null;
        if (AutonomyClient.confirm(action, action == Action.INTERVALS ? groupMinutes : 0,
                action == Action.INTERVALS ? privateMinutes : 0, action == Action.INTERVALS ? spaceMinutes : 0)) waitingWrite = true;
        else { AutonomyClient.cancelPreview(); needRead = false; writeMessage = "write_unknown"; }
        PhoneOverlay.requestRedraw();
    }
    private String interval(int n) { return n == 0 ? tr("follow") : tr("minutes", n); }
    private void edit(int which) {
        int current = which == 0 ? groupMinutes : which == 1 ? privateMinutes : spaceMinutes;
        State before = AutonomyClient.state();
        Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr("interval" + which), Math.max(5, current), 5, 240, n -> {
            if (PhoneOverlay.getCurrentPage() != (host == null ? this : host) || AutonomyClient.state() != before || preview != null) return;
            change(which,n);
            PhoneOverlay.requestRedraw();
        }));
    }
    private void chooseRhythm(int index, State s) {
        if (!allowed(Action.INTERVALS, s)) return;
        if (host != null && !host.canChangeRhythm()) return;
        if (host != null && index != 3) {
            start(new Action[]{Action.UNIFIED_SAVE, Action.UNIFIED_DAILY, Action.UNIFIED_ACTIVE}[index]);
            return;
        }
        if (index == 3) {
            if (customExpanded && host == null) { customExpanded = false; return; }
            var m = s.minutes();
            if (host!=null && !m.hasSavedCustom() && m.rhythm()==null && host.activeRhythm()!=null) {
                groupMinutes=host.activeRhythm().groupMinutes;
                privateMinutes=host.activeRhythm().privateMinutes;
                spaceMinutes=host.activeRhythm().spaceMinutes;
                customExpanded=true; dirty=true; loadedMemory=false; PhoneOverlay.requestRedraw(); return;
            }
            groupMinutes = m.hasSavedCustom() ? m.savedGroup() : m.group();
            privateMinutes = m.hasSavedCustom() ? m.savedPrivate() : m.privateChat();
            spaceMinutes = m.hasSavedCustom() ? m.savedSpace() : m.space();
            customExpanded = true;
            dirty = true; loadedMemory = m.hasSavedCustom();
        } else {
            customExpanded = false;
            start(new Action[]{Action.RHYTHM_SAVE, Action.RHYTHM_DAILY, Action.RHYTHM_ACTIVE}[index]);
        }
        PhoneOverlay.requestRedraw();
    }
    private Row button(String key, Action action, State s) {
        return formButton(tr(key), () -> start(action), true).enabled(allowed(action, s));
    }
    private Layout layout() {
        update();
        var groups = new ArrayList<Group>();
        var rows = new ArrayList<Row>();
        State s = AutonomyClient.state();
        rhythmBar = null;
        java.util.Arrays.fill(tracks,null);
        if (preview != null) {
            rows.add(text(tr("action_" + preview.name())));
            if (!AutonomyService.rhythmAction(preview)) rows.add(note(tr(preview == Action.RESET_MINE || preview == Action.UNLIMIT_MINE || preview == Action.RESTORE_MINE ? "mineScope" : "worldScope")));
            if (original.world() != null && (preview == Action.RESET_WORLD || preview == Action.UNLIMIT_WORLD || preview == Action.RESTORE_WORLD)) {
                World w = original.world();
                rows.add(note(tr("worldLimits", w.legacyUnlimited() || w.unlimited() ? "∞" : w.limit(), w.unlimited() ? "∞" : w.eventsLimit())));
                rows.add(text(tr("calls", w.used(), w.unlimited() || w.legacyUnlimited() ? "∞" : Math.max(0L, (long)w.limit() - w.used()))));
                rows.add(text(tr("events", w.eventsUsed(), w.unlimited() ? "∞" : Math.max(0L, (long)w.eventsLimit() - w.eventsUsed()))));
            } else if (original.mine() != null && (preview == Action.RESET_MINE || preview == Action.UNLIMIT_MINE || preview == Action.RESTORE_MINE)) {
                Mine m = original.mine(); rows.add(note(tr("mineLimit", m.unlimited() ? "∞" : m.limit()))); rows.add(text(tr("mineUsage", m.used(), m.unlimited() ? "∞" : Math.max(0L, (long)m.limit() - m.used()))));
            }
            if (preview == Action.RESET_WORLD) rows.add(note(tr("resetWorldHint")));
            if (preview == Action.UNLIMIT_WORLD || preview == Action.UNLIMIT_MINE) rows.add(note(tr("unlimitHint")));
            if (!AutonomyService.rhythmAction(preview)) { rows.add(note(tr("history"))); rows.add(note(tr("cost"))); rows.add(note(tr("utc"))); }
            if (preview == Action.RESTORE_MINE || preview == Action.RESTORE_WORLD) rows.add(note(tr("restoreHint")));
            if (AutonomyService.rhythmAction(preview)) {
                Rhythm r = switch (preview) { case RHYTHM_SAVE, UNIFIED_SAVE -> Rhythm.SAVE; case RHYTHM_DAILY, UNIFIED_DAILY -> Rhythm.DAILY; case RHYTHM_ACTIVE, UNIFIED_ACTIVE -> Rhythm.ACTIVE; default -> Rhythm.CUSTOM; };
                rows.add(text(tr("interval0") + ": " + interval(r == Rhythm.CUSTOM ? groupMinutes : r.groupMinutes)));
                rows.add(text(tr("interval1") + ": " + interval(r == Rhythm.CUSTOM ? privateMinutes : r.privateMinutes)));
                rows.add(text(tr("interval2") + ": " + interval(r == Rhythm.CUSTOM ? spaceMinutes : r.spaceMinutes)));
                rows.add(note(tr("rhythmCost")));
            }
            rows.add(formButton(tr("confirm"), this::confirm, true));
            rows.add(formButton(tr("cancel"), () -> { cancel(); if (confirmOnly) PhoneOverlay.popPage(); }, false));
            groups.add(group(tr("review"), rows, List.of()));
        } else if (writeMessage != null && !waitingWrite) {
            rows.add(note(tr(writeMessage)));
            if (confirmOnly) rows.add(formButton(tr("done40"), PhoneOverlay::popPage, true));
            else rows.add(formButton(tr("retry"), () -> { writeMessage = null; needRead = true; }, false));
            groups.add(group("", rows, List.of()));
        } else if (waitingWrite || s == null || s.status() != Status.OK) {
            rows.add(note(tr(waitingWrite || AutonomyClient.pending() ? "loading" : s == null ? "retryHint" : "status_" + s.status().name())));
            rows.add(formButton(tr("retry"), () -> { needRead = true; }, false).enabled(!AutonomyClient.pending()));
            groups.add(group("", rows, List.of()));
        } else {
            if (confirmOnly) {
                groups.add(group("", List.of(note(tr("status_STALE")),formButton(tr("done40"),PhoneOverlay::popPage,false)),List.of()));
                return groupLayout(font(),width(),0,groups);
            }
            if (AutonomyClient.supportsRhythm() && s.minutes() != null) {
                var m = s.minutes();
                rhythmBar = text(" "); rows.add(rhythmBar);
                if (host == null) rows.add(note(m.rhythm() == null ? tr("rhythmFollowing") : tr("rhythmCurrent", tr("rhythm_" + m.rhythm().name()))));
                Rhythm base = host == null ? null : host.activeRhythm();
                rows.add(text(tr("rhythmSummary", interval(base != null && m.group()==0 && m.rhythm()==null ? base.groupMinutes : m.group()),
                        interval(base != null && m.privateChat()==0 && m.rhythm()==null ? base.privateMinutes : m.privateChat()),
                        interval(base != null && m.space()==0 && m.rhythm()==null ? base.spaceMinutes : m.space()))));
                if (host != null) rows.add(formButton(tr(customExpanded ? "fold40" : "expand40"), () -> {
                    if (customExpanded) fold();
                    else { customExpanded = true; PhoneOverlay.requestRedraw(); }
                },false).enabled(host.canChangeRhythm() && s.canManageWorld()));
                if (!s.canManageWorld()) rows.add(note(tr("noPermission")));
                if (customExpanded && s.canManageWorld()) {
                    if (host == null || loadedMemory) rows.add(note(tr(m.hasSavedCustom() ? "customSaved" : "customStarting")));
                    for (int i = 0; i < 3; i++) {
                        int n = i, value = i == 0 ? groupMinutes : i == 1 ? privateMinutes : spaceMinutes;
                        rows.add(nav(tr("interval" + i), () -> interval(value), () -> edit(n)));
                        if (host != null) {
                            tracks[i] = text(" "); rows.add(tracks[i]);
                        } else rows.add(formButton(tr("followFor", tr("interval" + i)), () -> {
                            if (n == 0) groupMinutes = 0; else if (n == 1) privateMinutes = 0; else spaceMinutes = 0;
                        }, false));
                    }
                    if (host == null || dirty) rows.add(button("save", Action.INTERVALS, s));
                }
                groups.add(group(tr("rhythmTitle"), rows, List.of()));
                rows = new ArrayList<>();
            }
            if (host != null) return groupLayout(font(),width(),0,groups);
            World w = s.world();
            if (w != null) {
                rows.add(text(tr("calls", w.total(), w.unlimited() || w.legacyUnlimited() ? "∞" : Math.max(0L, (long)w.limit()-w.used()))));
                rows.add(text(tr("events", w.eventsTotal(), w.unlimited() ? "∞" : Math.max(0L, (long)w.eventsLimit()-w.eventsUsed()))));
                rows.add(button("resetWorld", Action.RESET_WORLD, s));
                rows.add(button(w.unlimited() ? "restore" : "unlimit", w.unlimited() ? Action.RESTORE_WORLD : Action.UNLIMIT_WORLD, s));
                if (!s.canManageWorld() || w.paused() || w.reason() == Reason.PENDING || w.limit() <= 0 || w.eventsLimit() <= 0)
                    rows.add(note(tr("worldDisabled")));
                groups.add(group(tr("world"), rows, List.of()));
            }
            if (!AutonomyService.WORLD.equals(group)) {
                rows = new ArrayList<>(); Mine m = s.mine();
                if (m == null) rows.add(note(tr("mineUnavailable")));
                else {
                    rows.add(text(tr("mineUsage", m.used(), m.unlimited() ? "∞" : Math.max(0L, (long)m.limit()-m.used()))));
                    rows.add(button("reset", Action.RESET_MINE, s));
                    rows.add(button(m.unlimited() ? "restore" : "unlimit", m.unlimited() ? Action.RESTORE_MINE : Action.UNLIMIT_MINE, s));
                    if (!s.canManageMine()) rows.add(note(tr("mineDisabled")));
                }
                groups.add(group(tr("mine"), rows, List.of(note(tr("separate")))));
            }
            rows = new ArrayList<>();
            if (!AutonomyClient.supportsRhythm()) {
            for (int i = 0; i < 3; i++) {
                int n = i, value = i == 0 ? groupMinutes : i == 1 ? privateMinutes : spaceMinutes;
                rows.add(nav(tr("interval" + i), () -> interval(value), () -> edit(n)).enabled(s.canManageWorld()));
                rows.add(formButton(tr("followFor", tr("interval" + i)), () -> {
                    if (n == 0) groupMinutes = 0; else if (n == 1) privateMinutes = 0; else spaceMinutes = 0;
                }, false).enabled(s.canManageWorld()));
            }
            rows.add(note(tr("intervalHint")));
            rows.add(button("save", Action.INTERVALS, s));
            if (!s.canManageWorld()) rows.add(note(tr("noPermission")));
            groups.add(group(tr("intervals"), rows, List.of()));
            }
        }
        return groupLayout(font(), width(), scrollOffset(), groups);
    }
    @Override protected int contentHeight() { return layout().totalHeight(); }
    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        Layout l = layout(); SpaceSettingsLayout.render(g, font(), l, x, y, colors());
        if (rhythmBar != null) {
            State s = AutonomyClient.state(); Rhythm current = s.minutes().rhythm();
            if (host != null && current == null) current = host.activeRhythm();
            int left = x + rhythmBar.x() + PhoneText.px(4), top = y + rhythmBar.y() + PhoneText.px(2);
            int width = rhythmBar.width() - PhoneText.px(8), height = rhythmBar.height() - PhoneText.px(4);
            int tint = ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF8EAF0) : colors().accentSoft();
            int accent = ChatPage.modern() ? ModernInbox.rose() : colors().topBarBg();
            int ink = ChatPage.modern() ? ModernInbox.ink() : colors().textPrimary();
            PlanBar.box(g, left, top, width, height, tint);
            for (int i = 0; i < 4; i++) {
                int a = left + width * i / 4, b = left + width * (i + 1) / 4;
                boolean active = current != null && current.ordinal() == i;
                if (active) PlanBar.box(g, a + 1, top + 1, b - a - 2, height - 2, accent);
                else if (i == 3 && customExpanded && (host == null || dirty)) PlanBar.box(g, a + 1, top + 1, b - a - 2, height - 2, net.minecraft.util.FastColor.ARGB32.lerp(.32f, tint, accent));
                PlanBar.text(g, tr("rhythm_" + Rhythm.values()[i].name()), a, top, b - a, height, active ? -1 : ink, .85f, true);
            }
        }
        for (int i=0;i<tracks.length;i++) {
            var t=tracks[i]; if (t==null) continue;
            int value = i==0 ? groupMinutes : i==1 ? privateMinutes : spaceMinutes;
            int left=x+t.x()+PhoneText.px(12), cy=y+t.y()+t.height()/2;
            int w0=t.width()-2*PhoneText.px(12), dot=PhoneText.px(4);
            int fill=(int)Math.round(w0*Math.clamp((value-5)/235.0,0,1));
            int color=ChatPage.modern()?ModernInbox.rose():colors().topBarBg();
            PlanBar.box(g,left,cy-2,w0,4,colors().accentSoft());
            if (fill>0) PlanBar.box(g,left,cy-2,fill,4,color);
            PlanBar.box(g,left+fill-dot,cy-dot,dot*2,dot*2,color);
        }
        if (preview != null) previewDrawn = true;
    }
    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || y < 0 || host == null && y >= contentViewHeight()) return false;
        Layout l = layout();
        if (rhythmBar != null && rhythmBar.hit(x, y)) {
            int left = rhythmBar.x() + PhoneText.px(4), width = rhythmBar.width() - PhoneText.px(8);
            if (x >= left && x < left + width) chooseRhythm(PlanBar.index((int)x - left, width), AutonomyClient.state());
            return true;
        }
        for (Row row : l.rows()) if (row.action() != null && row.hit(x, y)) { row.action().run(); return true; }
        return false;
    }
}
