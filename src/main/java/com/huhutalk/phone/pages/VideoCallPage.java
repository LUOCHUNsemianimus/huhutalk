package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Camera-style viewfinder for the existing call session. */
public final class VideoCallPage extends PhonePage {
    private final String stableId;
    private final String maidName;

    public VideoCallPage(String stableId, String maidName) {
        this.stableId = stableId;
        this.maidName = maidName;
    }

    public String callMaidId() {
        return stableId;
    }

    public boolean hasActiveVideo() {
        return stableId.equals(VoiceCallClient.maidId()) && VoiceCallClient.phase() != null;
    }

    /**
     * 真实布局：女仆主画面 + 玩家小窗；性能布局：玩家主画面。
     * <p>绘制与离屏渲染都只读这一处判定，避免出现两套分歧配置。
     */
    public boolean usesRealisticVideoLayout() {
        return HuhuTalkClientSettings.isRealisticVideoCall();
    }

    /** 玩家小窗是否显示（只有真实布局有主画面之外的玩家小窗）。 */
    public boolean showsPlayerVideo() {
        return usesRealisticVideoLayout();
    }

    @Override
    protected String title() {
        return PhoneText.tr("gui.huhutalk.call.video.title", displayNameFor());
    }

    /** 本页拨出的通话以快照姓名为准；缺名或等于 stableId 时用本地化通用名。 */
    private String displayNameFor() {
        String name = ownsActiveCall() ? VoiceCallClient.displayName() : maidName;
        String trimmed = name == null ? "" : name.strip();
        if (trimmed.isEmpty() || trimmed.equals(stableId)) {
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
        int margin = PhoneText.px(8);
        int viewW = Math.max(1, width - 2 * margin);
        int viewH = Math.max(1, height - controlsHeight() - margin);
        int left = x + margin;
        int top = y + margin;
        boolean connected = hasActiveVideo();
        boolean realistic = usesRealisticVideoLayout();
        String error = VoiceCallClient.localizedErrorKey();
        String state = PhoneText.tr(!VoiceCallClient.isActive() && error != null
                ? error : VoiceCallClient.statusKey());
        graphics.fill(left, top, left + viewW, top + viewH, 0xFF050506);
        // 断开时连旧预览 blit 都不调用，避免挂断当帧残留上一通电话的画面。
        boolean mainDrawn = connected && (realistic
                ? VideoCallView.drawMaid(this, graphics, left, top, viewW, viewH)
                : VideoCallView.drawPlayerMain(this, graphics, left, top, viewW, viewH));
        if (!connected || !mainDrawn) {
            centerText(graphics, connected ? PhoneText.tr("gui.huhutalk.call.video.unavailable") : state,
                    left, top, viewW, viewH, 1.0F);
        }
        if (connected && realistic) {
            int pipW = Math.max(1, Math.min(viewW / 4, viewH / 3));
            int pipH = Math.max(1, pipW * 3 / 2);
            int pipX = left + viewW - pipW - margin;
            int pipY = top + margin;
            graphics.fill(pipX - 1, pipY - 1, pipX + pipW + 1, pipY + pipH + 1, 0xFFFFFFFF);
            graphics.fill(pipX, pipY, pipX + pipW, pipY + pipH, 0xFF050506);
            VideoCallView.drawPlayer(this, graphics, pipX, pipY, pipW, pipH);
        }
        PhoneShapes.drawViewfinderCorners(graphics, left, top, viewW, viewH);

        if (connected) {
            String timer = VoiceCallPage.formatElapsed(VoiceCallClient.elapsedMillis());
            centerText(graphics, timer + "  " + state, x, y + height - controlsHeight() + margin,
                    width, PhoneText.px(14), 0.85F);
        }

        boolean ownCall = ownsActiveCall();
        if (!VoiceCallClient.isActive() || ownCall) {
            int columns = ownCall ? 3 : 1;
            int buttonWidth = Math.max(1, (width - 2 * margin) / columns);
            for (int column = 0; column < columns; column++) {
                int buttonX = x + margin + column * buttonWidth;
                int buttonY = y + buttonTop(height);
                int filledWidth = Math.max(1, buttonWidth - PhoneText.px(4));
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
        if (VoiceCallClient.isActive() && !ownCall) {
            return false;
        }
        int margin = PhoneText.px(8);
        int columns = ownCall ? 3 : 1;
        int columnWidth = Math.max(1, (width() - 2 * margin) / columns);
        for (int column = 0; column < columns; column++) {
            if (!hit(margin + column * columnWidth, buttonTop(contentViewHeight()),
                    Math.max(1, columnWidth - PhoneText.px(4)), buttonHeight(), x, y)) {
                continue;
            }
            if (!ownCall) {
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
        return VoiceCallClient.isActive() && stableId.equals(VoiceCallClient.maidId());
    }

    private static String controlText(boolean ownCall, int column) {
        if (!ownCall) {
            return PhoneText.tr("gui.huhutalk.call.dial");
        }
        return PhoneText.tr(switch (column) {
            case 0 -> "gui.huhutalk.call.hangup";
            case 1 -> VoiceCallClient.muted() ? "gui.huhutalk.call.unmute" : "gui.huhutalk.call.mute";
            default -> "gui.huhutalk.call.video.interrupt";
        });
    }

    private void centerText(GuiGraphics graphics, String text, int x, int y, int w, int h, float size) {
        float scale = PhoneText.scale(size);
        String fit = PhoneText.truncate(font(), text, Math.max(1, w - 4), scale);
        PhoneText.drawCenteredIn(graphics, font(), fit, x, y, w, h, 0xFFFFFFFF, scale);
    }

    private static int buttonHeight() { return PhoneText.px(28); }
    private static int controlsHeight() { return PhoneText.px(62); }
    private static int buttonTop(int height) { return height - buttonHeight() - PhoneText.px(8); }
}
