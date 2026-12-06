package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.GroupChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.lwjgl.glfw.GLFW;

/** Phone-local call status and controls, sharing the message banner background. */
public final class VoiceCallHud {
    private static final BannerAnimation realBanner = new BannerAnimation();
    private static final BannerAnimation demoBanner = new BannerAnimation();
    private static Object renderedIncoming;

    private static final class BannerAnimation {
        Object identity;
        long started;
        int y;
    }
    private record ConnectedCall(String id, UUID player, String maid, boolean video, UUID group) {}
    private record SuspendedCall(ConnectedCall call, IPhonePage page) {}
    private static SuspendedCall suspended;
    private static boolean suspendedRendered;
    private static ScreenRectangle suspendedBounds;
    private static IPhonePage suspendedRenderPage;

    private static void clearSuspendedBounds() {
        suspendedRendered = false;
        suspendedBounds = null;
        suspendedRenderPage = null;
    }

    private static void recordSuspendedBounds(ScreenRectangle bounds, IPhonePage page) {
        suspendedBounds = bounds;
        suspendedRenderPage = page;
        suspendedRendered = true;
    }
    private VoiceCallHud() {}

    public static boolean hasIncomingCall() {
        if (PlayerIncomingCallUi.bubble() != null) return true;
        realBanner.identity = null;
        return PhoneOverlay.demoIncomingBanner() != null;
    }

    public static void onPageBack(IPhonePage leaving) {
        if (leaving instanceof VideoCallPage page && page.isDemoCall()) return;
        boolean video = leaving instanceof VideoCallPage page && !page.isVoiceCall();
        if (!(leaving instanceof VideoCallPage) && !(leaving instanceof ChatPage)) return;
        ConnectedCall call = leaving instanceof VideoCallPage page && page.isGroupCall()
                ? connectedGroupCall() : connectedCall(video);
        if (call == null || !matches(leaving, call)) return;
        if (!video && validSuspension() && suspended.call().video()) return;
        suspended = new SuspendedCall(call, leaving);
        clearSuspendedBounds();
        PhoneOverlay.requestRedraw();
    }

    static void suspendVideo(VideoCallPage page) {
        onPageBack(page);
    }

    private static ConnectedCall connectedGroupCall() {
        var state = GroupVideoClient.activeSession();
        return state == null ? null : new ConnectedCall(state.call().toString(), null, null, !GroupVideoClient.isVoice(state), state.group());
    }

    public static CallEndSnapshot.Session matchingGroupSession(VideoCallPage page) {
        var call = connectedGroupCall();
        return call != null && matches(page, call)
                ? CallEndSnapshot.Session.group(call.group(), UUID.fromString(call.id())) : null;
    }

    private static ConnectedCall connectedCall(boolean video) {
        var state = PlayerCallClient.snapshot();
        var local = Minecraft.getInstance().player;
        if (local == null) return null;
        if (state != null && state.phase() == PlayerCallState.Phase.CONNECTED
                && (state.kind() == PlayerCallState.Kind.VIDEO) == video) {
            UUID self = local.getUUID();
            if (state.caller().uuid().equals(self)) return new ConnectedCall(state.callId().toString(), state.recipient().uuid(), null, video, null);
            if (state.recipient().uuid().equals(self)) return new ConnectedCall(state.callId().toString(), state.caller().uuid(), null, video, null);
        }
        if (MaidModPresence.isLoaded()) {
            String id = VoiceCallClient.connectedCallId();
            if (id != null) return new ConnectedCall(id, null, VoiceCallClient.maidId(), video, null);
        }
        return null;
    }

    private static boolean matches(IPhonePage page, ConnectedCall call) {
        if (page instanceof VideoCallPage video && call.video() != video.isVoiceCall()) {
            if (call.group() != null) return video.matchesGroup(call.group());
            if (video.isGroupCall()) return false;
            return call.player() == null ? !video.isPlayerCall() && video.callMaidId().equals(call.maid())
                    : video.matchesPlayer(call.player());
        }
        if (!call.video() && page instanceof ChatPage chat) {
            return call.player() == null ? chat.matchesMaid(call.maid()) : chat.matchesPlayer(call.player());
        }
        return false;
    }

    private static boolean validSuspension() {
        if (suspended == null) return false;
        ConnectedCall call = suspended.call();
        return call.equals(call.group() == null ? connectedCall(call.video()) : connectedGroupCall());
    }

    public static void reset() {
        realBanner.identity = null;
        renderedIncoming = null;
        suspended = null;
        clearSuspendedBounds();
    }

    public static void startBannerFrame() {
        clearSuspendedBounds();
        renderedIncoming = null;
    }

    public static void clearDemoBanner() {
        if (renderedIncoming instanceof DemoCallOverlay) renderedIncoming = null;
        demoBanner.identity = null;
    }

