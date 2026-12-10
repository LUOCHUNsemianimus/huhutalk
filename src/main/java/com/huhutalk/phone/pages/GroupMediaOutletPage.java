package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;

import com.huhutalk.api.phone.ui.PhoneSwitch;
import com.huhutalk.api.phone.ui.PhoneTextInput;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupMediaOutletPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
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

    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    private SpaceSettingsLayout.Layout settingsLayout() {
        var groups = new java.util.ArrayList<SpaceSettingsLayout.Group>();
        boolean edit = editable();
        if (snapshot != null && supported(session)) {
            for (Kind kind : KINDS) {
                int index = kind.ordinal();
                var toggle = new PhoneSwitch().on(enabled[index]).onChange(value -> {
                    enabled[index] = value;
                    edited();
                });
                toggle.setEnabled(edit);
                String controlLabel = tr(kind.name() + "_label");
                var on = edit ? SpaceSettingsLayout.control(controlLabel, toggle, () -> {
                    enabled[index] = !enabled[index];
                    edited();
                }) : SpaceSettingsLayout.control(controlLabel, tr(enabled[index] ? "on" : "off"), null);
                java.util.function.Supplier<String> value = () -> tr("seconds_only", intervals[index].value());
                var delay = edit ? SpaceSettingsLayout.nav(tr("interval"), value, intervals[index]::startEditing)
                        : SpaceSettingsLayout.control(tr("interval"), value, null);
                groups.add(SpaceSettingsLayout.group(tr(kind.name() + "_section"), List.of(on, delay), List.of()));
            }
        }
        Profile draft = draft();
        String message = !supported(session) ? "unavailable" : edit && !draft.valid() ? "invalid" : status;
        var operations = new java.util.ArrayList<SpaceSettingsLayout.Row>();
        if (!"ready".equals(message)) operations.add(SpaceSettingsLayout.note(tr(message)));
        if (snapshot != null && !authorized) operations.add(SpaceSettingsLayout.note(tr("read_only")));
        if (snapshot != null && authorized) {
            operations.add(SpaceSettingsLayout.action(tr("apply"), () -> send(draft())).enabled(canSave(draft)));
        }
        operations.add(SpaceSettingsLayout.action(tr("reload"), () -> {
            reset("loading");
            send(null);
        }).enabled(current() && pending == null));
        groups.add(SpaceSettingsLayout.group("", operations, List.of(SpaceSettingsLayout.note(tr("help")))));
        return SpaceSettingsLayout.layout(font(), width(), scrollOffset(), groups);
    }

    @Override protected int contentHeight() { return settingsLayout().totalHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        SpaceSettingsLayout.render(g, font(), settingsLayout(), x, y, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS || !current()
                || y < 0 || y >= contentViewHeight()) return false;
        for (var row : settingsLayout().rows()) {
            if (row.widget() != null && row.widget().mousePressed(x, y, button)) return true;
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        return false;
    }
}
