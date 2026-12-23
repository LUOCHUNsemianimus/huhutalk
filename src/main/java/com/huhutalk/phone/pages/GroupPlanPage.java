package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

public final class GroupPlanPage extends PhonePage {
    private final GroupChat.Group group;
    private final Session session = Session.current();
    private UUID pending;
    private long deadline;
    private Snapshot snapshot;
    private Plan selected;
    private String message = "";
    private boolean saved;

    GroupPlanPage(GroupChat.Group group) { this.group = group; }

    static boolean showsSponsor(GroupChat.Group group) {
        return group.members().stream().anyMatch(m -> m.actor().kind() == GroupChat.Kind.MAID)
                && group.members().stream().filter(m -> m.actor().kind() == GroupChat.Kind.PLAYER).count() > 1;
    }

    static void openModel(GroupChat.Group group) {
        GroupDialoguePaymentPage.open(showsSponsor(group) ? group.id() : null);
    }

    static boolean supported(Session session) {
        var c = session.connection();
        return c != null && c.getConnection().isConnected() && NetworkRegistry.hasChannel(c, Request.TYPE.id())
                && NetworkRegistry.hasChannel(c, Result.TYPE.id());
    }
    static String tr(String key, Object... args) { return PhoneText.tr("gui.huhutalk.quick_plan." + key, args); }
    private boolean live() { return session.equals(Session.current()) && supported(session); }
    String summary() { return snapshot == null ? tr(pending == null ? "choose" : "loading")
            : GroupBudgetPage.tr(snapshot.current().name()); }
    String sponsor() {
        if (snapshot == null) return tr("manage");
        if (snapshot.paused()) return tr("paused");
        return tr(switch (snapshot.funding()) {
            case SELF -> "self";
            case SHARED -> "shared";
            default -> "off";
        });
    }

