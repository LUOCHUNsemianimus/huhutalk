package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.phone.pages.VideoCallControls.Button;
import com.huhutalk.phone.pages.VideoCallControls.Icon;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.client.render.PlayerCallRemoteVideoTexture;
import com.huhutalk.client.render.PlayerCallVideoCapture;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.network.C2SPlayerCallPacket;
import java.util.Locale;
import java.util.UUID;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Camera-style viewfinder for the existing call session. */
public final class VideoCallPage extends PhonePage {
    private final String stableId;
    private final String maidName;
    private final UUID playerId;
    private boolean playerRearCamera;
    private static final Icon[] PLAYER_CONTROLS = {Icon.MIC, Icon.SPEAKER, Icon.HANGUP};
    private static final Icon[] MAID_CONTROLS = {Icon.INTERRUPT, Icon.MIC, Icon.SPEAKER, Icon.HANGUP};

    public boolean playerRearCamera() { return playerRearCamera; }

    public VideoCallPage(String stableId, String maidName) {
        this.playerId = null;
        this.stableId = stableId;
        this.maidName = maidName;
    }

    public VideoCallPage(UUID playerId, String displayName) {
        this.playerId = java.util.Objects.requireNonNull(playerId);
        this.stableId = "";
        this.maidName = displayName == null ? "" : displayName;
    }

    public boolean isPlayerCall() { return playerId != null; }
    public boolean matchesPlayer(UUID peer) { return playerId != null && playerId.equals(peer); }

    public String callMaidId() {
        return stableId;
    }

    public boolean hasActiveVideo() {
        if (isPlayerCall()) {
            PlayerCallState state = playerState();
            return state != null && state.phase() == PlayerCallState.Phase.CONNECTED;
        }
        return stableId.equals(VoiceCallClient.maidId()) && VoiceCallClient.phase() != null;
    }

    /**
     * 真实布局：女仆主画面 + 玩家小窗；性能布局：只有女仆主画面。
     * <p>绘制与离屏渲染都只读这一处判定，避免出现两套分歧配置。
     */
    public boolean usesRealisticVideoLayout() {
        return HuhuTalkClientSettings.isRealisticVideoCall();
    }

    /** Realistic mode keeps the self-view open. In performance mode a maid call shows it while the rear camera is selected. */
    public boolean showsPlayerVideo() {
        return usesRealisticVideoLayout() || (!isPlayerCall() && playerRearCamera);
    }

    /**
     * 悬浮视频页在 GUI 缩放大于 2 时，用 GUI 2 的固定像素密度绘制/命中。
     * <p>
     * 手机整体尺寸本身按屏幕高度比例计算，GUI 2 与 4 的物理机身相同；但顶栏、按钮和边距
     * 是固定 GUI 像素，GUI 4 下会相对机身翻倍，主画面被挤窄。这里只对本页、且只在悬浮窗
     * （模型屏是离屏像素布局，必须保持原尺寸）按 {@code 2 / 当前GUI缩放} 缩小页面固定量。
     * 布局、绘制、点击都读这一个比例，GUI 1/2 恒为 1，其他页面仍走 {@link PhonePage} 默认值。
     */
    @Override
    protected float layoutDensity() {
        if (!PhoneOverlay.isFloatingScreen()) {
            return 1.0f;
        }
        // 用 double 保留真实 GUI 比例，避免整数截断后 2 / 4 之类的比例失真。
        double guiScale = Math.max(1.0D, Minecraft.getInstance().getWindow().getGuiScale());
        return guiScale > 2.0D ? (float) (2.0D / guiScale) : 1.0f;
    }

    /** 页面固定像素量：按布局密度换算，绘制与命中共用。 */
    private int px(int pixels) {
        return layoutPx(pixels);
    }

    /** 页面文字倍率：与固定像素量共用同一布局密度。 */
    private float textScale(float relative) {
        return PhoneText.scale(relative) * layoutDensity();
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.call.video.title", displayNameFor());
    }

