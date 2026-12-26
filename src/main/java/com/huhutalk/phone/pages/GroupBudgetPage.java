package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.core.social.AutonomyService.Action;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.network.GroupBudgetPayloads.*;
import com.huhutalk.network.GroupRepairPayloads;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import com.huhutalk.network.GroupPlanPayloads.Plan;
import com.huhutalk.common.chat.WorldBudgetPreset;
import static com.huhutalk.api.phone.ui.PhoneText.px;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

/** One snapshot, one draft and at most one explicit change per receipt. */
public final class GroupBudgetPage extends PhonePage {
    private com.huhutalk.common.chat.GroupChat.Group simpleGroup;
    // An explicit local preview only. Applying one field never authorizes the other.
    private BudgetPreset worldPreview;
    private boolean previewRecommended;
    private boolean details;
    private boolean worldOnly;
    private BudgetPreset initialChoice;
    private SocialSettingsPage inlineParent;
    private boolean inlineResume;
    private boolean inlineTransient;
    void inlineResume() { inlineResume = true; }

    static GroupBudgetPage inline(SocialSettingsPage parent, BudgetPreset choice) {
        var page = worldOnly(choice);
        page.inlineParent = parent;
        page.details = true;
        page.inlineTransient = choice != null;
        return page;
    }
    private boolean active() {
        return inlineParent == null ? PhoneOverlay.getCurrentPage() == this
                : PhoneOverlay.getCurrentPage() == inlineParent && inlineParent.ownsInline(this);
    }
    boolean inlineWriting() { return pending != null && writing; }
    boolean inlineHasSnapshot() { return snapshot != null; }
    boolean inlineMatches(com.huhutalk.network.SocialSettingsPayloads.Snapshot parent,
                          com.huhutalk.network.SocialSettingsPayloads.EventBudgetReceipt events) {
        return snapshot != null && pending == null && snapshot.admin() && live() && parent != null && events != null
                && snapshot.events() == events.limit() && snapshot.eventUsed() == events.used()
                && snapshot.remaining() == events.remaining()
                && snapshot.calls() == (parent.world().unlimited() ? -1 : parent.world().dailyLimit())
                && snapshot.callUsed() == parent.usedToday() && snapshot.paused() == parent.world().budgetPaused();
    }
    boolean inlineReady() { return snapshot != null && pending == null && snapshot.admin() && live() && (inlineParent == null || inlineParent.inlineCanEdit()); }
    int inlineEvents() { return snapshot == null ? -1 : snapshot.events(); }
    int inlineCalls() { return snapshot == null ? -1 : snapshot.calls(); }
    BudgetPreset inlinePreview() { return worldPreview; }
    void inlinePick(BudgetPreset choice) {
        if (!active() || !inlineReady()) return;
        if (worldPreview == choice) { inlineBack(); return; }
        field = null;
        pick(choice);
        if (worldPreview == null) inlineTransient = false;
    }
    boolean inlineBack() {
        if (inlineTransient) { inlineParent.inlineCancel(this); return true; }
        if (field != null || worldPreview != null) { field = null; worldPreview = null; preset = null; draft = 0; review = false; setScrollOffset(offset); PhoneOverlay.requestRedraw(); return true; }
        return false;
    }
    int inlineHeight() { return layout().totalHeight(); }
    void inlineRender(GuiGraphics g, int x, int y) { SpaceSettingsLayout.render(g, font(), layout(), x, y, colors()); }
    void inlineClick(double x, double y) {
        if (inlineParent != null && inlineParent.inlineBusy()) return;
        for (var row : layout().rows()) if (row.action() != null && row.hit(x, y)) { row.action().run(); return; }
    }


    static GroupBudgetPage worldOnly(BudgetPreset choice) {
        var page = new GroupBudgetPage(com.huhutalk.network.GroupBudgetPayloads.WORLD_ID);
        page.worldOnly = true;
        page.initialChoice = choice;
        return page;
    }
    static boolean worldSupported(Session s) {
        return s.connection() != null && s.connection().getConnection().isConnected()
                && NetworkRegistry.hasChannel(s.connection(), WorldRequest.TYPE.id())
                && NetworkRegistry.hasChannel(s.connection(), Result.TYPE.id());
    }

