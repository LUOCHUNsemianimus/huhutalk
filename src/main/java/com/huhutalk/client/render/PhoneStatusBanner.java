package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Shared background for phone status banners. */
public final class PhoneStatusBanner {
    private static String lastMaid;
    private static long nextAvatarAttempt;

    private PhoneStatusBanner() {}

    public static void render(GuiGraphics graphics, int x, int y, int width, int height, ColorScheme theme) {
        PhoneShapes.fillRoundedRect(graphics, x, y, width, height, PhoneText.px(7),
                0xF2000000 | (theme.cardBg() & 0xFFFFFF));
    }

    /** Capture between frames so the avatar's render target cannot replace the phone target. */
    public static void prepareMaidAvatar(String stableId) {
        if (stableId == null || stableId.isBlank() || !MaidModPresence.isLoaded()) return;
        long now = System.nanoTime();
        if (stableId.equals(lastMaid) && now < nextAvatarAttempt) return;
        lastMaid = stableId;
        nextAvatarAttempt = now + 1_000_000_000L;
        if (MaidAvatarManager.hasAvatar(stableId) || MaidAvatarManager.isCapturing(stableId)) return;
        if (MaidAvatarManager.captureIfLoaded(stableId) == 1) com.huhutalk.phone.PhoneOverlay.requestRedraw();
    }

    public static void drawMaidAvatar(GuiGraphics graphics, String stableId, String name,
                                      int x, int y, int size, ColorScheme theme) {
        var texture = MaidModPresence.isLoaded() ? MaidAvatarManager.getOrLoadTexture(stableId) : null;
        int[] dimensions = texture == null ? null : MaidAvatarManager.getTextureSize(stableId);
        if (dimensions != null) {
            PhoneImages.draw(graphics, texture, x, y, size, size, dimensions[0], dimensions[1]);
            return;
        }
        PhoneShapes.fillRoundedRect(graphics, x, y, size, size, PhoneText.px(4), theme.accentSoft());
        String initial = name == null || name.isBlank() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
        PhoneText.drawCenteredIn(graphics, Minecraft.getInstance().font, initial,
                x, y, size, size, theme.textPrimary(), PhoneText.scale(1f));
    }
}
