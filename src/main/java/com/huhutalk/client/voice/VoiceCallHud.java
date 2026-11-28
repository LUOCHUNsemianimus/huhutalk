package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.client.MaidCallClientHooks;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.anim.AnimEasing;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Phone-local call status and controls, sharing the message banner background. */
public final class VoiceCallHud {
    private static Object identity;
    private static long started;
    private static int visibleY;
    private VoiceCallHud() {}

    private static PlayerCallState player() {
        PlayerCallState s = PlayerCallClient.snapshot();
        return s != null && s.phase() != PlayerCallState.Phase.ENDED ? s : null;
    }
    private static boolean maid() { return MaidModPresence.isLoaded() && VoiceCallClient.snapshot().active(); }
    public static boolean hasCall() {
        boolean active = player() != null || PlayerCallClient.pending() != null
                && PlayerCallClient.pending().operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL || maid();
        if (!active) identity = null;
        return active;
    }
    public static void renderPhone(GuiGraphics g, int px, int py, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (!hasCall() || mc.player == null || mc.level == null || mc.options.hideGui) return;
        PlayerCallState s = player();
        var pending = PlayerCallClient.pending();
        boolean playerCall = s != null || pending != null && pending.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL;
        boolean recipient = s != null && s.recipient().uuid().equals(mc.player.getUUID());
        boolean incoming = recipient && s.phase() == PlayerCallState.Phase.RINGING;
        UUID peer = playerCall ? (s == null ? pending.subject() : recipient ? s.caller().uuid() : s.recipient().uuid()) : null;
        Object key = playerCall ? (s == null ? pending.requestId() : s.callId()) : VoiceCallClient.snapshot().maidId();
        if (!key.equals(identity)) { identity = key; started = System.nanoTime(); }
        float progress = HuhuTalkClientSettings.isUiAnimationEnabled() ? Math.min(1f, (System.nanoTime() - started) / 250_000_000f) : 1f;
        int margin = PhoneText.px(5), h = PhoneText.px(34), x = px + margin, w = Math.max(1, width - margin * 2);
        visibleY = margin - Math.round((1f - AnimEasing.easeOut(progress)) * (h + margin));
        int y = py + visibleY, inset = PhoneText.px(5), avatar = PhoneText.px(24), ax = x + inset, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        int fg = playerCall ? colors.playerText() : colors.maidText();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, playerCall ? colors.playerBubble() : colors.maidBubble());
        String name;
        if (playerCall) {
            PhoneImages.drawPlayerHead(g, peer, ax, ay, avatar);
            var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(peer);
            name = info == null ? peer.toString() : info.getProfile().getName();
        } else {
            var snap = VoiceCallClient.snapshot(); name = snap.displayName();
            var texture = MaidAvatarManager.getOrLoadTexture(snap.maidId());
            int[] size = texture == null ? null : MaidAvatarManager.getTextureSize(snap.maidId());
            if (texture != null && size != null) PhoneImages.draw(g, texture, ax, ay, avatar, avatar, size[0], size[1]);
            else g.fill(ax, ay, ax + avatar, ay + avatar, 0xFFB0BEC5);
        }
        int button = PhoneText.px(20), gap = PhoneText.px(3), right = x + w - inset;
        int bx = right - button, by = y + (h - button) / 2;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneText.px(5), colors.dangerBg());
        float scale = PhoneText.scale(0.75f);
        PhoneText.drawCenteredIn(g, mc.font, "×", bx, by, button, button, colors.dangerText(), scale);
        if (incoming) {
            bx -= button + gap;
            PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneText.px(5), colors.accent());
            PhoneText.drawCenteredIn(g, mc.font, "✓", bx, by, button, button, 0xFFFFFFFF, scale);
        }
        int tx = ax + avatar + inset, tw = Math.max(1, bx - gap - tx), line = Math.max(1, PhoneText.height(mc.font, scale));
        boolean video = playerCall ? (s == null ? pending.kind() : s.kind()) == PlayerCallState.Kind.VIDEO
                : MaidCallClientHooks.isConnectedVideoPage();
        String status = PhoneText.tr(video ? "gui.huhutalk.chat.tool_video_call" : "gui.huhutalk.maid_info.action.voice_call");
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name == null ? "" : name, tw, scale), tx, y + PhoneText.px(5), fg, scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, status, tw, scale), tx, y + PhoneText.px(6) + line, fg, scale);
        g.disableScissor();
    }
    public static boolean handleClick(double x, double y, int width, int button, int action) {
        if (!hasCall() || identity == null || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        int margin = PhoneText.px(5), h = PhoneText.px(34), size = PhoneText.px(20), gap = PhoneText.px(3);
        int buttonY = visibleY + (h - size) / 2;
        if (y < Math.max(0, buttonY) || y >= buttonY + size) return false;
        PlayerCallState s = player(); var mc = Minecraft.getInstance();
        boolean incoming = s != null && s.phase() == PlayerCallState.Phase.RINGING && mc.player != null && s.recipient().uuid().equals(mc.player.getUUID());
        int right = width - margin - PhoneText.px(5);
        if (x >= right - size && x < right) {
            if (action != GLFW.GLFW_PRESS) return true;
            if (s != null) { if (s.phase() == PlayerCallState.Phase.CONNECTED) PlayerCallClient.hangup(); else if (incoming) PlayerCallClient.reject(); else PlayerCallClient.cancel(); }
            else if (PlayerCallClient.pending() != null && PlayerCallClient.pending().operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL) PlayerCallClient.cancel();
            else if (maid()) VoiceCallClient.hangup();
            return true;
        }
        if (incoming && x >= right - size * 2 - gap && x < right - size - gap) {
            if (action == GLFW.GLFW_PRESS) PlayerIncomingCallUi.accept();
            return true;
        }
        return false;
    }
}
