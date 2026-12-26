package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.chat.GroupDialoguePaymentClient;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupDialoguePaymentPayloads;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 群设置里的「管理」页：手机设置的群选择器与群设置里的「管理」入口共用这一条路由。
 *
 * <p>页面只负责把各子页入口按固定分组排成整行动作；几何、描边、命中都复用
 * {@link SpaceSettingsLayout}，绘制与点击读同一份 {@code Layout}。禁用的入口只在行内显示
 * 原因（{:code disconnected}/{@code unsupported}/客户端通道缺失），不再占第二行说明。
 */
final class GroupSchedulingHomePage extends PhonePage {
    private static final String PREFIX = "gui.huhutalk.group_chat.directory.";
    private static final String TITLE_KEY = "gui.huhutalk.group_chat.manage_title";

    /**
     * 一个整行入口。{@code value} 可为 null；只有赞助行需要把当前状态显示在右侧。
     */
    record Entry(String key, Runnable open, String disabledHelp, Supplier<String> value) {
        Entry(String key, Runnable open) {
            this(key, open, null, null);
        }

        Entry(String key, Runnable open, String disabledHelp) {
            this(key, open, disabledHelp, null);
        }

        Entry withValue(Supplier<String> value) {
            return new Entry(key, open, disabledHelp, value);
        }
    }

    record Section(String key, List<Entry> entries) {
    }

    private enum SponsorState { LOCAL, MISSING, IDLE, LOADING, ON, PAUSED, OFF, UNKNOWN }

    private final Group group;
    private final ClientPacketListener connection;
    private List<Section> sections = List.of();
    private Consumer<GroupDialoguePaymentPayloads.Receipt> sponsorReceiver;
    private SponsorState sponsorState = SponsorState.IDLE;
    private long sponsorDeadline;
    private long sponsorRetryAt;
    private GroupDiagnostics diagnostic;
    private boolean details;
    private int directoryOffset;

    GroupSchedulingHomePage(Group group, ClientPacketListener connection) {
        this.group = group;
        this.connection = connection;
    }

    void sections(List<Section> sections) {
        this.sections = List.copyOf(sections);
    }

