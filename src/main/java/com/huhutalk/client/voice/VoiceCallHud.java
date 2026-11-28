package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.PhoneStatusBanner;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ThemeManager;
import com.huhutalk.common.voice.PlayerCallState;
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
        var local = Minecraft.getInstance().player;
        return s != null && local != null && s.phase() == PlayerCallState.Phase.RINGING
                && s.recipient().uuid().equals(local.getUUID()) ? s : null;
    }
    public static boolean hasIncomingCall() {
        if (player() != null) return true;
        identity = null;
        return false;
    }
    public static void renderPhone(GuiGraphics g, int px, int py, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (!hasIncomingCall() || mc.level == null || mc.options.hideGui) return;
        PlayerCallState s = player();
        UUID peer = s.caller().uuid();
        UUID key = s.callId();
        if (!key.equals(identity)) { identity = key; started = System.nanoTime(); }
        float progress = HuhuTalkClientSettings.isUiAnimationEnabled() ? Math.min(1f, (System.nanoTime() - started) / 250_000_000f) : 1f;
        int margin = PhoneText.px(5), h = PhoneText.px(34), x = px + margin, w = Math.max(1, width - margin * 2);
        visibleY = margin - Math.round((1f - AnimEasing.easeOut(progress)) * (h + margin));
        int y = py + visibleY, inset = PhoneText.px(5), avatar = PhoneText.px(24), ax = x + inset, ay = y + (h - avatar) / 2;
        var colors = ThemeManager.getActive();
        g.enableScissor(px, py, px + width, py + height);
        PhoneStatusBanner.render(g, x, y, w, h, colors);
        PhoneImages.drawPlayerHead(g, peer, ax, ay, avatar);
        var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(peer);
        String name = info == null ? peer.toString() : info.getProfile().getName();
        int button = PhoneText.px(20), gap = PhoneText.px(3), right = x + w - inset;
        int bx = right - button, by = y + (h - button) / 2;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneText.px(5), colors.dangerBg());
        float scale = PhoneText.scale(0.75f);
        PhoneText.drawCenteredIn(g, mc.font, "×", bx, by, button, button, colors.dangerText(), scale);
        bx -= button + gap;
        PhoneShapes.fillRoundedRect(g, bx, by, button, button, PhoneText.px(5), colors.accent());
        PhoneText.drawCenteredIn(g, mc.font, "✓", bx, by, button, button, 0xFFFFFFFF, scale);
        int tx = ax + avatar + inset, tw = Math.max(1, bx - gap - tx), line = Math.max(1, PhoneText.height(mc.font, scale));
        boolean video = s.kind() == PlayerCallState.Kind.VIDEO;
        String status = PhoneText.tr(video ? "gui.huhutalk.chat.tool_video_call" : "gui.huhutalk.maid_info.action.voice_call");
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, name == null ? "" : name, tw, scale), tx, y + PhoneText.px(5), colors.textPrimary(), scale);
        PhoneText.draw(g, mc.font, PhoneText.truncate(mc.font, status, tw, scale), tx, y + PhoneText.px(6) + line, colors.textSecondary(), scale);
        g.disableScissor();
    }
    public static boolean handleClick(double x, double y, int width, int button, int action) {
        if (!hasIncomingCall() || !player().callId().equals(identity) || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        int margin = PhoneText.px(5), h = PhoneText.px(34), size = PhoneText.px(20), gap = PhoneText.px(3);
        int buttonY = visibleY + (h - size) / 2;
        if (y < Math.max(0, buttonY) || y >= buttonY + size) return false;
        int right = width - margin - PhoneText.px(5);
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
}
