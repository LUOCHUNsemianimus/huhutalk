package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.common.voice.PlayerCallState;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Player call status and remote video view. */
public final class PlayerCallPage extends PhonePage {
    private final UUID peer;
    private final String name;
    private final PlayerCallState.Kind requestedKind;
    public PlayerCallPage(UUID peer, String name, PlayerCallState.Kind kind) {
        this.peer = peer; this.name = name; this.requestedKind = kind;
    }
    @Override protected String title() { return name; }
    private PlayerCallState ownState() {
        PlayerCallState s = PlayerCallClient.snapshot();
        return s != null && (s.caller().uuid().equals(peer) || s.recipient().uuid().equals(peer)) ? s : null;
    }
    private String status(PlayerCallState s) {
        var pending = PlayerCallClient.pending();
        if (pending != null) return pending.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL
                ? "dialing" : "pending";
        if (PlayerCallClient.timedOut()) return "timeout";
        if (PlayerCallClient.lastCode() != null && PlayerCallClient.lastCode() != com.huhutalk.core.voice.PlayerCallSessions.Code.OK)
            return "error." + PlayerCallClient.lastCode().name().toLowerCase(Locale.ROOT);
        if (s == null) return PlayerCallClient.available() ? "unavailable" : "unsupported";
        if (s.phase() == PlayerCallState.Phase.RINGING) return "ringing";
        if (s.phase() == PlayerCallState.Phase.CONNECTED) return "connected";
        return s.endReason().name().toLowerCase(Locale.ROOT);
    }
    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        PlayerCallState s = ownState();
        PlayerCallState.Kind kind = s == null ? requestedKind : s.kind();
        int panelH = Math.max(20, h - 55);
        g.fill(x + 5, y + 5, x + w - 5, y + panelH, 0xFF111116);
        float scale = PhoneText.scale(0.8f);
        PhoneText.drawCenteredIn(g, font(), PhoneText.tr(kind == PlayerCallState.Kind.VOICE ? "gui.huhutalk.player_call.voice" : "gui.huhutalk.player_call.video"), x + 5, y + 10, w - 10, 18, colors().topBarText(), scale);
        boolean connected = s != null && s.phase() == PlayerCallState.Phase.CONNECTED;
        var video = connected && kind == PlayerCallState.Kind.VIDEO ? PlayerCallRemoteVideoTexture.location(s.callId()) : null;
        if (video != null) {
            int tw = PlayerCallRemoteVideoTexture.width(), th = PlayerCallRemoteVideoTexture.height();
            int availableW = Math.max(1, w - 12), availableH = Math.max(1, panelH - 29);
            double fit = Math.min((double) availableW / tw, (double) availableH / th);
            int dw = Math.max(1, (int) (tw * fit)), dh = Math.max(1, (int) (th * fit));
            g.blit(video, x + (w - dw) / 2, y + 25 + (availableH - dh) / 2, dw, dh, 0f, 0f, tw, th, tw, th);
        } else {
            String message = connected && kind == PlayerCallState.Kind.VIDEO
                    ? (PlayerCallMediaClient.available() ? "waiting_video" : "unsupported") : status(s);
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.player_call." + message), w - 14, scale), x + 5, y + panelH / 2, w - 10, 18, colors().topBarText(), scale);
        }
        if (connected && kind == PlayerCallState.Kind.VOICE) {
            String mute = PlayerCallMediaClient.isMuted() ? "unmute" : "mute";
            PhoneText.drawCenteredIn(g, font(), PhoneText.tr("gui.huhutalk.player_call." + mute), x + 8, y + panelH - 24, w - 16, 20, colors().topBarText(), scale);
        }
        if (connected && kind == PlayerCallState.Kind.VIDEO && PlayerCallMediaClient.available()) {
            String facing = PlayerCallVideoCapture.isRear() ? "camera_rear" : "camera_front";
            int leftWidth = w / 2 - 10, rightX = w / 2 + 2, rightWidth = w - 8 - rightX;
            PhoneShapes.fillRoundedRect(g, x + 8, y + panelH - 24, Math.max(1, leftWidth), 20, 5, colors().dangerBg());
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.player_call." + facing), leftWidth, scale), x + 8, y + panelH - 24, leftWidth, 20, colors().dangerText(), scale);
            String mute = PlayerCallMediaClient.isMuted() ? "unmute" : "mute";
            PhoneShapes.fillRoundedRect(g, x + rightX, y + panelH - 24, Math.max(1, rightWidth), 20, 5, colors().dangerBg());
            PhoneText.drawCenteredIn(g, font(), PhoneText.truncate(font(), PhoneText.tr("gui.huhutalk.player_call." + mute), rightWidth, scale), x + rightX, y + panelH - 24, rightWidth, 20, colors().dangerText(), scale);
        }
        if (canEnd(s)) {
            PhoneShapes.fillRoundedRect(g, x + 8, y + h - 40, Math.max(1, w - 16), 24, 6, colors().dangerBg());
            PhoneText.drawCenteredIn(g, font(), PhoneText.tr("gui.huhutalk.player_call.hangup"), x + 8, y + h - 40, w - 16, 24, colors().dangerText(), scale);
        }
    }
    private boolean canEnd(PlayerCallState s) {
        var p = PlayerCallClient.pending();
        if (p != null) return p.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL && p.subject().equals(peer);
        if (s == null || s.phase() == PlayerCallState.Phase.ENDED) return false;
        return s.phase() == PlayerCallState.Phase.CONNECTED || Minecraft.getInstance().player != null
                && s.caller().uuid().equals(Minecraft.getInstance().player.getUUID());
    }
    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        PlayerCallState s = ownState();
        int h = contentViewHeight();
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS && s != null
                && s.phase() == PlayerCallState.Phase.CONNECTED && s.kind() == PlayerCallState.Kind.VIDEO
                && PlayerCallMediaClient.available()
                && x >= 8 && x < width() / 2 - 2 && y >= Math.max(20, h - 55) - 24 && y < Math.max(20, h - 55) - 4) {
            PlayerCallVideoCapture.toggleFacing();
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS && s != null
                && s.phase() == PlayerCallState.Phase.CONNECTED
                && (s.kind() == PlayerCallState.Kind.VOICE && x >= 8 && x < width() - 8
                    || s.kind() == PlayerCallState.Kind.VIDEO && PlayerCallMediaClient.available() && x >= width() / 2 + 2 && x < width() - 8)
                && y >= Math.max(20, h - 55) - 24 && y < Math.max(20, h - 55) - 4) {
            PlayerCallMediaClient.setMuted(!PlayerCallMediaClient.isMuted());
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS && x >= 8 && x < width() - 8 && y >= h - 40 && y < h - 16 && canEnd(s)) {
            if (s != null && s.phase() == PlayerCallState.Phase.CONNECTED) PlayerCallClient.hangup();
            else PlayerCallClient.cancel();
            return true;
        }
        return false;
    }
}
