package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import static com.huhutalk.phone.pages.PlanBar.*;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import com.huhutalk.network.transport.PacketDistributor;

import static com.huhutalk.api.phone.ui.PhoneText.px;

/** Shared schedule editor for the active group plan host and connection. */
public final class GroupPlanPanel {
    private final GroupPlanHost host;
    private final GroupChat.Group group;
    private final Session session = Session.current();
    private Snapshot snapshot;
    private Quote world;
    private RhythmResult rhythm;
    private int draftMinutes;
    private Values active, remembered, draft;
    private Plan target;
    private UUID pending;
    private long deadline, retry, animation, savedUntil;
    private int previous = -1;
    private boolean expanded, confirming, writing, dragging;
    private String status = "";

    GroupPlanPanel(GroupPlanHost host, GroupChat.Group group) {
        this.host = host;
        this.group = group;
    }

    private boolean live() {
        return PhoneOverlay.isVisible() && GroupPlanHost.currentPanel() == this
                && session.equals(Session.current()) && AutonomyClient.supportsUnified();
    }

    private boolean schedule() { return snapshot.owner() && !snapshot.disabled() && GroupPlanPage.hasMaid(host.roster().get()); }
    private boolean usable() { return snapshot != null && pending == null && retry == 0 && live(); }
    private String unavailable() {
        if (snapshot.disabled()) return tr("disabled");
        if (!snapshot.owner()) return tr("owner40");
        return GroupPlanPage.tr("maid_required");
    }

    void refresh() {
        if (!live() || pending != null) return;
        writing = false;
        retry = 0;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        var read = new PanelRequest(new Request(pending, group.id(), null, Plan.CUSTOM, false, false), null);
        PacketDistributor.sendToServer(new RhythmRequest(read, 0, false));
        PhoneOverlay.requestRedraw();
    }

    void tick() {
        if (!live()) {
            snapshot = null;
            pending = null;
            writing = false;
            retry = 0;
            if (confirming) cancel();
            return;
        }
        long now = System.nanoTime();
        if (retry != 0 && now >= retry) refresh();
        if (pending != null && now >= deadline) clear(tr("retry"));
        if (savedUntil != 0 && now >= savedUntil) {
            if (status.equals(tr("saved"))) status = "";
            savedUntil = 0;
        }
        if (animation != 0 && now - animation >= 160_000_000L) animation = 0;
        if (pending != null || retry != 0 || animation != 0 || savedUntil != 0)
            PhoneOverlay.requestRedraw();
    }

    public static void receiveRhythm(RhythmResult packet, Player player) {
        var panel = GroupPlanHost.currentPanel();
        if (panel != null) panel.accept(packet, player);
    }

    private void accept(RhythmResult packet, Player player) {
        var linked = packet.pace().linked();
        var response = linked.panel();
        var result = response.result();
        long now = System.nanoTime();
        if (!live() || player != session.player()
                || !matchesRequest(group.id(), pending, deadline, result.group(), result.id(), now)) return;
        pending = null;
        boolean wasWriting = writing;
        writing = false;
        if (result.status() == Status.BUSY && !wasWriting) {
            retry = now + 300_000_000L;
        } else if (result.status() == Status.OK && wasWriting) {
            status = tr("saved");
            savedUntil = now + 2_000_000_000L;
            cancel();
            refresh();
        } else if (result.status() == Status.OK && result.data() != null && response.active() != null) {
            if (snapshot != null && result.data().current() != snapshot.current()) {
                previous = snapshot.current().ordinal();
                animation = now;
            }
            snapshot = result.data();
            rhythm = packet;
            world = linked.quote();
            active = response.active();
            remembered = response.remembered();
            var choice = host.initialPlan().get();
            if (choice != null) chooseRhythm(choice);
        } else {
            switch (result.status()) {
                case STALE -> { clear(tr("stale")); refresh(); }
                case DENIED -> clear(tr("denied"));
                default -> clear(tr("retry"));
            }
        }
        PhoneOverlay.requestRedraw();
    }

    static boolean matchesRequest(UUID group, UUID pending, long deadline,
                                  UUID responseGroup, UUID responseId, long now) {
        return pending != null && group.equals(responseGroup) && pending.equals(responseId) && now - deadline < 0;
    }

    private void clear(String message) {
        snapshot = null;
        pending = null;
        retry = 0;
        writing = false;
        status = message;
        cancel();
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.plan_panel." + key, args);
    }
    private boolean funded() {
        return snapshot.funding() == Funding.SOLE || snapshot.funding() == Funding.SELF || snapshot.funding() == Funding.SHARED;
    }
    String sponsor() {
        if (snapshot == null) return tr("manage");
        return tr(snapshot.paused() ? "paused" : switch(snapshot.funding()) {
            case SELF -> "self";
            case SHARED -> "shared";
            default -> "off";
        });
    }

