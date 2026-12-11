package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.render.PhoneScreenTarget;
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
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

final class SocialSettingsPage extends PhonePage {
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
    private final PhoneDropdown activityMenu = menu(Field.ACTIVITY, 0);
    private final PhoneDropdown interactionMenu = menu(Field.WORLD_SPACE_INTERACTION, 0);
    private final PhoneDropdown budgetMenu = new PhoneDropdown().onChange(choice -> {
        if (choice == 0) saveLimit();
        else send(Field.WORLD_UNLIMITED, 0);
    });
    private final PhoneDropdown sharing = menu(Field.SHARING, -1);
    private final PhoneDropdown outlet = menu(Field.OUTLET, -1);
    private final List<PhoneDropdown> menus = List.of(activityMenu, interactionMenu, budgetMenu, sharing, outlet);
    private Session session;
    private Session openedIn;
    private CompletableFuture<Receipt> pending;
    private Snapshot snapshot;
    private CompletableFuture<AutomaticSource> pendingSource;
    private AutomaticSource automaticSource;
    private boolean confirmingFriendlyResources;
    private int settingsScroll;
    private String status = "";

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
            case WORLD -> PhoneText.tr("gui.huhutalk.settings.autonomous.world");
            case OWNER -> tr("owner_title");
            case MAID -> tr("maid_title", maidName);
        };
    }

    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        if (openedIn == null) openedIn = Session.current();
        session = openedIn;
        send(Field.READ, 0);
    }

    @Override public void onClose() {
        var closing = pending;
        pending = null;
        if (closing != null) closing.cancel(false);
        clearSource();
        var closingEvents = pendingEvents;
        pendingEvents = null;
        if (closingEvents != null) closingEvents.cancel(false);
        events = null;
        eventStatus = "";
        snapshot = null;
        confirmingFriendlyResources = false;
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
        status = "";
        if (field == Field.READ) clearSource();
        var response = SocialSettingsClient.request(session, maidId, field, value);
        pending = response;
        response.whenComplete((receipt, error) -> {
            if (pending != response) return;
            pending = null;
            if (!current()) return;
            if (error == null && receipt.status() == Status.OK) {
                snapshot = receipt.snapshot();
                if (scope == Scope.WORLD && field == Field.READ && session.supportsEventBudget()) {
                    requestEvents(false, 0);
                }
                if (field == Field.READ && !maidId.isEmpty() && session.supportsSource()) readSource();
                if (field == Field.READ || field == Field.DAILY_LIMIT || field.requiresBudgetChannel()) {
                    limit.value(Integer.toString(snapshot.world().dailyLimit()));
                }
            } else {
                snapshot = null;
                status = error != null ? "no_receipt" : receipt.status().name().toLowerCase(Locale.ROOT);
            }
            PhoneScreenTarget.markDirty();
        });
        PhoneScreenTarget.markDirty();
    }

    private void requestEvents(boolean write, int value) {
        if (!current() || pendingEvents != null) return;
        eventStatus = "";
        var response = SocialSettingsClient.requestEventBudget(session, write, value);
        pendingEvents = response;
        response.whenComplete((receipt, error) -> {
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
        });
        PhoneScreenTarget.markDirty();
    }

    private void saveEventLimit() {
        if (events == null) return;
        try {
            int value = Integer.parseInt(eventLimit.value().strip());
            if (value >= 0) {
                if (value != events.limit()) {
                    requestEvents(true, value);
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
        var response = SocialSettingsClient.requestSource(session, maidId);
        pendingSource = response;
        response.whenComplete((source, error) -> {
            if (pendingSource != response) return;
            pendingSource = null;
            if (!current()) return;
            automaticSource = source;
            PhoneScreenTarget.markDirty();
        });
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

    private void saveLimit() {
        String value = limit.value().strip();
        if (value.matches("[0-9]{1,10}")) {
            long parsed = Long.parseLong(value);
            if (parsed <= Integer.MAX_VALUE) {
                send(Field.DAILY_LIMIT, Math.toIntExact(parsed));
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

    @Override protected void onBack() {
        if (confirmingFriendlyResources) closeFriendlyResourcesConfirmation();
        else super.onBack();
    }

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        if (!current()) {
            add(rows, tr("unavailable"), null, null);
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
            boolean editable = snapshot.canEditWorld() && pending == null;
            if (scope == Scope.WORLD) {
                addMenu(rows, tr("activity_label"), activityMenu, activity.ordinal(), editable,
                        Arrays.stream(Activity.values()).map(SocialSettingsPage::activityLabel).toArray(String[]::new));
                add(rows, tr("activity_hint_" + activity.name().toLowerCase(Locale.ROOT)), null, null);
                if (session.supportsEventBudget()) {
                    if (events != null) {
                        if (snapshot.canEditWorld()) {
                            boolean canEditLimit = editable && pendingEvents == null;
                            var lines = font().split(Component.literal(tr("event_budget_limit")),
                                    Math.max(1, (int) (eventLimitLabelWidth() / topBarTextScale())));
                            int height = Math.max(lines.size() * topBarLineHeight(),
                                    eventLimit.preferredHeight(font())) + 2 * pad();
                            rows.add(new Row(lines, nextTop(rows), height, null,
                                    canEditLimit ? eventLimit::startEditing : null, null, eventLimit));
                        }
                        add(rows, tr("event_budget", events.remaining(), events.limit()), null, null);
                    } else if (pendingEvents == null && !eventStatus.isEmpty()) {
                        add(rows, tr("event_budget_retry"), null, () -> requestEvents(false, 0));
                    }
                    if (!eventStatus.isEmpty()) add(rows, tr(eventStatus), null, null);
                }
                var world = snapshot.world();
                boolean budget = session.supportsBudget();
                add(rows, tr("quota", snapshot.usedToday(), world.dailyLimit()), null, null);
                add(rows, tr("quota_unit"), null, null);
                if (budget) {
                    addMenu(rows, tr("budget_mode"), budgetMenu, world.unlimited() ? 1 : 0, editable,
                            tr("budget_limited"), tr("budget_unlimited"));
                    addChannel(rows, tr("budget_enabled"), world.budgetPaused(), Field.WORLD_BUDGET_PAUSED, editable);
                }
                addChannel(rows, tr("free_world", effective(world.freeWorldActive())),
                        !world.freeWorld(), Field.FREE_WORLD, editable);
                addChannel(rows, tr("team_recruitment", effective(world.teamRecruitment() && world.freeWorldActive())),
                        !world.teamRecruitment(), Field.WORLD_TEAM_RECRUITMENT, editable);
                boolean friendlyResources = world.friendlyResources();
                add(rows, tr("friendly_resources"), friendlyResources, editable
                        ? friendlyResources ? this::beginFriendlyResourcesConfirmation
                                : () -> send(Field.WORLD_FRIENDLY_RESOURCES, 1)
                        : null);
                add(rows, tr("friendly_resources_hint"), null, null);
                addChannel(rows, tr("world_autonomous_outing"), !world.activities().autonomousOuting(),
                        Field.WORLD_AUTONOMOUS_OUTING, editable && world.freeWorldActive());
                addChannel(rows, tr("world_pause_work"), !world.activities().pauseWork(),
                        Field.WORLD_PAUSE_WORK, editable && world.freeWorldActive());
                addChannel(rows, tr("world_private_chat"), world.blockPrivateChat(), Field.WORLD_PRIVATE_CHAT, editable);
                addChannel(rows, tr("world_space_post"), world.blockSpacePost(), Field.WORLD_SPACE_POST, editable);
                var interaction = world.interaction();
                addMenu(rows, tr("world_interaction_label"), interactionMenu, interaction.ordinal(), editable,
                        Arrays.stream(Interaction.values()).map(SocialSettingsPage::interactionLabel).toArray(String[]::new));
                if (snapshot.canEditWorld()) {
                    add(rows, tr("daily_limit"), null, null);
                    rows.add(new Row(List.of(), nextTop(rows), limit.preferredHeight(font()), null,
                            editable ? limit::startEditing : null, null, limit));
                    add(rows, tr(budget ? "budget_save_limited" : "save_limit"), null,
                            editable ? this::saveLimit : null);
                } else {
                    add(rows, tr("read_only"), null, null);
                }
            }
            if (scope != Scope.WORLD) {
                var rules = snapshot.restrictions();
                var effective = snapshot.effective();
                add(rows, tr(scope == Scope.OWNER ? "owner_social" : "maid_social", effective(effective.social())),
                        !rules.blockSocial(), pending == null ? () -> send(Field.SOCIAL, rules.blockSocial() ? 1 : 0) : null);
                addChannel(rows, tr("private_chat", effective(effective.privateChat())),
                        rules.blockPrivateChat(), Field.PRIVATE_CHAT, pending == null);
                if (scope == Scope.OWNER) {
                    var world = snapshot.world();
                    boolean budgetAvailable = !world.budgetPaused()
                            && (world.unlimited() || snapshot.usedToday() < world.dailyLimit());
                    boolean contact = effective.social() && rules.worldGreeting() && budgetAvailable;
                    addChannel(rows, tr("group_reminder", effective(rules.groupReminder()
                                    && effective.social() && budgetAvailable)), !rules.groupReminder(), Field.GROUP_REMINDER, pending == null);
                    addChannel(rows, tr("world_greeting", effective(contact && effective.privateChat())), !rules.worldGreeting(), Field.WORLD_GREETING, pending == null);
                    addChannel(rows, tr("world_voice", effective(contact && rules.worldVoice())), !rules.worldVoice(), Field.WORLD_VOICE,
                            pending == null && rules.worldGreeting());
                    addChannel(rows, tr("world_video", effective(contact && rules.worldVideo())), !rules.worldVideo(), Field.WORLD_VIDEO,
                            pending == null && rules.worldGreeting());
                    add(rows, tr("owner_contact_hint"), null, null);
                }
                addChannel(rows, tr("space_post", effective(effective.spacePost())),
                        rules.blockSpacePost(), Field.SPACE_POST, pending == null);
                var interaction = effective.spaceReply() ? Interaction.COMMENT_AND_REPLY
                        : effective.spaceComment() ? Interaction.COMMENT : Interaction.OFF;
                addChannel(rows, tr("space_interaction", interactionLabel(interaction)),
                        rules.blockSpaceInteraction(), Field.SPACE_INTERACTION, pending == null);
                if (scope == Scope.MAID) {
                    if (session.supportsSource() && (pending != null || automaticSource != null || status.isEmpty())) {
                        add(rows, pending != null && pendingSource == null && automaticSource == null
                                ? tr("source_waiting") : sourceLabel(), null, null);
                        add(rows, tr("source_hint"), null, null);
                    }
                    var permissions = snapshot.activityPermissions();
                    addChannel(rows, tr("maid_autonomous_outing", effective(permissions.autonomousOuting())),
                            !rules.activities().autonomousOuting(), Field.MAID_AUTONOMOUS_OUTING, pending == null);
                    addChannel(rows, tr("maid_pause_work", effective(permissions.pauseWork())),
                            !rules.activities().pauseWork(), Field.MAID_PAUSE_WORK, pending == null);
                    addMenu(rows, tr("sharing_label"), sharing, snapshot.preferences().sharing() + 1, pending == null,
                            tr("sharing_-1"), tr("sharing_0"), tr("sharing_1"));
                    addMenu(rows, tr("outlet_label"), outlet, snapshot.preferences().outlet() + 1, pending == null,
                            tr("outlet_-1"), tr("outlet_0"), tr("outlet_1"));
                }
                add(rows, tr(scope == Scope.OWNER ? "owner_hint" : "maid_hint"), null, null);
            }
        }
        if (scope == Scope.MAID && snapshot != null) {
            add(rows, tr("ask_about_maid"), null, () -> PhoneOverlay.pushPage(new AskAiPage(maidId)));
        }
        if (!status.isEmpty()) add(rows, tr(status), null, null);
        if (pending != null) {
            add(rows, tr(snapshot == null ? "loading" : "saving"), null, null);
        } else {
            add(rows, tr("refresh"), null, () -> send(Field.READ, 0));
        }
        return rows;
    }

    private void addChannel(List<Row> rows, String label, boolean blocked, Field field, boolean editable) {
        add(rows, label, !blocked, editable ? () -> send(field, blocked ? 1 : 0) : null);
    }

    static String activityLabel(Activity activity) {
        return PhoneText.tr("message.huhutalk.social.activity." + activity.name().toLowerCase(Locale.ROOT));
    }

    static String interactionLabel(Interaction interaction) {
        return tr("interaction_" + interaction.name().toLowerCase(Locale.ROOT));
    }

    private static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.social." + key, args);
    }

    private static String effective(boolean allowed) {
        return tr(allowed ? "effective_allowed" : "effective_blocked");
    }

    private int pad() { return PhoneText.px(6); }

    private int nextTop(List<Row> rows) {
        return rows.isEmpty() ? pad() : rows.getLast().top() + rows.getLast().height() + pad();
    }

    private void add(List<Row> rows, String text, Boolean checked, Runnable action) {
        int available = width() - 4 * pad();
        if (checked != null) available -= toggle.preferredWidth(font()) + pad();
        var lines = font().split(Component.literal(text), Math.max(1, (int) (available / topBarTextScale())));
        int height = Math.max(lines.size() * topBarLineHeight(),
                checked == null ? 0 : toggle.preferredHeight(font())) + 2 * pad();
        rows.add(new Row(lines, nextTop(rows), height, checked, action));
    }

    @Override protected int contentHeight() {
        return nextTop(layout());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        for (Row row : layout()) {
            int top = scrollY(row.top());
            if (top + row.height() <= 0 || top >= h) continue;
            if (row.dropdown() != null) {
                placeMenu(row.dropdown(), top);
                row.dropdown().render(g, x, y);
                continue;
            }
            if (row.input() != null) {
                row.input().setEnabled(row.action() != null);
                if (row.input() == eventLimit) {
                    int editWidth = eventLimitWidth();
                    int editHeight = eventLimit.preferredHeight(font());
                    eventLimit.bounds(w - pad() - editWidth, top + (row.height() - editHeight) / 2, editWidth, editHeight);
                    int textY = y + top + (row.height() - row.lines().size() * topBarLineHeight()) / 2;
                    for (var line : row.lines()) {
                        PhoneText.draw(g, font(), line, x + 2 * pad(), textY,
                                row.action() == null ? colors().textMuted() : colors().textPrimary(), topBarTextScale());
                        textY += topBarLineHeight();
                    }
                } else {
                    row.input().bounds(pad(), top, w - 2 * pad(), row.height());
                }
                row.input().render(g, x, y);
                continue;
            }
            if (row.action() != null || row.checked() != null) {
                PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(),
                        row.checked() == null ? colors().accentSoft() : colors().cardBg());
            }
            if (row.checked() != null) {
                placeSwitch(row, top);
                toggle.colors(row.action() == null ? colors().textMuted() : colors().accent(), colors().neutralBg());
                toggle.render(g, x, y);
            }
            int lineY = y + top + (row.height() - row.lines().size() * topBarLineHeight()) / 2;
            int color = row.action() == null ? colors().textSecondary() : colors().textPrimary();
            for (var line : row.lines()) {
                PhoneText.draw(g, font(), line, x + 2 * pad(), lineY, color, topBarTextScale());
                lineY += topBarLineHeight();
            }
        }
    }

    private int eventLimitWidth() {
        return Math.min(PhoneText.px(70), (width() - 2 * pad()) / 2);
    }

    private int eventLimitLabelWidth() {
        return width() - eventLimitWidth() - 4 * pad();
    }

    private void placeMenu(PhoneDropdown menu, int top) {
        menu.bounds(pad(), top, width() - 2 * pad(), menu.preferredHeight(font()));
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
            } else if (row.input() == eventLimit && row.action() != null) {
                int editWidth = eventLimitWidth();
                int editHeight = eventLimit.preferredHeight(font());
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
