package com.huhutalk.client.voice;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * 世界左上角的通话 HUD。
 *
 * <p>独立注册在 {@code RegisterGuiLayersEvent}，不放进 {@code PhoneOverlay.render} 的
 * 可见性守卫里：手机收起后仍然显示。只画信息，不注册任何输入/按键，不影响攻击或走路。
 * F1（hideGui）、无世界、无活动通话时隐藏。</p>
 *
 * <p>头像是联系人缓存纹理；没有缓存时直接画占位。这里对每个 maidId 只查询一次，
 * 不在每帧重复读头像文件。</p>
 */
public final class VoiceCallHud {

    private static final int MARGIN = 8;
    private static final int BOX_W = 190;
    private static final int BOX_H = 30;
    private static final int AVATAR = 20;

    private static String avatarMaid;
    private static ResourceLocation avatarTexture;
    private static int[] avatarDims;
    private static boolean avatarTried;

    private VoiceCallHud() {
    }

    public static void render(GuiGraphics g, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || minecraft.level == null) {
            clearAvatarCache();
            return;
        }
        if (minecraft.options.hideGui) {
            return;
        }
        VoiceCallClient.Snapshot snapshot = VoiceCallClient.snapshot();
        if (!snapshot.active()) {
            // 无通话/断线后释放本 HUD 的引用，下一通同 maid 会重新取最新头像；
            // 不触碰 MaidAvatarManager 的共享纹理缓存。
            clearAvatarCache();
            return;
        }
        int screenW = minecraft.getWindow().getGuiScaledWidth();
        int boxW = Math.min(PhoneText.px(BOX_W), Math.max(1, screenW - PhoneText.px(MARGIN) * 2));
        int boxH = PhoneText.px(BOX_H);
        int x = PhoneText.px(MARGIN);
        int y = PhoneText.px(MARGIN);

        PhoneShapes.fillRoundedRect(g, x, y, boxW, boxH, PhoneText.px(6), 0x99000000);
        Font font = minecraft.font;
        int avatarSize = PhoneText.px(AVATAR);
        int avatarX = x + PhoneText.px(4);
        int avatarY = y + (boxH - avatarSize) / 2;
        ResourceLocation texture = avatarTexture(snapshot.maidId());
        if (texture != null && avatarDims != null) {
            g.blit(texture, avatarX, avatarY, avatarSize, avatarSize, 0.0f, 0.0f,
                    avatarDims[0], avatarDims[1], avatarDims[0], avatarDims[1]);
        } else {
            PhoneShapes.fillRoundedRect(g, avatarX, avatarY, avatarSize, avatarSize,
                    PhoneText.px(4), 0xFFB0BEC5);
        }

        int textX = avatarX + avatarSize + PhoneText.px(6);
        int textW = Math.max(1, x + boxW - PhoneText.px(4) - textX);
        float s = PhoneText.scale(0.75f);
        String name = snapshot.displayName().isBlank()
                ? PhoneText.tr("gui.huhutalk.call.unknown_name")
                : snapshot.displayName();
        name = PhoneText.truncate(font, name, textW, s);
        int lineH = Math.max(1, PhoneText.height(font, s));
        PhoneText.draw(g, font, name, textX, y + PhoneText.px(4), 0xFFFFFFFF, s);

        String timer = formatElapsed(snapshot.elapsedMillis());
        String status = snapshot.muted()
                ? PhoneText.tr("gui.huhutalk.call.mic_muted")
                : PhoneText.tr(snapshot.statusKey());
        String second = timer.isEmpty() ? status : timer + " · " + status;
        second = PhoneText.truncate(font, second, textW, s);
        PhoneText.draw(g, font, second, textX, y + PhoneText.px(4) + lineH + PhoneText.px(1),
                snapshot.muted() ? 0xFFFF9A9A : 0xFFD8D8D8, s);
    }

    private static ResourceLocation avatarTexture(String maidId) {
        if (!maidId.equals(avatarMaid)) {
            avatarMaid = maidId;
            avatarTried = false;
            avatarTexture = null;
            avatarDims = null;
        }
        if (!avatarTried) {
            avatarTried = true;
            avatarTexture = MaidAvatarManager.getOrLoadTexture(maidId);
            avatarDims = avatarTexture == null ? null : MaidAvatarManager.getTextureSize(maidId);
        }
        return avatarTexture;
    }

    /** 只清 HUD 自己的引用，不释放共享头像纹理。 */
    private static void clearAvatarCache() {
        avatarMaid = null;
        avatarTexture = null;
        avatarDims = null;
        avatarTried = false;
    }

    private static String formatElapsed(long millis) {
        long totalSeconds = Math.max(0L, millis / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (totalSeconds <= 0L) {
            return "";
        }
        if (hours > 0L) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }
}
