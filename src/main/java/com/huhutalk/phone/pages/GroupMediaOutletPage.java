package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupMediaOutletPayloads.Kind;
import com.huhutalk.network.GroupMediaOutletPayloads.Policy;
import com.huhutalk.network.GroupMediaOutletPayloads.Profile;
import com.huhutalk.network.GroupMediaOutletPayloads.Request;
import com.huhutalk.network.GroupMediaOutletPayloads.Result;
import com.huhutalk.network.GroupMediaOutletPayloads.Snapshot;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Mod.EventBusSubscriber(modid = "huhutalk", value = Dist.CLIENT)
public final class GroupMediaOutletPage extends PhonePage {
    private record Row(String label, String control, Runnable action) {}

    private final UUID group;
    private final ClientPacketListener connection;
    private final PhoneTextInput interval = new PhoneTextInput().maxLength(5);
    private Snapshot saved;
    private Profile draft;
    private boolean canEdit;
    private boolean refreshRequired;
    private Request pending;
    private long deadline;
    private String notice = "";

    GroupMediaOutletPage(UUID group, ClientPacketListener connection) {
        this.group = group;
        this.connection = connection;
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.group_chat.media_outlets." + key, args);
    }

    @Override protected String title() { return tr("title"); }
    @Override protected boolean showBackButton() { return true; }
    @Override public void onOpen() { send(null); }

    @Override public void onPhoneHidden() {
        if (pending != null) {
            refreshRequired |= pending.next() != null;
            pending = null;
            notice = "interrupted";
        }
    }

    @Override public void onClose() {
        pending = null;
        saved = null;
        draft = null;
        canEdit = false;
        refreshRequired = false;
        notice = "";
    }

    private boolean connected() {
        return connection != null && connection == Minecraft.getInstance().getConnection()
                && connection.getConnection().isConnected() && PacketTransport.supports(connection.getConnection());
    }

    private boolean current() {
        return connected() && PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() == this;
    }

    private boolean editable() {
        return current() && canEdit && pending == null && !interval.focused();
    }

    private void send(Profile next) {
        if (!current() || pending != null) return;
        pending = new Request(UUID.randomUUID(), group, next == null ? null : saved.version(), next);
        deadline = System.nanoTime() + 8_000_000_000L;
        notice = next == null ? "loading" : "saving";
        PacketDistributor.sendToServer(pending);
        PhoneOverlay.requestRedraw();
    }

