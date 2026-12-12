package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneRow;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.core.space.SpaceService.SourceStatus;
import com.huhutalk.network.SocialSettingsPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class SocialSettingsPage extends PhonePage {
    static final String TITLE_KEY = "gui.huhutalk.social.title";
    static final String WORLD_TITLE = "gui.huhutalk.settings.autonomous.world";
    static final String OWNER_TITLE = "gui.huhutalk.social.owner_title";

    record Session(Connection connection, ClientLevel level, LocalPlayer player) {
        static Session current() {
            var mc = Minecraft.getInstance();
            var listener = mc.getConnection();
            return new Session(listener == null ? null : listener.getConnection(), mc.level, mc.player);
        }

        boolean active(PhonePage page) {
            return connection != null && connection.isConnected() && level != null && player != null
                    && equals(current()) && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == page;
        }
    }

    enum Scope { WORLD, OWNER, MAID }

    private final Scope scope;
    private final String maidId;
    private final String maidName;
    private final Session session = Session.current();
    private boolean reloadOnReveal;
    private final List<PhoneRow> rows = new ArrayList<>();
    private Snapshot snapshot;
    private EventBudgetReceipt events;
    private SourceReceipt source;
    private boolean sourcePending;
    private boolean eventsPending;
    private boolean settingsPending;
    private boolean confirmingResources;
    private String status = "";
    private String eventStatus = "";
    private String sourceStatus = "";
    private int generation;
    private boolean open;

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

    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        reloadOnReveal = false;
        open = true;
        send(Field.READ, 0);
        rebuild();
    }

    @Override public void onPhoneHidden() {
        onClose();
        reloadOnReveal = true;
    }

    @Override public void onClose() {
        reloadOnReveal = false;
        generation++;
        open = false;
        snapshot = null;
        events = null;
        source = null;
        settingsPending = eventsPending = sourcePending = confirmingResources = false;
        status = eventStatus = sourceStatus = "";
        rows.clear();
        actions.clear();
    }

    private boolean current() {
        return open && session.active(this);
    }

    private <T> void exchange(Predicate<Consumer<T>> dispatch, Consumer<T> received, Consumer<String> failed) {
        var reply = new CompletableFuture<T>();
        if (!dispatch.test(reply::complete)) {
            failed.accept("unavailable");
            rebuild();
            return;
        }
        int opened = generation;
        reply.orTimeout(10, TimeUnit.SECONDS).whenComplete((value, error) ->
                Minecraft.getInstance().execute(() -> {
                    if (opened != generation || !current()) return;
                    if (error == null) received.accept(value);
                    else failed.accept("no_receipt");
                    rebuild();
                }));
    }

    private void send(Field field, int value) {
        if (!current() || settingsPending || eventsPending) return;
        settingsPending = true;
        status = "";
        rebuild();
        this.<Receipt>exchange(callback -> SocialSettingsClient.request(maidId, field, value, callback), receipt -> {
            settingsPending = false;
            if (receipt.status() != Status.OK) {
                settingsFailed(statusKey(receipt.status()));
                return;
            }
            snapshot = receipt.snapshot();
            if (scope == Scope.WORLD && field == Field.READ) requestEvents(false, 0);
            if (scope == Scope.MAID && !sourcePending) readSource();
        }, this::settingsFailed);
    }

    private void settingsFailed(String reason) {
        settingsPending = false;
        snapshot = null;
        status = reason;
    }

    private void requestEvents(boolean write, int limit) {
        if (!current() || settingsPending || eventsPending) return;
        eventsPending = true;
        eventStatus = "";
        rebuild();
        this.<EventBudgetReceipt>exchange(callback -> SocialSettingsClient.eventBudget(write, limit, callback), receipt -> {
            eventsPending = false;
            if (receipt.status() == Status.OK) events = receipt;
            else eventsFailed(statusKey(receipt.status()));
        }, this::eventsFailed);
    }

    private void eventsFailed(String reason) {
        eventsPending = false;
        events = null;
        eventStatus = reason;
    }

    private void readSource() {
        source = null;
        sourceStatus = "";
        sourcePending = true;
        this.<SourceReceipt>exchange(callback -> SocialSettingsClient.source(maidId, callback), receipt -> {
            sourcePending = false;
            if (receipt.status() == Status.OK) source = receipt;
            else sourceStatus = statusKey(receipt.status());
        }, reason -> {
            sourcePending = false;
            sourceStatus = reason;
        });
    }

    private String sourceLabel() {
        if (sourcePending) return tr("source_waiting");
        if (source == null) return tr(sourceStatus.equals("no_receipt") ? "source_no_receipt" : "source_maid_unavailable");
        var model = source.source();
        if (model.status() == SourceStatus.AVAILABLE) {
            return tr("source_configured", disclosed(model.provider()), disclosed(model.model()));
        }
        return tr("source_" + model.status().name().toLowerCase(Locale.ROOT));
    }

    private static String disclosed(String value) {
        return value.isBlank() ? tr("source_undisclosed") : value;
    }

    private void rebuild() {
        rows.clear();
        actions.clear();
        rowsWidth = width();
        if (!current()) {
            note(tr("unavailable"));
        } else if (confirmingResources) {
            note(tr("friendly_resources_confirm"));
            button(tr("friendly_resources_cancel"), () -> { confirmingResources = false; rebuild(); });
            button(tr("friendly_resources_disable"), () -> {
                confirmingResources = false;
                send(Field.WORLD_FRIENDLY_RESOURCES, 0);
            });
        } else {
            if (snapshot != null) {
                if (scope == Scope.WORLD) worldRows();
                else personalRows();
            }
            if (settingsPending) note(tr(snapshot == null ? "loading" : "saving"));
            if (!status.isEmpty()) note(tr(status));
            if (!settingsPending && !eventsPending) button(tr("refresh"), () -> send(Field.READ, 0));
        }
        PhoneScreenTarget.markDirty();
    }

    private void worldRows() {
        var world = snapshot.world();
        boolean edit = snapshot.canEditWorld() && !settingsPending && !eventsPending;
        if (!snapshot.canEditWorld()) note(tr("read_only"));
        menu("activity_label", world.activity().ordinal(), edit, Field.ACTIVITY, 0,
                Arrays.stream(Activity.values()).map(SocialSettingsPage::activityLabel).toArray(String[]::new));
        note(tr("activity_hint_" + world.activity().name().toLowerCase(Locale.ROOT)));
        note(tr("quota", snapshot.usedToday(), world.dailyLimit()));
        menu("budget_mode", world.unlimited() ? 1 : 0, edit,
                choice -> send(choice == 1 ? Field.WORLD_UNLIMITED : Field.DAILY_LIMIT, choice == 1 ? 0 : world.dailyLimit()),
                tr("budget_limited"), tr("budget_unlimited"));
        number("daily_limit", world.dailyLimit(), edit && !world.unlimited(), value -> send(Field.DAILY_LIMIT, value));
        toggle(tr("budget_enabled"), !world.budgetPaused(), edit, enabled -> send(Field.WORLD_BUDGET_PAUSED, enabled ? 0 : 1));
        note(tr("quota_unit"));
        if (events != null) {
            number("event_budget_limit", events.limit(), edit, value -> requestEvents(true, value));
            note(tr("event_budget", events.remaining(), events.limit()));
        }
        if (eventsPending) note(tr(events == null ? "loading" : "saving"));
        if (!eventStatus.isEmpty()) note(tr(eventStatus));
        toggle(tr("world_private_chat"), !world.blockPrivateChat(), edit, Field.WORLD_PRIVATE_CHAT);
        toggle(tr("world_space_post"), !world.blockSpacePost(), edit, Field.WORLD_SPACE_POST);
        menu("world_interaction_label", world.interaction().ordinal(), edit, Field.WORLD_SPACE_INTERACTION, 0,
                Arrays.stream(Interaction.values()).map(SocialSettingsPage::interactionLabel).toArray(String[]::new));
        toggle(tr("free_world", effective(world.freeWorldActive())), world.freeWorld(), edit, Field.FREE_WORLD);
        toggle(tr("team_recruitment", effective(world.teamRecruitment() && world.freeWorldActive())),
                world.teamRecruitment(), edit, Field.WORLD_TEAM_RECRUITMENT);
        toggle(tr("world_autonomous_outing"), world.activities().autonomousOuting(),
                edit && world.freeWorldActive(), Field.WORLD_AUTONOMOUS_OUTING);
        toggle(tr("world_pause_work"), world.activities().pauseWork(),
                edit && world.freeWorldActive(), Field.WORLD_PAUSE_WORK);
        toggle(tr("friendly_resources"), world.friendlyResources(), edit, enabled -> {
            if (enabled) send(Field.WORLD_FRIENDLY_RESOURCES, 1);
            else {
                confirmingResources = true;
                setScrollOffset(0);
                rebuild();
            }
        });
        note(tr("friendly_resources_hint"));
    }

    private void personalRows() {
        var rules = snapshot.restrictions();
        var allowed = snapshot.effective();
        boolean edit = !settingsPending;
        toggle(tr(scope == Scope.OWNER ? "owner_social" : "maid_social", effective(allowed.social())),
                !rules.blockSocial(), edit, Field.SOCIAL);
        toggle(tr("private_chat", effective(allowed.privateChat())), !rules.blockPrivateChat(), edit, Field.PRIVATE_CHAT);
        toggle(tr("space_post", effective(allowed.spacePost())), !rules.blockSpacePost(), edit, Field.SPACE_POST);
        var interaction = allowed.spaceReply() ? Interaction.COMMENT_AND_REPLY
                : allowed.spaceComment() ? Interaction.COMMENT : Interaction.OFF;
        toggle(tr("space_interaction", interactionLabel(interaction)), !rules.blockSpaceInteraction(), edit, Field.SPACE_INTERACTION);
        if (scope == Scope.OWNER) {
            var world = snapshot.world();
            boolean withinBudget = !world.budgetPaused() && (world.unlimited() || snapshot.usedToday() < world.dailyLimit());
            boolean contact = allowed.social() && rules.worldGreeting() && withinBudget;
            toggle(tr("group_reminder", effective(allowed.social() && rules.groupReminder() && withinBudget)),
                    rules.groupReminder(), edit, Field.GROUP_REMINDER);
            toggle(tr("world_greeting", effective(contact && allowed.privateChat())), rules.worldGreeting(), edit, Field.WORLD_GREETING);
            toggle(tr("world_voice", effective(contact && rules.worldVoice())), rules.worldVoice(),
                    edit && rules.worldGreeting(), Field.WORLD_VOICE);
            toggle(tr("world_video", effective(contact && rules.worldVideo())), rules.worldVideo(),
                    edit && rules.worldGreeting(), Field.WORLD_VIDEO);
            note(tr("owner_contact_hint"));
            note(tr("owner_hint"));
        } else {
            note(sourceLabel());
            note(tr("source_hint"));
            var permissions = snapshot.activityPermissions();
            toggle(tr("maid_autonomous_outing", effective(permissions.autonomousOuting())),
                    rules.activities().autonomousOuting(), edit, Field.MAID_AUTONOMOUS_OUTING);
            toggle(tr("maid_pause_work", effective(permissions.pauseWork())),
                    rules.activities().pauseWork(), edit, Field.MAID_PAUSE_WORK);
            menu("sharing_label", snapshot.preferences().sharing() + 1, edit, Field.SHARING, -1,
                    tr("sharing_-1"), tr("sharing_0"), tr("sharing_1"));
            menu("outlet_label", snapshot.preferences().outlet() + 1, edit, Field.OUTLET, -1,
                    tr("outlet_-1"), tr("outlet_0"), tr("outlet_1"));
            note(tr("maid_hint"));
        }
    }

    private void number(String key, int saved, boolean editable, Consumer<Integer> save) {
        var input = new PhoneTextInput().value(Integer.toString(saved)).maxLength(10).onCommit(value -> {
            if (!current()) return;
            try {
                int parsed = Integer.parseInt(value.strip());
                if (parsed >= 0) {
                    save.accept(parsed);
                    return;
                }
            } catch (NumberFormatException invalid) {
                invalidLimit();
                return;
            }
            invalidLimit();
        });
        addRow(tr(key), input, editable);
    }

    private void invalidLimit() {
        status = "invalid_limit";
        rebuild();
    }

    private void toggle(String label, boolean value, boolean editable, Field field) {
        toggle(label, value, editable, enabled -> send(field, enabled ? 1 : 0));
    }

    private void toggle(String label, boolean value, boolean editable, Consumer<Boolean> change) {
        addRow(label, new PhoneSwitch().on(value).onChange(change)
                .colors(editable ? colors().accent() : colors().textMuted(), colors().neutralBg()), editable);
    }

    private void menu(String key, int selected, boolean editable, Field field, int offset, String... options) {
        menu(key, selected, editable, choice -> send(field, choice + offset), options);
    }

    private void menu(String key, int selected, boolean editable, Consumer<Integer> change, String... options) {
        addRow(tr(key), new PhoneDropdown().options(options).selected(selected).onChange(change::accept)
                .colors(colors().cardBg(), editable ? colors().textPrimary() : colors().textMuted(),
                        colors().cardBg(), colors().accentSoft()), editable);
    }

    private void addRow(String label, PhoneWidget widget, boolean enabled) {
        widget.setEnabled(enabled);
        rows.add(PhoneRow.of(label, widget).pad(6)
                .labelColor(enabled ? colors().textPrimary() : colors().textMuted()).background(colors().cardBg()));
    }

    private void note(String label) {
        int textWidth = Math.max(1, (int) ((width() - PhoneText.px(24)) / PhoneText.scale(1.0f)));
        for (var line : font().getSplitter().splitLines(label, textWidth, net.minecraft.network.chat.Style.EMPTY)) {
            rows.add(PhoneRow.of(line.getString()).pad(6).labelColor(colors().textSecondary()));
        }
    }

    private void button(String label, Runnable action) {
        rows.add(PhoneRow.of("›  " + label).pad(6).background(colors().accentSoft()));
        actions.put(rows.get(rows.size() - 1), action);
    }

    private final java.util.Map<PhoneRow, Runnable> actions = new java.util.IdentityHashMap<>();

    private int rowsWidth;

    private int layout() {
        if (rowsWidth != width()) rebuild();
        int pad = PhoneText.px(6);
        int top = pad;
        for (PhoneRow row : rows) {
            row.layout(font(), pad, scrollY(top), width() - 2 * pad);
            top += row.height() + pad;
        }
        return top;
    }

    @Override protected int contentHeight() { return layout(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (reloadOnReveal && session.active(this)) onOpen();
        if (open && !current()) {
            onClose();
            rebuild();
        }
        layout();
        for (PhoneRow row : rows) {
            if (row.y() + row.height() > 0 && row.y() < h) row.render(g, x, y);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || y < 0 || y >= contentViewHeight()) return false;
        layout();
        for (PhoneRow row : rows) {
            var run = actions.get(row);
            if (run != null && row.contains(x, y)) {
                run.run();
                return true;
            }
            if (row.mousePressed(x, y, button)) {
                PhoneScreenTarget.markDirty();
                return true;
            }
        }
        return false;
    }

    @Override protected void onBack() {
        if (confirmingResources) {
            confirmingResources = false;
            rebuild();
        } else super.onBack();
    }

    private static String statusKey(Status status) { return status.name().toLowerCase(Locale.ROOT); }
    private static String effective(boolean enabled) { return tr(enabled ? "effective_allowed" : "effective_blocked"); }
    private static String activityLabel(Activity activity) {
        return PhoneText.tr("message.huhutalk.social.activity." + activity.name().toLowerCase(Locale.ROOT));
    }
    private static String interactionLabel(Interaction interaction) {
        return tr("interaction_" + interaction.name().toLowerCase(Locale.ROOT));
    }
    static String tr(String key, Object... args) { return PhoneText.tr("gui.huhutalk.social." + key, args); }
}
