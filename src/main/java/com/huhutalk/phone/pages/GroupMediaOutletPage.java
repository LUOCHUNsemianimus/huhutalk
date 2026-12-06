package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupMediaOutletPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class GroupMediaOutletPage extends PhonePage {
    private static final Kind[] KINDS = Kind.values();
    private static final int SAVE_ROW = 7;
    private static final int RELOAD_ROW = 8;
    private final UUID group;
    private final ClientPacketListener session;
    private final boolean[] enabled = new boolean[KINDS.length];
    private final PhoneTextInput[] intervals = new PhoneTextInput[KINDS.length];
    private Snapshot snapshot;
    private Request pending;
    private long deadline;
    private boolean authorized;
    private String status = "unavailable";

    GroupMediaOutletPage(UUID group, ClientPacketListener session) {
        this.group = group;
        this.session = session;
        for (Kind kind : KINDS) {
            intervals[kind.ordinal()] = new PhoneTextInput().maxLength(5)
                    .onCommit(value -> edited());
        }
    }

    static boolean supported(ClientPacketListener session) {
        return session != null && session == Minecraft.getInstance().getConnection()
                && NetworkRegistry.hasChannel(session, Request.TYPE.id())
                && NetworkRegistry.hasChannel(session, Result.TYPE.id());
    }

    private boolean current() {
        return PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this && supported(session);
    }

    @Override public void onOpen() { send(null); }

    @Override public void onClose() { pending = null; }

    private void send(Profile next) {
        if (!current() || pending != null) return;
        pending = new Request(UUID.randomUUID(), group, next == null ? null : snapshot.version(), next);
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        status = next == null ? "loading" : "saving";
        PacketDistributor.sendToServer(pending);
        PhoneOverlay.requestRedraw();
    }

    @SubscribeEvent
    public static void receive(Received event) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupMediaOutletPage page) || !page.current()) return;
        Result result = event.result();
        Request request = page.pending;
        if (request == null || !request.id().equals(result.id()) || !page.group.equals(result.group())) return;
        if (System.nanoTime() - page.deadline >= 0) {
            page.reset("timeout");
            return;
        }

        Snapshot next = result.snapshot();
        if (result.status() == Status.OK && next != null && next.version() >= 0 && next.profile().valid()) {
            page.pending = null;
            page.snapshot = next;
            page.authorized = result.canEdit();
            for (Kind kind : KINDS) {
                Policy policy = next.profile().policy(kind);
                page.enabled[kind.ordinal()] = policy.enabled();
                page.intervals[kind.ordinal()].value(Integer.toString(policy.intervalSeconds()));
            }
            page.status = !page.authorized ? "read_only" : request.next() == null ? "ready" : "saved";
            PhoneOverlay.requestRedraw();
        } else {
            page.reset(switch (result.status()) {
                case CONFLICT -> "conflict";
                case DENIED -> "read_only";
                default -> "error";
            });
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupMediaOutletPage page)) return;
        if (!supported(page.session) && (page.pending != null || page.snapshot != null)) {
            page.reset("unavailable");
        } else if (page.pending != null && System.nanoTime() - page.deadline >= 0) {
            page.reset("timeout");
        }
    }

    private void reset(String message) {
        pending = null;
        snapshot = null;
        authorized = false;
        status = message;
        PhoneOverlay.requestRedraw();
    }

    private void edited() {
        status = "ready";
        PhoneOverlay.requestRedraw();
    }

    private boolean editable() {
        return current() && pending == null && authorized && snapshot != null;
    }

    private Policy policy(int index) {
        String value = intervals[index].value();
        if (value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return new Policy(enabled[index], -1);
        }
        return new Policy(enabled[index], Integer.parseInt(value));
    }

    private Profile draft() { return new Profile(policy(0), policy(1), policy(2)); }

    private boolean canSave(Profile draft) {
        return editable() && draft.valid() && !draft.equals(snapshot.profile());
    }

    private static String tr(String key, Object... args) {
        return GroupChatPage.tr("media_outlets." + key, args);
    }

    @Override protected String title() { return tr("title"); }

    private int margin() { return layoutPx(4); }
    private int rowHeight() { return topBarLineHeight() + 2 * margin(); }

    private List<FormattedCharSequence> help() {
        return font().split(Component.literal(tr("help")),
                Math.max(1, (int) ((width() - 4 * margin()) / topBarTextScale())));
    }

    @Override protected int contentHeight() {
        return (RELOAD_ROW + 1) * rowHeight() + help().size() * topBarLineHeight() + 2 * margin();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        Profile draft = draft();
        String message = !supported(session) ? "unavailable" : editable() && !draft.valid() ? "invalid" : status;
        row(g, x, y, 0, tr(message), false, false);
        if (snapshot != null && supported(session)) {
            for (Kind kind : KINDS) {
                int index = kind.ordinal();
                int toggleRow = 1 + index * 2;
                row(g, x, y, toggleRow, tr(kind.name(), tr(enabled[index] ? "on" : "off")), true, editable());
                row(g, x, y, toggleRow + 1, tr("seconds", intervals[index].value()), true, editable());
            }
        }
        row(g, x, y, SAVE_ROW, tr("apply"), true, canSave(draft));
        row(g, x, y, RELOAD_ROW, tr("reload"), true, current() && pending == null);
        int lineY = y + scrollY((RELOAD_ROW + 1) * rowHeight()) + margin();
        for (var line : help()) {
            PhoneText.draw(g, font(), line, x + 2 * margin(), lineY, colors().textSecondary(), topBarTextScale());
            lineY += topBarLineHeight();
        }
    }

    private void row(GuiGraphics g, int x, int y, int row, String text, boolean button, boolean active) {
        int left = x + margin();
        int top = y + scrollY(row * rowHeight());
        int w = width() - 2 * margin();
        if (button) PhoneShapes.fillRoundedRect(g, left, top, w, rowHeight() - 1, margin(), colors().cardBg());
        float scale = topBarTextScale();
        String visible = font().plainSubstrByWidth(text, Math.max(1, (int) ((w - 2 * margin()) / scale)));
        PhoneText.drawCenteredIn(g, font(), visible, left, top, w, rowHeight(),
                active || !button ? colors().textPrimary() : colors().textMuted(), scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || x < margin() || x >= width() - margin() || y < 0 || y >= contentViewHeight()) return false;
        int row = logicalY(y) / rowHeight();
        if (row == RELOAD_ROW && current() && pending == null) {
            reset("loading");
            send(null);
        } else if (row == SAVE_ROW && canSave(draft())) {
            send(draft());
        } else if (row >= 1 && row < SAVE_ROW && editable()) {
            int index = (row - 1) / 2;
            if (row % 2 == 1) {
                enabled[index] = !enabled[index];
                edited();
            } else {
                intervals[index].startEditing();
            }
        }
        return true;
    }
}