    public static void receive(Result result) {
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupMediaOutletPage page) || !page.current()) return;
        var request = page.pending;
        if (request == null || !request.id().equals(result.id()) || !page.group.equals(result.group())
                || System.nanoTime() - page.deadline >= 0) return;

        page.pending = null;
        var snapshot = result.snapshot();
        if (result.status() == Status.OK && snapshot != null && snapshot.profile().valid()) {
            Profile next = snapshot.profile();
            if (request.next() == null && result.canEdit() && page.saved != null) {
                next = rebase(page.saved.profile(), page.draft, next);
            }
            page.saved = snapshot;
            page.draft = next;
            page.canEdit = result.canEdit();
            page.refreshRequired = false;
            page.notice = request.next() == null ? "" : "saved";
        } else {
            page.refreshRequired |= result.status() == Status.CONFLICT || result.status() == Status.DENIED;
            if (result.status() == Status.DENIED) page.canEdit = false;
            page.notice = switch (result.status()) {
                case CONFLICT -> "conflict";
                case DENIED -> "denied";
                default -> "error";
            };
        }
        PhoneOverlay.requestRedraw();
    }

    private static Profile rebase(Profile before, Profile draft, Profile server) {
        return new Profile(
                rebase(before.privateOutlet(), draft.privateOutlet(), server.privateOutlet()),
                rebase(before.videoOutlet(), draft.videoOutlet(), server.videoOutlet()),
                rebase(before.spaceOutlet(), draft.spaceOutlet(), server.spaceOutlet()));
    }

    private static Policy rebase(Policy before, Policy draft, Policy server) {
        return new Policy(before.enabled() == draft.enabled() ? server.enabled() : draft.enabled(),
                before.intervalSeconds() == draft.intervalSeconds() ? server.intervalSeconds() : draft.intervalSeconds());
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END
                || !(PhoneOverlay.getCurrentPage() instanceof GroupMediaOutletPage page)) return;
        if (!page.connected() && (page.saved != null || page.pending != null)) {
            page.onClose();
            PhoneOverlay.requestRedraw();
        } else if (page.pending != null && System.nanoTime() - page.deadline >= 0) {
            page.pending = null;
            page.notice = "timeout";
            PhoneOverlay.requestRedraw();
        }
    }

    private void edit(Kind kind, Policy next) {
        draft = new Profile(kind == Kind.PRIVATE ? next : draft.privateOutlet(),
                kind == Kind.VIDEO ? next : draft.videoOutlet(), kind == Kind.SPACE ? next : draft.spaceOutlet());
        if (!refreshRequired) notice = "";
        PhoneOverlay.requestRedraw();
    }

    private void editInterval(Kind kind, Policy policy) {
        interval.value(Integer.toString(policy.intervalSeconds())).onCommit(value -> {
            if (!current() || !canEdit || pending != null || draft == null) return;
            try {
                var next = new Policy(policy.enabled(), Integer.parseInt(value.strip()));
                if (!next.valid()) throw new NumberFormatException();
                edit(kind, next);
            } catch (NumberFormatException invalid) {
                notice = "invalid";
                PhoneOverlay.requestRedraw();
            }
        }).startEditing();
    }

    private List<Row> rows() {
        var rows = new ArrayList<Row>();
        boolean edit = editable();
        if (saved != null && connected()) {
            for (Kind kind : Kind.values()) {
                var policy = draft.policy(kind);
                String label = tr(kind.name());
                rows.add(new Row(label, tr(policy.enabled() ? "on" : "off"),
                        edit ? () -> edit(kind, new Policy(!policy.enabled(), policy.intervalSeconds())) : null));
                rows.add(new Row(tr("interval", label), tr("seconds", policy.intervalSeconds()),
                        edit ? () -> editInterval(kind, policy) : null));
            }
            if (canEdit) {
                boolean changed = !draft.equals(saved.profile());
                rows.add(new Row("", tr("apply"), edit && changed && !refreshRequired ? () -> send(draft) : null));
                rows.add(new Row("", tr("restore"), edit && changed ? () -> {
                    draft = saved.profile();
                    if (!refreshRequired) notice = "";
                } : null));
            } else {
                rows.add(new Row(tr("read_only"), null, null));
            }
            rows.add(new Row(tr("help"), null, null));
            rows.add(new Row(tr("space_help"), null, null));
        }
        String message = connected() ? notice : "unavailable";
        if (!message.isEmpty()) rows.add(new Row(tr(message), null, null));
        rows.add(new Row("", tr("reload"), current() && pending == null && !interval.focused() ? () -> send(null) : null));
        return rows;
    }

    private static int rowHeight() { return PhoneText.px(26); }

    @Override protected int contentHeight() { return rows().size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        int top = scrollY(0);
        for (var row : rows()) {
            int left = controlLeft(row, w);
            drawText(graphics, row.label(), x, y + top, left, colors().textPrimary());
            if (row.control() != null) {
                int inset = PhoneText.px(3);
                int tint = row.action() == null ? 0xff808080 : colors().accent();
                graphics.renderOutline(x + left + inset, y + top + inset, w - left - 2 * inset,
                        rowHeight() - 2 * inset, tint);
                drawText(graphics, row.control(), x + left, y + top, w - left, tint);
            }
            top += rowHeight();
        }
        if (interval.focused()) {
            int padding = PhoneText.px(6);
            int height = interval.preferredHeight(font());
            interval.bounds(padding, h - height, w - 2 * padding, height);
            interval.render(graphics, x, y);
        }
    }

    private static int controlLeft(Row row, int width) {
        if (row.control() == null) return width;
        return row.label().isEmpty() ? 0 : width * 3 / 5;
    }

    private void drawText(GuiGraphics graphics, String value, int x, int y, int width, int color) {
        if (value.isEmpty()) return;
        float scale = Math.min(PhoneText.scale(.85f), (float) Math.max(1, width - PhoneText.px(8))
                / Math.max(1, font().width(value)));
        PhoneText.drawCenteredIn(graphics, font(), value, x, y, width, rowHeight(), color, scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || y < 0 || y >= contentViewHeight() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || action != GLFW.GLFW_PRESS) return false;
        var rows = rows();
        int index = logicalY(y) / rowHeight();
        if (index < 0 || index >= rows.size()) return false;
        var row = rows.get(index);
        if (row.action() == null || x < controlLeft(row, width())) return false;
        row.action().run();
        PhoneOverlay.requestRedraw();
        return true;
    }
}
