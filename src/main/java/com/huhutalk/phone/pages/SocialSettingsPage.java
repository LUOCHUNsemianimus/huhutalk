package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.network.ServerFeatureClient;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.core.space.SpaceService.AutomaticSource;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.EventBudgetReceipt;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class SocialSettingsPage extends PhonePage {
    static final String WORLD_TITLE = "gui.huhutalk.settings.autonomous.world";
    static final String OWNER_TITLE = "gui.huhutalk.social.owner_title";
    static final String TITLE_KEY = "gui.huhutalk.social.title";

    private record Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action,
                       PhoneDropdown dropdown, PhoneTextInput input) {
        Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action) {
            this(lines, top, height, checked, action, null, null);
        }
    }

    enum Scope { WORLD, OWNER, MAID }

    private final Scope scope;
    private final String maidId;
    private final String maidName;
    private final PhoneSwitch toggle = new PhoneSwitch();
    private final PhoneTextInput limit = new PhoneTextInput().maxLength(32)
            .onCommit(value -> PhoneScreenTarget.markDirty());
    private final PhoneTextInput eventLimit = new PhoneTextInput().maxLength(10)
            .onCommit(value -> saveEventLimit());
    private CompletableFuture<EventBudgetReceipt> pendingEvents;
    private EventBudgetReceipt events;
    private String eventStatus = "";
    private final PhoneDropdown interactionMenu = menu(Field.WORLD_SPACE_INTERACTION, 0);
    private final PhoneDropdown budgetMenu = new PhoneDropdown().onChange(choice -> {
        if (choice == 0) saveLimit();
        else reviewLegacy(Field.WORLD_UNLIMITED, 0, false);
    });
    private final PhoneDropdown sharing = menu(Field.SHARING, -1);
    private final PhoneDropdown outlet = menu(Field.OUTLET, -1);
    private final List<PhoneDropdown> menus = List.of(interactionMenu, budgetMenu, sharing, outlet);
    private Session session;
    private Session openedIn;
    private CompletableFuture<Receipt> pending;
    private boolean activityPending;
    private Snapshot snapshot;
    private CompletableFuture<AutomaticSource> pendingSource;
    private AutomaticSource automaticSource;
    private boolean confirmingFriendlyResources;
    private int settingsScroll;
    private boolean quotaDetails;
    private int activityTop = -1;
    private int quotaTop = -1;
    private int inlineTop = -1;
    private GroupBudgetPage inlineBudget;
    private int inlineScroll;

    boolean ownsInline(GroupBudgetPage panel) { return inlineBudget == panel && current(); }
    GroupBudgetPage activeInline() { return current() ? inlineBudget : null; }
    void inlineSaved(GroupBudgetPage panel) {
        if (!ownsInline(panel)) return;
        inlineBudget = null;
        panel.onClose();
        snapshot = null;
        events = null;
        send(Field.READ, 0);
    }
    boolean inlineAuthorized() { return current() && snapshot != null && snapshot.canEditWorld() && worldBudget(); }
    boolean inlineBusy() { return pending != null || pendingEvents != null; }
    boolean inlineCanEdit() { return inlineAuthorized() && !inlineBusy(); }
    void inlineCancel(GroupBudgetPage panel) {
        if (ownsInline(panel)) collapseInline();
    }
    void inlineForbidden(GroupBudgetPage panel) {
        if (ownsInline(panel)) {
            snapshot = null;
            events = null;
            send(Field.READ, 0);
        }
    }
    private void collapseInline() {
        if (inlineBudget == null || inlineBudget.inlineWriting() || activityPending) return;
        boolean refresh = !inlineAuthorized() || !inlineBudget.inlineMatches(snapshot, events);
        closeInline();
        setScrollOffset(inlineScroll);
        if (refresh) {
            snapshot = null;
            events = null;
            if (pending == null) send(Field.READ, 0);
        }
        PhoneScreenTarget.markDirty();
    }
    private void closeInline() {
        if (inlineBudget != null) inlineBudget.onClose();
        inlineBudget = null;
    }
    private void openInline(BudgetPreset choice) {
        if (!current() || snapshot == null || pending != null || pendingEvents != null) return;
        if (inlineBudget != null) {
            if (inlineBudget.inlineWriting()) return;
            if (choice != null) inlineBudget.inlinePick(choice);
            else collapseInline();
        } else {
            inlineScroll = scrollOffset();
            inlineBudget = GroupBudgetPage.inline(this, choice);
            inlineBudget.onOpen();
        }
        PhoneScreenTarget.markDirty();
    }

    private String status = "";
    private Field legacyField;
    private int legacyValue;
    private boolean legacyEvent;
    private Snapshot legacySnapshot;
    private EventBudgetReceipt legacyEvents;

    private boolean worldBudget() { return GroupBudgetPage.worldSupported(session); }
    private void reviewLegacy(Field field, int value, boolean event) {
        if (!current() || snapshot == null || !snapshot.canEditWorld() || pending != null || pendingEvents != null) return;
        if (worldBudget()) return;
        legacyField = field;
        legacyValue = value;
        legacyEvent = event;
        legacySnapshot = snapshot;
        legacyEvents = events;
        settingsScroll = scrollOffset();
        setScrollOffset(0);
        PhoneScreenTarget.markDirty();
    }
    private void cancelLegacy() {
        legacyField = null;
        snapshot = null;
        events = null;
        setScrollOffset(settingsScroll);
        send(Field.READ, 0);
    }
    private void confirmLegacy() {
        if (!current() || session.connection() == null || !session.connection().getConnection().isConnected()
                || snapshot != legacySnapshot || events != legacyEvents || snapshot == null || !snapshot.canEditWorld()
                || pending != null || pendingEvents != null) { cancelLegacy(); return; }
        var field = legacyField;
        int value = legacyValue;
        boolean event = legacyEvent;
        legacyField = null;
        if (event) requestEvents(true, value); else send(field, value);
    }

    private AutonomyPage rhythm;
    private int rhythmTop = -1;
    private boolean expandOnLoad;
    private boolean focusQuota;
    private int quotaControlTop = -1;
    static void openQuotaControls() {
        var page = new SocialSettingsPage();
        page.focusQuota = true;
        PhoneOverlay.pushPage(page);
    }
    static void openRhythm() {
        var page = new SocialSettingsPage();
        page.expandOnLoad = true;
        PhoneOverlay.pushPage(page);
    }
    boolean canChangeRhythm() {
        // A private local owner can manage timing but not the administrator-only world switches.
        var state = AutonomyClient.state();
        return current() && snapshot != null && rhythm != null && state != null && state.canManageWorld()
                && state.status() == com.huhutalk.core.social.AutonomyService.Status.OK
                && snapshot.world().activity()!=Activity.OFF
                && pending == null && inlineBudget == null && legacyField == null;
    }
    com.huhutalk.core.social.SocialPolicyStore.Rhythm activeRhythm() {
        if (snapshot == null) return null;
        return switch (snapshot.world().activity()) {
            case OFF -> null;
            case QUIET -> com.huhutalk.core.social.SocialPolicyStore.Rhythm.SAVE;
            case DAILY -> com.huhutalk.core.social.SocialPolicyStore.Rhythm.DAILY;
            case ACTIVE -> com.huhutalk.core.social.SocialPolicyStore.Rhythm.ACTIVE;
        };
    }
    void refreshAfterRhythm() { if (current()) send(Field.READ,0); }
    void showRhythm() { setScrollOffset(0); }
    private void addQuotaControl(List<Row> rows, String key, com.huhutalk.core.social.AutonomyService.Action action,
                                 com.huhutalk.core.social.AutonomyService.State s) {
        boolean enabled = pending==null && !rhythm.busy() && !AutonomyClient.pending()
                && com.huhutalk.core.social.AutonomyService.eligible(action,s);
        if (enabled) add(rows,AutonomyPage.tr(key),null,()->AutonomyPage.openConfirm(com.huhutalk.core.social.AutonomyService.WORLD,action));
    }
    private void toggleActivity() {
        int level = Activity.DAILY.ordinal();
        var s = AutonomyClient.state();
        var m = s == null ? null : s.minutes();
        if (m != null && m.rhythm() != null && m.rhythm().ordinal()<3) level=m.rhythm().ordinal()+1;
        if (rhythm != null) rhythm.refreshInline();
        send(Field.ACTIVITY,snapshot.world().activity()==Activity.OFF ? level : 0);
    }

    @Override protected boolean onDragReorderStart(double x,double y) {
        return rhythm != null && rhythmTop>=0 && canChangeRhythm() && rhythm.dragStart(x,y-scrollY(rhythmTop));
    }
    @Override protected void onDragReorderMove(double x,double y) { if (rhythm!=null) rhythm.dragMove(x); }
    @Override protected void onDragReorderEnd(double x,double y) { if (rhythm!=null) { rhythm.dragMove(x); rhythm.dragEnd(); } }
    @Override protected void onDragReorderCancel() { if (rhythm!=null) rhythm.dragEnd(); }

    SocialSettingsPage() {
        this(Scope.WORLD);
    }

    SocialSettingsPage(Scope scope) {
        this(scope, "", "");
    }

    SocialSettingsPage(String maidId, String maidName) {
        this(Scope.MAID, maidId, maidName);
    }

    private SocialSettingsPage(Scope scope, String maidId, String maidName) {
        this.scope = scope;
        this.maidId = maidId;
        this.maidName = maidName;
    }

    @Override protected String title() {
        return switch (scope) {
            case WORLD -> PhoneText.tr(WORLD_TITLE);
            case OWNER -> PhoneText.tr(OWNER_TITLE);
            case MAID -> tr("maid_title", maidName);
        };
    }


    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        if (openedIn == null) openedIn = Session.current();
        session = openedIn;
        if (scope == Scope.WORLD && AutonomyClient.supportsUnified()) {
            rhythm=AutonomyPage.inline(this);
            rhythm.onOpen();
            if (expandOnLoad) { rhythm.expand(); expandOnLoad=false; }
        }
        snapshot = null;
        events = null;
        send(Field.READ, 0);
    }

    @Override public void onClose() {
        if (rhythm!=null) { rhythm.onClose(); rhythm=null; }
        closeInline();
        var closing = pending;
        pending = null;
        activityPending = false;
        if (closing != null) closing.cancel(false);
        clearSource();
        var closingEvents = pendingEvents;
        pendingEvents = null;
        if (closingEvents != null) closingEvents.cancel(false);
        events = null;
        eventStatus = "";
        snapshot = null;
        confirmingFriendlyResources = false;
        legacyField = null;
        menus.forEach(menu -> menu.setExpanded(false).finishExpansion());
        status = "";
        session = null;
    }

    private boolean current() {
        return session != null && session.equals(Session.current()) && PhoneOverlay.isVisible()
                && PhoneOverlay.getCurrentPage() == this;
    }

    private void send(Field field, int value) {
        if (!current() || pending != null) return;
        if (inlineBudget != null && inlineBudget.inlineWriting()) return;
        if (inlineBudget != null && field != Field.READ) {
            if (field != Field.ACTIVITY || !activityEditable()) return;
        }
        status = "";
        if (field == Field.READ) clearSource();
        activityPending = field == Field.ACTIVITY;
        var response = new CompletableFuture<Receipt>();
        if (!SocialSettingsClient.request(maidId, field, value, response::complete))
            response.complete(new Receipt(null, Status.UNAVAILABLE, null));
        response.orTimeout(8, TimeUnit.SECONDS);
        pending = response;
        response.whenCompleteAsync((receipt, error) -> {
            if (pending != response) return;
            pending = null;
            activityPending = false;
            if (!current()) return;
            if (error == null && receipt.status() == Status.OK) {
                snapshot = receipt.snapshot();
                if (scope == Scope.WORLD && field == Field.READ && ServerFeatureClient.socialSettings()) {
                    requestEvents(false, 0);
                }
                if (field == Field.READ && !maidId.isEmpty() && ServerFeatureClient.socialSettings()) readSource();
                if (field == Field.READ || field == Field.DAILY_LIMIT || field == Field.WORLD_UNLIMITED || field == Field.WORLD_BUDGET_PAUSED) {
                    limit.value(Integer.toString(snapshot.world().dailyLimit()));
                }
            } else {
                snapshot = null;
                status = error != null ? "no_receipt" : receipt.status().name().toLowerCase(Locale.ROOT);
                if (field == Field.ACTIVITY && inlineBudget != null) {
                    closeInline();
                    setScrollOffset(inlineScroll);
                }
            }
            PhoneScreenTarget.markDirty();
        }, Minecraft.getInstance());
        PhoneScreenTarget.markDirty();
    }

    private void requestEvents(boolean write, int value) {
        if (!current() || pendingEvents != null) return;
        if (inlineBudget != null && inlineBudget.inlineWriting()) return;
        eventStatus = "";
        var response = new CompletableFuture<EventBudgetReceipt>();
        if (!SocialSettingsClient.eventBudget(write, value, response::complete))
            response.complete(new EventBudgetReceipt(null, Status.UNAVAILABLE, 0, 0, 0));
        response.orTimeout(8, TimeUnit.SECONDS);
        pendingEvents = response;
        response.whenCompleteAsync((receipt, error) -> {
            if (pendingEvents != response) return;
            pendingEvents = null;
            if (!current()) return;
            if (error == null && receipt.status() == Status.OK) {
                events = receipt;
                eventLimit.value(Integer.toString(receipt.limit()));
            } else {
                if (!write) events = null;
                if (events != null) eventLimit.value(Integer.toString(events.limit()));
                eventStatus = error == null ? receipt.status().name().toLowerCase(Locale.ROOT) : "no_receipt";
            }
            PhoneScreenTarget.markDirty();
        }, Minecraft.getInstance());
        PhoneScreenTarget.markDirty();
    }

    private void saveEventLimit() {
        if (events == null) return;
        try {
            int value = Integer.parseInt(eventLimit.value().strip());
            if (value >= 0) {
                if (value != events.limit()) {
                    reviewLegacy(Field.READ, value, true);
                } else {
                    eventLimit.value(Integer.toString(value));
                    eventStatus = "";
                    PhoneScreenTarget.markDirty();
                }
                return;
            }
        } catch (NumberFormatException invalid) { }
        eventStatus = "invalid_limit";
        eventLimit.value(Integer.toString(events.limit()));
        PhoneScreenTarget.markDirty();
    }

    private void clearSource() {
        var closing = pendingSource;
        pendingSource = null;
        automaticSource = null;
        if (closing != null) closing.cancel(false);
    }

    private void readSource() {
        var response = new CompletableFuture<AutomaticSource>();
        if (!SocialSettingsClient.source(maidId, receipt -> response.complete(
                receipt.status() == Status.OK ? receipt.source() : null))) return;
        response.orTimeout(8, TimeUnit.SECONDS);
        pendingSource = response;
        response.whenCompleteAsync((source, error) -> {
            if (pendingSource != response) return;
            pendingSource = null;
            if (!current()) return;
            automaticSource = source;
            PhoneScreenTarget.markDirty();
        }, Minecraft.getInstance());
    }

    private String sourceLabel() {
        if (pendingSource != null) return tr("source_waiting");
        if (automaticSource == null) return tr("source_no_receipt");
        return switch (automaticSource.status()) {
            case AVAILABLE -> tr("source_configured",
                    automaticSource.provider().isEmpty() ? tr("source_undisclosed") : automaticSource.provider(),
                    automaticSource.model().isEmpty() ? tr("source_undisclosed") : automaticSource.model());
            case MAID_UNAVAILABLE -> tr("source_maid_unavailable");
            case LLM_DISABLED -> tr("source_llm_disabled");
            case SITE_MISSING -> tr("source_site_missing");
            case SITE_DISABLED -> tr("source_site_disabled");
            case MODEL_MISSING -> tr("source_model_missing");
            case CREDENTIAL_MISSING -> tr("source_credential_missing");
        };
    }

    private PhoneDropdown menu(Field field, int offset) {
        return new PhoneDropdown().onChange(choice -> send(field, choice + offset));
    }

    private void addMenu(List<Row> rows, String label, PhoneDropdown dropdown,
                         int selected, boolean editable, String... options) {
        add(rows, label, null, null);
        dropdown.options(options).selected(selected);
        dropdown.setEnabled(editable);
        if (!editable && dropdown.expanded()) dropdown.setExpanded(false).finishExpansion();
        int height = dropdown.preferredHeight(font()) + dropdown.expandedHeight();
        rows.add(new Row(List.of(), nextTop(rows), height, null, null, dropdown, null));
    }

    private void addInlineMenu(List<Row> rows, String label, PhoneDropdown dropdown,
                               int selected, boolean editable, String... options) {
        dropdown.options(options).selected(selected);
        dropdown.setEnabled(editable);
        if (!editable && dropdown.expanded()) dropdown.setExpanded(false).finishExpansion();
        int labelWidth = width() - inlineMenuWidth(dropdown) - 4 * pad();
        var lines = font().split(Component.literal(label), Math.max(1, (int) (labelWidth / baseTopBarTextScale())));
        int height = Math.max(lines.size() * topBarLineHeight(), dropdown.preferredHeight(font()))
                + dropdown.expandedHeight() + 2 * pad();
        rows.add(new Row(lines, nextTop(rows), height, null, null, dropdown, null));
    }

    private void saveLimit() {
        String value = limit.value().strip();
        if (value.matches("[0-9]{1,10}")) {
            long parsed = Long.parseLong(value);
            if (parsed <= Integer.MAX_VALUE) {
                reviewLegacy(Field.DAILY_LIMIT, Math.toIntExact(parsed), false);
                return;
            }
        }
        status = "invalid_limit";
    }

    private void beginFriendlyResourcesConfirmation() {
        settingsScroll = scrollOffset();
        confirmingFriendlyResources = true;
        setScrollOffset(0);
    }

    private void closeFriendlyResourcesConfirmation() {
        confirmingFriendlyResources = false;
        setScrollOffset(settingsScroll);
        PhoneScreenTarget.markDirty();
    }

    @Override public boolean onBackPressed() {
        if (rhythm != null && rhythm.backInline()) return true;
        if (activityPending) return true;
        if (inlineBudget == null) return false;
        if (!inlineBusy() && !inlineBudget.inlineWriting() && !inlineBudget.inlineBack()) collapseInline();
        return true;
    }

    @Override protected void onBack() {
        if (rhythm != null && rhythm.backInline()) return;
        if (activityPending) return;
        if (inlineBudget != null) {
            if (!inlineBusy() && !inlineBudget.inlineWriting() && !inlineBudget.inlineBack()) collapseInline();
        }
        else if (legacyField != null) cancelLegacy();
        else if (confirmingFriendlyResources) closeFriendlyResourcesConfirmation();
        else super.onBack();
    }

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        rhythmTop = -1;
        activityTop = -1;
        quotaTop = -1;
        inlineTop = -1;
        if (!current()) {
            add(rows, tr("unavailable"), null, null);
            return rows;
        }
        if (legacyField != null) {
            String before = legacyEvent ? Integer.toString(legacyEvents.limit())
                    : legacyField == Field.WORLD_BUDGET_PAUSED ? GroupBudgetPage.tr(snapshot.world().budgetPaused() ? "paused" : "running")
                    : snapshot.world().unlimited() ? GroupBudgetPage.tr("unlimited") : Integer.toString(snapshot.world().dailyLimit());
            String after = legacyField == Field.WORLD_UNLIMITED ? GroupBudgetPage.tr("unlimited")
                    : legacyField == Field.WORLD_BUDGET_PAUSED ? GroupBudgetPage.tr(legacyValue == 0 ? "running" : "paused") : Integer.toString(legacyValue);
            add(rows, GroupBudgetPage.tr("review"), null, null);
            add(rows, GroupBudgetPage.tr("was", legacyEvent ? GroupBudgetPage.tr("EVENTS") : GroupBudgetPage.tr(legacyField == Field.WORLD_BUDGET_PAUSED ? "PAUSE" : "CALLS"), before), null, null);
            add(rows, GroupBudgetPage.tr("next", after), null, null);
            add(rows, GroupBudgetPage.tr("all"), null, null);
            add(rows, GroupBudgetPage.tr("price"), null, null);
            if (legacyEvent ? legacyValue > legacyEvents.limit()
                    : legacyField == Field.WORLD_BUDGET_PAUSED ? legacyValue == 0 && snapshot.world().budgetPaused()
                    : legacyField == Field.WORLD_UNLIMITED ? !snapshot.world().unlimited()
                    : !snapshot.world().unlimited() && legacyValue > snapshot.world().dailyLimit())
                add(rows, GroupBudgetPage.tr("risk"), null, null);
            add(rows, GroupBudgetPage.tr("save"), null, this::confirmLegacy);
            add(rows, GroupBudgetPage.tr("cancel"), null, this::cancelLegacy);
            return rows;
        }
        if (confirmingFriendlyResources) {
            add(rows, tr("friendly_resources_confirm"), null, null);
            add(rows, tr("friendly_resources_cancel"), null, this::closeFriendlyResourcesConfirmation);
            add(rows, tr("friendly_resources_disable"), null, () -> {
                closeFriendlyResourcesConfirmation();
                send(Field.WORLD_FRIENDLY_RESOURCES, 0);
            });
            return rows;
        }
        if (snapshot != null) {
            var activity = snapshot.world().activity();
            boolean editable = snapshot.canEditWorld() && pending == null && inlineBudget == null;
            if (scope == Scope.WORLD) {
                if (!snapshot.canEditWorld() && rhythm == null) add(rows, tr("read_only"), null, null);
                var world = snapshot.world();
                if (rhythm == null) {
                    activityTop = nextTop(rows);
                    rows.add(new Row(List.of(), activityTop, PhoneText.px(26), null, null));
                    if (AutonomyClient.available()) add(rows, AutonomyPage.tr("open"), null,
                            () -> AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD));
                } else {
                    if (!snapshot.canEditWorld()) add(rows, AutonomyPage.tr("adminSwitch"),null,null);
                    add(rows,AutonomyPage.tr("master40"),activity!=Activity.OFF,
                            editable && !rhythm.busy() ? this::toggleActivity : null);
                    if (activity != Activity.OFF) {
                        rhythmTop=nextTop(rows);
                        rows.add(new Row(List.of(),rhythmTop,rhythm.inlineHeight(),null,null));
                    } else {
                        rhythm.updateState();
                        add(rows,tr("need_activity"),null,null);
                    }
                }
                if (worldBudget()) {
                    quotaTop = nextTop(rows);
                    rows.add(new Row(List.of(), quotaTop, PhoneText.px(26), null, null));
                    if (inlineBudget != null) {
                        inlineTop = nextTop(rows);
                        rows.add(new Row(List.of(), inlineTop, inlineBudget.inlineHeight(), null, null));
                    }
                    add(rows, tr(inlineBudget == null ? "quota_open" : "quota_collapse"), null,
                            pending == null && pendingEvents == null && (inlineBudget == null || !inlineBudget.inlineWriting())
                                    ? () -> openInline(null) : null);
                }
                if (rhythm!=null && inlineBudget==null) {
                    var s = AutonomyClient.state();
                    if (s!=null && s.world()!=null && s.canManageWorld()) {
                        var w=s.world();
                        if (focusQuota && !rhythm.busy() && !AutonomyClient.pending()) quotaControlTop = nextTop(rows);
                        if (!w.unlimited()) addQuotaControl(rows,"resetWorld",com.huhutalk.core.social.AutonomyService.Action.RESET_WORLD,s);
                        addQuotaControl(rows,w.unlimited()?"restore":"unlimit",w.unlimited()
                                ? com.huhutalk.core.social.AutonomyService.Action.RESTORE_WORLD
                                : com.huhutalk.core.social.AutonomyService.Action.UNLIMIT_WORLD,s);
                    }
                }
                if (pending != null) add(rows, tr("saving"), null, null);
                boolean budget = ServerFeatureClient.socialSettings();
                if (ServerFeatureClient.socialSettings() && events == null && pendingEvents == null && !eventStatus.isEmpty())
                    add(rows, tr("event_budget_retry"), null, () -> requestEvents(false, 0));
                if (!eventStatus.isEmpty()) add(rows, tr(eventStatus), null, null);
                if (!worldBudget()) {
                add(rows, tr("quota_legacy"), null, null);
                quotaTop = nextTop(rows);
                rows.add(new Row(List.of(), quotaTop, PhoneText.px(26), null, null));
                if (quotaDetails) {
                    boolean editing = snapshot.canEditWorld();
                    boolean unlimitedAll = events != null && events.remaining() == Long.MAX_VALUE;
                    String eventLabel = events == null ? tr("quota_event_unavailable") : unlimitedAll ? AutonomyPage.tr("unlimitedAll")
                            : tr("quota_event_used", Math.max(0, events.limit() - events.remaining()), events.limit());
                    String requestLabel = tr("quota_requests_used", snapshot.usedToday(), unlimitedAll || world.unlimited() ? "∞" : Integer.toString(world.dailyLimit()));
                    if (editing && ServerFeatureClient.socialSettings() && events != null && !unlimitedAll) {
                        addLimitRow(rows, tr("quota_event_count", Math.max(0, events.limit() - events.remaining())), eventLimit, editable && pendingEvents == null);
                    } else add(rows, eventLabel, null, null);
                    if (editing && !unlimitedAll) {
                        addLimitRow(rows, tr("quota_requests_count", snapshot.usedToday()), limit, editable);
                        if (budget) {
                            addInlineMenu(rows, tr("budget_mode"), budgetMenu, world.unlimited() ? 1 : 0, editable,
                                    tr("budget_limited"), tr("budget_unlimited"));
                        }
                        add(rows, tr(budget ? "budget_save_limited" : "save_limit"), null, editable ? this::saveLimit : null);
                    } else add(rows, requestLabel, null, null);
                    add(rows, tr(world.budgetPaused() ? "quota_paused" : world.unlimited() ? "quota_unlimited" : "quota_shared"), null, null);
                }
                }
                if (budget) add(rows, tr("budget_enabled"), !world.budgetPaused(), editable ? () -> {
                    if (world.budgetPaused()) {
                        if (worldBudget()) {
                            openInline(BudgetPreset.CUSTOM);
                            if (inlineBudget != null) inlineBudget.inlineResume();
                        }
                        else reviewLegacy(Field.WORLD_BUDGET_PAUSED, 0, false);
                    } else send(Field.WORLD_BUDGET_PAUSED, 1);
                } : null);
                addChannel(rows, tr("free_world"), !world.freeWorld(), Field.FREE_WORLD, editable);
                if (world.activity() != Activity.ACTIVE) add(rows, tr("need_active"), null, null);
                if (world.freeWorldActive()) {
                    addChannel(rows, tr("world_autonomous_outing"), !world.activities().autonomousOuting(),
                            Field.WORLD_AUTONOMOUS_OUTING, editable);
                    addRestrictedChannel(rows, "world_pause_work", !world.activities().pauseWork(), Field.WORLD_PAUSE_WORK,
                            editable, world.activities().autonomousOuting() ? "" : "need_world_outing");
                    addChannel(rows, tr("team_recruitment"), !world.teamRecruitment(), Field.WORLD_TEAM_RECRUITMENT, editable);
                }
                boolean friendlyResources = world.friendlyResources();
                add(rows, tr("friendly_resources"), friendlyResources, editable
                        ? friendlyResources ? this::beginFriendlyResourcesConfirmation
                                : () -> send(Field.WORLD_FRIENDLY_RESOURCES, 1)
                        : null);
                add(rows, tr("friendly_resources_hint"), null, null);
                addChannel(rows, tr("world_private_chat"), world.blockPrivateChat(), Field.WORLD_PRIVATE_CHAT, editable);
                addChannel(rows, tr("world_space_post"), world.blockSpacePost(), Field.WORLD_SPACE_POST, editable);
                var interaction = world.interaction();
                addInlineMenu(rows, tr("world_interaction_label"), interactionMenu, interaction.ordinal(), editable,
                        Arrays.stream(Interaction.values()).map(SocialSettingsPage::worldInteractionLabel).toArray(String[]::new));


            }
            if (scope != Scope.WORLD) {
                var rules = snapshot.restrictions();
                var effective = snapshot.effective();
                var world = snapshot.world();
                String socialReason = world.activity() == Activity.OFF ? "need_activity"
                        : scope == Scope.MAID && !rules.blockSocial() && !effective.social() ? "owner_social_blocked" : "";
                addRestrictedChannel(rows, scope == Scope.OWNER ? "owner_social" : "maid_social",
                        rules.blockSocial(), Field.SOCIAL, pending == null, socialReason);
                String dependentSocial = !socialReason.isEmpty() ? socialReason
                        : rules.blockSocial() ? "need_social" : "";
                String privateReason = !dependentSocial.isEmpty() ? dependentSocial
                        : world.blockPrivateChat() ? "world_private_blocked"
                        : !rules.blockPrivateChat() && !effective.privateChat() ? "owner_private_blocked" : "";
                addRestrictedChannel(rows, "private_chat", rules.blockPrivateChat(), Field.PRIVATE_CHAT, pending == null, privateReason);
                if (scope == Scope.OWNER) {
                    boolean budgetAvailable = !world.budgetPaused()
                            && (world.unlimited() || snapshot.usedToday() < world.dailyLimit());
                    String contactReason = dependentSocial;
                    if (!budgetAvailable) add(rows, tr("need_budget"), null, null);
                    addRestrictedChannel(rows, "group_reminder", !rules.groupReminder(), Field.GROUP_REMINDER, pending == null, contactReason);
                    addRestrictedChannel(rows, "world_greeting", !rules.worldGreeting(), Field.WORLD_GREETING, pending == null,
                            contactReason);
                    String callReason = !contactReason.isEmpty() ? contactReason
                            : !rules.worldGreeting() ? "need_greeting" : "";
                    addRestrictedChannel(rows, "world_voice", !rules.worldVoice(), Field.WORLD_VOICE, pending == null, callReason);
                    addRestrictedChannel(rows, "world_video", !rules.worldVideo(), Field.WORLD_VIDEO, pending == null, callReason);
                    add(rows, tr("owner_contact_hint"), null, null);
                }
                String postReason = !dependentSocial.isEmpty() ? dependentSocial
                        : world.blockSpacePost() ? "world_post_blocked"
                        : !rules.blockSpacePost() && !effective.spacePost() ? "owner_post_blocked" : "";
                addRestrictedChannel(rows, "space_post", rules.blockSpacePost(), Field.SPACE_POST, pending == null, postReason);
                String interactionReason = !dependentSocial.isEmpty() ? dependentSocial
                        : world.interaction() == Interaction.OFF ? "world_interaction_blocked"
                        : !rules.blockSpaceInteraction() && !effective.spaceComment() ? "owner_interaction_blocked" : "";
                addRestrictedChannel(rows, "space_interaction", rules.blockSpaceInteraction(), Field.SPACE_INTERACTION, pending == null, interactionReason);
                if (scope == Scope.MAID) {
                    if (ServerFeatureClient.socialSettings() && (pending != null || automaticSource != null || status.isEmpty())) {
                        add(rows, pending != null && pendingSource == null && automaticSource == null
                                ? tr("source_waiting") : sourceLabel(), null, null);
                        add(rows, tr("source_hint"), null, null);
                    }
                    String outingReason = !world.freeWorldActive() ? (world.activity() != Activity.ACTIVE
                            ? (world.freeWorld() ? "need_outing_active" : "need_outing_active_and_free")
                            : "need_outing_free")
                            : !world.activities().autonomousOuting() ? "need_world_outing"
                            : !dependentSocial.isEmpty() ? dependentSocial : "";
                    addRestrictedChannel(rows, "maid_autonomous_outing", !rules.activities().autonomousOuting(),
                            Field.MAID_AUTONOMOUS_OUTING, pending == null, outingReason);
                    String pauseReason = !outingReason.isEmpty() ? outingReason
                            : !world.activities().pauseWork() ? "need_world_pause"
                            : !rules.activities().autonomousOuting() ? "need_maid_outing" : "";
                    addChannel(rows, tr("maid_pause_work"), !rules.activities().pauseWork(),
                            Field.MAID_PAUSE_WORK, pending == null && pauseReason.isEmpty());
                    if (!pauseReason.isEmpty() && !pauseReason.equals(outingReason)) add(rows, tr(pauseReason), null, null);
                    addMenu(rows, tr("sharing_label"), sharing, snapshot.preferences().sharing() + 1, pending == null,
                            tr("sharing_-1"), tr("sharing_0"), tr("sharing_1"));
                    addMenu(rows, tr("outlet_label"), outlet, snapshot.preferences().outlet() + 1, pending == null,
                            tr("outlet_-1"), tr("outlet_0"), tr("outlet_1"));
                }
                add(rows, tr(scope == Scope.OWNER ? "owner_hint" : "maid_hint"), null, null);
            }
        }
        if (snapshot == null && inlineBudget != null) {
            inlineTop = nextTop(rows);
            rows.add(new Row(List.of(), inlineTop, inlineBudget.inlineHeight(), null, null));
            add(rows, tr("quota_collapse"), null, inlineBudget.inlineWriting() ? null : this::collapseInline);
        }
        if (scope == Scope.MAID && snapshot != null) {
            add(rows, tr("ask_about_maid"), null, () -> PhoneOverlay.pushPage(AskAiPage.forMaid(maidId, maidName, "")));
        }
        if (!status.isEmpty()) add(rows, tr(status), null, null);
        if (pending != null) {
            add(rows, tr(snapshot == null ? "loading" : "saving"), null, null);
        } else {
            add(rows, tr("refresh"), null, () -> send(Field.READ, 0));
        }
        return rows;
    }

    private void addLimitRow(List<Row> rows, String label, PhoneTextInput input, boolean editable) {
        var lines = font().split(Component.literal(label), Math.max(1, (int) (eventLimitLabelWidth() / baseTopBarTextScale())));
        int height = Math.max(lines.size() * topBarLineHeight(), input.preferredHeight(font())) + 2 * pad();
        rows.add(new Row(lines, nextTop(rows), height, null, editable ? input::startEditing : null, null, input));
    }

    private void addChannel(List<Row> rows, String label, boolean blocked, Field field, boolean editable) {
        add(rows, label, !blocked, editable ? () -> send(field, blocked ? 1 : 0) : null);
    }

    private void addRestrictedChannel(List<Row> rows, String key, boolean blocked, Field field,
                                      boolean editable, String reason) {
        addChannel(rows, tr(key), blocked, field, editable && reason.isEmpty());
        if (!reason.isEmpty()) add(rows, tr(reason), null, null);
    }

    static String activityLabel(Activity activity) {
        return PhoneText.tr("message.huhutalk.social.activity." + activity.name().toLowerCase(Locale.ROOT));
    }

    static String interactionLabel(Interaction interaction) {
        return tr("interaction_" + interaction.name().toLowerCase(Locale.ROOT));
    }

    private static String worldInteractionLabel(Interaction interaction) {
        return tr("world_interaction_" + interaction.name().toLowerCase(Locale.ROOT));
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.social." + key, args);
    }

    private int pad() { return PhoneText.px(6); }

    private int nextTop(List<Row> rows) {
        return rows.isEmpty() ? pad() : rows.get(rows.size() - 1).top() + rows.get(rows.size() - 1).height() + pad();
    }

    private void add(List<Row> rows, String text, Boolean checked, Runnable action) {
        int available = width() - 4 * pad();
        if (checked != null) available -= toggle.preferredWidth(font()) + pad();
        else if (ChatPage.modern() && action != null) available -= PhoneText.px(12);
        var lines = font().split(Component.literal(text), Math.max(1, (int) (available / baseTopBarTextScale())));
        int height = Math.max(lines.size() * topBarLineHeight(),
                checked == null ? 0 : toggle.preferredHeight(font())) + 2 * pad();
        rows.add(new Row(lines, nextTop(rows), height, checked, action));
    }

    @Override protected int contentHeight() {
        return nextTop(layout());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        if (inlineBudget != null) {
            inlineBudget.tick();
            if (!current()) closeInline();
        }
        var visibleRows = layout();
        if (focusQuota && quotaControlTop >= 0) {
            focusQuota = false;
            setScrollOffset(Math.max(0, quotaControlTop - PhoneText.px(50)));
        }
        for (Row row : visibleRows) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            if (row.top() == rhythmTop && rhythm != null) {
                rhythm.inlineRender(g,x,y+top);
                continue;
            }
            if (row.top() == inlineTop && inlineBudget != null) {
                inlineBudget.inlineRender(g, x, y + top);
                continue;
            }
            if (row.top() == activityTop) {
                PlanBar.text(g, tr("activity_label"), x + pad(), y + top, activityLabelWidth(), row.height(), colors().textPrimary(), .75f, false);
                drawActivity(g, x + pad() + activityLabelWidth(), y + top, w - 2 * pad() - activityLabelWidth());
                continue;
            }
            if (row.top() == quotaTop && worldBudget()) {
                var world = snapshot.world();
                int inset = PhoneText.px(12), labelWidth = Math.min(PhoneText.px(64), w / 3);
                PlanBar.text(g, GroupBudgetPage.tr("worldQuota"), x + inset, y + top, labelWidth,
                        row.height(), colors().textPrimary(), .75f, false);
                if (events != null && events.remaining() == Long.MAX_VALUE) {
                    PlanBar.text(g, AutonomyPage.tr("unlimitedAll"), x + inset + labelWidth, y + top,
                            w - 2 * inset - labelWidth, row.height(), colors().textPrimary(), .75f, true);
                    continue;
                }
                GroupBudgetControls.draw(g, x + inset + labelWidth, y + top, w - 2 * inset - labelWidth, colors(),
                        inlineBudget != null && inlineBudget.inlineHasSnapshot() ? inlineBudget.inlineEvents() : events == null ? -1 : events.limit(),
                        inlineBudget != null && inlineBudget.inlineHasSnapshot() ? inlineBudget.inlineCalls() : world.unlimited() ? -1 : world.dailyLimit(),
                        inlineBudget == null ? null : inlineBudget.inlinePreview(),
                        snapshot.canEditWorld() && pending == null && pendingEvents == null && (inlineBudget == null ? events != null : inlineBudget.inlineReady()),
                        worldBudget());
                continue;
            }
            if (row.top() == quotaTop) {
                var world = snapshot.world();
                String label = tr("quota_heading");
                if (events != null && events.remaining() == Long.MAX_VALUE) label += " · " + AutonomyPage.tr("unlimitedAll");
                if (!quotaDetails && (world.budgetPaused() || world.unlimited()))
                    label += " · " + tr(world.budgetPaused() ? "quota_short_paused" : "quota_short_unlimited");
                int buttonWidth = quotaButtonWidth();
                PlanBar.text(g, label, x + 2 * pad(), y + top, w - buttonWidth - 4 * pad(), row.height(), colors().textPrimary(), .75f, false);
                int bx = x + w - pad() - buttonWidth;
                PlanBar.box(g, bx, y + top, buttonWidth, row.height(), colors().accentSoft());
                PlanBar.text(g, tr(quotaDetails ? "quota_collapse" : snapshot.canEditWorld() ? "quota_adjust" : "quota_view"),
                        bx, y + top, buttonWidth, row.height(), colors().textPrimary(), .75f, true);
                continue;
            }
            if (row.dropdown() != null) {
                placeMenu(row.dropdown(), top);
                if (row.dropdown() == budgetMenu || row.dropdown() == interactionMenu) {
                    int textY = y + top + (row.height() - row.dropdown().expandedHeight() - row.lines().size() * topBarLineHeight()) / 2;
                    for (var line : row.lines()) {
                        PhoneText.draw(g, font(), line, x + 2 * pad(), textY, colors().textPrimary(), baseTopBarTextScale());
                        textY += topBarLineHeight();
                    }
                }
                row.dropdown().render(g, x, y);
                continue;
            }
            if (row.input() != null) {
                row.input().setEnabled(row.action() != null);
                if (row.input() == eventLimit || row.input() == limit) {
                    int editWidth = eventLimitWidth();
                    int editHeight = row.input().preferredHeight(font());
                    row.input().bounds(w - pad() - editWidth, top + (row.height() - editHeight) / 2, editWidth, editHeight);
                    int textY = y + top + (row.height() - row.lines().size() * topBarLineHeight()) / 2;
                    for (var line : row.lines()) {
                        PhoneText.draw(g, font(), line, x + 2 * pad(), textY,
                                row.action() == null ? colors().textMuted() : colors().textPrimary(), baseTopBarTextScale());
                        textY += topBarLineHeight();
                    }
                } else {
                    row.input().bounds(pad(), top, w - 2 * pad(), row.height());
                }
                row.input().render(g, x, y);
                continue;
            }
            if (row.action() != null || row.checked() != null) {
                if (ChatPage.modern()) ModernProfile.card(g, x + pad(), y + top, w - 2 * pad(), row.height());
                else PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(),
                        row.checked() == null ? colors().accentSoft() : colors().cardBg());
            }
            if (row.checked() != null) {
                placeSwitch(row, top);
                toggle.colors(row.action() == null ? colors().textMuted() : colors().accent(), colors().neutralBg());
                toggle.render(g, x, y);
            }
            if (ChatPage.modern() && row.action() != null && row.checked() == null)
                PhoneText.draw(g, font(), "›", x + w - 2 * pad() - PhoneText.px(4),
                        y + top + (row.height() - topBarLineHeight()) / 2, ModernInbox.rose(), baseTopBarTextScale());
            int lineY = y + top + (row.height() - row.lines().size() * topBarLineHeight()) / 2;
            int color = row.action() == null ? (row.checked() != null ? colors().textMuted() : colors().textSecondary()) : colors().textPrimary();
            for (var line : row.lines()) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), lineY, color, baseTopBarTextScale());
                lineY += topBarLineHeight();
            }
        }
    }

    private int activityLabelWidth() { return Math.min(PhoneText.px(64), width() / 3); }

    private boolean activityEditable() {
        return current() && snapshot != null && snapshot.canEditWorld() && pending == null && pendingEvents == null
                && (inlineBudget == null || inlineBudget.inlineReady());
    }

    private void drawActivity(GuiGraphics g, int x, int y, int w) {
        boolean enabled = activityEditable();
        int bg = enabled ? (ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF8EAF0) : colors().accentSoft()) : 0xFFAAAAAA;
        int active = enabled ? (ChatPage.modern() ? ModernInbox.rose() : colors().topBarBg()) : 0xFF777777;
        PlanBar.box(g, x, y, w, PhoneText.px(26), bg);
        int selected = snapshot.world().activity().ordinal();
        for (var option : Activity.values()) {
            int i = option.ordinal(), left = x + w * i / 4, right = x + w * (i + 1) / 4;
            if (i == selected) PlanBar.box(g, left + 1, y + 1, Math.max(1, right - left - 2), PhoneText.px(24), active);
            PlanBar.text(g, activityLabel(option), left, y, right - left, PhoneText.px(26),
                    i == selected ? -1 : enabled ? colors().textPrimary() : 0xFF555555, .85f, true);
        }
    }

    private int eventLimitWidth() {
        return Math.min(PhoneText.px(70), (width() - 2 * pad()) / 2);
    }

    private int eventLimitLabelWidth() {
        return width() - eventLimitWidth() - 4 * pad();
    }

    private int quotaButtonWidth() { return Math.min(PhoneText.px(48), width() / 3); }

    private int inlineMenuWidth(PhoneDropdown menu) {
        String[] options = menu == budgetMenu
                ? new String[] { tr("budget_limited"), tr("budget_unlimited") }
                : Arrays.stream(Interaction.values()).map(SocialSettingsPage::worldInteractionLabel).toArray(String[]::new);
        int desired = Arrays.stream(options).mapToInt(font()::width).max().orElse(0);
        return Math.min(width() - 4 * pad() - PhoneText.px(46),
                Math.max(eventLimitWidth(), (int) Math.ceil(desired * PhoneText.scale(1.0f)) + PhoneText.px(22)));
    }

    private void placeMenu(PhoneDropdown menu, int top) {
        if (menu == budgetMenu || menu == interactionMenu) {
            int menuWidth = inlineMenuWidth(menu);
            menu.bounds(width() - pad() - menuWidth, top + pad(), menuWidth, menu.preferredHeight(font()));
        }
        else menu.bounds(pad(), top, width() - 2 * pad(), menu.preferredHeight(font()));
        menu.colors(colors().cardBg(), menu.enabled() ? colors().textPrimary() : colors().textMuted(),
                colors().cardBg(), colors().accentSoft());
    }

    private void placeSwitch(Row row, int top) {
        int switchW = toggle.preferredWidth(font());
        int switchH = toggle.preferredHeight(font());
        toggle.setEnabled(row.action() != null);
        toggle.setValue(row.checked());
        toggle.onChange(ignored -> row.action().run());
        toggle.bounds(width() - 2 * pad() - switchW, top + (row.height() - switchH) / 2, switchW, switchH);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || y < 0 || y >= contentViewHeight()) {
            return false;
        }
        var rows = layout();
        for (Row row : rows) {
            int top = scrollY(row.top());
            if (rhythm != null && row.top()==rhythmTop && hit(0,top,width(),row.height(),x,y)) {
                if (inlineBudget == null && pending == null) rhythm.inlineClick(x,y-top);
                PhoneScreenTarget.markDirty();
                return true;
            }
            if (rhythm != null && rhythm.busy() && row.top()>rhythmTop) return true;
            if (row.top() == inlineTop && inlineBudget != null && hit(0, top, width(), row.height(), x, y)) {
                inlineBudget.inlineClick(x, y - top);
                PhoneScreenTarget.markDirty();
                return true;
            }
            if (row.top() == activityTop && hit(pad() + activityLabelWidth(), top, width() - 2 * pad() - activityLabelWidth(), row.height(), x, y)) {
                if (activityEditable()) {
                    int choice = PlanBar.index((int) x - pad() - activityLabelWidth(), width() - 2 * pad() - activityLabelWidth());
                    if (choice != snapshot.world().activity().ordinal()) send(Field.ACTIVITY, choice);
                }
                return true;
            }
            int quotaInset = PhoneText.px(12), quotaLabelWidth = Math.min(PhoneText.px(64), width() / 3);
            if (row.top() == quotaTop && worldBudget() && hit(quotaInset + quotaLabelWidth, top, width() - 2 * quotaInset - quotaLabelWidth, row.height(), x, y)) {
                if (events != null && events.remaining() == Long.MAX_VALUE && AutonomyClient.available()) {
                    if (rhythm!=null && snapshot.canEditWorld()) AutonomyPage.openConfirm(com.huhutalk.core.social.AutonomyService.WORLD,
                            com.huhutalk.core.social.AutonomyService.Action.RESTORE_WORLD);
                    else if (rhythm==null) AutonomyPage.open(com.huhutalk.core.social.AutonomyService.WORLD);
                    return true;
                }
                if (snapshot.canEditWorld() && pending == null && pendingEvents == null && (inlineBudget == null ? events != null : inlineBudget.inlineReady()))
                    openInline(GroupBudgetControls.hit((int)x - quotaInset - quotaLabelWidth, width() - 2 * quotaInset - quotaLabelWidth));
                return true;
            }
            if (row.top() == quotaTop && !worldBudget() && hit(width() - pad() - quotaButtonWidth(), top, quotaButtonWidth(), row.height(), x, y)) {
                quotaDetails = !quotaDetails;
                if (!quotaDetails) budgetMenu.setExpanded(false).finishExpansion();
                PhoneScreenTarget.markDirty();
                return true;
            }
            if (row.dropdown() != null) {
                placeMenu(row.dropdown(), top);
                if (row.dropdown().mousePressed(x, y, button)) {
                    menus.stream().filter(menu -> menu != row.dropdown()).forEach(menu -> menu.setExpanded(false));
                    PhoneScreenTarget.markDirty();
                    return true;
                }
            } else if (row.checked() != null) {
                placeSwitch(row, top);
                if (toggle.mousePressed(x, y, button)) {
                    PhoneScreenTarget.markDirty();
                    return true;
                }
            } else if (row.input() != null && row.action() != null) {
                int editWidth = eventLimitWidth();
                int editHeight = row.input().preferredHeight(font());
                if (hit(width() - pad() - editWidth, top + (row.height() - editHeight) / 2,
                        editWidth, editHeight, x, y)) {
                    row.action().run();
                    PhoneScreenTarget.markDirty();
                    return true;
                }
            } else if (row.action() != null && hit(pad(), top, width() - 2 * pad(), row.height(), x, y)) {
                row.action().run();
                PhoneScreenTarget.markDirty();
                return true;
            }
        }
        boolean expanded = menus.stream().anyMatch(PhoneDropdown::expanded);
        if (expanded) {
            menus.forEach(menu -> menu.setExpanded(false));
            PhoneScreenTarget.markDirty();
        }
        return expanded;
    }
}