    private void cancel() {
        target = null;
        draft = null;
        boolean resetScroll = confirming;
        confirming = false;
        if (resetScroll) host.resetScroll().run();
        dragging = false;
        PhoneOverlay.requestRedraw();
    }
    boolean back() {
        if (pending != null) return false;
        if (draft != null) cancel();
        else if (expanded) expanded = false;
        else return false;
        PhoneOverlay.requestRedraw();
        return true;
    }
    private Values showing() { return draft == null ? active : draft; }
    private boolean canManage() {
        return GroupDialoguePaymentClient.available(session.connection()) && GroupDialoguePaymentClient.secure(session.connection());
    }
    private String source() {
        if (snapshot.paused()) return tr("paused");
        return switch (snapshot.funding()) {
            case SOLE -> tr("solo");
            case UNAVAILABLE -> tr("insecure");
            default -> sponsor();
        };
    }
    private String forecast(Values v) {
        if (!funded()) return tr("missing");
        if (v.units() < 0) return tr("noLimit",source());
        return tr("estimate",source(),BudgetPreset.remaining(v.units(),snapshot.used())/2);
    }
    static final int BAR = 20, INFO = 49, FOLD = 77, DETAIL = 101, WAIT = 124;

    int height() { return snapshot == null ? px(58) : rhythmHeight(); }

    boolean click(int x, int y, int width) {
        tick();
        if (snapshot != null) return clickRhythm(x, y, width);
        if (pending == null && retry == 0 && at(y, 27, 52) && x >= px(6) && x < width - px(6)) {
            status = "";
            refresh();
        }
        return true;
    }

    boolean startDrag(int x, int y, int width) {
        if (!usable() || !expanded || confirming || !schedule() || !at(y, WAIT + 18, 157)
                || x < px(6) || x >= width - px(6)) return false;
        dragging = true;
        move(x, width);
        return true;
    }

    void move(int x, int width) {
        if (!dragging || !usable()) return;
        double fraction = Math.max(0, Math.min(1, (x - px(10)) / (double) Math.max(1, width - px(20))));
        editRhythm(showing(), 5 + (int) Math.round(fraction * 235));
    }

    void stop() { dragging = false; }

    void render(GuiGraphics g, int x, int y, int width, ColorScheme colors) {
        tick();
        if (snapshot != null) {
            renderRhythm(g, x, y, width, colors);
            return;
        }
        int left = x + px(6), w = width - px(12);
        boolean waiting = pending != null || retry != 0;
        text(g, !live() ? tr("unavailable") : waiting ? tr("loading") : status,
                left, y, w, px(25), colors.textPrimary(), .85f, true);
        if (!waiting && live()) {
            box(g, left, y + px(27), w, px(25), colors.accentSoft());
            text(g, GroupBudgetPage.tr("refresh"), left, y + px(27), w, px(25), colors.textPrimary(), .85f, true);
        }
    }

    private boolean at(int y, int start, int end) { return y >= px(start) && y < px(end); }

    private int currentMinutes() {
        if (rhythm.minutes() > 0) return rhythm.minutes();
        return snapshot.current() == Plan.CUSTOM ? (rhythm.floor() >= 5 ? rhythm.floor() : 60) : PaceProfile.valueOf(snapshot.current().name()).window()/60;
    }
    private int selectedMinutes() { return draft == null ? currentMinutes() : draftMinutes; }
    private boolean rhythmLimited() {
        return draft != null && draft.opening() && !snapshot.paused() && !rhythm.off() && world != null && !world.paused()
                && rhythm.floor() > draftMinutes;
    }
    private WorldQuotaRecommendation quotaOffer() {
        if (target == null || target == Plan.CUSTOM || draft == null || !draft.opening()) return null;
        var preset = WorldQuotaRecommendation.valueOf(target.name());
        if (!preset.canSync(world, rhythm.off(), snapshot.paused(), currentMinutes())) return null;
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && com.huhutalk.network.GroupPlanPayloads.supportsQuotaRhythm(connection.getConnection()) ? preset : null;
    }
    private boolean rhythmOffer() {
        return quotaOffer() != null || rhythmLimited() && world.access() != Access.VIEW;
    }
    private String rhythmCost() {
        var quota = quotaOffer();
        return quota == null ? tr("rhythm_risk") : tr("quota_change", world.events(), quota.events(0), world.calls(), quota.calls(0));
    }
    private String rhythmScope() {
        if (quotaOffer() != null) return tr(rhythmLimited() ? "quota_speed" : "quota_only");
        if (!rhythmLimited()) return tr("rhythm_scope");
        return tr(!rhythmOffer() ? "rhythm_view" : world.access() == Access.ADMIN ? "rhythm_admin" : "rhythm_local");
    }
    private String syncLabel() { return tr(quotaOffer() == null ? "rhythm_sync" : "quota_sync"); }
    boolean confirming() { return confirming; }

