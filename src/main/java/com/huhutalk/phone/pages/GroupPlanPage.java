package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.UUID;

import static com.huhutalk.phone.pages.SpaceSettingsLayout.*;

public final class GroupPlanPage extends PhonePage {
    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }

    private final GroupChat.Group roster;
    private Plan initialPlan;
    private ClientPacketListener connection;
    private ClientLevel level;
    private Player player;
    private UUID pending;
    private long deadline;
    private long expires;
    private String status;
    private PanelResult panel;
    private Quote quote;
    private boolean smart;
    private PaceProfile savedPace;
    private Values custom;
    private Draft draft;
    private GroupPlanPanel rhythmPanel;

    GroupPlanPanel rhythmPanel() { return rhythmPanel; }

    record Draft(Plan plan, Values values, boolean schedule, boolean limit,
                         WorldQuotaRecommendation world) {}

    GroupPlanPage(GroupChat.Group roster) {
        this(roster, null);
    }

    GroupPlanPage(GroupChat.Group roster, Plan initialPlan) {
        this.roster = roster;
        this.initialPlan = initialPlan;
    }

    GroupChat.Group currentRoster() {
        var row = com.huhutalk.client.chat.GroupInboxClient.row(roster.id());
        return row == null ? roster : row.group();
    }

    static boolean hasMaid(GroupChat.Group group) {
        return group.members().stream().anyMatch(member -> member.actor().kind() == GroupChat.Kind.MAID);
    }

    void resetPlanScroll() { setScrollOffset(0); }

    private void missingMaid(ArrayList<Row> rows) {
        var group = currentRoster();
        rows.add(note(tr("maid_required")));
        if (!com.huhutalk.integration.maid.MaidModPresence.isLoaded()) rows.add(note(tr("maid_mod_required")));
        else if (player == null || group.member(GroupChat.Actor.player(player.getUUID())) == null)
            rows.add(note(tr("maid_invite_forbidden")));
        else if (group.members().size() >= GroupChat.MAX_MEMBERS) rows.add(note(tr("maid_group_full")));
        else rows.add(formButton(tr("maid_invite"), () -> GroupChatPage.openMembers(group), true));
    }

    static boolean showsSponsor(GroupChat.Group group) {
        return hasMaid(group)
                && group.members().stream().filter(m -> m.actor().kind() == GroupChat.Kind.PLAYER).count() > 1;
    }

    static void openModel(GroupChat.Group group) {
        GroupDialoguePaymentPage.open(showsSponsor(group) ? group.id() : null);
    }

    static void openPayment(GroupChat.Group group, Funding funding) {
        if (funding == null || funding == Funding.UNAVAILABLE) openModel(group);
        else GroupDialoguePaymentPage.open(funding == Funding.SOLE ? null : group.id());
    }

    static String tr(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.plan_forge." + key, args);
    }

    @Override protected String title() { return tr("title"); }

    @Override public void onOpen() {
        var minecraft = Minecraft.getInstance();
        connection = minecraft.getConnection();
        level = minecraft.level;
        player = minecraft.player;
        pending = null;
        rhythmPanel = AutonomyClient.supportsUnified() ? new GroupPlanPanel(
                new GroupPlanHost(this::currentRoster, this::resetPlanScroll, this::takeInitialPlan), roster) : null;
        if (rhythmPanel == null) read();
        else rhythmPanel.refresh();
    }

    private static String quickText(String key, Object... args) {
        return PhoneText.tr("gui.huhutalk.quick_plan." + key, args);
    }

    @Override protected void renderTopBar(GuiGraphics graphics, int x, int y, int width) {
        if (ChatPage.modern())
            ChatPage.drawModernNav(graphics, font(), x, y, width, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(graphics, x, y, width);
    }

    private boolean live() {
        var minecraft = Minecraft.getInstance();
        return connection != null && level != null && player != null
                && minecraft.getConnection() == connection && minecraft.level == level
                && minecraft.player == player && connection.getConnection().isConnected()
                && PacketTransport.supports(connection.getConnection());
    }

    private void read() { send(null, false); }

    private void send(Draft change, boolean linked) {
        if (!live() || pending != null || PhoneOverlay.getCurrentPage() != this) return;
        if (change != null && (!hasMaid(currentRoster()) || change != draft || panel == null || System.nanoTime() - expires >= 0)) return;
        pending = UUID.randomUUID();
        deadline = System.nanoTime() + 5_000_000_000L;
        var request = new Request(pending, roster.id(), change == null ? null : panel.result().data().token(),
                change == null ? Plan.CUSTOM : change.plan(),
                change != null && change.schedule(), change != null && change.limit());
        panel = null;
        draft = null;
        status = null;
        PacketTransport.sendToServer(new RecommendedSync(
                new LinkedRequest(new PanelRequest(request, change != null && change.plan() == Plan.CUSTOM
                        ? change.values() : null), linked), true));
        PhoneOverlay.requestRedraw();
    }

    public static void receive(PaceResult response, Player sender) {
        var panel = response.linked().panel();
        var result = panel.result();
        if (!(PhoneOverlay.getCurrentPage() instanceof GroupPlanPage page) || !page.live()
                || sender != page.player || !page.roster.id().equals(result.group())
                || !result.id().equals(page.pending) || System.nanoTime() - page.deadline >= 0) return;
        page.pending = null;
        page.status = result.status().name();
        if (result.data() != null && panel.active() != null) {
            page.panel = panel;
            page.quote = response.linked().quote();
            page.smart = response.smart();
            page.savedPace = response.savedPace();
            page.custom = panel.active();
            var state = result.data();
            var choice = page.takeInitialPlan();
            if (choice != null && hasMaid(page.currentRoster()))
                page.choose(choice, state.owner() && !state.disabled(), false);
            page.expires = page.deadline + 115_000_000_000L;
        } else if (result.status() == Status.OK) {
            page.read();
        }
        PhoneOverlay.requestRedraw();
    }

    @Override protected void onBack() {
        if (rhythmPanel != null) {
            if (!rhythmPanel.back()) super.onBack();
            return;
        }
        if (draft == null) super.onBack();
        else {
            draft = null;
            PhoneOverlay.requestRedraw();
        }
    }

    private void preview(Plan plan, Values values, boolean schedule, boolean limit) {
        draft = previewChange(plan, values, schedule, limit, panel.active(), smart, savedPace,
                panel.result().data().paused(), quote);
        if (draft == null) status = "same";
    }

    static Draft previewChange(Plan plan, Values values, boolean schedule, boolean limit, Values active,
                               boolean smart, PaceProfile savedPace, boolean paused, Quote quote) {
        boolean paceChange = smart && plan != Plan.CUSTOM && PaceProfile.valueOf(plan.name()) != savedPace;
        schedule = schedule && (paceChange || values.opening() != active.opening()
                || values.seconds() != active.seconds());
        limit = limit && values.units() != active.units();
        if (!schedule && !limit) return null;
        WorldQuotaRecommendation world = null;
        if (plan != Plan.CUSTOM && schedule && values.opening() && !paused
                && quote != null && quote.access() != Access.VIEW
                && (!active.opening() || values.seconds() != active.seconds() || paceChange)) {
            var target = WorldQuotaRecommendation.valueOf(plan.name());
            if (target.higherThan(quote)) world = target;
        }
        return new Draft(plan, values.restore(active, schedule, limit), schedule, limit, world);
    }

    private String units(int value) {
        return value == -1 ? GroupBudgetPage.tr("unlimited") : Integer.toString(value);
    }

    private String opening(Values values) {
        return tr(values.opening() ? "seconds" : "off_delay", values.seconds());
    }

    private Runnable editNumber(String key, int value, int min, java.util.function.IntConsumer apply) {
        var source = panel;
        return () -> Minecraft.getInstance().setScreen(new ScheduleNumberScreen(tr(key), value, min,
                Integer.MAX_VALUE, next -> {
                    if (live() && PhoneOverlay.getCurrentPage() == this && panel == source) {
                        apply.accept(next);
                        PhoneOverlay.requestRedraw();
                    }
                }));
    }

    Plan takeInitialPlan() {
        var choice = initialPlan;
        initialPlan = null;
        return choice;
    }

    private void choose(Plan plan, boolean schedule, boolean limit) {
        var active = panel.active();
        int seconds = smart ? PaceProfile.valueOf(plan.name()).quiet : plan.delay;
        preview(plan, new Values(seconds > 0, seconds > 0 ? seconds : active.seconds(), plan.units),
                schedule, limit);
        resetPlanScroll();
    }

    private void options(ArrayList<Row> rows) {
        var active = panel.active();
        var state = panel.result().data();
        boolean schedule = state.owner() && !state.disabled();
        boolean limit = state.payer() && !state.paused();
        rows.add(note(tr("current", GroupBudgetPage.tr(state.current().name()), opening(active), units(active.units()))));
        if (quote != null) rows.add(note(tr("world_current", quote.events(), units(quote.calls()))));
        if (!hasMaid(currentRoster())) { missingMaid(rows); return; }
        if (!schedule) rows.add(note(tr(state.disabled() ? "disabled" : "owner")));
        if (!limit) rows.add(note(GroupBudgetPage.tr(state.paused() ? "group_paused" : "payer")));
        boolean payment = com.huhutalk.client.chat.GroupDialoguePaymentClient.available(connection)
                && com.huhutalk.client.chat.GroupDialoguePaymentClient.secure(connection);
        if (showsSponsor(currentRoster())) {
            String sponsor = state.paused() ? "paused" : switch (state.funding()) {
                case SELF -> "self";
                case SHARED -> "shared";
                default -> "off";
            };
            rows.add(note(quickText(sponsor)));
        }
        rows.add(nav(GroupBudgetPage.tr("payment"), payment ? () -> openPayment(roster, state.funding()) : null));
        if (!payment) rows.add(note(GroupBudgetPage.tr("payment_unavailable")));
        rows.add(nav(quickText("advanced"),
                () -> GroupChatPage.openAdvancedScheduling(currentRoster())));
        if (schedule || limit) {
            for (var plan : Plan.values()) {
                if (plan == Plan.CUSTOM) continue;
                rows.add(nav(GroupBudgetPage.tr(plan.name()),
                        () -> plan == Plan.SAVE ? quickText("quiet") : quickText("idle", plan.delay),
                        () -> choose(plan, schedule, limit)));
            }
            if (schedule) {
                rows.add(nav(tr("opening"), () -> opening(custom),
                        () -> custom = new Values(!custom.opening(), custom.seconds(), custom.units())));
                rows.add(nav(tr("delay"), () -> Integer.toString(custom.seconds()),
                        editNumber("delay", custom.seconds(), 1,
                                next -> custom = new Values(custom.opening(), next, custom.units()))));
            }
            if (limit) rows.add(nav(tr("limit"), () -> units(custom.units()),
                    editNumber("limit", custom.units(), -1,
                            next -> custom = new Values(custom.opening(), custom.seconds(), next))));
            var remembered = panel.remembered();
            if (remembered != null) rows.add(nav(tr("remembered"),
                    () -> custom = remembered.restore(active, schedule, limit)));
            rows.add(formButton(tr("preview"), () -> preview(Plan.CUSTOM, custom, schedule, limit), true));
        }
    }

    private Layout layout() {
        long now = System.nanoTime();
        if (pending != null && now - deadline >= 0) {
            pending = null;
            status = "timeout";
        }
        if (panel != null && now - expires >= 0) {
            panel = null;
            draft = null;
            status = "STALE";
        }
        var rows = new ArrayList<Row>();
        if (!live()) rows.add(note(GroupBudgetPage.tr("unavailable")));
        else if (rhythmPanel != null) {
            if (!hasMaid(currentRoster())) missingMaid(rows);
            else rhythmPanel.confirmationRows(rows);
        }
        else if (pending != null) rows.add(note(GroupBudgetPage.tr("waiting")));
        else if (draft != null) {
            var change = draft;
            var active = panel.active();
            if (change.schedule()) rows.add(note(tr("schedule_change", opening(active), opening(change.values()))));
            if (change.limit()) rows.add(note(tr("limit_change", units(active.units()), units(change.values().units()))));
            if (change.schedule() && change.limit()) {
                rows.add(formButton(quickText("schedule"), () -> preview(change.plan(), change.values(), true, false), false));
                rows.add(formButton(quickText("limit"), () -> preview(change.plan(), change.values(), false, true), false));
            }
            rows.add(note(quickText("risk")));
            rows.add(fullWidthButton(tr("confirm"), () -> send(change, false), true));
            if (change.world() != null) {
                var target = change.world();
                rows.add(note(GroupBudgetPage.tr("preset_preview", GroupBudgetPage.tr(target.name()),
                        quote.events(), target.events(0), units(quote.calls()), units(target.calls(0)))));
                rows.add(fullWidthButton(tr("confirm_linked"), () -> send(change, true), true));
            }
            rows.add(formButton(GroupBudgetPage.tr("cancel"), () -> draft = null, false));
        } else {
            if ("same".equals(status)) rows.add(note(tr("same")));
            else if (status != null && !status.equals("OK")) rows.add(note(GroupBudgetPage.tr(
                    status.equals("DENIED") ? "FORBIDDEN" : status)));
            if (panel != null) options(rows);
            rows.add(formButton(tr("reload"), this::read, false));
        }
        return groupLayout(font(), width(), scrollOffset(), java.util.List.of(group(null, rows, java.util.List.of())));
    }

    @Override public void onClose() { rhythmPanel = null; }

    private boolean useFormLayout() {
        return rhythmPanel == null || !hasMaid(currentRoster()) || rhythmPanel.confirming();
    }

    @Override protected int contentHeight() {
        return useFormLayout() ? layout().totalHeight() : rhythmPanel.height();
    }

    @Override protected boolean onDragReorderStart(double x, double y) {
        return !useFormLayout() && y >= 0 && y < contentViewHeight()
                && rhythmPanel.startDrag((int) x, (int) y + scrollOffset(), width());
    }

    @Override protected void onDragReorderMove(double x, double y) {
        if (rhythmPanel != null) rhythmPanel.move((int) x, width());
    }

    @Override protected void onDragReorderEnd(double x, double y) { onDragReorderCancel(); }

    @Override protected void onDragReorderCancel() {
        if (rhythmPanel != null) rhythmPanel.stop();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        if (rhythmPanel != null) rhythmPanel.tick();
        if (useFormLayout()) SpaceSettingsLayout.render(g, font(), layout(), x, y, colors());
        else rhythmPanel.render(g, x, y - scrollOffset(), w, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || y < 0 || y >= contentViewHeight()) return false;
        if (!useFormLayout()) return rhythmPanel.click((int) x, (int) y + scrollOffset(), width());
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        return false;
    }
}
