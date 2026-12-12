// Adapted for Forge 1.20.1 from Apache-2.0 HuhuTalk v1.2.2 (57cad05).
package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupChatSchedulingSettings.OutingPolicy;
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
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.client.network.ClientPayloadSetup;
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
        return connection != null && ClientPayloadSetup.supportsGroupOuting();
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

    private List<Row> rows() {
        var activeRows = new ArrayList<Row>();
        activeRows.add(note(GroupChatPage.tr("outing_current_plan")));
        if (!feedback.isEmpty()) activeRows.add(note(feedback));
        if (!loaded) {
            if (feedback.isEmpty()) activeRows.add(note(GroupChatPage.tr(
                    current() ? "loading" : "directory.disconnected")));
            if (current() && pending == null) activeRows.add(action(GroupChatPage.tr("refresh"),
                    () -> send(Action.READ, null, null)));
        } else {
            addPlanRows(activeRows);
        }
        if (loaded && saved != null) {
            var limits = activeRows;
            limits.add(note(GroupChatPage.tr("outing_limits")));
            limits.add(toggle(GroupChatPage.tr("outing_enabled"), enabled, () -> enabled = !enabled));
            limits.add(number("outing_people_label", participants, 0, roster.size(), 1, value -> participants = value));
            limits.add(number("outing_distance_label", distance, 5, 24, 1, value -> distance = value));
            limits.add(number("outing_duration_label", duration, 1, 120, 1, value -> duration = value));
            limits.add(number("outing_interval_label", interval, 0, Integer.MAX_VALUE, 10, value -> interval = value));
            limits.add(toggle(GroupChatPage.tr("outing_pause_yes"), pauseWork, () -> pauseWork = !pauseWork));
            var choices = activeRows;
            choices.add(note(GroupChatPage.tr("outing_roster")));
            for (var member : availableMaids) {
                UUID id = member.actor().id();
                choices.add(toggle(member.name(), roster.contains(id), () -> toggleMaid(id)));
            }
            var draft = draft();
            if (draft == null) choices.add(note(GroupChatPage.tr("outing_required_limits")));
            choices.add(action(GroupChatPage.tr("outing_apply"),
                    () -> send(Action.SAVE, draft, null)).enabled(idle() && draft != null && !saved.equals(draft)));
            choices.add(action(GroupChatPage.tr("cancel"),
                    () -> loadDraft(saved, version)).enabled(idle() && (draft == null || !saved.equals(draft))));
        }
        return activeRows;
    }

    private void addPlanRows(List<Row> rows) {
        var current = plan;
        if (current == null) {
            rows.add(note(GroupChatPage.tr("outing_no_plan")));
            return;
        }
        String phase = switch (current.phase()) {
            case WAITING_APPROVAL -> GroupChatPage.tr("outing_waiting");
            case DEPARTING -> GroupChatPage.tr("outing_departing", current.seconds());
            case ACTIVE -> GroupChatPage.tr("outing_active", current.seconds());
            case RETURNING -> GroupChatPage.tr("outing_returning");
        };
        rows.add(note(phase));
        for (var maid : current.ownedMaids()) {
            var member = group.member(com.huhutalk.common.chat.GroupChat.Actor.maid(maid));
            if (member != null) {
                rows.add(new Row(member.name(), GroupChatPage.tr("outing_contact"),
                        () -> PhoneOverlay.pushPage(new ChatPage(maid.toString(), member.name())), null));
            }
        }
        if (current.phase() == GroupOutingPayloads.Phase.WAITING_APPROVAL) {
            rows.add(note(GroupChatPage.tr("outing_approval_expires", current.seconds())));
        }
        if (current.mayApprove() && current.seconds() > 0) {
            rows.add(action(GroupChatPage.tr("outing_approve"), () -> send(Action.APPROVE, null, current)).enabled(idle()));
        }
        if (current.mayRecall()) {
            rows.add(action(GroupChatPage.tr("outing_recall"), () -> send(Action.RECALL, null, current)).enabled(idle()));
        }
        if (current.mayCancel()) {
            rows.add(action(GroupChatPage.tr("outing_cancel"), () -> send(Action.CANCEL, null, current)).enabled(idle()));
        }
    }

    private record Row(String text, String button, Runnable run, Runnable decrease) {
        Row enabled(boolean enabled) {
            return enabled ? this : new Row(text, button, null, null);
        }
    }

    private static Row note(String text) {
        return new Row(text, null, null, null);
    }

    private static Row action(String text, Runnable run) {
        return new Row(text, GroupChatPage.tr("outing_open"), run, null);
    }

    private Row toggle(String label, boolean value, Runnable change) {
        return new Row(label, value ? GroupChatPage.tr("outing_on") : GroupChatPage.tr("outing_off"),
                idle() ? change : null, null);
    }

    private Row number(String key, int value, int min, int max, int delta,
                       java.util.function.IntConsumer onChange) {
        return new Row(GroupChatPage.tr(key) + "  " + value, "+",
                idle() && value < max ? () -> onChange.accept((int) Math.min(max, (long) value + delta)) : null,
                idle() && value > min ? () -> onChange.accept(Math.max(min, value - delta)) : null);
    }

    @Override protected String title() { return GroupChatPage.tr("outing_title"); }
    @Override protected boolean showBackButton() { return true; }
    @Override public void onOpen() { refreshAt = 0; tick(); }
    @Override public void onClose() { pending = null; loaded = false; }

    private static int rowHeight() { return PhoneText.px(26); }
    @Override protected int contentHeight() { return rows().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        tick();
        int top = scrollY(0);
        for (var row : rows()) {
            if (top + rowHeight() > 0 && top < h) {
                int left = row.button() == null ? w : 3 * w / 5;
                drawText(graphics, row.text(), x, y + top, left, colors().textPrimary());
                if (row.button() != null) {
                    if (row.button().equals("+")) {
                        int half = (w - left) / 2;
                        drawButton(graphics, "-", x + left, y + top, half, row.decrease());
                        drawButton(graphics, "+", x + left + half, y + top, w - left - half, row.run());
                    } else {
                        drawButton(graphics, row.button(), x + left, y + top, w - left, row.run());
                    }
                }
            }
            top += rowHeight();
        }
    }

    private void drawText(GuiGraphics graphics, String text, int x, int y, int w, int color) {
        float scale = Math.min(PhoneText.scale(.85f), (float) Math.max(1, w - PhoneText.px(8))
                / Math.max(1, font().width(text)));
        PhoneText.drawCenteredIn(graphics, font(), text, x, y, w, rowHeight(), color, scale);
    }

    private void drawButton(GuiGraphics graphics, String text, int x, int y, int w, Runnable run) {
        int tint = run == null ? 0xff808080 : colors().accent();
        int inset = PhoneText.px(3);
        graphics.renderOutline(x, y + inset, w - inset, rowHeight() - 2 * inset, tint);
        drawText(graphics, text, x, y, w - inset, tint);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !current()
                || y < 0 || y >= contentViewHeight() || x < 3 * width() / 5 || x >= width()) return false;
        int index = logicalY(y) / rowHeight();
        var rows = rows();
        if (index < 0 || index >= rows.size()) return false;
        var row = rows.get(index);
        var run = "+".equals(row.button()) && x < 3 * width() / 5 + (width() - 3 * width() / 5) / 2
                ? row.decrease() : row.run();
        if (run == null) return false;
        run.run();
        setScrollOffset(scrollOffset());
        PhoneOverlay.requestRedraw();
        return true;
    }
}
