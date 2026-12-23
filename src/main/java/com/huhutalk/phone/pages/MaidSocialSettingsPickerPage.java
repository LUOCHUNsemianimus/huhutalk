package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidListCache;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.network.C2SRequestMaidListPacket;
import com.huhutalk.network.S2CMaidListPacket;
import com.huhutalk.network.S2CMaidListPacket.MaidDisplayInfo;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
final class MaidSocialSettingsPickerPage extends PhonePage {
    static final String TITLE_KEY = "gui.huhutalk.social.maid_picker_title";
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(10);

    private enum ReadState { UNAVAILABLE, LOADING, READY }

    private Session session;
    private ReadState readState = ReadState.UNAVAILABLE;
    private long requestStarted;
    private List<MaidDisplayInfo> source;
    private List<MaidDisplayInfo> maids = List.of();

    @Override protected String title() { return PhoneText.tr(TITLE_KEY); }

    @Override protected int pageBackground() { return ChatPage.modern() ? ModernProfile.background() : colors().pageBgList(); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override public void onOpen() {
        if (session == null) session = Session.current();
        clearList();
        setScrollOffset(0);
        var connection = session.connection();
        boolean supported = current() && MaidModPresence.isLoaded()
                && NetworkRegistry.hasChannel(connection, C2SRequestMaidListPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CMaidListPacket.TYPE.id());
        if (!supported) return;

        source = MaidListCache.getList();
        requestStarted = System.nanoTime();
        readState = ReadState.LOADING;
        try {
            PacketDistributor.sendToServer(new C2SRequestMaidListPacket());
        } catch (RuntimeException error) {
            HuhuTalk.LOGGER.warn("Failed to request the maid list for social settings", error);
            clearList();
        }
    }

    @Override public void onClose() {
        clearList();
    }

    private void clearList() {
        readState = ReadState.UNAVAILABLE;
        source = null;
        maids = List.of();
    }

    private boolean current() {
        return session != null && session.equals(Session.current()) && session.level() != null
                && session.player() != null && session.connection() != null
                && session.connection().getConnection().isConnected();
    }

    @SubscribeEvent
    public static void clientTick(ClientTickEvent.Post event) {
        if (PhoneOverlay.isVisible() && PhoneOverlay.getCurrentPage() instanceof MaidSocialSettingsPickerPage page) {
            page.updateList();
        }
    }

    private void updateList() {
        if (readState == ReadState.UNAVAILABLE) return;
        if (!current() || (readState == ReadState.LOADING && System.nanoTime() - requestStarted >= TIMEOUT)) {
            clearList();
            PhoneScreenTarget.markDirty();
            return;
        }
        var latest = MaidListCache.getList();
        if (latest != source) {
            source = latest;
            maids = latest.stream().filter(maid -> !maid.stableId().isBlank())
                    .sorted(Comparator.comparing(MaidDisplayInfo::name).thenComparing(MaidDisplayInfo::stableId))
                    .toList();
            readState = ReadState.READY;
            PhoneScreenTarget.markDirty();
        }
    }

    private int rowHeight() { return PhoneText.px(24); }

    @Override protected int contentHeight() { return maids.size() * rowHeight(); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        int pad = PhoneText.px(6);
        if (!current() || maids.isEmpty()) {
            String key = current() ? switch (readState) {
                case LOADING -> "loading";
                case READY -> "maid_picker_empty";
                case UNAVAILABLE -> "unavailable";
            } : "unavailable";
            var message = Component.translatable("gui.huhutalk.social." + key);
            int lineY = y + pad;
            for (var line : font().split(message, Math.max(1, (int) ((w - 2 * pad) / topBarTextScale())))) {
                PhoneText.draw(g, font(), line, x + pad, lineY, colors().textSecondary(), topBarTextScale());
                lineY += topBarLineHeight();
            }
            return;
        }
        for (int i = 0; i < maids.size(); i++) {
            int top = scrollY(i * rowHeight());
            if (top + rowHeight() <= 0 || top >= h) continue;
            if (ChatPage.modern()) ModernProfile.card(g, x + pad, y + top, w - 2 * pad, rowHeight() - 2);
            else PhoneShapes.fillRoundedRect(g, x + pad, y + top, w - 2 * pad, rowHeight() - 2, pad, colors().cardBg());
            int arrow = ChatPage.modern() ? PhoneText.px(12) : 0;
            PhoneText.drawLeftIn(g, font(), maids.get(i).name(), x + pad, y + top, w - 2 * pad - arrow,
                    rowHeight(), pad, colors().textPrimary(), topBarTextScale());
            if (ChatPage.modern()) PhoneText.draw(g, font(), "›", x + w - 2 * pad - PhoneText.px(4),
                    y + top + (rowHeight() - topBarLineHeight()) / 2, ModernInbox.rose(), topBarTextScale());
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (readState != ReadState.READY || !current() || source != MaidListCache.getList()
                || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || y < 0 || y >= contentViewHeight()) return false;
        int pad = PhoneText.px(6);
        for (int i = 0; i < maids.size(); i++) {
            if (hit(pad, scrollY(i * rowHeight()), width() - 2 * pad, rowHeight() - 2, x, y)) {
                var maid = maids.get(i);
                PhoneOverlay.pushPage(new SocialSettingsPage(maid.stableId(), maid.name()));
                return true;
            }
        }
        return false;
    }
}
