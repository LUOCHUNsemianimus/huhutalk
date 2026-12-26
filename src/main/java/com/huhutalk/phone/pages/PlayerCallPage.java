package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public final class PlayerCallPage extends PhonePage {
    private static final String PREFIX = "gui.huhutalk.player_call.";
    private static UUID announced;
    private static UUID opened;

    private enum Action {
        DIAL("voice"), DIAL_VIDEO("video"), ACCEPT("incoming.accept"), DECLINE("incoming.reject"),
        END("hangup"), CANCEL("cancel"), MUTE("mute"), UNMUTE("unmute"),
        SPEAKER_OFF("speaker_off"), SPEAKER_ON("speaker_on"), CAMERA("switch_camera");

        private final String key;

        Action(String key) {
            this.key = key;
        }
    }

    private final UUID peer;
    private final String peerName;
    private long shownSecond = -1;

    public PlayerCallPage(UUID peer, String peerName) {
        this.peer = peer;
        this.peerName = peerName;
    }

    void dialFromChat(boolean video) {
        Action target = video ? Action.DIAL_VIDEO : Action.DIAL;
        if ((!ChatPage.modern() || VideoCallControls.hasServerChannel()) && actions(call()).contains(target))
            PlayerCallClient.dial(peer, video ? PlayerCallState.Kind.VIDEO : PlayerCallState.Kind.VOICE);
    }

    public static void tick() {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;
        var state = PlayerCallClient.snapshot();
        if (state != null && state.phase() == PlayerCallState.Phase.RINGING
                && state.recipient().uuid().equals(mc.player.getUUID())) {
            UUID caller = state.caller().uuid();
            var info = mc.getConnection().getPlayerInfo(caller);
            String name = info == null ? caller.toString() : info.getProfile().getName();
            if (!state.callId().equals(announced)) {
                announced = state.callId();
                mc.player.displayClientMessage(Component.translatable(PREFIX
                        + (state.kind() == PlayerCallState.Kind.VIDEO ? "incoming.video_notice" : "incoming.notice"), name), true);
            }
            if (PhoneOverlay.isVisible() && !PhoneOverlay.isCameraMode() && mc.screen == null
                    && !state.callId().equals(opened)) {
                opened = state.callId();
                if (!(PhoneOverlay.getCurrentPage() instanceof PlayerCallPage page && page.peer.equals(caller))) {
                    PhoneOverlay.pushPage(new PlayerCallPage(caller, name));
                }
            }
        }
        if (PhoneOverlay.getCurrentPage() instanceof PlayerCallPage page) {
            long seconds = PlayerCallClient.elapsedMillis() / 1000;
            if (seconds != page.shownSecond) {
                page.shownSecond = seconds;
                PhoneOverlay.requestRedraw();
            }
        }
    }

    public static void resetIncoming() {
        announced = null;
        opened = null;
    }

    private static String text(String key) {
        return PhoneText.tr(PREFIX + key);
    }

    @Override protected String title() {
        var call = call();
        var pending = PlayerCallClient.pending();
        boolean video = call != null && call.kind() == PlayerCallState.Kind.VIDEO
                || pending != null && pending.subject().equals(peer) && pending.kind() == PlayerCallState.Kind.VIDEO;
        return text(video ? "video" : "title");
    }

    private PlayerCallState call() {
        var state = PlayerCallClient.snapshot();
        return state != null && (state.caller().uuid().equals(peer) || state.recipient().uuid().equals(peer)) ? state : null;
    }

    private List<Action> actions(PlayerCallState call) {
        var pending = PlayerCallClient.pending();
        if (pending != null) {
            return pending.operation() == com.huhutalk.network.C2SPlayerCallPacket.Operation.DIAL
                    && pending.subject().equals(peer) ? List.of(Action.CANCEL) : List.of();
        }
        if (call == null || call.phase() == PlayerCallState.Phase.ENDED) {
            var active = PlayerCallClient.snapshot();
            return PlayerCallClient.available() && (active == null || active.phase() == PlayerCallState.Phase.ENDED)
                    ? List.of(Action.DIAL, Action.DIAL_VIDEO) : List.of();
        }
        return switch (call.phase()) {
            case RINGING -> call.caller().uuid().equals(peer) ? List.of(Action.ACCEPT, Action.DECLINE) : List.of(Action.CANCEL);
            case CONNECTED -> {
                Action mic = PlayerCallMediaClient.isMuted() ? Action.UNMUTE : Action.MUTE;
                Action speaker = PlayerCallMediaClient.isPlaybackMuted() ? Action.SPEAKER_ON : Action.SPEAKER_OFF;
                yield call.kind() == PlayerCallState.Kind.VIDEO
                        ? List.of(mic, speaker, Action.CAMERA, Action.END)
                        : List.of(mic, Action.END);
            }
            case ENDED -> List.of();
        };
    }

    private String status(PlayerCallState call) {
        if (ChatPage.modern() && !VideoCallControls.hasServerChannel()) return text("server_unsupported");
        if (PlayerCallClient.pending() != null) return text("pending");
        if (PlayerCallClient.timedOut()) return text("timeout");
        var code = PlayerCallClient.lastCode();
        if (code != null && code != com.huhutalk.core.voice.PlayerCallSessions.Code.OK) {
            return text("error." + code.name().toLowerCase(Locale.ROOT));
        }
        if (call == null) return PlayerCallClient.available() ? "" : text("unsupported");
        return switch (call.phase()) {
            case RINGING -> text(call.caller().uuid().equals(peer) ? "incoming.title" : "ringing");
            case CONNECTED -> String.format(Locale.ROOT, "%d:%02d", Math.max(0, shownSecond) / 60, Math.max(0, shownSecond) % 60);
            case ENDED -> text(call.endReason().name().toLowerCase(Locale.ROOT));
        };
    }

    private static int rowHeight() { return PhoneText.px(26); }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int w, int h, float partialTick) {
        var call = call();
        float scale = PhoneText.scale(1.0f);
        boolean modern = ChatPage.modern();
        if (modern) VideoCallControls.backdrop(graphics, x, y, w, h);
        int primary = modern ? VideoCallControls.INK : colors().textPrimary();
        int secondary = modern ? 0xFFFFD6E4 : colors().textSecondary();
        var options = actions(call);
        boolean unsupported = modern && call == null && !VideoCallControls.hasServerChannel();
        if (unsupported) options = List.of(Action.DIAL, Action.DIAL_VIDEO);
        var layout = CallControlLayout.of(w, h, options.size(), rowHeight(), modern);
        int controls = layout.top();
        int row = layout.identityRow(rowHeight());
        scale = Math.min(scale, row / (float) font().lineHeight);
        boolean connectedVideo = call != null && call.kind() == PlayerCallState.Kind.VIDEO
                && call.phase() == PlayerCallState.Phase.CONNECTED;
        int titleY = modern && !connectedVideo
                ? VideoCallControls.identity(graphics, peer, peerName, x, y, w, controls - 2 * row)
                : y;
        String name = PhoneText.truncate(font(), peerName, w - 4, scale);
        PhoneText.drawCenteredIn(graphics, font(), name, x, titleY, w, row, primary, scale);
        String state = PhoneText.truncate(font(), status(call), w - 4, scale);
        PhoneText.drawCenteredIn(graphics, font(), state, x, titleY + row, w, row, secondary, scale);
        int videoHeight = controls - row * 2;
        if (connectedVideo && videoHeight > 0) {
            int imageY = y + row * 2;
            if (!PlayerCallRemoteVideoTexture.drawPrivate(call.callId(), graphics, x, imageY, w, videoHeight)) {
                PhoneText.drawCenteredIn(graphics, font(), text("waiting_video"), x, imageY, w, videoHeight,
                        secondary, scale);
            }
            PlayerCallVideoCapture.drawLocalPreview(graphics, x + w * 3 / 4, imageY, w / 4, videoHeight / 3);
        }
        for (int i = 0; i < options.size(); i++) {
            Action action = options.get(i);
            var bounds = layout.button(i);
            int left = x + bounds.x();
            int right = left + bounds.width();
            int top = y + bounds.y();
            int background = switch (action) {
                case ACCEPT, DIAL, DIAL_VIDEO -> 0xFF247444;
                case END, CANCEL, DECLINE -> 0xFFAA303B;
                default -> 0xFF464655;
            };
            if (modern) {
                int color = unsupported ? VideoCallControls.DISABLED : switch (action) {
                    case ACCEPT, DIAL, DIAL_VIDEO -> VideoCallControls.ANSWER;
                    case END, CANCEL, DECLINE -> VideoCallControls.HANGUP;
                    case UNMUTE, SPEAKER_ON -> VideoCallControls.MUTED;
                    default -> VideoCallControls.NEUTRAL;
                };
                CallIcon icon = switch (action) {
                    case ACCEPT, DIAL -> CallIcon.ANSWER;
                    case DIAL_VIDEO -> CallIcon.VIDEO;
                    case END, CANCEL, DECLINE -> CallIcon.HANGUP;
                    case MUTE -> CallIcon.MIC;
                    case UNMUTE -> CallIcon.MIC_MUTED;
                    case SPEAKER_OFF -> CallIcon.SPEAKER;
                    case SPEAKER_ON -> CallIcon.SPEAKER_MUTED;
                    case CAMERA -> CallIcon.FLIP;
                };
                VideoCallControls.circle(graphics, font(), text(action.key), icon, x, y, bounds,
                        color, PhoneText.scale(0.82f), false);
                continue;
            }
            graphics.fill(left, top, right, top + bounds.height(), background);
            float buttonScale = PhoneText.scale(0.82f);
            String label = PhoneText.truncate(font(), text(action.key), right - left - 4, buttonScale);
            PhoneText.drawCenteredIn(graphics, font(), label, left, top, right - left, bounds.height(), 0xFFFFFFFF, buttonScale);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return false;
        if (ChatPage.modern() && call() == null && !VideoCallControls.hasServerChannel()) return false;
        var options = actions(call());
        if (options.isEmpty() || x < 0 || x >= width()) return false;
        int index = CallControlLayout.of(width(), contentViewHeight(), options.size(), rowHeight(),
                ChatPage.modern()).hit(x, y);
        if (index < 0) return false;
        switch (options.get(index)) {
            case DIAL -> PlayerCallClient.dial(peer, PlayerCallState.Kind.VOICE);
            case DIAL_VIDEO -> PlayerCallClient.dial(peer, PlayerCallState.Kind.VIDEO);
            case ACCEPT -> PlayerCallClient.accept();
            case DECLINE -> PlayerCallClient.reject();
            case CANCEL -> PlayerCallClient.cancel();
            case END -> PlayerCallClient.hangup();
            case MUTE -> PlayerCallMediaClient.setMuted(true);
            case UNMUTE -> PlayerCallMediaClient.setMuted(false);
            case SPEAKER_OFF, SPEAKER_ON -> PlayerCallMediaClient.togglePlaybackMute();
            case CAMERA -> PlayerCallVideoCapture.toggleFacing();
        }
        PhoneOverlay.requestRedraw();
        return true;
    }
}