    @Override protected String title() { return tr("title"); }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }
    @Override public void onOpen() { refresh(); }
    @Override public void onClose() { pending = null; snapshot = null; selected = null; }

    void refresh() { send(false); }
    private boolean scopeSchedule() { return snapshot.owner() && !snapshot.disabled(); }
    private boolean scopeLimit() { return snapshot.payer() && snapshot.cap() != selected.units; }

    private void send(boolean write) {
        if (pending != null || !live()) return;
        if (write && (PhoneOverlay.getCurrentPage() != this || snapshot == null || selected == null
                || selected == Plan.CUSTOM || !(scopeSchedule() || scopeLimit()))) return;
        saved = false;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 8_000_000_000L;
        var request = new Request(pending, group.id(), write ? snapshot.token() : null,
                write ? selected : Plan.CUSTOM, write && scopeSchedule(), write && scopeLimit());
        message = tr(write ? "saving" : "loading");
        snapshot = null;
        selected = null;
        setScrollOffset(0);
        PacketDistributor.sendToServer(request);
        PhoneOverlay.requestRedraw();
    }

    void tick() {
        if ((snapshot != null || pending != null) && (!live() || pending != null && System.nanoTime() >= deadline)) {
            onClose();
            message = tr("error");
            PhoneOverlay.requestRedraw();
        }
    }

    public static void receive(Result result, Player player) {
        var current = PhoneOverlay.getCurrentPage();
        var page = current instanceof GroupPlanPage plan ? plan :
                current instanceof GroupChatPage members ? members.quickPlan : null;
        if (page == null || !result.id().equals(page.pending) || !page.group.id().equals(result.group())
                || !page.live() || player != page.session.player()) return;
        page.pending = null;
        page.snapshot = result.data();
        if (result.status() == Status.OK && result.data() == null && current == page) {
            page.saved = true;
            page.message = tr("saved");
        } else page.message = switch (result.status()) {
            case OK -> "";
            case STALE -> tr("stale");
            case DENIED -> tr("denied");
            default -> tr("error");
        };
        PhoneOverlay.requestRedraw();
    }

    private void choose(Plan plan) {
        if (plan == Plan.CUSTOM) {
            GroupChatPage.openAdvancedScheduling(group);
            return;
        }
        selected = plan;
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    private String cap(int units) { return units < 0 ? GroupBudgetPage.tr("unlimited") : Integer.toString(units); }

    private Layout layout() {
        var groups = new ArrayList<Group>();
        var rows = new ArrayList<Row>();
        var s = snapshot;
        if (s == null) {
            rows.add(note(message));
            if (saved) rows.add(formButton(tr("done"), PhoneOverlay::popPage, true));
            else if (pending == null) {
                rows.add(formButton(GroupBudgetPage.tr("refresh"), this::refresh, false));
                rows.add(nav(tr("advanced"), () -> GroupChatPage.openAdvancedScheduling(group)));
            }
            groups.add(group(group.name(), rows, List.of()));
        } else if (group.members().stream().noneMatch(m -> m.actor().kind() == GroupChat.Kind.MAID)) {
            rows.add(note(tr("noMaids")));
            rows.add(nav(tr("advanced"), () -> GroupChatPage.openAdvancedScheduling(group)));
            groups.add(group(group.name(), rows, List.of()));
        } else {
            if (selected != null) {
                rows.add(nav(tr("chosen", GroupBudgetPage.tr(selected.name())), () -> tr("change"), () -> {
                    selected = null;
                    setScrollOffset(0);
                    PhoneOverlay.requestRedraw();
                }));
            } else for (var plan : Plan.values()) {
                String name = GroupBudgetPage.tr(plan.name());
                rows.add(nav(name, () -> switch (plan) {
                    case SAVE -> tr("quiet");
                    case DAILY, ACTIVE -> tr("idle", plan.delay);
                    case CUSTOM -> tr("advanced");
                }, () -> choose(plan)));
            }
            groups.add(group(tr("current", summary()), rows, List.of()));
            rows = new ArrayList<>();
            boolean funded = s.funding() == Funding.SOLE || s.funding() == Funding.SELF || s.funding() == Funding.SHARED;
            boolean canSchedule = scopeSchedule();
            boolean changeCap = selected != null && scopeLimit();
            if (selected != null) {
                if (canSchedule) rows.add(note(selected == Plan.SAVE ? tr("saveHint") : tr("idleHint", selected.delay)));
                else rows.add(note(tr(s.disabled() ? "disabled" : "owner")));
            }
            if (funded) {
                int next = changeCap ? selected.units : s.cap();
                rows.add(text(changeCap ? tr("delta", cap(s.cap()), cap(next)) : tr("cap", cap(next))));
                if (next >= 0) rows.add(note(tr("estimate", BudgetPreset.remaining(next, s.used()) / 2)));
                if (s.paused()) rows.add(note(GroupBudgetPage.tr("hold")));
                else if (!s.payer()) rows.add(note(tr("payer")));
                if (s.source() != TextState.READY) rows.add(note(GroupBudgetPage.tr(s.source().name())));
            } else rows.add(note(GroupBudgetPage.tr(s.funding() == Funding.UNAVAILABLE ? "untrusted" : "required")));
            if (selected != null && (canSchedule || changeCap)) {
                rows.add(note(tr("risk")));
                rows.add(formButton(tr(changeCap ? canSchedule ? "both" : "limit" : "schedule"),
                        () -> send(true), true));
            } else if (selected != null) rows.add(note(tr("readonly")));
            if (GroupDialoguePaymentClient.secure(session.connection()) && GroupDialoguePaymentClient.available(session.connection()))
                rows.add(nav(GroupBudgetPage.tr("payment"), () -> openModel(group)));
            groups.add(group(funded ? GroupBudgetPage.tr(s.funding().name()) : tr("funding"), rows, List.of()));
        }
        return groupLayout(font(), width(), scrollOffset(), groups);
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        SpaceSettingsLayout.render(g, font(), layout(), x, y, colors());
    }
    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!live() || action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || y < 0 || y >= contentViewHeight()) return false;
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) { row.action().run(); return true; }
        }
        return false;
    }
}