    @Override protected String title() {
        return details ? GroupDiagnostics.tr("title") : PhoneText.tr(TITLE_KEY, group.name());
    }
    @Override protected int pageBackground() { return ChatPage.modern() ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5) : colors().pageBgList(); }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, 0);
        else super.renderTopBar(g, x, y, w);
    }

    @Override protected boolean showBackButton() { return true; }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }

    @Override public void onOpen() {
        readSponsor();
        refreshDiagnostic();
    }

    private void refreshDiagnostic() {
        diagnostic = new GroupDiagnostics(group.id());
        diagnostic.read();
        PhoneOverlay.requestRedraw();
    }

    void acceptDiagnostic(com.huhutalk.network.GroupDiagnosticPayloads.Result result,
                          net.minecraft.world.entity.player.Player player) {
        if (diagnostic != null) diagnostic.accept(result, player);
    }

    private void showDetails() {
        directoryOffset = scrollOffset();
        details = true;
        if (diagnostic == null || diagnostic.expired()) refreshDiagnostic();
        setScrollOffset(0);
        PhoneOverlay.requestRedraw();
    }

    @Override public boolean onBackPressed() {
        if (!details) return false;
        details = false;
        setScrollOffset(directoryOffset);
        PhoneOverlay.requestRedraw();
        return true;
    }

    @Override protected void onBack() {
        if (!onBackPressed()) super.onBack();
    }

    @Override public void onClose() {
        cancelSponsorRead();
        sponsorRetryAt = 0;
    }

    /** 由客户端 tick 调用：只处理本页可见期间的赞助状态读超时与重试。 */
    static void tickVisible() {
        if (PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof GroupSchedulingHomePage page)
            page.tick();
    }

    private void tick() {
        long now = System.nanoTime();
        if (diagnostic == null && connection == Minecraft.getInstance().getConnection())
            refreshDiagnostic();
        if (diagnostic != null && diagnostic.waiting() && diagnostic.expired()) {
            diagnostic.timeout();
            PhoneOverlay.requestRedraw();
        }
        if (sponsorDeadline != 0 && now - sponsorDeadline >= 0) {
            cancelSponsorRead();
            sponsorState = SponsorState.UNKNOWN;
            PhoneOverlay.requestRedraw();
        }
        if (sponsorRetryAt != 0 && now - sponsorRetryAt >= 0) {
            sponsorRetryAt = 0;
            readSponsor();
            PhoneOverlay.requestRedraw();
        }
    }

    /**
     * 只在本页可见时读取一次本群赞助状态。payment 客户端同时只能挂一个待处理请求，
     * 所以离开页面（含进入赞助子页）时取消接收，回到本页时再重新读取。
     */
    private void readSponsor() {
        cancelSponsorRead();
        if (!GroupDialoguePaymentClient.available(connection)
                || !GroupDialoguePaymentClient.secure(connection)) {
            sponsorState = SponsorState.UNKNOWN;
            return;
        }
        var request = new GroupDialoguePaymentPayloads.Request(UUID.randomUUID(), null,
                GroupDialoguePaymentClient.nextOperation(), group.id(),
                GroupDialoguePaymentPayloads.Action.READ, 0, 0, null);
        sponsorState = SponsorState.LOADING;
        sponsorReceiver = receipt -> {
            cancelSponsorRead();
            if (!request.exchange().equals(receipt.exchange())) return;
            if (receipt.result() == GroupDialoguePaymentPayloads.Result.OK) {
                var sponsor = receipt.sponsor();
                sponsorState = receipt.token() == null || sponsor == null ? SponsorState.OFF
                        : sponsor.own() && sponsor.version() == 0
                                ? (sponsor.enabled() ? SponsorState.LOCAL : SponsorState.MISSING)
                        : sponsor.paused() ? SponsorState.PAUSED
                        : sponsor.enabled() ? SponsorState.ON : SponsorState.OFF;
            } else {
                sponsorState = SponsorState.UNKNOWN;
                if (receipt.result() == GroupDialoguePaymentPayloads.Result.SLOW_DOWN) {
                    sponsorRetryAt = System.nanoTime() + GroupDialoguePaymentPage.READ_RETRY_DELAY;
                }
            }
            PhoneOverlay.requestRedraw();
        };
        if (GroupDialoguePaymentClient.send(connection, request, 0, sponsorReceiver)) {
            sponsorDeadline = System.nanoTime() + 8_000_000_000L;
        } else {
            cancelSponsorRead();
            sponsorState = SponsorState.UNKNOWN;
        }
    }

    private void cancelSponsorRead() {
        if (sponsorReceiver != null) GroupDialoguePaymentClient.cancel(sponsorReceiver);
        sponsorReceiver = null;
        sponsorDeadline = 0;
    }

    /** 赞助行右侧的当前状态；未知/读取中保持简短，不扩散成新的详情页。 */
    String sponsorValue() {
        return switch (sponsorState) {
            case LOCAL -> GroupChatPage.tr("scene.local");
            case MISSING -> GroupChatPage.tr("scene.key");
            case ON -> tr("payment.status_on");
            case PAUSED -> tr("payment.status_paused");
            case OFF -> tr("payment.status_off");
            case LOADING -> tr("payment.status_loading");
            case UNKNOWN -> tr("payment.status_unknown");
            case IDLE -> "";
        };
    }

    private SpaceSettingsLayout.Layout layout() {
        boolean connected = connection != null && connection == Minecraft.getInstance().getConnection()
                && connection.getConnection().isConnected();
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        boolean supported = GroupDiagnostics.supported(
                com.huhutalk.client.social.SocialSettingsClient.Session.current());
        if (connected && supported) {
            if (details) return detailsLayout();
            groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.nav(
                    GroupDiagnostics.tr("title"), () -> diagnostic == null ? GroupDiagnostics.tr("unavailable")
                            : diagnostic.summary(), this::showDetails)), List.of()));
        }
        else {
            groups.add(SpaceSettingsLayout.group("", List.of(SpaceSettingsLayout.control(
                    GroupDiagnostics.tr("title"), tr(connected ? "unsupported" : "disconnected"), null)
                    .enabled(false)), List.of()));
        }
        var tools = new ArrayList<SpaceSettingsLayout.Row>();
        tools.add(tool(GroupPlanPage.tr("title"), connected, supported,
                () -> PhoneOverlay.pushPage(new GroupPlanPage(group))));
        tools.add(tool(GroupBudgetPage.tr("group"), connected, supported,
                () -> PhoneOverlay.pushPage(new GroupBudgetPage(group))));
        groups.add(SpaceSettingsLayout.group("", tools, List.of()));
        for (Section section : sections) {
            var rows = new ArrayList<SpaceSettingsLayout.Row>();
            for (Entry entry : section.entries()) {
                if (connected && entry.open() != null) {
                    rows.add(entry.value() == null
                            ? SpaceSettingsLayout.nav(entryLabel(entry.key()), entry.open())
                            : SpaceSettingsLayout.nav(entryLabel(entry.key()), entry.value(), entry.open()));
                } else {
                    String help = !connected ? "disconnected"
                            : entry.disabledHelp() != null ? entry.disabledHelp() : "unsupported";
                    rows.add(SpaceSettingsLayout.control(entryLabel(entry.key()), tr(help), null).enabled(false));
                }
            }
            groups.add(SpaceSettingsLayout.group(tr(section.key()), rows, List.of()));
        }
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private SpaceSettingsLayout.Row tool(String label, boolean connected, boolean supported, Runnable open) {
        return connected && supported ? SpaceSettingsLayout.nav(label, open)
                : SpaceSettingsLayout.control(label, tr(connected ? "unsupported" : "disconnected"), null).enabled(false);
    }

    void openPayment() {
        var snapshot = diagnostic == null ? null : diagnostic.data();
        GroupPlanPage.openPayment(group, snapshot == null ? null : snapshot.funding());
    }

    @Override protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float tick) {
        SpaceSettingsLayout.render(g, font(), layout(), originX, originY, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || y < 0 || y >= contentViewHeight()) return false;
        for (var row : layout().rows()) {
            if (row.enabled() && row.action() != null && row.hit(x, y)) {
                row.action().run();
                return true;
            }
        }
        return false;
    }

    private void addEntry(List<SpaceSettingsLayout.Row> rows, String key) {
        for (var section : sections) for (var entry : section.entries()) {
            if (!entry.key().equals(key)) continue;
            if (entry.open() != null) rows.add(SpaceSettingsLayout.nav(entryLabel(key), entry.open()));
            else rows.add(SpaceSettingsLayout.control(entryLabel(key),
                    tr(entry.disabledHelp() == null ? "unsupported" : entry.disabledHelp()), null).enabled(false));
        }
    }

    private SpaceSettingsLayout.Layout detailsLayout() {
        var groups = new ArrayList<SpaceSettingsLayout.Group>();
        var rows = new ArrayList<SpaceSettingsLayout.Row>();
        var s = diagnostic == null ? null : diagnostic.data();
        if (s != null) {
            rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr(GroupDiagnostics.funding(s))));
            rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr("direct")));
            rows.add(SpaceSettingsLayout.text(GroupDiagnostics.tr(GroupDiagnostics.payment(s))));
            addEntry(rows, "payment");
            groups.add(SpaceSettingsLayout.group(GroupDiagnostics.tr("count", s.players()), rows, List.of()));
            rows = new ArrayList<>();
            rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr(GroupDiagnostics.replies(s))));
            addEntry(rows, "ordinary");
            rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr(GroupDiagnostics.opening(s))));
            if (s.seconds() > 0 && GroupDiagnostics.opening(s).equals("waiting"))
                rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr("seconds", s.seconds())));
            addEntry(rows, "opening");
            if (!s.worldBudget() || !s.events()) {
                if (!s.worldBudget() && !s.opening()) rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr("world")));
                if (!s.events() && (!s.opening() || !s.worldBudget()))
                    rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr("events")));
                rows.add(SpaceSettingsLayout.nav(GroupDiagnostics.tr("world_settings"),
                        () -> PhoneOverlay.pushPage(new SocialSettingsPage(SocialSettingsPage.Scope.WORLD))));
            }
            groups.add(SpaceSettingsLayout.group(GroupDiagnostics.tr("conditions"), rows, List.of()));
            rows = new ArrayList<>();
            rows.add(SpaceSettingsLayout.nav(GroupTracePage.tr("title"),
                    () -> PhoneOverlay.pushPage(new GroupTracePage(group.id(), group))));
            rows.add(SpaceSettingsLayout.nav(GroupRepairPage.tr("title"),
                    () -> PhoneOverlay.pushPage(new GroupRepairPage(group.id(), group, null))));
            rows.add(SpaceSettingsLayout.formButton(GroupDiagnostics.tr("explain"), this::explain, true));
        } else {
            rows.add(SpaceSettingsLayout.note(GroupDiagnostics.tr(diagnostic != null && diagnostic.waiting()
                    ? "loading" : "unavailable")));
        }
        rows.add(SpaceSettingsLayout.formButton(GroupDiagnostics.tr("refresh"), this::refreshDiagnostic, false)
                .enabled(diagnostic == null || !diagnostic.waiting()));
        groups.add(SpaceSettingsLayout.group("", rows, List.of()));
        return SpaceSettingsLayout.groupLayout(font(), width(), scrollOffset(), groups);
    }

    private void explain() {
        PhoneOverlay.pushPage(AskAiPage.forGroup(group, GroupDiagnostics.tr("question")));
    }

    private String entryLabel(String key) {
        if (key.equals("payment")
                && (sponsorState == SponsorState.LOCAL || sponsorState == SponsorState.MISSING))
            return GroupChatPage.tr("scene.model");
        return switch (key) {
            case "ordinary", "opening", "continuation" -> tr(key);
            default -> tr(key);
        };
    }

    private static String tr(String key) { return PhoneText.tr(PREFIX + key); }
}
