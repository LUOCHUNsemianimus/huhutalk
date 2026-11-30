package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.social.SocialSettingsClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Interaction;
import com.huhutalk.network.SocialSettingsPayloads.Field;
import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Snapshot;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

final class SocialSettingsPage extends PhonePage {
    static final String TITLE_KEY = "gui.huhutalk.social.title";

    private record Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action,
                       PhoneSlider slider) {
        Row(List<FormattedCharSequence> lines, int top, int height, Boolean checked, Runnable action) {
            this(lines, top, height, checked, action, null);
        }
    }

    private final String maidId;
    private final String maidName;
    private final PhoneSwitch toggle = new PhoneSwitch();
    private final PhoneTextInput limit = new PhoneTextInput().maxLength(32)
            .onCommit(value -> PhoneScreenTarget.markDirty());
    private final PhoneSlider sharing = preferenceSlider(Field.SHARING);
    private final PhoneSlider outlet = preferenceSlider(Field.OUTLET);
    private Session session;
    private CompletableFuture<Receipt> pending;
    private Snapshot snapshot;
    private String status = "";

    SocialSettingsPage() {
        this("", "");
    }

    SocialSettingsPage(String maidId, String maidName) {
        this.maidId = maidId;
        this.maidName = maidName;
    }

    @Override protected String title() {
        return maidId.isEmpty() ? PhoneText.tr(TITLE_KEY) : tr("maid_title", maidName);
    }

    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        session = Session.current();
        send(Field.READ, 0);
    }

    @Override public void onClose() {
        var closing = pending;
        pending = null;
        if (closing != null) closing.cancel(false);
        snapshot = null;
        sharing.mouseReleased(0, 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        outlet.mouseReleased(0, 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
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
        var response = SocialSettingsClient.request(session, maidId, field, value);
        pending = response;
        response.whenComplete((receipt, error) -> {
            if (pending != response) return;
            pending = null;
            if (!current()) return;
            if (error == null && receipt.status() == Status.OK) {
                snapshot = receipt.snapshot();
                if (field == Field.READ || field == Field.DAILY_LIMIT) {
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

    private PhoneSlider preferenceSlider(Field field) {
        return new PhoneSlider().onChange(value -> PhoneScreenTarget.markDirty()).onCommit(value -> {
            if (snapshot == null) return;
            int selected = choice(value);
            int saved = field == Field.SHARING ? snapshot.preferences().sharing() : snapshot.preferences().outlet();
            if (selected != saved) send(field, selected);
            PhoneScreenTarget.markDirty();
        });
    }

    private static int choice(double value) {
        return (int) Math.round(value * 2) - 1;
    }

    private void addPreference(List<Row> rows, String key, PhoneSlider slider, int saved) {
        if (!slider.dragging()) slider.setValue((saved + 1) / 2.0);
        String label = tr(key, tr(key + "_" + choice(slider.value())));
        add(rows, label, null, null);
        rows.add(new Row(List.of(), nextTop(rows), slider.preferredHeight(font()), null, null, slider));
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

    private List<Row> layout() {
        var rows = new ArrayList<Row>();
        if (!current()) {
            add(rows, tr("unavailable"), null, null);
            return rows;
        }
        if (snapshot != null) {
            var activity = snapshot.world().activity();
            Activity[] activities = Activity.values();
            boolean editable = snapshot.canEditWorld() && pending == null;
            var next = activities[(activity.ordinal() + 1) % activities.length];
            if (maidId.isEmpty()) {
                String name = PhoneText.tr("message.huhutalk.social.activity." + activity.name().toLowerCase(Locale.ROOT));
                add(rows, tr(snapshot.canEditWorld() ? "cycle_activity" : "activity", name), null,
                        editable ? () -> send(Field.ACTIVITY, next.ordinal()) : null);
                add(rows, tr("quota", snapshot.usedToday(), snapshot.world().dailyLimit()), null, null);
                var world = snapshot.world();
                if (activity == Activity.ACTIVE || world.freeWorld()) {
                    addChannel(rows, tr("free_world", effective(world.freeWorldActive())),
                            !world.freeWorld(), Field.FREE_WORLD, editable);
                }
                if (world.freeWorldActive()) {
                    addChannel(rows, tr("world_autonomous_outing"), !world.activities().autonomousOuting(),
                            Field.WORLD_AUTONOMOUS_OUTING, editable);
                    addChannel(rows, tr("world_pause_work"), !world.activities().pauseWork(),
                            Field.WORLD_PAUSE_WORK, editable);
                }
                addChannel(rows, tr("world_private_chat"), world.blockPrivateChat(), Field.WORLD_PRIVATE_CHAT, editable);
                addChannel(rows, tr("world_space_post"), world.blockSpacePost(), Field.WORLD_SPACE_POST, editable);
                var interaction = world.interaction();
                add(rows, tr("world_space_interaction", interactionLabel(interaction)), null, editable
                        ? () -> send(Field.WORLD_SPACE_INTERACTION, (interaction.ordinal() + 1) % Interaction.values().length)
                        : null);
                if (snapshot.canEditWorld()) {
                    add(rows, tr("daily_limit"), null, null);
                    rows.add(new Row(List.of(), nextTop(rows), limit.preferredHeight(font()), null,
                            editable ? limit::startEditing : null));
                    add(rows, tr("save_limit"), null, editable ? this::saveLimit : null);
                } else {
                    add(rows, tr("read_only"), null, null);
                }
            }
            var rules = snapshot.restrictions();
            var effective = snapshot.effective();
            add(rows, tr(maidId.isEmpty() ? "owner_social" : "maid_social", effective(effective.social())),
                    !rules.blockSocial(), pending == null ? () -> send(Field.SOCIAL, rules.blockSocial() ? 1 : 0) : null);
            addChannel(rows, tr("private_chat", effective(effective.privateChat())),
                    rules.blockPrivateChat(), Field.PRIVATE_CHAT, pending == null);
            if (maidId.isEmpty()) {
                addChannel(rows, tr("group_reminder"), !rules.groupReminder(), Field.GROUP_REMINDER, pending == null);
                addChannel(rows, tr("world_greeting"), !rules.worldGreeting(), Field.WORLD_GREETING, pending == null);
                addChannel(rows, tr("world_voice"), !rules.worldVoice(), Field.WORLD_VOICE,
                        pending == null && rules.worldGreeting());
                addChannel(rows, tr("world_video"), !rules.worldVideo(), Field.WORLD_VIDEO,
                        pending == null && rules.worldGreeting());
            }
            addChannel(rows, tr("space_post", effective(effective.spacePost())),
                    rules.blockSpacePost(), Field.SPACE_POST, pending == null);
            var interaction = effective.spaceReply() ? Interaction.COMMENT_AND_REPLY
                    : effective.spaceComment() ? Interaction.COMMENT : Interaction.OFF;
            addChannel(rows, tr("space_interaction", interactionLabel(interaction)),
                    rules.blockSpaceInteraction(), Field.SPACE_INTERACTION, pending == null);
            if (!maidId.isEmpty()) {
                var permissions = snapshot.activityPermissions();
                addChannel(rows, tr("maid_autonomous_outing", effective(permissions.autonomousOuting())),
                        !rules.activities().autonomousOuting(), Field.MAID_AUTONOMOUS_OUTING, pending == null);
                addChannel(rows, tr("maid_pause_work", effective(permissions.pauseWork())),
                        !rules.activities().pauseWork(), Field.MAID_PAUSE_WORK, pending == null);
                addPreference(rows, "sharing", sharing, snapshot.preferences().sharing());
                addPreference(rows, "outlet", outlet, snapshot.preferences().outlet());
            }
            add(rows, tr(maidId.isEmpty() ? "owner_hint" : "maid_hint"), null, null);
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

    private static String interactionLabel(Interaction interaction) {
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
            if (row.slider() != null) {
                placeSlider(row, top);
                row.slider().render(g, x, y);
                continue;
            }
            if (row.lines().isEmpty()) {
                limit.setEnabled(row.action() != null);
                limit.bounds(pad(), top, w - 2 * pad(), row.height());
                limit.render(g, x, y);
                continue;
            }
            if (row.action() != null || row.checked() != null) {
                PhoneShapes.fillRoundedRect(g, x + pad(), y + top, w - 2 * pad(), row.height(), pad(), colors().cardBg());
            }
            if (row.checked() != null) {
                int switchW = toggle.preferredWidth(font());
                int switchH = toggle.preferredHeight(font());
                toggle.setEnabled(row.action() != null);
                toggle.setValue(row.checked());
                toggle.bounds(w - 2 * pad() - switchW, top + (row.height() - switchH) / 2, switchW, switchH);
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

    private void placeSlider(Row row, int top) {
        row.slider().setEnabled(pending == null);
        row.slider().bounds(2 * pad(), top, width() - 4 * pad(), row.height());
    }

    @Override protected void onContentMoved(double x, double y) {
        sharing.mouseDragged(x, y);
        outlet.mouseDragged(x, y);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_RELEASE
                && (sharing.dragging() || outlet.dragging())) {
            sharing.mouseReleased(x, y, button);
            outlet.mouseReleased(x, y, button);
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || y < 0 || y >= contentViewHeight()) {
            return false;
        }
        for (Row row : layout()) {
            if (row.slider() != null) {
                placeSlider(row, scrollY(row.top()));
                if (row.slider().mousePressed(x, y, button)) return true;
            }
            if (row.action() != null && hit(pad(), scrollY(row.top()), width() - 2 * pad(), row.height(), x, y)) {
                row.action().run();
                PhoneScreenTarget.markDirty();
                return true;
            }
        }
        return false;
    }
}