    static boolean recommendedAvailable(Session s, boolean worldOnly) {
        return s.connection() != null && s.connection().getConnection().isConnected()
                && NetworkRegistry.hasChannel(s.connection(), RecommendedPair.TYPE.id())
                && NetworkRegistry.hasChannel(s.connection(), Result.TYPE.id())
                && NetworkRegistry.hasChannel(s.connection(), (worldOnly ? WorldRequest.TYPE : Pair.TYPE).id());
    }
    private boolean recommendedAvailable() { return live() && recommendedAvailable(session, worldOnly); }
    private boolean pairAvailable() {
        return live() && (recommendedAvailable() || worldOnly || NetworkRegistry.hasChannel(session.connection(),PacePair.TYPE.id()));
    }
    private int pairLimit(BudgetPreset choice, Field f, boolean recommended) {
        if (recommended || choice == BudgetPreset.CUSTOM) return choice.limit(f, 0);
        var pace = com.huhutalk.common.chat.PaceProfile.valueOf(choice.name());
        return f == Field.EVENTS ? pace.events : pace.calls;
    }
    private int header() {
        return inlineParent == null && snapshot != null && field == null && target == null ? (simpleGroup != null ? px(49) : worldOnly ? px(32) : px(64)) : 0;
    }

    private void applyWorld() {
        if (snapshot == null || !snapshot.admin() || pending != null || worldPreview == null
                || worldPreview == BudgetPreset.CUSTOM || !pairAvailable() || previewRecommended != recommendedAvailable()
                || !active() || inlineParent != null && !inlineParent.inlineCanEdit()) return;
        pending = UUID.randomUUID();
        var pair = new Pair(pending,groupId,snapshot.token(),WorldBudgetPreset.valueOf(worldPreview.name()));
        writing = true;
        worldPreview = null;
        snapshot = null;
        deadline = System.nanoTime()+8_000_000_000L;
        notice = tr("waiting");
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
        if (previewRecommended) PacketDistributor.sendToServer(new RecommendedPair(pair));
        else if (worldOnly) PacketDistributor.sendToServer(new WorldRequest(
                new Request(pair.id(), groupId, pair.token(), Field.EVENTS, 0), pair.preset()));
        else PacketDistributor.sendToServer(new PacePair(pair));
    }
    private WorldBudgetPreset worldMatch(int events,int calls) {
        return WorldBudgetPreset.valueOf(WorldQuotaBar.match(events, calls, recommendedAvailable()).name());
    }
    private void pick(BudgetPreset option) {
        if (simpleGroup != null) plan = option;
        else {
            if (snapshot.remaining() == Long.MAX_VALUE) {
                if (!AutonomyClient.supportsUnified()) AutonomyPage.open(groupId);
                else if (snapshot.admin()) AutonomyPage.openConfirm(groupId,Action.RESTORE_WORLD);
                return;
            }
            if (!snapshot.admin() || !pairAvailable() || inlineParent != null && !inlineParent.inlineCanEdit()) return;
            details = inlineParent != null || option == BudgetPreset.CUSTOM;
            previewRecommended = recommendedAvailable();
            worldPreview = option == BudgetPreset.CUSTOM || inlineParent == null && worldPreview == option || pairLimit(option,Field.EVENTS,previewRecommended)==snapshot.events() && pairLimit(option,Field.CALLS,previewRecommended)==snapshot.calls() ? null : option;
        }
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    private BudgetPreset plan = BudgetPreset.CUSTOM;

    GroupBudgetPage(com.huhutalk.common.chat.GroupChat.Group group) {
        this(group.id());
        simpleGroup = group;
        selectedName = group.name();
    }

    private final UUID groupId;
    private final Session session = Session.current();
    private Snapshot snapshot;
    private SettingsGuide.Request suggested;
    private String selectedName;
    GroupBudgetPage(UUID id, SettingsGuide.Request suggestion, String name) {
        this(id);
        suggested = suggestion;
        selectedName = name;
    }

    private GroupFollowUp.Target target;
    private GroupFollowUp.Question question;
    private UUID checking;
    private boolean proposed;

    GroupBudgetPage(GroupFollowUp.Target target, GroupFollowUp.Question question) {
        this(target.group());
        this.target = target;
        this.question = question;
    }

    private UUID pending;
    private long deadline;
    private Field field;
    private int draft, offset;
    private BudgetPreset preset;
    private boolean review;
    private String notice = "";

    GroupBudgetPage(UUID groupId) { this.groupId = groupId; }

    static String tr(String key, Object... args) { return PhoneText.tr("gui.huhutalk.budget_hub." + key, args); }
    static boolean supported(Session s) {
        return s.connection() != null && s.connection().getConnection().isConnected()
                && NetworkRegistry.hasChannel(s.connection(), Request.TYPE.id())
                && NetworkRegistry.hasChannel(s.connection(), Result.TYPE.id());
    }
    private boolean live() { return session.equals(Session.current()) && (worldOnly ? worldSupported(session) : supported(session)); }
    @Override protected String title() { return tr(field == null ? (simpleGroup == null ? (worldOnly ? "worldQuota" : "hubTitle") : "simple") : review ? "review" : preset == null ? "plans" : "edit"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return header()+layout().totalHeight(); }
    @Override public void onOpen() { refresh(); }
    @Override public void onClose() { checking = pending = null; snapshot = null; field = null; }
    private void refresh() {
        if (target == null) { send(Field.READ, 0); return; }
        if (checking != null || pending != null) return;
        if (!live() || GroupFollowUp.current(groupId.toString()) != target
                || !NetworkRegistry.hasChannel(session.connection(),GroupRepairPayloads.Request.TYPE.id())
                || !NetworkRegistry.hasChannel(session.connection(),GroupRepairPayloads.Result.TYPE.id())) {
            reset("ERROR");
            return;
        }
        snapshot = null;
        field = null;
        checking = UUID.randomUUID();
        deadline = System.nanoTime()+8_000_000_000L;
        notice = tr("waiting");
        setScrollOffset(0);
        PacketDistributor.sendToServer(new GroupRepairPayloads.Request(checking,groupId,target.topic(),null));
    }

    void receiveTarget(GroupRepairPayloads.Result result,Player player) {
        if (target == null || player != session.player() || !live() || !result.id().equals(checking)
                || !groupId.equals(result.group()) || result.topic()!=target.topic()) return;
        checking = null;
        if (result.status() != GroupRepairPayloads.Status.OK || result.data()==null
                || target != GroupFollowUp.current(groupId.toString())) {
            if (result.status()==GroupRepairPayloads.Status.DENIED && target == GroupFollowUp.current(groupId.toString()))
                GroupFollowUp.clear();
            reset(result.status()==GroupRepairPayloads.Status.BUSY ? "BUSY" : "ERROR");
            return;
        }
        selectedName = result.data().name();
        send(Field.READ,0);
    }
    private void send(Field op, int value) {
        if (pending != null || checking != null) return;
        if (target != null && (target != GroupFollowUp.current(groupId.toString())
                || op != Field.READ && (!review || field != op || draft != value || snapshot == null
                || PhoneOverlay.getCurrentPage() != this))) { reset("STALE"); return; }
        if (op == Field.GROUP && (!groupAvailable() || !review || field != op || draft != value)) return;
        if (!live() || !active() || op != Field.READ && inlineParent != null && !inlineParent.inlineCanEdit()) return;
        if (!live() || !active() || op != Field.READ &&
                (snapshot == null || !snapshot.admin() && worldOnly || worldOnly &&
                 (op == Field.GROUP || !review || field != op || draft != value))) { reset("ERROR"); return; }
        writing = op != Field.READ;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        Request request = new Request(pending, groupId, op == Field.READ ? null : snapshot.token(), op, value);
        field = null;
        snapshot = null;
        notice = tr("waiting");
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
        if (worldOnly) PacketDistributor.sendToServer(new WorldRequest(request, null));
        else PacketDistributor.sendToServer(request);
    }
    private void reset(String key) {
        checking = null;
        pending = null;
        snapshot = null;
        field = null;
        notice = tr(key);
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    public static void receive(Result result, Player player) {
        var current = PhoneOverlay.getCurrentPage();
        GroupBudgetPage page = current instanceof GroupBudgetPage p ? p
                : current instanceof SocialSettingsPage parent ? parent.activeInline() : null;
        if (page == null || !page.active() || !page.live()
                || player != page.session.player() || !result.id().equals(page.pending)
                || !page.groupId.equals(result.group())) return;
        if (result.status() != Status.OK || result.data() == null) {
            if (page.target != null && result.status() == Status.FORBIDDEN
                    && page.target == GroupFollowUp.current(page.groupId.toString())) GroupFollowUp.clear();
            page.reset(result.status().name());
            if (result.status() == Status.FORBIDDEN && page.inlineParent != null) page.inlineParent.inlineForbidden(page);
            return;
        }
        page.pending = null;
        if (page.inlineParent != null && page.writing) {
            page.inlineParent.inlineSaved(page);
            return;
        }
        page.notice = page.writing ? tr("saved") : "";
        page.snapshot = result.data();
        if (page.inlineParent != null && !page.snapshot.admin() && page.inlineParent.inlineCanEdit())
            page.inlineParent.inlineForbidden(page);
        var preview = page.worldPreview;
        if (!page.writing || !page.snapshot.admin() || preview != null && preview != BudgetPreset.CUSTOM
                && page.pairLimit(preview,Field.EVENTS,page.previewRecommended) == page.snapshot.events()
                && page.pairLimit(preview,Field.CALLS,page.previewRecommended) == page.snapshot.calls()) page.worldPreview = null;
        if (page.target != null) {
            if (page.target != GroupFollowUp.current(page.groupId.toString())) { page.reset("STALE"); return; }
            page.follow();
        }
        if (page.worldOnly && page.initialChoice != null) {
            var choice = page.initialChoice;
            page.initialChoice = null;
            if (page.snapshot.admin()) {
                page.pick(choice);
                if (page.inlineParent != null && page.worldPreview == null && !page.inlineResume) page.inlineTransient = false;
            }
        }
        if (page.inlineResume) {
            page.inlineResume = false;
            if (page.snapshot.admin() && page.snapshot.paused()) page.edit(Field.PAUSE);
        }
        var suggestion = page.suggested;
        page.suggested = null;
        if (suggestion != null && suggestion.budget() != null && suggestion.value() != null) {
            var f = suggestion.budget();
            var s = page.snapshot;
            boolean allowed = switch (f) {
                case GROUP -> s.model() != null && s.model().configured() && s.model().editable();
                case EVENTS,CALLS -> s.admin();
                default -> false;
            };
            if (allowed && suggestion.value() >= 0) {
                page.edit(f);
                page.preset = BudgetPreset.CUSTOM;
                page.draft = suggestion.value();
                page.review = true;
            } else page.notice = SettingsGuide.tr("recheck");
        }
        PhoneOverlay.requestRedraw();
    }
    private void follow() {
        var f = question.field();
        if (f == null) return;
        Integer preview = question.value();
        if (question.preset()!=null && question.preset()!=BudgetPreset.CUSTOM)
            preview = question.preset().limit(f,0);
        GroupFollowUp.focus(target,f,writing ? null : preview);
        target = GroupFollowUp.current(groupId.toString());
        if (proposed || !question.adjust()) return;
        proposed = true;
        if (f == Field.GROUP ? snapshot.model() == null || !snapshot.model().configured() || !snapshot.model().editable()
                : !snapshot.admin()) {
            notice = tr(f == Field.GROUP ? "payer" : "admin");
            return;
        }
        edit(f);
        if (question.preset() != null) select(question.preset());
        else {
            preset = BudgetPreset.CUSTOM;
            draft = question.value();
            review = true;
        }
    }

    private boolean writing;
    void tick() {
        if (checking != null && (!live() || System.nanoTime()-deadline >= 0)) reset("ERROR");
        else if ((snapshot != null || pending != null) && !live()) reset("ERROR");
        else if (pending != null && System.nanoTime() - deadline >= 0) reset("ERROR");
    }
    private void cancel() {
        if (inlineParent != null) { inlineBack(); return; }
        field = null;
        if (worldOnly && inlineParent == null) { refresh(); return; }
        setScrollOffset(offset);
        PhoneOverlay.requestRedraw();
    }
    @Override public boolean onBackPressed() {
        if (worldOnly && field != null) { cancel(); return true; }
        if (field == null && worldPreview != null) {
            worldPreview = null;
            if (worldOnly) refresh(); else PhoneOverlay.requestRedraw();
            return true;
        }
        if (field == null) return false;
        if (preset == null || simpleGroup != null && (!review || preset != BudgetPreset.CUSTOM)) cancel();
        else {
            if (!review || preset != BudgetPreset.CUSTOM) preset = null;
            review = false;
            setScrollOffset(0);
            PhoneOverlay.requestRedraw();
        }
        return true;
    }
    @Override protected void onBack() { if (!onBackPressed()) super.onBack(); }
    private String format(Field f, int value) {
        if (f == Field.PAUSE) return tr(value == 1 ? "paused" : "running");
        return value < 0 ? tr("unlimited") : String.valueOf(value);
    }
    private int current(Field f) {
        return switch (f) {
            case EVENTS -> snapshot.events();
            case CALLS -> snapshot.calls();
            case GROUP -> snapshot.model().limit();
            case PAUSE -> snapshot.paused() ? 1 : 0;
            default -> throw new IllegalArgumentException();
        };
    }
    private void edit(Field f) {
        offset = scrollOffset();
        field = f;
        preset = inlineParent != null && f != Field.PAUSE ? BudgetPreset.CUSTOM : null;
        review = f == Field.PAUSE;
        draft = review ? 1 - current(f) : current(f);
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }
    private void input() {
        var before = snapshot;
        var target = field;
        Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr(field.name()), Math.max(0, draft),
                0, Integer.MAX_VALUE, value -> {
            if (active() && live() && snapshot == before && field == target && !review)
                choose(value);
        }));
    }
    private void choose(int value) { draft = value; PhoneOverlay.requestRedraw(); }
    private Row setting(Field f, String value, boolean enabled) {
        return enabled ? nav(tr(f.name()), () -> value, () -> edit(f))
                : control(tr(f.name()), value, null).enabled(false);
    }
    private String context() {
        return GroupFollowUp.tr("target",selectedName) + (target.sequence() > 0 ? "  #"+target.sequence()
                : " · "+GroupRepairPage.tr(target.topic().name()));
    }

    private void answer(List<Group> groups) {
        var rows = new ArrayList<Row>();
        var f = question.field();
        if (f == null) rows.add(note(GroupFollowUp.tr("choose")));
        else {
            rows.add(text(tr(f.name())));
            rows.add(note(tr(f.name()+"_unit")));
            var model = snapshot.model();
            if (f == Field.GROUP && (model == null || !model.configured())) {
                rows.add(note(tr(model == null ? "untrusted" : "required")));
            } else {
                int cap = current(f);
                rows.add(text(tr("was",tr(f.name()),format(f,cap))));
                rows.add(note(forecast(f,cap)));
                if (f == Field.GROUP) {
                    rows.add(note(tr(model.funding().name())));
                    if (model.source()!=com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.READY)
                        rows.add(note(tr(model.source().name())));
                }
                if (snapshot.paused() || f == Field.GROUP && model.paused()) rows.add(note(tr("stillPaused")));
                var plan = question.preset();
                if ((plan != null && plan != BudgetPreset.CUSTOM || question.value()!=null) && !writing && field == null) {
                    int limit = plan == null ? question.value() : plan.limit(f,cap);
                    rows.add(text(plan == null ? tr("next",format(f,limit)) : tr(plan.name())+" · "+format(f,limit)));
                    if (cap>=0 && limit!=cap)
                        rows.add(note(GroupFollowUp.tr("delta",(limit>cap?"+":"")+(limit-cap))));
                    rows.add(note(forecast(f,limit)));
                    rows.add(note(GroupFollowUp.tr("preview")));
                }
            }
            rows.add(note(tr("price")));
            rows.add(note(tr("day")));
        }
        groups.add(group(context(),rows,List.of()));
    }

    private void autonomyButtons(List<Row> rows, boolean mine) {
        if (!AutonomyClient.available()) return;
        if (!AutonomyClient.supportsUnified()) {
            rows.add(formButton(AutonomyPage.tr(mine ? "openMine" : "open"), () -> AutonomyPage.open(groupId),false));
            return;
        }
        var m=snapshot.model();
        if (mine && (m==null || !m.configured() || !m.editable()) || !mine && !snapshot.admin()) return;
        boolean unlimited=mine ? m.limit()==-1 : snapshot.remaining()==Long.MAX_VALUE;
        boolean enabled=pending==null && !(mine ? m.paused() : snapshot.paused());
        if (!unlimited) {
            boolean used=mine ? m.used()>0 : snapshot.callUsed()>0 || snapshot.eventUsed()>0;
            rows.add(formButton(AutonomyPage.tr(mine ? "reset" : "resetWorld"),()->AutonomyPage.openConfirm(groupId,
                    mine ? Action.RESET_MINE : Action.RESET_WORLD),false).enabled(enabled && used));
        }
        var change=mine ? (unlimited ? Action.RESTORE_MINE : Action.UNLIMIT_MINE)
                        : (unlimited ? Action.RESTORE_WORLD : Action.UNLIMIT_WORLD);
        rows.add(formButton(AutonomyPage.tr(unlimited ? "restore" : "unlimit"),
                ()->AutonomyPage.openConfirm(groupId,change),false).enabled(enabled || unlimited && !mine));
    }
    private void overview(List<Group> groups) {
        var s = snapshot;
        var rows = new ArrayList<Row>();
        var current = worldMatch(s.events(),s.calls());
        boolean unlimitedAll = s.remaining() == Long.MAX_VALUE;
        boolean canPair = !unlimitedAll && s.admin() && pairAvailable() && (inlineParent == null || inlineParent.inlineAuthorized());
        if (worldPreview != null && (canPair || inlineParent != null)) {
            var wanted = worldPreview;
            rows.add(text(tr("pendingPlan",tr(wanted.name()))));
            rows.add(text(tr("eventsDelta",s.events(),pairLimit(wanted,Field.EVENTS,previewRecommended))));
            rows.add(text(tr("callsDelta",format(Field.CALLS,s.calls()),pairLimit(wanted,Field.CALLS,previewRecommended))));
            rows.add(note(tr("all")));
            rows.add(note(tr("price")));
            if (s.paused()) rows.add(note(tr("stillPaused")));
            if (s.events()>=0 && pairLimit(wanted,Field.EVENTS,previewRecommended)>s.events() || s.calls()>=0 && pairLimit(wanted,Field.CALLS,previewRecommended)>s.calls())
                rows.add(note(tr("risk")));
            rows.add(formButton(tr("pairSave"),this::applyWorld,true).enabled(canPair && (inlineParent == null || inlineParent.inlineCanEdit())));
            rows.add(formButton(tr("cancel"),() -> { if (inlineParent != null) inlineBack(); else { worldPreview=null; if (worldOnly) refresh(); else PhoneOverlay.requestRedraw(); } },false));
        } else {
            boolean editLimits = !unlimitedAll && s.admin() && (inlineParent == null || inlineParent.inlineCanEdit()) && (!canPair || details);
            rows.add(setting(Field.EVENTS, s.eventUsed() + " / " + (unlimitedAll ? tr("unlimited") : s.events()), editLimits).usage(s.eventUsed(), unlimitedAll ? -1 : s.events()));
            rows.add(setting(Field.CALLS, s.callUsed() + " / " + (unlimitedAll ? tr("unlimited") : format(Field.CALLS, s.calls())), editLimits)
                    .usage(s.callUsed(), s.calls()));
            autonomyButtons(rows,false);
            if (!s.admin() || inlineParent != null && !inlineParent.inlineCanEdit()) rows.add(note(tr("admin")));
            if (canPair && inlineParent == null) rows.add(formButton(tr(details ? "less" : "more"),() -> {
                details = !details;
                PhoneOverlay.requestRedraw();
            },false));
            if (s.admin() && inlineParent == null && (!canPair || details)) {
                rows.add(setting(Field.PAUSE, format(Field.PAUSE, current(Field.PAUSE)), true));
            }
            if (s.paused()) rows.add(note(tr("worldPaused")));
        }
        var world = group(tr(worldPreview == null ? "world" : "worldReview"),rows,List.of());
        if (worldOnly || worldPreview != null) { groups.add(world); return; }
        rows = new ArrayList<>();
        var m = s.model();
        autonomyButtons(rows,true);
        if (m != null && m.configured()) {
            rows.add(setting(Field.GROUP, m.used() + " / " + format(Field.GROUP, m.limit()), groupAvailable()).usage(m.used(),m.limit()));
            rows.add(note(tr(m.funding() == com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding.SOLE
                    ? "personalText" : "sharedText")));
            if (m.paused()) rows.add(note(tr("hold")));
            if (!m.editable()) rows.add(note(tr("payer")));
            if (!m.paused()) switch (m.source()) {
                case READY -> {}
                default -> rows.add(note(tr(m.source().name())));
            }
        } else rows.add(note(tr(m == null ? "untrusted" : "required")));
        if (GroupDialoguePaymentClient.available(session.connection()) && GroupDialoguePaymentClient.secure(session.connection()))
            rows.add(nav(tr("payment"), () -> GroupDialoguePaymentPage.open(
                    m != null && m.funding() == com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding.SOLE
                            ? null : groupId)));
        groups.add(group(m != null && m.configured() ? tr(m.funding().name()) : tr("groupQuota"), rows, List.of()));
        groups.add(world);
    }
    private void select(BudgetPreset choice) {
        preset = choice;
        draft = choice.limit(field, current(field));
        review = choice != BudgetPreset.CUSTOM;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private String forecast(Field f, int cap) {
        if (cap == -1) return tr("noForecast");
        var s = snapshot;
        long used = switch (f) {
            case EVENTS -> s.eventUsed();
            case CALLS -> s.callUsed();
            case GROUP -> s.model().used();
            default -> throw new IllegalArgumentException();
        };
        long left = BudgetPreset.remaining(cap, used);
        if (left == 0) return tr("spent");
        if (f == Field.EVENTS) {
            // A depleted balance cannot disclose how many held events exceed the old cap.
            if (s.remaining() == 0) return tr("eventMax", left);
            left = Math.max(0L, (long) cap - s.events() + s.remaining());
            if (left == 0) return tr("spent");
        }
        return f == Field.GROUP ? tr("groupLeft", left, left / 2)
                : tr(f == Field.EVENTS ? "eventLeft" : "callLeft", left);
    }

    private void plans(List<Group> groups) {
        var rows = new ArrayList<Row>();
        var f = field;
        int original = current(f);
        rows.add(text(tr("was", tr(f.name()), format(f, original))));
        for (var choice : BudgetPreset.values()) {
            String label = tr(choice.name());
            String value = choice == BudgetPreset.CUSTOM ? tr("manual") : format(f, choice.limit(f, original));
            rows.add(nav(label, () -> value, () -> select(choice)));
        }
        rows.add(note(tr(f.name() + "_unit")));
        rows.add(note(tr("previewOnly")));
        groups.add(group(f == Field.GROUP && snapshot.model() != null && snapshot.model().configured()
                ? tr(snapshot.model().funding().name()) : tr(f == Field.GROUP ? "groupQuota" : "worldQuota"), rows, List.of()));
    }

    private void editor(List<Group> groups) {
        if (preset == null && field != Field.PAUSE) { plans(groups); return; }
        var rows = new ArrayList<Row>();
        var f = field;
        var value = draft;
        if (target != null) rows.add(note(context()));
        else if (selectedName != null && f == Field.GROUP) rows.add(note(selectedName));
        if (preset != null) rows.add(text(tr(preset.name())));
        rows.add(note(tr(f.name() + "_help")));
        rows.add(text(tr("was", tr(f.name()), format(f, current(f)))));
        if (review) {
            rows.add(text(tr("next", format(f, value))));
            if (preset != null) {
                rows.add(note(forecast(f, value)));
                if (target != null && current(f)>=0 && value>=0 && value!=current(f))
                    rows.add(note(GroupFollowUp.tr("delta", (value>current(f)?"+":"")+(value-current(f)))));
                if ((f == Field.CALLS && snapshot.paused()) || (f == Field.GROUP && snapshot.model().paused()))
                    rows.add(note(tr("stillPaused")));
                if (value == current(f)) rows.add(note(tr("sameLimit")));
            }
            rows.add(note(tr(f == Field.GROUP ? "same" : "all")));
            rows.add(note(tr("price")));
            if (f == Field.PAUSE ? value == 0 && current(f) == 1
                    : current(f) >= 0 && (value < 0 || value > current(f))) rows.add(note(tr("risk")));
            rows.add(formButton(tr("save"), () -> send(f, value), true).enabled(value != current(f)));
        } else {
            rows.add(nav(tr("input"), () -> format(f, draft), this::input));
            rows.add(formButton("+10", () -> choose((int)Math.min(Integer.MAX_VALUE, (long)Math.max(0, draft) + 10)), false));
            rows.add(formButton(tr("zero"), () -> choose(0), false));
            if (f != Field.EVENTS) rows.add(formButton(tr("unlimited"), () -> choose(-1), false));
            rows.add(note(forecast(f, value)));
            rows.add(formButton(tr("review"), () -> {
                review = true;
                setScrollOffset(0);
                PhoneOverlay.requestRedraw();
            }, true).enabled(value != current(f)));
        }
        rows.add(formButton(tr("cancel"), this::cancel, false));
        groups.add(group(f == Field.GROUP && snapshot.model() != null && snapshot.model().configured()
                ? tr(snapshot.model().funding().name()) : tr(f == Field.GROUP ? "groupQuota" : "worldQuota"), rows, List.of()));
    }
    private void previewLimit(Field f, BudgetPreset choice) {
        if (!live() || snapshot == null || pending != null) return;
        if (f == Field.GROUP ? snapshot.model() == null || !snapshot.model().configured()
                || !snapshot.model().editable() : !snapshot.admin()) return;
        edit(f);
        select(choice);
    }

    private Row planLimit(Field f, boolean enabled) {
        return planLimit(f, enabled, plan);
    }

    private Row planLimit(Field f, boolean enabled, BudgetPreset choice) {
        int before = current(f);
        int after = choice.limit(f, before);
        String value = format(f, before);
        if (enabled && before != after) value = tr("change", value, format(f, after));
        String summary = value;
        return nav(tr(f.name()), () -> summary, enabled ? () -> previewLimit(f, choice) : null).enabled(enabled);
    }

    private void simple(List<Group> groups) {
        var s = snapshot;
        var m = s.model();
        boolean funded = m != null && m.configured();
        groups.add(group(tr("selection", tr(plan.name())), List.of(
                nav(tr("opening"), () -> tr(plan.name()), () -> GroupChatPage.reviewOpening(simpleGroup, plan))
        ), List.of()));
        var rows = new ArrayList<Row>();
        if (funded) {
            rows.add(text(tr(m.funding().name())));
            rows.add(planLimit(Field.GROUP, m.editable()));
            int cap = m.editable() ? plan.limit(Field.GROUP, m.limit()) : m.limit();
            rows.add(note(forecast(Field.GROUP, cap)));
            if (!m.editable()) rows.add(note(tr("payer")));
            if (m.paused()) rows.add(note(tr("hold")));
            else switch (m.source()) {
                case READY -> {}
                default -> rows.add(note(tr(m.source().name())));
            }
            rows.add(note(tr("estimate")));
        } else {
            rows.add(note(tr(m == null ? "untrusted" : "noSponsor")));
            if (plan != BudgetPreset.CUSTOM) {
                int cap = plan.limit(Field.GROUP, 0);
                rows.add(note(tr("estimatePlan", cap, cap / 2)));
            }
        }
        if (GroupDialoguePaymentClient.available(session.connection()) && GroupDialoguePaymentClient.secure(session.connection()))
            rows.add(nav(tr("payment"), () -> GroupDialoguePaymentPage.open(
                    m != null && m.funding() == com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding.SOLE
                            ? null : groupId)));
        groups.add(group(tr("funds"), rows, List.of()));
        rows = new ArrayList<>();
        autonomyButtons(rows,true);
        boolean owner = session.player() != null && !simpleGroup.members().isEmpty()
                && simpleGroup.members().getFirst().actor().equals(
                com.huhutalk.common.chat.GroupChat.Actor.player(session.player().getUUID()));
        rows.add(note(tr(owner ? "separate" : "ownerOnly")));
        groups.add(group(simpleGroup.name(), rows, List.of()));
        rows = new ArrayList<>();
        rows.add(planLimit(Field.EVENTS, s.admin()));
        rows.add(planLimit(Field.CALLS, s.admin()));
        rows.add(note(tr(s.admin() ? "globalChange" : "admin")));
        if (s.paused()) rows.add(note(tr("worldPaused")));
        if (AutonomyClient.supportsUnified()) autonomyButtons(rows,false);
        groups.add(group(tr("shared"), rows, List.of()));
    }

    private Layout layout() {
        var groups = new ArrayList<Group>();
        if (field != null) editor(groups);
        else {
            if (!notice.isEmpty()) groups.add(group("", List.of(note(notice)), List.of()));
            if (snapshot != null) {
                if (target != null) answer(groups);
                if (simpleGroup != null) simple(groups);
                else overview(groups);
            }
            if (simpleGroup != null && session.equals(Session.current())) {
                groups.add(group(tr("advanced"), List.of(
                        nav(tr("scheduleMore"), () -> GroupChatPage.openAdvancedScheduling(simpleGroup)),
                        nav(tr("budgetMore"), () -> PhoneOverlay.pushPage(new GroupBudgetPage(groupId)))), List.of()));
            }
            if (inlineParent == null && pending == null && checking == null) groups.add(group("", List.of(note(tr("day")),
                    formButton(tr("refresh"), this::refresh, false)), List.of()));
        }
        return groupLayout(font(), width(), inlineParent == null ? scrollOffset()-header() : 0, groups);
    }
    private boolean groupAvailable() {
        return live() && GroupDialoguePaymentClient.secure(session.connection()) && snapshot != null && pending == null && snapshot.model() != null
                && snapshot.model().configured() && snapshot.model().editable()
                && WorldQuotaBar.groupMatch(snapshot.model().limit(), true) != null;
    }
    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (header() > 0) {
            int inset = px(12), top = y-scrollOffset();
            int ink = ChatPage.modern() ? ModernInbox.ink() : colors().textPrimary();
            int labelWidth = simpleGroup == null ? Math.min(px(64), w / 3) : 0;
            int barLeft = x + inset + labelWidth, barWidth = w - 2 * inset - labelWidth;
            if (simpleGroup != null) {
                PlanBar.text(g,tr("previewTitle"),x+inset,top,w-inset*2,px(26),ink,.75f,false);
                PlanBar.draw(g,barLeft,top+px(20),barWidth,colors(),Plan.valueOf(plan.name()),null,-1,0);
            } else {
                if (!worldOnly) {
                    var m = snapshot.model();
                    var current = WorldQuotaBar.groupMatch(m == null ? 0 : m.limit(), m != null && m.configured());
                    PlanBar.text(g,tr("groupQuota"),x+inset,top,labelWidth,px(26),ink,.75f,false);
                    WorldQuotaBar.draw(g,barLeft,top,barWidth,colors(),current,null,groupAvailable());
                }
                int worldTop = top + (worldOnly ? 0 : px(32));
                PlanBar.text(g,tr("worldQuota"),x+inset,worldTop,labelWidth,px(26),ink,.75f,false);
                if (snapshot.remaining() == Long.MAX_VALUE)
                    PlanBar.text(g,AutonomyPage.tr("unlimitedAll"),barLeft,worldTop,barWidth,px(26),ink,.75f,true);
                else WorldQuotaBar.draw(g,barLeft,worldTop,barWidth,colors(),snapshot.events(),snapshot.calls(),
                        worldPreview,snapshot.admin() && pairAvailable(),recommendedAvailable());
            }
        }
        SpaceSettingsLayout.render(g, font(), layout(), x, y, colors());
    }
    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || y < 0 || y >= contentViewHeight()) return false;
        if (header() > 0 && y+scrollOffset() < header()) {
            int inset = px(12);
            int labelWidth = simpleGroup == null ? Math.min(px(64), width() / 3) : 0;
            int localY = (int)(y + scrollOffset());
            int barTop = simpleGroup != null ? px(20) : !worldOnly && localY >= px(32) ? px(32) : 0;
            if (x>=inset+labelWidth && x<width()-inset && localY>=barTop && localY<barTop+px(26)) {
                var choice = WorldQuotaBar.hit((int)x-inset-labelWidth,width()-2*inset-labelWidth);
                if (simpleGroup == null && !worldOnly && barTop == 0) {
                    worldPreview = null;
                    if (groupAvailable()) {
                        previewLimit(Field.GROUP, choice);
                    }
                } else pick(choice);
            }
            return true;
        }
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) { row.action().run(); return true; }
        }
        return false;
    }
}