    public static void renderSuspended(GuiGraphics g, int px, int py, int width, int height) {
        clearSuspendedBounds();
        IPhonePage page = PhoneOverlay.getCurrentPage();
        if (!validSuspension() || matches(page, suspended.call())) {
            suspended = null;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.options.hideGui) return;
        ConnectedCall call = suspended.call();
        if (call.group() != null && page instanceof GroupChatPage groupPage && !groupPage.isDemo()) {
            renderGroupResume(g, px, py, width, height, page, call);
            return;
        }
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height();
        int x = px + margin, y = py + margin, w = Math.max(1, width - margin * 2);
        int avatar = PhoneStatusBanner.avatar(), ax = x + margin, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, colors);
        String name;
        if (call.group() != null) {
            name = GroupVideoClient.activeSession().name();
        } else if (call.player() != null) {
            var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(call.player());
            name = info == null ? call.player().toString() : info.getProfile().getName();
            PhoneImages.drawPlayerHead(g, call.player(), ax, ay, avatar);
        } else {
            name = VoiceCallClient.displayName();
            PhoneStatusBanner.drawMaidAvatar(g, call.maid(), name, ax, ay, avatar, colors);
        }
        String label = PhoneText.tr(call.group() != null ? "gui.huhutalk.group_video.resume"
                : call.video() ? "gui.huhutalk.call.ongoing_video" : "gui.huhutalk.call.ongoing_voice");
        float scale = PhoneStatusBanner.textScale(0.70f);
        int tx = call.group() == null ? ax + avatar + margin : ax, arrow = x + w - PhoneStatusBanner.px(10), tw = Math.max(0, arrow - tx - margin);
        int line = Math.max(1, PhoneText.height(mc.font, scale));
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, label, tw, scale), tx, y + PhoneStatusBanner.margin(), colors.textPrimary(), scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name, tw, scale), tx, y + PhoneStatusBanner.px(5) + line, colors.textSecondary(), scale);
        PhoneText.drawCenteredIn(g, mc.font, "›", arrow, y, PhoneStatusBanner.px(6), h, colors.textPrimary(), scale);
        g.disableScissor();
        recordSuspendedBounds(new ScreenRectangle(x - px, y - py, w, h), page);
    }

    private static void renderGroupResume(GuiGraphics g, int px, int py, int width, int height,
                                          IPhonePage page, ConnectedCall call) {
        var font = Minecraft.getInstance().font;
        var colors = ThemeManager.getActive();
        float scale = PhoneStatusBanner.textScale(0.70f);
        int statusHeight = Math.min(height, PhoneOverlay.getStatusBarHeight());
        int padding = PhoneText.px(3);
        String glyph = call.video() ? "📹" : "☎";
        String label = glyph + " " + PhoneText.tr("gui.huhutalk.group_video.resume");
        int minWidth = Math.max(PhoneText.px(16), PhoneText.width(font, glyph, scale) + 2 * padding);

        // Leave the clock and right-hand indicators room on the normal status bar.
        int left = 14 + PhoneText.width(font, "00:00", PhoneText.scale(0.75f)) + padding;
        int right = width - Math.max(14, PhoneText.px(56));
        if (right - left < minWidth) {
            // Compact phone widths still reserve the rightmost 14 logical pixels for close.
            right = width - 14;
            left = Math.max(padding, (right - minWidth) / 2);
            label = glyph;
        } else if (PhoneText.width(font, label, scale) + 2 * padding > right - left) {
            label = glyph;
        }
        int w = Math.min(right - left, Math.max(minWidth, PhoneText.width(font, label, scale) + 2 * padding));
        if (w <= 0 || statusHeight <= 0) return;
        var bounds = new ScreenRectangle(left + (right - left - w) / 2, 0, w, statusHeight);
        int x = px + bounds.left(), y = py + bounds.top();
        g.enableScissor(x, y, x + bounds.width(), y + bounds.height());
        PhoneShapes.fillRoundedRect(g, x, y, bounds.width(), bounds.height(), padding, colors.accent());
        float fit = Math.min(scale, Math.min((float) bounds.width() / Math.max(1, font.width(label)),
                (float) bounds.height() / font.lineHeight));
        PhoneText.drawCenteredIn(g, font, label, x, y, bounds.width(), bounds.height(), 0xFFFFFFFF, fit);
        g.disableScissor();
        recordSuspendedBounds(bounds, page);
    }

    public static void renderPhone(GuiGraphics g, int px, int py, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        var call = PlayerIncomingCallUi.bubble();
        if (mc.level == null || mc.options.hideGui) return;
        if (call != null) {
            String status = PhoneText.tr(call.video() ? "gui.huhutalk.chat.tool_video_call" : "gui.huhutalk.maid_info.action.voice_call");
            renderIncoming(g, px, py, width, height, call.id(), realBanner, call.name(true), status, call::drawAvatar);
        } else {
            var demo = PhoneOverlay.demoIncomingBanner();
            if (demo != null) renderIncoming(g, px, py, width, height, demo, demoBanner, demo.name(), demo.detail(), demo.avatar());
        }
    }

    private static void renderIncoming(GuiGraphics g, int px, int py, int width, int height,
                                       Object key, BannerAnimation banner, String name, String status,
                                       DemoCallOverlay.Avatar drawAvatar) {
        Minecraft mc = Minecraft.getInstance();
        if (!key.equals(banner.identity)) {
            banner.identity = key;
            banner.started = System.nanoTime();
        }
        renderedIncoming = key;
        float progress = HuhuTalkClientSettings.isUiAnimationEnabled() ? Math.min(1f, (System.nanoTime() - banner.started) / 250_000_000f) : 1f;
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height(), x = px + margin, w = Math.max(1, width - margin * 2);
        banner.y = margin - Math.round((1f - AnimEasing.easeOut(progress)) * (h + margin));
        int y = py + banner.y, inset = PhoneStatusBanner.margin(), avatar = PhoneStatusBanner.avatar(), ax = x + inset, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, colors);
        drawAvatar.draw(g, ax, ay, avatar);
        int button = PhoneStatusBanner.button(), gap = PhoneStatusBanner.gap(), right = x + w - inset;
        int bx = right - button, by = y + (h - button) / 2;
        float scale = PhoneStatusBanner.textScale(0.70f);
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, button / 2, CallIcon.HANGUP_BACKGROUND);
        CallIcon.HANGUP.drawCentered(g, bx, by, button, button, Math.max(1, button * 4 / 5));
        bx -= button + gap;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, button / 2, CallIcon.ANSWER_BACKGROUND);
        CallIcon.ANSWER.drawCentered(g, bx, by, button, button, Math.max(1, button * 4 / 5));
        int tx = ax + avatar + inset, tw = Math.max(1, bx - gap - tx), line = Math.max(1, PhoneText.height(mc.font, scale));
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name == null ? "" : name, tw, scale), tx, y + PhoneStatusBanner.margin(), colors.textPrimary(), scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, status, tw, scale), tx, y + PhoneStatusBanner.px(5) + line, colors.textSecondary(), scale);
        g.disableScissor();
    }
    public static boolean handleClick(double x, double y, int width, int button, int action) {
        return handleClick(x, y, width, button, action, true);
    }

    public static boolean handleClick(double x, double y, int width, int button, int action, boolean allowSuspended) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || PlayerIncomingCallUi.fullscreen() != null) return false;
        var call = PlayerIncomingCallUi.bubble();
        if (call != null) {
            return call.id().equals(renderedIncoming) && clickIncoming(x, y, width, action, realBanner,
                    PlayerIncomingCallUi::accept, PlayerIncomingCallUi::reject);
        }
        return allowSuspended && renderedIncoming == null && PhoneOverlay.demoIncomingBanner() == null
                && handleSuspendedClick(x, y, action);
    }

    public static boolean hasRenderedDemoBanner() {
        var demo = PhoneOverlay.demoIncomingBanner();
        return demo != null && demo == renderedIncoming;
    }

    public static boolean handleDemoClick(double x, double y, int width, int button, int action) {
        var demo = PhoneOverlay.demoIncomingBanner();
        return button == GLFW.GLFW_MOUSE_BUTTON_LEFT && demo != null && demo == renderedIncoming
                && clickIncoming(x, y, width, action, demoBanner, demo.accept(), demo.reject());
    }

    private static boolean clickIncoming(double x, double y, int width, int action, BannerAnimation banner,
                                         Runnable accept, Runnable reject) {
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height(), size = PhoneStatusBanner.button(), gap = PhoneStatusBanner.gap();
        int buttonY = banner.y + (h - size) / 2;
        if (y < Math.max(0, buttonY) || y >= buttonY + size) return false;
        int right = width - margin - PhoneStatusBanner.margin();
        if (x >= right - size && x < right) {
            if (action == GLFW.GLFW_PRESS) reject.run();
            return true;
        }
        if (x >= right - size * 2 - gap && x < right - size - gap) {
            if (action == GLFW.GLFW_PRESS) accept.run();
            return true;
        }
        return false;
    }

    private static boolean handleSuspendedClick(double x, double y, int action) {
        var bounds = suspendedBounds;
        if (bounds == null || suspendedRenderPage != PhoneOverlay.getCurrentPage() || !validSuspension()
                || matches(suspendedRenderPage, suspended.call())
                || x < bounds.left() || x >= bounds.right() || y < bounds.top() || y >= bounds.bottom()) return false;
        if (action == GLFW.GLFW_PRESS) {
            IPhonePage page = suspended.page();
            suspended = null;
            clearSuspendedBounds();
            if (page instanceof ChatPage chat) chat.showCallTools();
            if (PhoneOverlay.getCurrentPage() != page) PhoneOverlay.pushPage(page);
            PhoneOverlay.requestRedraw();
        }
        return true;
    }
}
