package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.VideoCallPage;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Phone-local call status and controls, sharing the message banner background. */
public final class VoiceCallHud {
    private static Object identity;
    private static long started;
    private static int visibleY;
    private record ConnectedCall(String id, UUID player, String maid, boolean video) {}
    private record SuspendedCall(ConnectedCall call, IPhonePage page) {}
    private static SuspendedCall suspended;
    private static boolean suspendedRendered;
    private VoiceCallHud() {}

    private static PlayerCallState player() {
        PlayerCallState s = PlayerCallClient.snapshot();
        var local = Minecraft.getInstance().player;
        return s != null && local != null && s.phase() == PlayerCallState.Phase.RINGING
                && s.recipient().uuid().equals(local.getUUID()) ? s : null;
    }
    public static boolean hasIncomingCall() {
        if (player() != null) return true;
        identity = null;
        return false;
    }

    public static void onPageBack(IPhonePage leaving) {
        boolean video = leaving instanceof VideoCallPage;
        if (!video && !(leaving instanceof ChatPage)) return;
        ConnectedCall call = connectedCall(video);
        if (call == null || !matches(leaving, call)) return;
        if (!video && validSuspension() && suspended.call().video()) return;
        suspended = new SuspendedCall(call, leaving);
        suspendedRendered = false;
        PhoneOverlay.requestRedraw();
    }

    private static ConnectedCall connectedCall(boolean video) {
        var state = PlayerCallClient.snapshot();
        var local = Minecraft.getInstance().player;
        if (local == null) return null;
        if (state != null && state.phase() == PlayerCallState.Phase.CONNECTED
                && (state.kind() == PlayerCallState.Kind.VIDEO) == video) {
            UUID self = local.getUUID();
            if (state.caller().uuid().equals(self)) return new ConnectedCall(state.callId().toString(), state.recipient().uuid(), null, video);
            if (state.recipient().uuid().equals(self)) return new ConnectedCall(state.callId().toString(), state.caller().uuid(), null, video);
        }
        if (MaidModPresence.isLoaded()) {
            String id = VoiceCallClient.connectedCallId();
            if (id != null) return new ConnectedCall(id, null, VoiceCallClient.maidId(), video);
        }
        return null;
    }

    private static boolean matches(IPhonePage page, ConnectedCall call) {
        if (call.video() && page instanceof VideoCallPage video) {
            return call.player() == null ? !video.isPlayerCall() && video.callMaidId().equals(call.maid())
                    : video.matchesPlayer(call.player());
        }
        if (!call.video() && page instanceof ChatPage chat) {
            return call.player() == null ? chat.matchesMaid(call.maid()) : chat.matchesPlayer(call.player());
        }
        return false;
    }

    private static boolean validSuspension() {
        return suspended != null && suspended.call().equals(connectedCall(suspended.call().video()));
    }

    public static void reset() {
        identity = null;
        suspended = null;
        suspendedRendered = false;
    }

    public static void startBannerFrame() { suspendedRendered = false; }