    /** 本页拨出的通话以快照姓名为准；缺名或等于 stableId 时用本地化通用名。 */
    private String displayNameFor() {
        String name = !isPlayerCall() && ownsActiveCall() ? VoiceCallClient.displayName() : maidName;
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty() || trimmed.equals(isPlayerCall() ? playerId.toString() : stableId)) {
            return PhoneText.tr("gui.huhutalk.call.unknown_name");
        }
        return trimmed;
    }

    @Override
    protected int pageBackground() {
        return 0xFF111116;
    }

    @Override
    protected int topBarBackground() {
        return BRAND_TOPBAR_BG;
    }

    @Override
    protected boolean showTopBar() {
        return !hasActiveVideo();
    }

    @Override
    protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        if (hasActiveVideo()) {
            renderFullscreen(graphics, x, y, width, height, -1, -1);
        } else {
            playerRearCamera = false;
            centerText(graphics, status(), x, y, width, height, 1.0F);
        }
    }

    public void renderFullscreen(GuiGraphics graphics, int x, int y, int width, int height,
                                 double mouseX, double mouseY) {
        graphics.enableScissor(x, y, x + width, y + height);
        try {
            graphics.fill(x, y, x + width, y + height, 0xFF050506);
            boolean mainDrawn = isPlayerCall() ? drawRemotePlayer(graphics, x, y, width, height)
                    : VideoCallView.drawMaid(this, graphics, x, y, width, height);
            if (!mainDrawn) {
                centerText(graphics, PhoneText.tr(isPlayerCall() ? "gui.huhutalk.player_call.waiting_video"
                        : "gui.huhutalk.call.video.unavailable"), x, y, width, height, 1.0F);
            }

            int margin = px(8);
            Button flip = controlButton(Icon.FLIP, width, height);
            if (showsPlayerVideo()) {
                int pipW = Math.max(1, Math.min(width / 4, height / 5));
                int pipH = Math.max(1, pipW * 3 / 2);
                int pipX = x + width - margin - pipW;
                int pipY = y + flip.y() + flip.size() + margin;
                graphics.fill(pipX - 1, pipY - 1, pipX + pipW + 1, pipY + pipH + 1, 0xA0FFFFFF);
                graphics.fill(pipX, pipY, pipX + pipW, pipY + pipH, 0xFF050506);
                if (isPlayerCall()) PlayerCallVideoCapture.drawLocalPreview(graphics, pipX, pipY, pipW, pipH);
                else VideoCallView.drawPlayer(this, graphics, pipX, pipY, pipW, pipH);
            }

            String elapsed = VoiceCallPage.formatElapsed(isPlayerCall()
                    ? PlayerCallClient.elapsedMillis() : VoiceCallClient.elapsedMillis());
            int statusInset = flip.size() + 2 * margin;
            int statusWidth = Math.max(1, width - 2 * statusInset);
            int lineHeight = Math.max(1, flip.size() / 2);
            centerText(graphics, elapsed, x + statusInset, y + margin, statusWidth, lineHeight, 0.85F);
            centerText(graphics, status(), x + statusInset, y + margin + lineHeight, statusWidth, lineHeight, 0.75F);

            Icon hovered = null;
            for (Icon icon : Icon.values()) {
                if (!hasControl(icon)) continue;
                Button button = controlButton(icon, width, height);
                boolean muted = muted(icon);
                int color = icon == Icon.HANGUP ? VideoCallControls.HANGUP
                        : muted ? VideoCallControls.MUTED : VideoCallControls.NEUTRAL;
                if (icon == Icon.FLIP && (isPlayerCall() ? PlayerCallVideoCapture.isRear() : playerRearCamera)) {
                    color = colors().accent();
                }
                if (isPlayerCall() && icon == Icon.HANGUP && PlayerCallClient.pending() != null) {
                    color = VideoCallControls.DISABLED;
                }
                button.draw(graphics, x, y, icon, color, muted);
                if (button.hit(mouseX, mouseY)) hovered = icon;
            }
            if (hovered != null) {
                Button button = controlButton(hovered, width, height);
                int labelY = hovered == Icon.MINIMIZE || hovered == Icon.FLIP
                        ? button.y() + button.size() + px(2) : button.y() - px(17);
                PhoneShapes.fillRoundedRect(graphics, x + margin, y + labelY, width - 2 * margin,
                        px(15), px(4), VideoCallControls.NEUTRAL);
                centerText(graphics, controlLabel(hovered), x + margin, y + labelY, width - 2 * margin, px(15), 0.8F);
            }
        } finally {
            graphics.disableScissor();
        }
    }

    public void clickFullscreen(int width, int height, double x, double y, int button, int action) {
        if (!hasActiveVideo() || button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return;
        for (Icon icon : Icon.values()) {
            if (!hasControl(icon) || !controlButton(icon, width, height).hit(x, y)) continue;
            switch (icon) {
                case MINIMIZE -> PhoneOverlay.popPage();
                case FLIP -> {
                    if (isPlayerCall()) PlayerCallVideoCapture.toggleFacing();
                    else playerRearCamera = !playerRearCamera;
                }
                case INTERRUPT -> VoiceCallClient.interrupt();
                case MIC -> {
                    if (isPlayerCall()) PlayerCallMediaClient.setMuted(!PlayerCallMediaClient.isMuted());
                    else VoiceCallClient.toggleMute();
                }
                case SPEAKER -> {
                    if (isPlayerCall()) PlayerCallMediaClient.togglePlaybackMute();
                    else VoiceCallClient.togglePlaybackMute();
                }
                case HANGUP -> {
                    if (isPlayerCall()) PlayerCallClient.hangup();
                    else VoiceCallClient.hangup();
                }
                case ANSWER -> throw new IllegalStateException("Answer is an incoming-call control");
            }
            PhoneOverlay.requestRedraw();
            return;
        }
    }

    private boolean hasControl(Icon icon) {
        return switch (icon) {
            case ANSWER -> false;
            case FLIP -> !isPlayerCall() || PlayerCallMediaClient.available();
            case INTERRUPT -> !isPlayerCall();
            default -> true;
        };
    }

    private Button controlButton(Icon icon, int width, int height) {
        int margin = px(8);
        if (icon == Icon.MINIMIZE || icon == Icon.FLIP) {
            int size = Math.max(1, Math.min(px(26), width / 5));
            return new Button(icon == Icon.MINIMIZE ? margin : width - margin - size, margin, size);
        }
        Icon[] controls = isPlayerCall() ? PLAYER_CONTROLS : MAID_CONTROLS;
        int gap = Math.max(1, Math.min(px(7), width / 16));
        int size = Math.max(1, Math.min(px(38), (width - 2 * margin - (controls.length - 1) * gap) / controls.length));
        for (int i = 0; i < controls.length; i++) {
            if (controls[i] == icon) {
                return VideoCallControls.bottomButton(width, height, size, gap, margin, controls.length, i);
            }
        }
        throw new IllegalArgumentException("Control is unavailable: " + icon);
    }

    private boolean muted(Icon icon) {
        return switch (icon) {
            case MIC -> isPlayerCall() ? PlayerCallMediaClient.isMuted() : VoiceCallClient.muted();
            case SPEAKER -> isPlayerCall() ? PlayerCallMediaClient.isPlaybackMuted() : VoiceCallClient.isPlaybackMuted();
            default -> false;
        };
    }

    private String controlLabel(Icon icon) {
        return PhoneText.tr(switch (icon) {
            case MINIMIZE -> "gui.huhutalk.call.video.minimize";
            case FLIP -> "gui.huhutalk.call.video.switch_camera";
            case INTERRUPT -> "gui.huhutalk.call.video.interrupt";
            case MIC -> muted(icon) ? "gui.huhutalk.call.video.mic_on" : "gui.huhutalk.call.video.mic_off";
            case SPEAKER -> muted(icon) ? "gui.huhutalk.call.video.sound_on" : "gui.huhutalk.call.video.sound_off";
            case HANGUP -> "gui.huhutalk.call.hangup";
            case ANSWER -> "gui.huhutalk.player_call.incoming.accept";
        });
    }

    private String status() {
        if (isPlayerCall()) return playerStatus();
        String error = VoiceCallClient.localizedErrorKey();
        return PhoneText.tr(!VoiceCallClient.isActive() && error != null ? error : VoiceCallClient.statusKey());
    }

    private boolean ownsActiveCall() {
        if (isPlayerCall()) {
            var pending = PlayerCallClient.pending();
            if (pending != null) return pending.operation() == C2SPlayerCallPacket.Operation.DIAL && playerId.equals(pending.subject());
            PlayerCallState state = playerState();
            if (state == null || state.phase() == PlayerCallState.Phase.ENDED) return false;
            var self = Minecraft.getInstance().player;
            return state.phase() == PlayerCallState.Phase.CONNECTED || self != null && state.caller().uuid().equals(self.getUUID());
        }
        return VoiceCallClient.isActive() && stableId.equals(VoiceCallClient.maidId());
    }

    private PlayerCallState playerState() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.kind() == PlayerCallState.Kind.VIDEO
                && (state.caller().uuid().equals(playerId) || state.recipient().uuid().equals(playerId)) ? state : null;
    }

    private String playerStatus() {
        var pending = PlayerCallClient.pending();
        PlayerCallState state = playerState();
        String key;
        if (pending != null) key = pending.operation() == C2SPlayerCallPacket.Operation.DIAL ? "dialing" : "pending";
        else if (PlayerCallClient.timedOut()) key = "timeout";
        else if (PlayerCallClient.lastCode() != null && PlayerCallClient.lastCode() != com.huhutalk.core.voice.PlayerCallSessions.Code.OK)
            key = "error." + PlayerCallClient.lastCode().name().toLowerCase(Locale.ROOT);
        else if (state == null) key = PlayerCallClient.available() ? "unavailable" : "unsupported";
        else if (state.phase() == PlayerCallState.Phase.RINGING) key = "ringing";
        else if (state.phase() == PlayerCallState.Phase.CONNECTED) key = "connected";
        else key = state.endReason().name().toLowerCase(Locale.ROOT);
        return PhoneText.tr("gui.huhutalk.player_call." + key);
    }

    private boolean drawRemotePlayer(GuiGraphics graphics, int x, int y, int w, int h) {
        PlayerCallState state = playerState();
        var texture = state == null ? null : PlayerCallRemoteVideoTexture.location(state.callId());
        if (texture == null) return false;
        int tw = PlayerCallRemoteVideoTexture.width(), th = PlayerCallRemoteVideoTexture.height();
        float scale = Math.max((float) w / tw, (float) h / th);
        int sw = Math.max(1, Math.min(tw, Math.round(w / scale)));
        int sh = Math.max(1, Math.min(th, Math.round(h / scale)));
        graphics.blit(texture, x, y, w, h, (tw - sw) / 2f, (th - sh) / 2f, sw, sh, tw, th);
        return true;
    }

    private void centerText(GuiGraphics graphics, String text, int x, int y, int w, int h, float size) {
        float scale = textScale(size);
        String fit = PhoneText.truncate(font(), text, Math.max(1, w - 4), scale);
        PhoneText.drawCenteredIn(graphics, font(), fit, x, y, w, h, 0xFFFFFFFF, scale);
    }

}