    void confirmationRows(java.util.List<SpaceSettingsLayout.Row> rows) {
        if (!confirming) return;
        rows.add(SpaceSettingsLayout.note(tr("rhythm_confirm", selectedMinutes())));
        rows.add(SpaceSettingsLayout.note(rhythmCost()));
        rows.add(SpaceSettingsLayout.note(rhythmScope()));
        rows.add(SpaceSettingsLayout.note(tr("rhythm_quiet", showing().seconds())));
        if (pending != null) {
            rows.add(SpaceSettingsLayout.note(tr("saving")));
            return;
        }
        if (rhythmOffer())
            rows.add(SpaceSettingsLayout.fullWidthButton(syncLabel(), () -> submitRhythm(true), true));
        if (!rhythmOffer() || world.access() == Access.ADMIN)
            rows.add(SpaceSettingsLayout.fullWidthButton(tr("onlyGroup"), () -> submitRhythm(false), !rhythmOffer()));
        rows.add(SpaceSettingsLayout.fullWidthButton(GroupBudgetPage.tr("cancel"), this::cancel, false));
    }

    private void confirm() {
        confirming = true;
        host.resetScroll().run();
        PhoneOverlay.requestRedraw();
    }
    private void chooseRhythm(Plan plan) {
        if (!usable()) return;
        cancel(); status = "";
        if (!schedule()) { expanded = true; return; }
        if (plan == Plan.CUSTOM) {
            expanded = true;
            draftMinutes = rhythm.remembered() >= 5 ? rhythm.remembered() : currentMinutes();
            draft = remembered == null ? active : remembered.restore(active,true,false);
            target = Plan.CUSTOM;
            return;
        }
        var profile = PaceProfile.valueOf(plan.name());
        draftMinutes = profile.window()/60;
        draft = new Values(true,profile.quiet,active.units());
        target = plan;
        confirm();
    }
    private void editRhythm(Values v, int minutes) {
        if (!usable() || confirming || !schedule()) return;
        draft = v; draftMinutes = minutes; target = Plan.CUSTOM; status = "";
        PhoneOverlay.requestRedraw();
    }
    private void submitRhythm(boolean raise) {
        if (!usable() || target == null || draft == null || !draft.valid() || !schedule()) return;
        if ((!active.opening() && draft.opening() || draft.opening() && draftMinutes < currentMinutes() || rhythmLimited() || quotaOffer() != null || draft.riskComparedTo(active)) && !confirming) {
            confirm(); return;
        }
        if (raise && (!confirming || !rhythmOffer())) return;
        pending=UUID.randomUUID(); deadline=System.nanoTime()+8_000_000_000L; writing=true;
        var req=new Request(pending,group.id(),snapshot.token(),target,true,false);
        var edit = new RhythmRequest(new PanelRequest(req,target == Plan.CUSTOM ? draft : null),
                target == Plan.CUSTOM ? draftMinutes : 0,raise);
        var quota = raise ? quotaOffer() : null;
        if (quota == null) PacketDistributor.sendToServer(edit);
        else PacketDistributor.sendToServer(new QuotaRhythmRequest(edit, quota.events(0), quota.calls(0)));
        PhoneOverlay.requestRedraw();
    }
    private int rhythmHeight() { return px(expanded ? (draft == null ? 245 : 273) : (draft == null ? 101 : 129)); }
    private boolean clickRhythm(int x,int y,int width) {
        if (pending != null || retry != 0 || !live()) return true;
        if (at(y,BAR,INFO) && x >= px(6) && x < width - px(6)) chooseRhythm(Plan.values()[PlanBar.index(x-px(6),width-px(12))]);
        else if (at(y,FOLD,DETAIL)) { expanded=!expanded; status=""; }
        else if (!expanded && draft != null && at(y,DETAIL,DETAIL+28)) { if (x<width/2) cancel(); else submitRhythm(false); }
        else if (expanded) {
            if (at(y,DETAIL,WAIT) && schedule() && x >= width-px(34) && x < width-px(6)) { var v=showing(); editRhythm(new Values(!v.opening(),v.seconds(),v.units()),selectedMinutes()); }
            else if (at(y,WAIT,WAIT+18) && schedule() && x>=width/2) {
                var before=snapshot; int value=selectedMinutes();
                Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr("rhythm_minutes"),value,5,240,n -> {
                    if (usable() && snapshot==before && !confirming) editRhythm(showing(),n);
                }));
            } else if (at(y, WAIT+18, 157) && startDrag(x, y, width)) { stop(); }
            else if (draft != null && at(y,157,185)) { if (x<width/2) cancel(); else submitRhythm(false); }
            else if (draft == null && at(y,190,214) && canManage()) GroupPlanPage.openPayment(group, snapshot.funding());
            else if (draft == null && at(y,214,242)) GroupChatPage.openAdvancedScheduling(host.roster().get());
        }
        PhoneOverlay.requestRedraw(); return true;
    }
    private void renderRhythm(GuiGraphics g,int x,int y,int width,ColorScheme colors) {
        boolean modern=ChatPage.modern();
        int ink=modern?ModernInbox.ink():colors.textPrimary(), muted=modern?ModernInbox.muted():colors.textSecondary();
        int accent=modern?ModernInbox.rose():colors.topBarBg();
        int tint=modern?com.huhutalk.client.theme.ThemeManager.modern(0xFFF8EAF0):colors.accentSoft();
        int left=x+px(6), w=width-px(12); var v=showing();
        text(g,GroupPlanPage.tr("title"),left,y,w/2,px(BAR),ink,.94f,false);
        text(g,pending!=null?tr(writing?"saving":"loading"):!schedule()?unavailable():status,left+w/2,y,w/2,px(BAR),accent,.8f,true);
        PlanBar.draw(g,left,y+px(BAR),w,colors,snapshot.current(),target,previous,animation);
        text(g,!v.opening() || rhythm.off() ? tr("off") : tr("rhythm_estimate",selectedMinutes(),Math.max(selectedMinutes(),rhythm.floor())),left,y+px(INFO),w,px(14),ink,.8f,true);
        text(g,rhythm.off()?tr("rhythm_off"):rhythm.floor()==0?tr("follow40"):tr("rhythm_floor",rhythm.floor()),left,y+px(63),w,px(13),muted,.78f,true);
        box(g,left,y+px(FOLD+1),w,px(19),tint); text(g,tr(expanded?"fold":"expand"),left,y+px(FOLD+1),w,px(19),ink,.85f,true);
        if (!expanded) { if (draft!=null) actions(g,left,y+px(DETAIL),w,tint,accent,ink); return; }
        text(g,tr("opening"),left,y+px(DETAIL),w*2/3,px(23),schedule()?ink:muted,.86f,false);
        int sw=px(28), sh=px(15), sx=left+w-sw, sy=y+px(DETAIL+4), pad=Math.max(1,px(1));
        box(g,sx,sy,sw,sh,!schedule()?muted:v.opening()?accent:tint); box(g,sx+(v.opening()?sw-sh:0)+pad,sy+pad,sh-2*pad,sh-2*pad,v.opening()||!schedule()?-1:muted);
        slider(g,left,y+px(WAIT),w,tr("rhythm_minutes"),String.valueOf(selectedMinutes()),(selectedMinutes()-5)/235.0,schedule(),ink,muted,accent,tint);
        int bottom=y+px(157);
        if (draft!=null) { actions(g,left,bottom,w,tint,accent,ink); bottom+=px(28); }
        text(g,!schedule()?unavailable():tr("rhythm_quiet",v.seconds()),left,bottom,w,px(16),muted,.78f,true);
        text(g,forecast(v),left,bottom+px(16),w,px(16),muted,.78f,true);
        if (draft==null) {
            box(g,left,y+px(190),w,px(21),tint); text(g,canManage()?GroupBudgetPage.tr("payment")+"  ›":tr("insecure"),left,y+px(190),w,px(21),canManage()?ink:muted,.84f,true);
            box(g,left,y+px(214),w,px(20),tint);
            text(g,tr("advanced")+"  ›",left,y+px(214),w,px(20),ink,.84f,true);
        }
    }

    private void actions(GuiGraphics g,int x,int y,int w,int tint,int accent,int ink) {
        int half = w/2, h = px(23);
        box(g,x,y,half-px(2),h,tint);
        box(g,x+half+px(2),y,w-half-px(2),h,accent);
        text(g,GroupBudgetPage.tr("cancel"),x,y,half,h,ink,.84f,true);
        text(g,tr("apply"),x+half,y,w-half,h,-1,.84f,true);
    }
    private void slider(GuiGraphics g,int x,int y,int w,String label,String number,double ratio,boolean enabled,
                        int ink,int muted,int accent,int tint) {
        int half = w/2;
        text(g,label,x,y,half,px(18),enabled?ink:muted,.82f,false);
        box(g,x+half,y,w-half,px(17),tint);
        text(g,enabled?number+"  ›":number,x+half,y,w-half,px(17),enabled?ink:muted,.82f,true);
        int start = x+px(4), length = w-2*px(4), at = (int)(Math.max(0, Math.min(1, ratio))*length);
        int cy = y+px(25), r = px(4);
        g.fill(start,cy-px(1),start+length,cy+px(1),tint);
        g.fill(start,cy-px(1),start+at,cy+px(1),enabled?accent:muted);
        box(g,start+at-r,cy-r,2*r,2*r,enabled?accent:muted);
    }
}
