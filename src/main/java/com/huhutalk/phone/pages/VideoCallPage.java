package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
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

    /** 玩家小窗是否显示（只有真实布局有主画面之外的玩家小窗）。 */
    public boolean showsPlayerVideo() {
        return usesRealisticVideoLayout();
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
    protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        int margin = px(8);
        int viewW = Math.max(1, width - 2 * margin);
        int viewH = Math.max(1, height - controlsHeight() - margin);
        int left = x + margin;
        int top = y + margin;
        boolean connected = hasActiveVideo();
        if (!connected) playerRearCamera = false;
        boolean realistic = showsPlayerVideo();
        String error = isPlayerCall() ? null : VoiceCallClient.localizedErrorKey();
        String state = isPlayerCall() ? playerStatus() : PhoneText.tr(!VoiceCallClient.isActive() && error != null
                ? error : VoiceCallClient.statusKey());
        graphics.fill(left, top, left + viewW, top + viewH, 0xFF050506);
        // 断开时连旧预览 blit 都不调用，避免挂断当帧残留上一通电话的画面。
        // 两档主画面都是女仆；性能档不额外绘制玩家小窗，也不保留玩家空位。
        // 女仆未加载/出图失败时沿用既有占位文字，绝不用玩家画面补主画面。
        boolean mainDrawn = connected && (isPlayerCall()
                ? drawRemotePlayer(graphics, left, top, viewW, viewH)
                : VideoCallView.drawMaid(this, graphics, left, top, viewW, viewH));
        if (!connected || !mainDrawn) {
            centerText(graphics, connected ? PhoneText.tr(isPlayerCall() ? "gui.huhutalk.player_call.waiting_video" : "gui.huhutalk.call.video.unavailable") : state,
                    left, top, viewW, viewH, 1.0F);
        }
        if (connected && realistic) {
            int pipW = Math.max(1, Math.min(viewW / 4, viewH / 3));
            int pipH = Math.max(1, pipW * 3 / 2);
            int pipX = left + viewW - pipW - margin;
            int pipY = top + margin;
            graphics.fill(pipX - 1, pipY - 1, pipX + pipW + 1, pipY + pipH + 1, 0xFFFFFFFF);
            graphics.fill(pipX, pipY, pipX + pipW, pipY + pipH, 0xFF050506);
            if (isPlayerCall()) PlayerCallVideoCapture.drawLocalPreview(graphics, pipX, pipY, pipW, pipH);
            else VideoCallView.drawPlayer(this, graphics, pipX, pipY, pipW, pipH);
            if (!isPlayerCall() || PlayerCallMediaClient.available()) {
            int switchH = Math.min(pipH, px(18));
            PhoneShapes.fillRoundedRect(graphics, pipX, pipY + pipH - switchH, pipW, switchH, px(4), 0xB0545561);
            centerText(graphics, PhoneText.tr("gui.huhutalk.call.video.switch_camera"), pipX, pipY + pipH - switchH, pipW, switchH, 0.7F);
            }
        }
        PhoneShapes.drawViewfinderCorners(graphics, left, top, viewW, viewH);

        if (connected) {
            String timer = VoiceCallPage.formatElapsed(isPlayerCall() ? PlayerCallClient.elapsedMillis() : VoiceCallClient.elapsedMillis()) + "  ";
            centerText(graphics, timer + state, x, y + height - controlsHeight() + margin,
                    width, px(14), 0.85F);
        }

        boolean ownCall = ownsActiveCall();
        if (canShowControls()) {
            int columns = controlCount();
            int buttonWidth = Math.max(1, (width - 2 * margin) / columns);
            for (int column = 0; column < columns; column++) {
                int buttonX = x + margin + column * buttonWidth;
                int buttonY = y + buttonTop(height);
                int filledWidth = Math.max(1, buttonWidth - px(4));
                PhoneShapes.fillRoundedRect(graphics, buttonX, buttonY, filledWidth, buttonHeight(),
                        buttonHeight() / 2, ownCall && column == 0 ? 0xFFD94F59 : 0xFF545561);
                centerText(graphics, controlText(ownCall, column), buttonX, buttonY,
                        filledWidth, buttonHeight(), 0.85F);
            }
        }
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) {
            return false;
        }
        boolean ownCall = ownsActiveCall();
        if (hasActiveVideo() && showsPlayerVideo() && (!isPlayerCall() || PlayerCallMediaClient.available())) {
            int margin = px(8);
            int viewW = Math.max(1, width() - 2 * margin);
            int viewH = Math.max(1, contentViewHeight() - controlsHeight() - margin);
            int pipW = Math.max(1, Math.min(viewW / 4, viewH / 3));
            int pipH = Math.max(1, pipW * 3 / 2);
            int pipX = margin + viewW - pipW - margin;
            int pipY = margin + margin;
            int switchH = Math.min(pipH, px(18));
            if (hit(pipX, pipY + pipH - switchH, pipW, switchH, x, y)) {
                if (isPlayerCall()) PlayerCallVideoCapture.toggleFacing();
                else playerRearCamera = !playerRearCamera;
                PhoneOverlay.requestRedraw();
                return true;
            }
        }
        if (!isPlayerCall() && !VoiceCallClient.isActive()) playerRearCamera = false;
        if (!canShowControls()) {
            return false;
        }
        int margin = px(8);
        int columns = controlCount();
        int columnWidth = Math.max(1, (width() - 2 * margin) / columns);
        for (int column = 0; column < columns; column++) {
            if (!hit(margin + column * columnWidth, buttonTop(contentViewHeight()),
                    Math.max(1, columnWidth - px(4)), buttonHeight(), x, y)) {
                continue;
            }
            if (isPlayerCall()) {
                PlayerCallState state = playerState();
                if (!ownCall) PlayerCallClient.dial(playerId, PlayerCallState.Kind.VIDEO);
                else if (column == 0) {
                    if (state != null && state.phase() == PlayerCallState.Phase.CONNECTED) PlayerCallClient.hangup();
                    else PlayerCallClient.cancel();
                } else if (column == 1) PlayerCallMediaClient.setMuted(!PlayerCallMediaClient.isMuted());
                else PlayerCallVideoCapture.toggleFacing();
            } else if (!ownCall) {
                VoiceCallClient.dial(stableId, maidName);
            } else if (column == 0) {
                VoiceCallClient.hangup();
            } else if (column == 1) {
                VoiceCallClient.toggleMute();
            } else {
                VoiceCallClient.interrupt();
            }
            PhoneOverlay.requestRedraw();
            return true;
        }
        return false;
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

    private String controlText(boolean ownCall, int column) {
        if (!ownCall) {
            return PhoneText.tr("gui.huhutalk.call.dial");
        }
        return PhoneText.tr(switch (column) {
            case 0 -> "gui.huhutalk.call.hangup";
            case 1 -> (isPlayerCall() ? PlayerCallMediaClient.isMuted() : VoiceCallClient.muted()) ? "gui.huhutalk.call.unmute" : "gui.huhutalk.call.mute";
            default -> isPlayerCall() ? "gui.huhutalk.call.video.switch_camera" : "gui.huhutalk.call.video.interrupt";
        });
    }

    private PlayerCallState playerState() {
        PlayerCallState state = PlayerCallClient.snapshot();
        return state != null && state.kind() == PlayerCallState.Kind.VIDEO
                && (state.caller().uuid().equals(playerId) || state.recipient().uuid().equals(playerId)) ? state : null;
    }

    private boolean canShowControls() {
        if (!isPlayerCall()) return !VoiceCallClient.isActive() || ownsActiveCall();
        if (ownsActiveCall()) return true;
        PlayerCallState current = PlayerCallClient.snapshot();
        return PlayerCallClient.pending() == null && (current == null || current.phase() == PlayerCallState.Phase.ENDED);
    }

    private int controlCount() {
        if (!ownsActiveCall()) return 1;
        if (isPlayerCall()) {
            if (!hasActiveVideo()) return 1;
            return showsPlayerVideo() || !PlayerCallMediaClient.available() ? 2 : 3;
        }
        return 3;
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

    private int buttonHeight() { return px(28); }
    private int controlsHeight() { return px(62); }
    private int buttonTop(int height) { return height - buttonHeight() - px(8); }
}
