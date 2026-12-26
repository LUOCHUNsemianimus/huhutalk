package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.WorldBudgetPreset;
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
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import static com.huhutalk.api.phone.ui.PhoneText.px;

/** Owned by one live member page. Drafts are never used as the current selection. */
public final class GroupPlanPanel {
    private final GroupChatPage host;
    private final GroupChat.Group group;
    private final Session session = Session.current();
    private Snapshot snapshot;
    private Quote world;
    private boolean paced;
    private int draftMinutes;
    private boolean unified() { return AutonomyClient.supportsUnified(); }
    private boolean paceChannel() {
        var c=session.connection();
        return linked() && NetworkRegistry.hasChannel(c,PaceRequest.TYPE.id())
                && NetworkRegistry.hasChannel(c,PaceResult.TYPE.id());
    }
    private boolean setPace() {
        return paced && target!=null && target!=Plan.CUSTOM && schedule() && snapshot.current()!=target;
    }
    private boolean linked() {
        var c = session.connection();
        return c != null && NetworkRegistry.hasChannel(c,LinkedRequest.TYPE.id())
                && NetworkRegistry.hasChannel(c,LinkedResult.TYPE.id());
    }

    private boolean recommended() {
        return linked() && NetworkRegistry.hasChannel(session.connection(),RecommendedSync.TYPE.id());
    }

    private boolean limited() {
        return world != null && target != null && draft != null && schedule() && !snapshot.paused()
                && target!=Plan.CUSTOM && draft.opening() && (setPace() || !active.opening() || active.seconds() != draft.seconds())
                && (recommended() ? WorldQuotaRecommendation.valueOf(target.name()).higherThan(world)
                           : paced ? PaceProfile.valueOf(target.name()).higherThan(world)
                           : world.lowerThan(WorldBudgetPreset.valueOf(target.name())));
    }

    private boolean offerSync() { return limited() && world.access() != Access.VIEW; }
    private boolean askSync() { return offerSync() && world.access() == Access.ADMIN; }
    private GroupDiagnostics diagnostic;
    private Values active, remembered, draft;
    private Plan target;
    private UUID pending;
    private long deadline, retry, animation, savedUntil;
    private int previous = -1, drag;
    private boolean expanded, confirming, writing;
    private String status = "";

    GroupPlanPanel(GroupChatPage host, GroupChat.Group group) {
        this.host = host;
        this.group = group;
    }

    static boolean supported(Session s) {
        var c = s.connection();
        return c != null && NetworkRegistry.hasChannel(c, PanelRequest.TYPE.id())
                && NetworkRegistry.hasChannel(c, PanelResult.TYPE.id());
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.plan_panel." + key, args);
    }
    private static String name(Plan p) { return GroupBudgetPage.tr(p.name()); }
    private boolean live() {
        return PhoneOverlay.getCurrentPage() == host && host.panel == this && session.equals(Session.current())
                && session.connection().getConnection().isConnected() && supported(session);
    }
    private boolean schedule() { return snapshot.owner() && !snapshot.disabled(); }
    private boolean payer() { return snapshot.payer() && !snapshot.paused(); }
    private boolean usable() { return snapshot != null && pending == null && retry == 0 && live(); }
    private boolean funded() {
        return snapshot.funding() == Funding.SOLE || snapshot.funding() == Funding.SELF || snapshot.funding() == Funding.SHARED;
    }
    String sponsor() {
        if (snapshot == null) return GroupPlanPage.tr("manage");
        return GroupPlanPage.tr(snapshot.paused() ? "paused" : switch(snapshot.funding()) {
            case SELF -> "self";
            case SHARED -> "shared";
            default -> "off";
        });
    }

    void refresh() {
        if (pending != null) return;
        writing = false;
        retry = 0;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        var read = new PanelRequest(new Request(pending, group.id(), null, Plan.CUSTOM, false, false), null);
        if (unified()) PacketDistributor.sendToServer(new RhythmRequest(read,0,false));
        else if (paceChannel()) PacketDistributor.sendToServer(new PaceRequest(new LinkedRequest(read,false)));
        else if (linked()) PacketDistributor.sendToServer(new LinkedRequest(read,false));
        else PacketDistributor.sendToServer(read);
    }

