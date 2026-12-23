package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupChatService.OutingPolicy;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupOutingPayloads;
import com.huhutalk.network.GroupOutingPayloads.Action;
import com.huhutalk.network.GroupOutingPayloads.Plan;
import com.huhutalk.network.GroupOutingPayloads.Request;
import com.huhutalk.network.GroupOutingPayloads.Result;
import com.huhutalk.phone.PhoneOverlay;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

public final class GroupOutingPage extends PhonePage {
    private static final long REFRESH = TimeUnit.SECONDS.toNanos(1);
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(8);
    private static final int MIN_PARTICIPANTS = 2;

    private final Group group;
    private final ClientPacketListener session = Minecraft.getInstance().getConnection();
    private final Set<UUID> roster = new LinkedHashSet<>();
    private final List<Member> availableMaids;
    private OutingPolicy saved;
    private Plan plan;
    private Request pending;
    private long version = -1;
    private long refreshAt;
    private long timeoutAt;
    private boolean loaded;
    private boolean enabled;
    private boolean pauseWork;
    private int participants;
    private int distance;
    private int duration;
    private int interval;
    private String feedback = "";

    GroupOutingPage(Group group) {
        this.group = group;
        availableMaids = group.members().stream().filter(member -> member.actor().kind() == Kind.MAID).toList();
    }

