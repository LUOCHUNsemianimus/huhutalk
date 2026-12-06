package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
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
    private record Row(String text, Runnable button, Runnable minus, Runnable plus) {}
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

    private static Row label(String text) { return new Row(text, null, null, null); }
    private static Row button(String text, Runnable action) { return new Row(text, action, null, null); }
    private static Row step(String text, Runnable minus, Runnable plus) { return new Row(text, null, minus, plus); }

    private List<Row> rows() {
        var rows = new ArrayList<Row>();
        if (!feedback.isEmpty()) rows.add(label(feedback));
        if (!loaded) {
            if (feedback.isEmpty()) rows.add(label(GroupChatPage.tr("loading")));
            return rows;
        }
        var current = plan;
        if (current == null) rows.add(label(GroupChatPage.tr("outing_no_plan")));
        else {
            String phase = switch (current.phase()) {
                case WAITING_APPROVAL -> "outing_waiting";
                case DEPARTING -> "outing_departing";
                case ACTIVE -> "outing_active";
                case RETURNING -> "outing_returning";
            };
            if (current.phase() == GroupOutingPayloads.Phase.WAITING_APPROVAL) {
                rows.add(label(GroupChatPage.tr(phase)));
                rows.add(label(GroupChatPage.tr("outing_approval_expires", current.seconds())));
            } else if (current.phase() == GroupOutingPayloads.Phase.RETURNING) {
                rows.add(label(GroupChatPage.tr(phase)));
            } else {
                rows.add(label(GroupChatPage.tr(phase, current.seconds())));
            }
            if (current.mayApprove() && current.seconds() > 0) {
                rows.add(button(GroupChatPage.tr("outing_approve"), () -> send(Action.APPROVE, null, current)));
            }
            if (current.mayRecall()) {
                rows.add(button(GroupChatPage.tr("outing_recall"), () -> send(Action.RECALL, null, current)));
            }
            if (current.mayCancel()) {
                rows.add(button(GroupChatPage.tr("outing_cancel"), () -> send(Action.CANCEL, null, current)));
            }
        }
        if (saved == null) return rows;
        rows.add(label(GroupChatPage.tr("outing_limits")));
        rows.add(button(GroupChatPage.tr(enabled ? "outing_enabled" : "outing_disabled"), () -> enabled = !enabled));
        rows.add(step(GroupChatPage.tr("outing_people", participants),
                participants > 0 ? () -> participants-- : null,
                participants < roster.size() ? () -> participants++ : null));
        rows.add(step(GroupChatPage.tr("outing_distance", distance),
                distance > 5 ? () -> distance-- : null, distance < 24 ? () -> distance++ : null));
        rows.add(step(GroupChatPage.tr("outing_duration", duration),
                duration > 1 ? () -> duration-- : null, duration < 120 ? () -> duration++ : null));
        rows.add(step(GroupChatPage.tr("outing_interval", interval),
                interval > 0 ? () -> interval = Math.max(0, interval - 10) : null,
                interval < Integer.MAX_VALUE ? () -> interval = (int) Math.min(Integer.MAX_VALUE, interval + 10L) : null));
        rows.add(button(GroupChatPage.tr(pauseWork ? "outing_pause_yes" : "outing_pause_no"), () -> pauseWork = !pauseWork));
        rows.add(label(GroupChatPage.tr("outing_roster")));
        for (var member : availableMaids) {
            UUID id = member.actor().id();
            rows.add(button((roster.contains(id) ? "\u2713  " : "\u25cb  ") + member.name(), () -> toggleMaid(id)));
        }
        var draft = draft();
        if (draft == null) rows.add(label(GroupChatPage.tr("outing_required_limits")));
        else if (!saved.equals(draft)) rows.add(button(GroupChatPage.tr("outing_apply"), () -> send(Action.SAVE, draft, null)));
        return rows;
    }

    @Override protected String title() { return GroupChatPage.tr("outing_title"); }
    private int rowHeight() { return PhoneText.px(27); }
    private int inset() { return PhoneText.px(6); }
    private int stepWidth() { return PhoneText.px(22); }

    @Override protected int contentHeight() { return rows().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        var rows = rows();
        int pad = inset(), rowH = rowHeight(), step = stepWidth();
        float scale = PhoneText.scale(0.9f);
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            int top = y + i * rowH - scrollOffset();
            if (top + rowH < y || top > y + h) continue;
            int textPad = pad;
            if (row.button() != null) {
                renderButton(graphics, x + pad, top, w - 2 * pad, rowH, row.text(), scale);
                continue;
            }
            if (row.minus() != null || row.plus() != null) {
                if (row.minus() != null) renderButton(graphics, x + pad, top, step, rowH, "\u2212", scale);
                if (row.plus() != null) renderButton(graphics, x + w - pad - step, top, step, rowH, "+", scale);
                textPad += step;
            }
            int labelWidth = Math.max(1, w - 2 * textPad);
            var text = PhoneText.truncate(font(), row.text(), labelWidth, scale);
            PhoneText.drawCenteredIn(graphics, font(), text, x + textPad, top, labelWidth, rowH, colors().textPrimary(), scale);
        }
    }

    private void renderButton(GuiGraphics g, int x, int y, int w, int h, String text, float scale) {
        PhoneShapes.fillRoundedRect(g, x, y + 2, w, h - 4, PhoneText.px(4), idle() ? 0xFF5B435F : 0xFF38313D);
        PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), text, Math.max(1, w - 3), scale),
                x, y, w, h, 0xFFFFFFFF, scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !idle()
                || x < inset() || x >= width() - inset()) return false;
        var rows = rows();
        int index = (int) (y + scrollOffset()) / rowHeight();
        if (index < 0 || index >= rows.size()) return false;
        var row = rows.get(index);
        var hit = row.button() != null ? row.button()
                : x < inset() + stepWidth() ? row.minus()
                : x >= width() - inset() - stepWidth() ? row.plus() : null;
        if (hit == null) return false;
        hit.run();
        setScrollOffset(scrollOffset());
        PhoneOverlay.requestRedraw();
        return true;
    }
}