    void acceptDiagnostic(com.huhutalk.network.GroupDiagnosticPayloads.Result result, Player player) {
        if (diagnostic != null && live()) diagnostic.accept(result, player);
    }

    void tick() {
        if (!live()) { clear(); return; }
        if (diagnostic != null && diagnostic.waiting() && diagnostic.expired()) {
            diagnostic.timeout();
            PhoneOverlay.requestRedraw();
        }
        long now = System.nanoTime();
        if (retry != 0 && now >= retry) refresh();
        if (pending != null && now >= deadline) clear();
        if (savedUntil != 0 && now >= savedUntil) {
            if (status.equals(tr("saved"))) status = "";
            savedUntil = 0;
            PhoneOverlay.requestRedraw();
        }
        if (animation != 0) {
            if (now - animation > 160_000_000L) animation = 0;
            PhoneOverlay.requestRedraw();
        }
    }

    private void clear() {
        snapshot = null;
        rhythm = null;
        world = null;
        diagnostic = null;
        active = remembered = null;
        pending = null;
        retry = 0;
        status = tr("retry");
        cancel();
    }

    private RhythmResult rhythm;
    public static void receiveRhythm(RhythmResult data, Player player) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage host)) return;
        var p = host.panel;
        var result = data.pace().linked().panel().result();
        if (p == null || !p.live() || player != p.session.player() || !result.id().equals(p.pending)
                || !result.group().equals(p.group.id())) return;
        p.rhythm = data;
        receivePaced(data.pace(),player);
    }

    public static void receivePaced(PaceResult response,Player player) {
        receive(response.linked().panel(),player,response.linked().quote(),response.smart());
    }

    public static void receiveLinked(LinkedResult result, Player player) {
        receive(result.panel(),player,result.quote(),false);
    }

    public static void receive(PanelResult response, Player player) {
        receive(response,player,null,false);
    }

    private static void receive(PanelResult response, Player player, Quote quote,boolean paced) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupChatPage host)) return;
        var p = host.panel;
        var result = response.result();
        if (p == null || !p.live() || player != p.session.player() || !result.id().equals(p.pending)
                || !result.group().equals(p.group.id())) return;
        p.pending = null;
        if (result.status() == Status.BUSY && !p.writing) {
            p.retry = System.nanoTime() + 300_000_000L;
        } else if (result.status() != Status.OK) {
            p.clear();
            if (result.status() == Status.STALE) {
                p.status = tr("stale");
                p.refresh();
            }
        } else if (p.writing) {
            p.status = tr("saved");
            p.savedUntil = System.nanoTime()+2_000_000_000L;
            p.cancel();
            p.refresh();
        } else if (result.data() != null && response.active() != null) {
            if (p.snapshot != null && result.data().current() != p.snapshot.current() && ChatPage.modern()) {
                p.previous = p.snapshot.current().ordinal();
                p.animation = System.nanoTime();
            }
            p.snapshot = result.data();
            p.world = quote;
            p.paced = paced;
            p.diagnostic = new GroupDiagnostics(p.group.id());
            p.diagnostic.read();
            p.active = response.active();
            p.remembered = response.remembered();
            if (p.status.equals(tr("retry"))) p.status = "";
        } else p.clear();
        PhoneOverlay.requestRedraw();
    }

    private void cancel() {
        target = null;
        draft = null;
        confirming = false;
        drag = 0;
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
    private void choose(Plan plan) {
        if (unified()) { chooseRhythm(plan); return; }
        if (!usable()) return;
        cancel();
        status = "";
        if (!schedule() && !payer()) { expanded = true; return; }
        if (plan == Plan.CUSTOM) {
            expanded = true;
            if (remembered != null && snapshot.current() != Plan.CUSTOM) {
                edit(remembered.restore(active, schedule(), payer()));
            }
            return;
        }
        int delay=paced ? PaceProfile.valueOf(plan.name()).quiet : plan.delay;
        var choice = new Values(delay > 0, delay > 0 ? delay : active.seconds(), plan.units);
        draft = choice.restore(active, schedule(), payer());
        if (draft.equals(active) && !(paced && schedule() && snapshot.current()!=plan)) {
            cancel();
            status = tr(!schedule() && !payer() ? "readonly" : "same");
            return;
        }
        target = plan;
        if (draft.riskComparedTo(active) || limited() || setPace() && snapshot.current()==Plan.CUSTOM) confirming = true;
        else submit();
    }

    private void edit(Values next) {
        if (!usable() || confirming) return;
        draft = next.equals(active) ? null : next;
        target = draft == null ? null : Plan.CUSTOM;
        status = "";
        PhoneOverlay.requestRedraw();
    }

    private void submit() { submit(false); }

    private void submit(boolean sync) {
        if (unified()) { submitRhythm(sync); return; }
        if (!usable() || target == null || draft == null || !draft.valid()) return;
        if ((draft.riskComparedTo(active) || limited()) && !confirming) {
            confirming = true;
            PhoneOverlay.requestRedraw();
            return;
        }
        boolean timing = schedule() && (setPace() || draft.opening() != active.opening() || draft.seconds() != active.seconds());
        boolean cap = payer() && draft.units() != active.units();
        if (!timing && !cap) return;
        if (sync && (!confirming || !offerSync() || !linked())) return;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        writing = true;
        var r = new Request(pending,group.id(),snapshot.token(),target,timing,cap);
        var update = new PanelRequest(r,target == Plan.CUSTOM ? draft : null);
        if (sync && recommended()) PacketDistributor.sendToServer(new RecommendedSync(new LinkedRequest(update,true),paced));
        else if (paced) PacketDistributor.sendToServer(new PaceRequest(new LinkedRequest(update,sync)));
        else if (sync) PacketDistributor.sendToServer(new LinkedRequest(update,true));
        else PacketDistributor.sendToServer(update);
        PhoneOverlay.requestRedraw();
    }

    private void number(boolean delay) {
        if (delay ? !schedule() : !payer()) return;
        var before = snapshot;
        var v = showing();
        Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr(delay ? "wait" : "cap"),
                delay ? v.seconds() : Math.max(0,v.units()), delay ? 1 : 0, Integer.MAX_VALUE, value -> {
            if (usable() && snapshot == before && !confirming) edit(delay
                    ? new Values(v.opening(),value,v.units()) : new Values(v.opening(),v.seconds(),value));
        }));
    }

    // One layout supplies the paint positions, touch targets and content height in both themes.
    static final int BAR = 20, INFO = 49, FOLD = 77, DETAIL = 101, WAIT = 124, CAP = 157, BOTTOM = 190;
    int height() {
        if (unified() && snapshot != null && rhythm != null) return rhythmHeight();
        if (snapshot == null) return px(37);
        if (confirming) return px(askSync() ? 222 : limited() ? 190 : 159);
        return px(!expanded ? DETAIL + (draft == null ? 0 : 28) : BOTTOM + (draft != null ? 78 : 77));
    }
    private boolean at(int y, int start, int end) { return y >= px(start) && y < px(end); }
    boolean click(int x, int y, int width) {
        if (unified() && snapshot != null && rhythm != null) return clickRhythm(x,y,width);
        if (pending != null || retry != 0 || !live()) return true;
        if (snapshot == null) { refresh(); return true; }
        int inset = px(6);
        if (confirming) {
            int top = limited() ? 158 : 127;
            if (at(y,top,top+24)) {
                if (x < width/2) cancel();
                else submit(offerSync());
            } else if (askSync() && at(y,187,211)) submit(false);
        } else if (at(y,BAR,INFO)) {
            int index = PlanBar.index(x-inset,width-2*inset);
            choose(Plan.values()[index]);
        } else if (at(y,FOLD,DETAIL)) {
            expanded = !expanded;
            status = "";
        } else if (!expanded && draft != null && at(y,DETAIL,DETAIL+28)) {
            if (x < width/2) cancel();
            else submit();
        } else if (expanded) {
            if (at(y,DETAIL,WAIT) && schedule()) {
                var v = showing();
                edit(new Values(!v.opening(),v.seconds(),v.units()));
            } else if (at(y,WAIT,BOTTOM)) {
                if (!startDrag(x,y,width)) number(y < px(CAP));
                drag = 0;
            } else if (draft != null && at(y,BOTTOM,BOTTOM+28)) {
                if (x < width/2) cancel();
                else submit();
            } else if (at(y,BOTTOM+30,BOTTOM+54)
                    && draft == null && canManage()) GroupPlanPage.openModel(group);
            else if (y >= px(BOTTOM+54) && draft == null) GroupChatPage.openAdvancedScheduling(group);
        }
        PhoneOverlay.requestRedraw();
        return true;
    }
    private boolean canManage() {
        return GroupDialoguePaymentClient.available(session.connection()) && GroupDialoguePaymentClient.secure(session.connection());
    }
    boolean startDrag(int x,int y,int width) {
        if (unified() && snapshot != null && rhythm != null) {
            if (!usable() || !expanded || confirming || !schedule() || !at(y,WAIT+18,CAP) || x < px(4) || x > width-px(4)) return false;
            drag=3; move(x,width); return true;
        }
        if (!usable() || !expanded || confirming || x < px(4) || x > width-px(4)) return false;
        drag = at(y,WAIT+18,CAP) && schedule() ? 1 : at(y,CAP+18,BOTTOM) && payer() ? 2 : 0;
        if (drag == 0) return false;
        move(x,width);
        return true;
    }
    void move(int x,int width) {
        if (drag == 0 || !usable()) return;
        double fraction = Math.clamp((x-px(10))/(double)Math.max(1,width-px(20)),0,1);
        var v = showing();
        if (drag == 3) { editRhythm(v, Math.max(5,Math.min(240,5+(int)Math.round(fraction*235)))); return; }
        if (drag == 1) edit(new Values(v.opening(),Math.max(1,(int)Math.round(fraction*120)*5),v.units()));
        else edit(new Values(v.opening(),v.seconds(),(int)Math.round(fraction*200)));
    }
    void stop() { drag = 0; }

    private String amount(int value) { return value < 0 ? GroupBudgetPage.tr("unlimited") : String.valueOf(value); }
    private String source() {
        if (snapshot.paused()) return GroupPlanPage.tr("paused");
        return switch (snapshot.funding()) {
            case SOLE -> tr("solo");
            case UNAVAILABLE -> GroupPlanPage.tr("insecure");
            default -> sponsor();
        };
    }
    private String forecast(Values v) {
        if (!funded()) return tr("missing");
        if (v.units() < 0) return tr("noLimit",source());
        return tr("estimate",source(),BudgetPreset.remaining(v.units(),snapshot.used())/2);
    }
    private String permission() {
        if (snapshot.disabled()) return GroupPlanPage.tr("disabled");
        if (!schedule() && !payer()) return tr("readonly");
        if (!schedule()) return tr("onlyPayer");
        if (!payer()) return tr("onlyOwner");
        return tr("edit");
    }
    private String timing(Values v) { return v.opening() ? tr("seconds",v.seconds()) : tr("off"); }

    void render(GuiGraphics g,int x,int y,int width,ColorScheme colors) {
        if (unified() && snapshot != null && rhythm != null) { renderRhythm(g,x,y,width,colors); return; }
        boolean modern = ChatPage.modern();
        int ink = modern ? ModernInbox.ink() : colors.textPrimary();
        int muted = modern ? ModernInbox.muted() : colors.textSecondary();
        int accent = modern ? ModernInbox.rose() : colors.topBarBg();
        int tint = modern ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF8EAF0) : colors.accentSoft();
        int gap = px(6), left = x+gap, w = width-2*gap;
        if (snapshot == null) {
            box(g,left,y+px(6),w,px(25),tint);
            text(g,pending==null && retry==0 ? tr("retry") : GroupPlanPage.tr("loading"),
                    left,y+px(6),w,px(25),ink,.85f,true);
            return;
        }
        boolean waiting = pending != null || retry != 0;
        text(g,GroupPlanPage.tr("title"),left+px(2),y,w/2,px(BAR),ink,.94f,false);
        var state = PlanStatus.resolve(snapshot, diagnostic == null ? null : diagnostic.data());
        boolean checking = state == PlanStatus.UNKNOWN && diagnostic != null && diagnostic.waiting();
        text(g,waiting || checking ? GroupPlanPage.tr(writing ? "saving" : "loading") : tr("state_" + state.name()),
                left+w/2,y,w/2,px(BAR),accent,.83f,true);
        int padding = Math.max(1,px(1));
        PlanBar.draw(g,left,y+px(BAR),w,colors,snapshot.current(),target,previous,animation);
        var v = showing();
        String hint = !schedule() && !payer() ? tr("restricted") : draft != null ? tr("preview",name(target)) : !status.isEmpty() ? status :
                paced && snapshot.current()!=Plan.CUSTOM ? tr("pace_"+snapshot.current().name()) :
                !active.opening() && paced ? tr("offState") : tr("hint_"+snapshot.current().name());
        if (paced && confirming && target!=null && target!=Plan.CUSTOM && schedule())
            hint=tr("review_"+target.name());
        text(g,hint,left+px(2),y+px(INFO),w-px(4),px(14),ink,.85f,false);
        text(g,forecast(v),left+px(2),y+px(63),w-px(4),px(13),muted,.79f,false);
        if (confirming) {
            text(g,tr("opening")+"  "+timing(active)+" → "+timing(v),left,y+px(77),w,px(16),ink,.82f,true);
            String delta = GroupPlanPage.tr("delta",amount(active.units()),amount(v.units()));
            text(g,funded()?delta:tr("missing"),left,y+px(93),w,px(16),accent,.82f,true);
            if (limited()) {
                var next = WorldBudgetPreset.valueOf(target.name());
                String info = askSync() ? "syncAsk" : offerSync() ? "syncAuto" : "syncView";
                text(g,tr(info),left,y+px(109),w,px(15),ink,.78f,true);
                var profile = paced ? PaceProfile.valueOf(target.name()) : null;
                var recommendation = WorldQuotaRecommendation.valueOf(target.name());
                String change = offerSync() ? tr("syncDelta",world.events(),recommended()?recommendation.events(0):paced?profile.events:next.events(0),
                        world.calls(),recommended()?recommendation.calls(0):paced?profile.calls:next.calls(0))
                        : tr("syncLimits",world.events(),world.calls());
                text(g,change,left,y+px(124),w,px(15),accent,.78f,true);
                text(g,tr(offerSync() ? "syncRisk" : "risk"),left,y+px(139),w,px(15),ink,.78f,true);
                actions(g,left,y+px(158),w,tint,accent,ink,true);
                if (askSync()) {
                    box(g,left,y+px(187),w,px(23),tint);
                    text(g,tr("onlyGroup"),left,y+px(187),w,px(23),ink,.84f,true);
                }
            } else {
                text(g,tr("risk"),left,y+px(109),w,px(15),ink,.78f,true);
                actions(g,left,y+px(127),w,tint,accent,ink,true);
            }
            return;
        }
        box(g,left,y+px(FOLD+1),w,px(19),tint);
        text(g,tr(expanded ? "fold" : "expand"),left,y+px(FOLD+1),w,px(19),ink,.85f,true);
        int cx = left+w-px(12), cy = y+px(FOLD+10), arm = px(3);
        g.fill(cx-arm,cy,cx+arm,cy+padding,ink);
        if (!expanded) {
            g.fill(cx,cy-arm,cx+padding,cy+arm,ink);
            if (draft != null) actions(g,left,y+px(DETAIL),w,tint,accent,ink,false);
            return;
        }
        text(g,tr("opening"),left,y+px(DETAIL),w*2/3,px(23),schedule()?ink:muted,.86f,false);
        int sw = px(28), sh = px(15), sx = left+w-sw, sy = y+px(DETAIL+4);
        box(g,sx,sy,sw,sh,!schedule()?muted:v.opening()?accent:tint);
        box(g,sx+(v.opening()?sw-sh:0)+padding,sy+padding,sh-2*padding,sh-2*padding,
                v.opening()||!schedule()?-1:muted);
        slider(g,left,y+px(WAIT),w,tr("wait"),tr("seconds",v.seconds()),v.seconds()/600.0,
                schedule(),ink,muted,accent,tint);
        slider(g,left,y+px(CAP),w,tr("cap"),amount(v.units()),v.units()<0?1:v.units()/200.0,
                payer(),ink,muted,accent,tint);
        int bottom = y+px(BOTTOM);
        if (draft != null) {
            actions(g,left,bottom,w,tint,accent,ink,false);
            bottom += px(28);
        }
        text(g,permission(),left,bottom,w,px(14),muted,.79f,true);
        String usage = funded() ? tr("used",snapshot.used()) : tr("missing");
        text(g,usage,left,bottom+px(14),w,px(14),muted,.8f,true);
        bottom += px(30);
        if (draft == null) {
            String model = snapshot.source()==TextState.MISSING_CREDENTIAL ? tr("configure") : GroupBudgetPage.tr("payment");
            box(g,left,bottom,w,px(21),tint);
            text(g,canManage() ? model+"  ›" : GroupPlanPage.tr("insecure"),left,bottom,w,px(21),canManage()?ink:muted,.84f,true);
            text(g,GroupPlanPage.tr("advanced")+"  ›",left,bottom+px(24),w,px(20),ink,.84f,true);
        } else {
            text(g,tr("help"),left,bottom,w,px(20),muted,.8f,true);
        }
    }

    private int currentMinutes() {
        if (rhythm.minutes() > 0) return rhythm.minutes();
        return snapshot.current() == Plan.CUSTOM ? 60 : PaceProfile.valueOf(snapshot.current().name()).window()/60;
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
        return connection != null && NetworkRegistry.hasChannel(connection, QuotaRhythmRequest.TYPE.id()) ? preset : null;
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
    private boolean rhythmAsk() { return rhythmOffer() && world.access() == Access.ADMIN; }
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
        confirming = !active.opening() || rhythmLimited() || quotaOffer() != null || draftMinutes < currentMinutes() || draft.riskComparedTo(active);
        if (!confirming) submitRhythm(false);
    }
    private void editRhythm(Values v, int minutes) {
        if (!usable() || confirming || !schedule()) return;
        draft = v; draftMinutes = minutes; target = Plan.CUSTOM; status = "";
        PhoneOverlay.requestRedraw();
    }
    private void submitRhythm(boolean raise) {
        if (!usable() || target == null || draft == null || !draft.valid() || !schedule()) return;
        if ((!active.opening() && draft.opening() || draft.opening() && draftMinutes < currentMinutes() || rhythmLimited() || quotaOffer() != null || draft.riskComparedTo(active)) && !confirming) {
            confirming = true; PhoneOverlay.requestRedraw(); return;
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
    private int rhythmHeight() { return px(confirming ? (rhythmAsk() ? 222 : 190) : expanded ? (draft == null ? 245 : 273) : (draft == null ? 101 : 129)); }
    private boolean clickRhythm(int x,int y,int width) {
        if (pending != null || retry != 0 || !live()) return true;
        if (confirming) {
            if (at(y,158,182)) { if (x < width/2) cancel(); else submitRhythm(rhythmOffer()); }
            else if (rhythmAsk() && at(y,187,211)) submitRhythm(false);
        } else if (at(y,BAR,INFO)) choose(Plan.values()[PlanBar.index(x-px(6),width-px(12))]);
        else if (at(y,FOLD,DETAIL)) { expanded=!expanded; status=""; }
        else if (!expanded && draft != null && at(y,DETAIL,DETAIL+28)) { if (x<width/2) cancel(); else submitRhythm(false); }
        else if (expanded) {
            if (at(y,DETAIL,WAIT) && schedule()) { var v=showing(); editRhythm(new Values(!v.opening(),v.seconds(),v.units()),selectedMinutes()); }
            else if (at(y,WAIT,WAIT+18) && schedule() && x>=width/2) {
                var before=snapshot; int value=selectedMinutes();
                Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr("rhythm_minutes"),value,5,240,n -> {
                    if (usable() && snapshot==before && !confirming) editRhythm(showing(),n);
                }));
            } else if (draft != null && at(y,157,185)) { if (x<width/2) cancel(); else submitRhythm(false); }
            else if (draft == null && at(y,190,214) && canManage()) GroupPlanPage.openModel(group);
            else if (draft == null && at(y,214,242)) GroupChatPage.openAdvancedScheduling(group);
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
        text(g,pending!=null?GroupPlanPage.tr(writing?"saving":"loading"):!schedule()?tr("owner40"):status,left+w/2,y,w/2,px(BAR),accent,.8f,true);
        PlanBar.draw(g,left,y+px(BAR),w,colors,snapshot.current(),target,previous,animation);
        text(g,!v.opening() || rhythm.off() ? tr("off") : tr("rhythm_estimate",selectedMinutes(),Math.max(selectedMinutes(),rhythm.floor())),left,y+px(INFO),w,px(14),ink,.8f,true);
        text(g,rhythm.off()?tr("rhythm_off"):rhythm.floor()==0?tr("follow40"):tr("rhythm_floor",rhythm.floor()),left,y+px(63),w,px(13),muted,.78f,true);
        if (confirming) {
            text(g,tr("rhythm_confirm",selectedMinutes()),left,y+px(78),w,px(16),ink,.8f,true);
            text(g,rhythmCost(),left,y+px(96),w,px(16),ink,.76f,true);
            text(g,rhythmScope(),left,y+px(115),w,px(17),accent,.75f,true);
            text(g,tr("rhythm_quiet",v.seconds()),left,y+px(134),w,px(16),muted,.76f,true);
            int half=w/2; box(g,left,y+px(158),half-px(2),px(23),tint); box(g,left+half+px(2),y+px(158),w-half-px(2),px(23),accent);
            text(g,GroupBudgetPage.tr("cancel"),left,y+px(158),half,px(23),ink,.84f,true);
            text(g,rhythmOffer()?syncLabel():tr("confirm"),left+half,y+px(158),w-half,px(23),-1,.8f,true);
            if (rhythmAsk()) { box(g,left,y+px(187),w,px(23),tint); text(g,tr("onlyGroup"),left,y+px(187),w,px(23),ink,.84f,true); }
            return;
        }
        box(g,left,y+px(FOLD+1),w,px(19),tint); text(g,tr(expanded?"fold":"expand"),left,y+px(FOLD+1),w,px(19),ink,.85f,true);
        if (!expanded) { if (draft!=null) actions(g,left,y+px(DETAIL),w,tint,accent,ink,false); return; }
        text(g,tr("opening"),left,y+px(DETAIL),w*2/3,px(23),schedule()?ink:muted,.86f,false);
        int sw=px(28), sh=px(15), sx=left+w-sw, sy=y+px(DETAIL+4), pad=Math.max(1,px(1));
        box(g,sx,sy,sw,sh,!schedule()?muted:v.opening()?accent:tint); box(g,sx+(v.opening()?sw-sh:0)+pad,sy+pad,sh-2*pad,sh-2*pad,v.opening()||!schedule()?-1:muted);
        slider(g,left,y+px(WAIT),w,tr("rhythm_minutes"),String.valueOf(selectedMinutes()),(selectedMinutes()-5)/235.0,schedule(),ink,muted,accent,tint);
        int bottom=y+px(157);
        if (draft!=null) { actions(g,left,bottom,w,tint,accent,ink,false); bottom+=px(28); }
        text(g,!schedule()?tr("owner40"):tr("rhythm_quiet",v.seconds()),left,bottom,w,px(16),muted,.78f,true);
        text(g,forecast(v),left,bottom+px(16),w,px(16),muted,.78f,true);
        if (draft==null) {
            box(g,left,y+px(190),w,px(21),tint); text(g,canManage()?GroupBudgetPage.tr("payment")+"  ›":GroupPlanPage.tr("insecure"),left,y+px(190),w,px(21),canManage()?ink:muted,.84f,true);
            text(g,GroupPlanPage.tr("advanced")+"  ›",left,y+px(214),w,px(20),ink,.84f,true);
        }
    }

    private void actions(GuiGraphics g,int x,int y,int w,int tint,int accent,int ink,boolean confirm) {
        int half = w/2, h = px(23);
        box(g,x,y,half-px(2),h,tint);
        box(g,x+half+px(2),y,w-half-px(2),h,accent);
        text(g,GroupBudgetPage.tr("cancel"),x,y,half,h,ink,.84f,true);
        text(g,tr(!confirm ? "apply" : offerSync() ? "sync" : "confirm"),x+half,y,w-half,h,-1,.84f,true);
    }
    private void slider(GuiGraphics g,int x,int y,int w,String label,String number,double ratio,boolean enabled,
                        int ink,int muted,int accent,int tint) {
        int half = w/2;
        text(g,label,x,y,half,px(18),enabled?ink:muted,.82f,false);
        box(g,x+half,y,w-half,px(17),tint);
        text(g,enabled?number+"  ›":number,x+half,y,w-half,px(17),enabled?ink:muted,.82f,true);
        int start = x+px(4), length = w-2*px(4), at = (int)(Math.clamp(ratio,0,1)*length);
        int cy = y+px(25), r = px(4);
        g.fill(start,cy-px(1),start+length,cy+px(1),tint);
        g.fill(start,cy-px(1),start+at,cy+px(1),enabled?accent:muted);
        box(g,start+at-r,cy-r,2*r,2*r,enabled?accent:muted);
    }
}
