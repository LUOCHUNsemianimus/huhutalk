package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.core.chat.GoalChatCommand;
import com.huhutalk.network.GoalControlPayloads;
import com.huhutalk.network.GoalControlPayloads.Operation;
import com.huhutalk.network.GoalControlPayloads.Request;
import com.huhutalk.network.GoalControlPayloads.Response;
import com.huhutalk.network.GoalControlPayloads.State;
import com.huhutalk.network.GoalControlPayloads.Worker;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class PhoneGoalControls {
    private static final long REFRESH_NS = TimeUnit.SECONDS.toNanos(2);
    private static final long TIMEOUT_NS = TimeUnit.SECONDS.toNanos(6);
    private static final String KEY = "gui.huhutalk.goal_control.";

    private UUID group;
    private String stableId = "";
    private ClientPacketListener session;
    private UUID request;
    private Operation pending;
    private long sentAt;
    private long nextPoll;
    private State state;
    private Worker selected;
    private boolean confirmClear;

    void reset() {
        session = null;
        request = null;
        pending = null;
        state = null;
        selected = null;
        confirmClear = false;
        nextPoll = 0;
    }

    void tick(UUID group, String stableId) {
        var connection = Minecraft.getInstance().getConnection();
        if (session != connection || !Objects.equals(this.group, group) || !this.stableId.equals(stableId)) {
            reset();
            this.group = group;
            this.stableId = stableId;
            session = connection;
        }
        if (!available() || !PhoneOverlay.isVisible()) return;
        long now = System.nanoTime();
        if (request != null && now - sentAt >= TIMEOUT_NS) {
            if (pending != Operation.READ) notify("timeout");
            request = null;
            pending = null;
            state = null;
            selected = null;
            confirmClear = false;
            PhoneOverlay.requestRedraw();
        }
        if (request == null && (nextPoll == 0 || now - nextPoll >= 0)) send(Operation.READ, now);
    }

    private boolean available() {
        return session != null && session == Minecraft.getInstance().getConnection()
                && PacketTransport.supports(session.getConnection());
    }

    public static void tickCurrentPage() {
        if (!PhoneOverlay.isVisible()) return;
        var page = PhoneOverlay.getCurrentPage();
        if (page instanceof GroupChatPage groupPage) groupPage.tickGoalControls();
        else if (page instanceof ChatPage chatPage) chatPage.tickGoalControls();
    }

    public static void receive(Response response) {
        var page = PhoneOverlay.getCurrentPage();
        if (page instanceof GroupChatPage groupPage) groupPage.goalControls.accept(response);
        else if (page instanceof ChatPage chatPage) chatPage.goalControls.accept(response);
    }

    private void accept(Response response) {
        if (!available() || !response.id().equals(request)) return;
        boolean acted = pending != Operation.READ;
        if (acted) display(GoalControlPayloads.feedbackKey(response.result(), group == null));
        request = null;
        pending = null;
        State next = response.state();
        if (state != null && !sameTarget(state, next)) confirmClear = false;
        if (!Objects.equals(state, next)) {
            state = next;
            Worker previous = selected;
            selected = null;
            if (next != null && !next.workers().isEmpty()) {
                selected = next.workers().stream()
                        .filter(worker -> previous != null && worker.entity().equals(previous.entity()))
                        .findFirst().orElse(next.workers().get(0));
            }
            PhoneOverlay.requestRedraw();
        } else if (acted) {
            PhoneOverlay.requestRedraw();
        }
    }

    private static boolean sameTarget(State current, State next) {
        return next != null && Objects.equals(current.order(), next.order()) && current.goal().equals(next.goal());
    }

    boolean typed(String text) {
        if (!available()) return false;
        var command = GoalChatCommand.parse(text, group != null);
        if (command == null) return false;
        if (group == null && state == null) return false;
        Operation operation = switch (command) {
            case PAUSE -> Operation.PAUSE;
            case RESUME -> Operation.RESUME;
            case CLEAR -> Operation.CLEAR;
            case RECALL -> Operation.RECALL;
        };
        if (operation == Operation.PAUSE || operation == Operation.RESUME) {
            if (state == null || selected == null) notify("unavailable");
            else if (state.workers().size() > 1) notify("choose_member");
            else submit(operation);
        } else {
            submit(operation);
        }
        return true;
    }

    private void submit(Operation operation) {
        if (state == null || !available()) {
            notify("unavailable");
        } else if (busy()) {
            notify("pending");
        } else {
            confirmClear = false;
            send(operation, System.nanoTime());
            PhoneOverlay.requestRedraw();
        }
    }

    private void send(Operation operation, long now) {
        UUID order = null;
        UUID worker = null;
        String goal = "";
        if (operation != Operation.READ) {
            order = state.order();
            goal = state.goal();
            if (operation == Operation.PAUSE || operation == Operation.RESUME) {
                worker = selected.entity();
                goal = selected.goal();
            }
        }
        request = UUID.randomUUID();
        pending = operation;
        sentAt = now;
        nextPoll = now + REFRESH_NS;
        PacketDistributor.sendToServer(new Request(request, group, stableId, operation, order, worker, goal));
    }

    private boolean busy() { return pending != null && pending != Operation.READ; }

    private int rowHeightLimit = Integer.MAX_VALUE;

    void rowHeightLimit(int limit) { rowHeightLimit = Math.max(1, limit); }

    private int rowHeight() { return Math.min(PhoneText.px(13), rowHeightLimit); }

    int height() { return state != null && available() ? rowHeight() * 2 + PhoneText.px(4) : 0; }

    void render(GuiGraphics g, Font font, int x, int y, int width) {
        if (height() == 0) return;
        int pad = PhoneText.px(4);
        int row = rowHeight();
        int inner = width - pad * 2;
        String title = group == null ? tr("private", state.label()) : tr("team");
        boolean cycle = selected != null && state.workers().size() > 1;
        if (selected != null) {
            title = group == null ? tr(selected.paused() ? "private_task_paused" : "private", state.label())
                    : tr(selected.paused() ? "member_paused" : "member_active", selected.name());
        }
        float scale = Math.min(PhoneText.scale(0.85f), row / (float) font.lineHeight);
        int titleWidth = cycle ? inner - row : inner;
        PhoneText.drawCenteredIn(g, font, PhoneText.truncate(font, title, titleWidth, scale),
                x + pad, y, titleWidth, row, 0xFF503C51, scale);
        if (cycle) drawButton(g, font, "›", x + width - pad - row, y, row, !busy());
        int split = selected == null ? 0 : inner / 2;
        if (selected != null) {
            drawButton(g, font, tr(selected.paused() ? "resume" : "pause"),
                    x + pad, y + row, split - pad, !busy());
        }
        drawButton(g, font, tr(confirmClear ? "confirm" : group == null ? "clear" : "clear_team"),
                x + pad + split, y + row, inner - split, !busy());
    }

    boolean click(double x, double y, int width) {
        if (y < 0 || y >= height() || x < 0 || x >= width) return false;
        if (busy()) return true;
        int pad = PhoneText.px(4);
        int row = rowHeight();
        if (y < row) {
            if (selected != null && state.workers().size() > 1 && x >= width - pad - row && x < width - pad) {
                int next = (state.workers().indexOf(selected) + 1) % state.workers().size();
                selected = state.workers().get(next);
                confirmClear = false;
                PhoneOverlay.requestRedraw();
            }
        } else if (y < 2 * row && x >= pad && x < width - pad) {
            int split = pad + (width - 2 * pad) / 2;
            if (selected != null && x < split - pad) {
                submit(selected.paused() ? Operation.RESUME : Operation.PAUSE);
            } else if (selected == null || x >= split) {
                if (confirmClear) submit(Operation.CLEAR);
                else {
                    confirmClear = true;
                    PhoneOverlay.requestRedraw();
                }
            }
        }
        return true;
    }

    private void drawButton(GuiGraphics g, Font font, String label, int x, int y, int width, boolean enabled) {
        int height = rowHeight();
        float scale = Math.min(PhoneText.scale(0.85f), height / (float) font.lineHeight);
        PhoneShapes.fillRoundedRect(g, x, y, width, height, height / 2,
                enabled ? 0xFF985473 : 0xFF766E79);
        PhoneText.drawCenteredIn(g, font, PhoneText.truncate(font, label, width - PhoneText.px(4), scale),
                x, y, width, height, 0xFFFFFFFF, scale);
    }

    private static String tr(String key, Object... args) { return PhoneText.tr(KEY + key, args); }

    private static void notify(String key) {
        display(KEY + key);
    }

    private static void display(String key) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.translatable(key), true);
    }
}
