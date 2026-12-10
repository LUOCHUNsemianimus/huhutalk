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

    private enum SponsorState { IDLE, LOADING, ON, PAUSED, OFF, UNKNOWN }

    private final Group group;
    private final ClientPacketListener connection;
    private List<Section> sections = List.of();
    private Consumer<GroupDialoguePaymentPayloads.Receipt> sponsorReceiver;
    private SponsorState sponsorState = SponsorState.IDLE;
    private long sponsorDeadline;
    private long sponsorRetryAt;

    GroupSchedulingHomePage(Group group, ClientPacketListener connection) {
        this.group = group;
        this.connection = connection;
    }

    void sections(List<Section> sections) {
        this.sections = List.copyOf(sections);
    }

    @Override protected String title() { return PhoneText.tr(TITLE_KEY, group.name()); }
    @Override protected int pageBackground() { return colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }
    @Override protected double scrollSpeed() { return SettingsPage.SCROLL_SPEED; }
    @Override protected int contentHeight() { return layout().totalHeight(); }

    @Override public void onOpen() {
        readSponsor();
    }

    @Override public void onClose() {
        cancelSponsorRead();
        sponsorRetryAt = 0;
    }

    /** 由客户端 tick 调用：只处理本页可见期间的赞助状态读超时与重试。 */
    void tick() {
        long now = System.nanoTime();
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
        for (Section section : sections) {
            var rows = new ArrayList<SpaceSettingsLayout.Row>();
            for (Entry entry : section.entries()) {
                if (connected && entry.open() != null) {
                    rows.add(entry.value() == null
                            ? SpaceSettingsLayout.nav(tr(entry.key()), entry.open())
                            : SpaceSettingsLayout.nav(tr(entry.key()), entry.value(), entry.open()));
                } else {
                    String help = !connected ? "disconnected"
                            : entry.disabledHelp() != null ? entry.disabledHelp() : "unsupported";
                    rows.add(SpaceSettingsLayout.control(tr(entry.key()), tr(help), null).enabled(false));
                }
            }
            groups.add(SpaceSettingsLayout.group(tr(section.key()), rows, List.of()));
        }
        return SpaceSettingsLayout.layout(font(), width(), scrollOffset(), groups);
    }

    @Override protected void renderContent(GuiGraphics g, int originX, int originY, int w, int h, float tick) {
        SpaceSettingsLayout.render(g, font(), layout(), originX, originY, colors());
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (action != GLFW.GLFW_PRESS || button != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || y < 0 || y >= contentViewHeight()) return false;
        for (var row : layout().rows()) {
            if (row.action() != null && row.hit(x, y)) {
                row.action().run();
                return true;
            }
        }
        return false;
    }

    private static String tr(String key) { return PhoneText.tr(PREFIX + key); }
}