    static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, GroupOutingPayloads.Request.TYPE.id())
                && NetworkRegistry.hasChannel(connection, GroupOutingPayloads.Result.TYPE.id());
    }

    private boolean current() {
        return session != null && session == Minecraft.getInstance().getConnection()
                && PhoneOverlay.getCurrentPage() == this && PhoneOverlay.isVisible() && available();
    }

    static void tick() {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupOutingPage page) || !page.current()) return;
        long now = System.nanoTime();
        if (page.pending != null && now >= page.timeoutAt) {
            page.pending = null;
            page.loaded = false;
            page.plan = null;
            page.feedback = GroupChatPage.tr("timeout");
            page.refreshAt = now + REFRESH;
            PhoneOverlay.requestRedraw();
        } else if (page.pending == null && now >= page.refreshAt) {
            page.send(Action.READ, null, null);
        }
    }

    public static void receive(Result result, Player player) {
        if (player != Minecraft.getInstance().player
                || !(PhoneOverlay.getCurrentPage() instanceof GroupOutingPage page) || !page.current()
                || page.pending == null || !page.pending.id().equals(result.id())
                || !page.group.id().equals(result.group())) return;
        Action action = page.pending.action();
        page.pending = null;
        page.refreshAt = System.nanoTime() + REFRESH;
        if (result.status() == Status.OK) {
            page.plan = result.plan();
            page.loaded = true;
            if (!java.util.Objects.equals(result.policy(), page.saved) || result.version() != page.version
                    || action == Action.SAVE) page.loadDraft(result.policy(), result.version());
            if (action != Action.READ) page.feedback = GroupChatPage.tr("scheduling_saved");
        } else {
            page.plan = null;
            page.loaded = false;
            page.feedback = GroupChatPage.tr(result.status() == Status.CONFLICT ? "scheduling_conflict" : "outing_unavailable");
        }
        page.setScrollOffset(page.scrollOffset());
        PhoneOverlay.requestRedraw();
    }

    private void loadDraft(OutingPolicy policy, long version) {
        this.version = version;
        saved = policy;
        roster.clear();
        if (policy == null) return;
        roster.addAll(policy.maids());
        enabled = policy.enabled();
        pauseWork = policy.pauseWork();
        participants = policy.maxParticipants();
        distance = policy.maxDistance();
        duration = policy.maxSeconds();
        interval = policy.intervalSeconds();
    }

    private boolean idle() { return pending == null && loaded; }

    private void send(Action action, OutingPolicy policy, Plan selected) {
        if (!current() || pending != null || action != Action.READ && !loaded) return;
        pending = new Request(UUID.randomUUID(), group.id(), action, action == Action.SAVE ? version : -1,
                policy, selected == null ? null : selected.id(), selected == null ? -1 : selected.proposedAt());
        timeoutAt = System.nanoTime() + TIMEOUT;
        if (action != Action.READ) feedback = GroupChatPage.tr("loading");
        PacketDistributor.sendToServer(pending);
        PhoneOverlay.requestRedraw();
    }

    private OutingPolicy draft() {
        if (enabled && (participants < MIN_PARTICIPANTS || interval <= 0)) return null;
        return new OutingPolicy(enabled, roster, participants, distance, duration, interval, pauseWork);
    }

    private void toggleMaid(UUID id) {
        if (!roster.remove(id)) roster.add(id);
        participants = Math.min(participants, roster.size());
    }

    private SpaceSettingsLayout.Layout settingsLayout() {
        var groupings = new ArrayList<SpaceSettingsLayout.Group>();
        var activeRows = new ArrayList<SpaceSettingsLayout.Row>();
        if (!feedback.isEmpty()) activeRows.add(SpaceSettingsLayout.note(feedback));
        if (!loaded) {
            if (feedback.isEmpty()) activeRows.add(SpaceSettingsLayout.note(GroupChatPage.tr(
                    current() ? "loading" : "directory.disconnected")));
            if (current() && pending == null) activeRows.add(SpaceSettingsLayout.action(GroupChatPage.tr("refresh"),
                    () -> send(Action.READ, null, null)));
        } else {
            addPlanRows(activeRows);
        }
        groupings.add(SpaceSettingsLayout.group(GroupChatPage.tr("outing_current_plan"), activeRows, List.of()));
        if (loaded && saved != null) {
            var limits = new ArrayList<SpaceSettingsLayout.Row>();
            limits.add(toggle(GroupChatPage.tr("outing_enabled"), enabled, () -> enabled = !enabled));
            limits.add(number("outing_people_label", participants, 0, roster.size(), 1, value -> participants = value));
            limits.add(number("outing_distance_label", distance, 5, 24, 1, value -> distance = value));
            limits.add(number("outing_duration_label", duration, 1, 120, 1, value -> duration = value));
            limits.add(number("outing_interval_label", interval, 0, Integer.MAX_VALUE, 10, value -> interval = value));
            limits.add(toggle(GroupChatPage.tr("outing_pause_yes"), pauseWork, () -> pauseWork = !pauseWork));
            groupings.add(SpaceSettingsLayout.group(GroupChatPage.tr("outing_limits"), limits, List.of()));
            var choices = new ArrayList<SpaceSettingsLayout.Row>();
            for (var member : availableMaids) {
                UUID id = member.actor().id();
                choices.add(toggle(member.name(), roster.contains(id), () -> toggleMaid(id)));
            }
            var draft = draft();
            if (draft == null) choices.add(SpaceSettingsLayout.note(GroupChatPage.tr("outing_required_limits")));
            choices.add(SpaceSettingsLayout.action(GroupChatPage.tr("outing_apply"),
                    () -> send(Action.SAVE, draft, null)).enabled(idle() && draft != null && !saved.equals(draft)));
            choices.add(SpaceSettingsLayout.action(GroupChatPage.tr("cancel"),
                    () -> loadDraft(saved, version)).enabled(idle() && (draft == null || !saved.equals(draft))));
            groupings.add(SpaceSettingsLayout.group(GroupChatPage.tr("outing_roster"), choices, List.of()));
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groupings);
    }

    private void addPlanRows(List<SpaceSettingsLayout.Row> rows) {
        var current = plan;
        if (current == null) {
            rows.add(SpaceSettingsLayout.note(GroupChatPage.tr("outing_no_plan")));
            return;
        }
        String phase = switch (current.phase()) {
            case WAITING_APPROVAL -> GroupChatPage.tr("outing_waiting");
            case DEPARTING -> GroupChatPage.tr("outing_departing", current.seconds());
            case ACTIVE -> GroupChatPage.tr("outing_active", current.seconds());
            case RETURNING -> GroupChatPage.tr("outing_returning");
        };
        rows.add(SpaceSettingsLayout.note(phase));
        if (current.phase() == GroupOutingPayloads.Phase.WAITING_APPROVAL) {
            rows.add(SpaceSettingsLayout.note(GroupChatPage.tr("outing_approval_expires", current.seconds())));
        }
        if (current.mayApprove() && current.seconds() > 0) {
            rows.add(SpaceSettingsLayout.action(GroupChatPage.tr("outing_approve"), () -> send(Action.APPROVE, null, current)).enabled(idle()));
        }
        if (current.mayRecall()) {
            rows.add(SpaceSettingsLayout.action(GroupChatPage.tr("outing_recall"), () -> send(Action.RECALL, null, current)).enabled(idle()));
        }
        if (current.mayCancel()) {
            rows.add(SpaceSettingsLayout.action(GroupChatPage.tr("outing_cancel"), () -> send(Action.CANCEL, null, current)).enabled(idle()));
        }
    }

    private SpaceSettingsLayout.Row toggle(String label, boolean value, Runnable change) {
        var widget = new PhoneSwitch().on(value).onChange(ignored -> change.run());
        widget.setEnabled(idle());
        return SpaceSettingsLayout.control(label, widget, change).enabled(idle());
    }

    private SpaceSettingsLayout.Row number(String key, int value, int min, int max, int delta,
                                           java.util.function.IntConsumer onChange) {
        int lower = Math.max(min, value - delta);
        int higher = (int) Math.min(max, (long) value + delta);
        double[] steps = lower == value ? (higher == value ? new double[]{value} : new double[]{value, higher})
                : higher == value ? new double[]{lower, value} : new double[]{lower, value, higher};
        var label = GroupChatPage.tr(key);
        var stepper = new PhoneStepper().steps(steps).setValue(value).onChange(next -> onChange.accept(next.intValue()));
        stepper.setEnabled(idle());
        return SpaceSettingsLayout.control(label, Integer.toString(value), stepper);
    }

    @Override protected String title() { return GroupChatPage.tr("outing_title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected int contentHeight() { return settingsLayout().totalHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        SpaceSettingsLayout.render(graphics, font(), settingsLayout(), x, y, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !current()
                || y < 0 || y >= contentViewHeight()) return false;
        for (var row : settingsLayout().rows()) {
            if (row.widget() != null && row.widget().mousePressed(x, y, button)) {
                PhoneOverlay.requestRedraw();
                return true;
            }
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                setScrollOffset(scrollOffset());
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        return false;
    }
}