    public static void renderSuspended(GuiGraphics g, int px, int py, int width, int height) {
        if (!validSuspension() || matches(PhoneOverlay.getCurrentPage(), suspended.call())) {
            suspended = null;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.options.hideGui) return;
        ConnectedCall call = suspended.call();
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height();
        int x = px + margin, y = py + margin, w = Math.max(1, width - margin * 2);
        int avatar = PhoneStatusBanner.avatar(), ax = x + margin, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, colors);
        String name;
        if (call.player() != null) {
            var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(call.player());
            name = info == null ? call.player().toString() : info.getProfile().getName();
            PhoneImages.drawPlayerHead(g, call.player(), ax, ay, avatar);
        } else {
            name = VoiceCallClient.displayName();
            PhoneStatusBanner.drawMaidAvatar(g, call.maid(), name, ax, ay, avatar, colors);
        }
        String label = PhoneText.tr(call.video() ? "gui.huhutalk.call.ongoing_video" : "gui.huhutalk.call.ongoing_voice");
        float scale = PhoneStatusBanner.textScale(0.70f);
        int tx = ax + avatar + margin, arrow = x + w - PhoneStatusBanner.px(10), tw = Math.max(0, arrow - tx - margin);
        int line = Math.max(1, PhoneText.height(mc.font, scale));
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, label, tw, scale), tx, y + PhoneStatusBanner.margin(), colors.textPrimary(), scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name, tw, scale), tx, y + PhoneStatusBanner.px(5) + line, colors.textSecondary(), scale);
        PhoneText.drawCenteredIn(g, mc.font, "›", arrow, y, PhoneStatusBanner.px(6), h, colors.textPrimary(), scale);
        g.disableScissor();
        suspendedRendered = true;
    }
    public static void renderPhone(GuiGraphics g, int px, int py, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (!hasIncomingCall() || mc.level == null || mc.options.hideGui) return;
        PlayerCallState s = player();
        UUID peer = s.caller().uuid();
        UUID key = s.callId();
        if (!key.equals(identity)) { identity = key; started = System.nanoTime(); }
        float progress = HuhuTalkClientSettings.isUiAnimationEnabled() ? Math.min(1f, (System.nanoTime() - started) / 250_000_000f) : 1f;
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height(), x = px + margin, w = Math.max(1, width - margin * 2);
        visibleY = margin - Math.round((1f - AnimEasing.easeOut(progress)) * (h + margin));
        int y = py + visibleY, inset = PhoneStatusBanner.margin(), avatar = PhoneStatusBanner.avatar(), ax = x + inset, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, colors);
        PhoneImages.drawPlayerHead(g, peer, ax, ay, avatar);
        var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(peer);
        String name = info == null ? peer.toString() : info.getProfile().getName();
        int button = PhoneStatusBanner.button(), gap = PhoneStatusBanner.gap(), right = x + w - inset;
        int bx = right - button, by = y + (h - button) / 2;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneStatusBanner.margin(), colors.dangerBg());
        float scale = PhoneStatusBanner.textScale(0.70f);
        PhoneText.drawCenteredIn(g, mc.font, "×", bx, by, button, button, colors.dangerText(), scale);
        bx -= button + gap;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneStatusBanner.margin(), colors.accent());
        PhoneText.drawCenteredIn(g, mc.font, "✓", bx, by, button, button, 0xFFFFFFFF, scale);
        int tx = ax + avatar + inset, tw = Math.max(1, bx - gap - tx), line = Math.max(1, PhoneText.height(mc.font, scale));
        boolean video = s.kind() == PlayerCallState.Kind.VIDEO;
        String status = PhoneText.tr(video ? "gui.huhutalk.chat.tool_video_call" : "gui.huhutalk.maid_info.action.voice_call");
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name == null ? "" : name, tw, scale), tx, y + PhoneStatusBanner.margin(), colors.textPrimary(), scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, status, tw, scale), tx, y + PhoneStatusBanner.px(5) + line, colors.textSecondary(), scale);
        g.disableScissor();
    }
    public static boolean handleClick(double x, double y, int width, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        if (!hasIncomingCall()) return handleSuspendedClick(x, y, width, action);
        if (!player().callId().equals(identity)) return false;
        int margin = PhoneStatusBanner.margin(), h = PhoneStatusBanner.height(), size = PhoneStatusBanner.button(), gap = PhoneStatusBanner.gap();
        int buttonY = visibleY + (h - size) / 2;
        if (y < Math.max(0, buttonY) || y >= buttonY + size) return false;
        int right = width - margin - PhoneStatusBanner.margin();
        if (x >= right - size && x < right) {
            if (action == GLFW.GLFW_PRESS) PlayerCallClient.reject();
            return true;
        }
        if (x >= right - size * 2 - gap && x < right - size - gap) {
            if (action == GLFW.GLFW_PRESS) PlayerIncomingCallUi.accept();
            return true;
        }
        return false;
    }

    private static boolean handleSuspendedClick(double x, double y, int width, int action) {
        int margin = PhoneStatusBanner.margin();
        if (!suspendedRendered || !validSuspension() || matches(PhoneOverlay.getCurrentPage(), suspended.call())
                || x < margin || x >= width - margin || y < margin || y >= margin + PhoneStatusBanner.height()) return false;
        if (action == GLFW.GLFW_PRESS) {
            IPhonePage page = suspended.page();
            suspended = null;
            suspendedRendered = false;
            if (page instanceof ChatPage chat) chat.showCallTools();
            PhoneOverlay.pushPage(page);
            PhoneOverlay.requestRedraw();
        }
        return true;
    }
}
