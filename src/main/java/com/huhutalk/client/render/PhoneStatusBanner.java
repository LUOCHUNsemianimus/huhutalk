package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Shared geometry and drawing for phone status banners. */
public final class PhoneStatusBanner {
    private static String lastMaid;
    private static long nextAvatarAttempt;

    private PhoneStatusBanner() {}

    private static float density() {
        if (!PhoneOverlay.isFloatingScreen()) return 1.0f;
        double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
        return guiScale > 2.0 ? (float) (2.0 / guiScale) : 1.0f;
    }

    public static float textScale(float relative) { return PhoneText.scale(relative) * density(); }
    public static int px(int units) { return Math.max(1, Math.round(textScale(units))); }
    public static int margin() { return px(4); }
    public static int height() { return px(28); }
    public static int avatar() { return px(18); }
    public static int button() { return px(16); }
    public static int gap() { return px(2); }

    public static void render(GuiGraphics graphics, int x, int y, int width, int height, ColorScheme theme) {
        PhoneShapes.fillRoundedRect(graphics, x, y, width, height, px(6),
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
        PhoneShapes.fillRoundedRect(graphics, x, y, size, size, px(4), theme.accentSoft());
        String initial = name == null || name.isBlank() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
        PhoneText.drawCenteredIn(graphics, Minecraft.getInstance().font, initial,
                x, y, size, size, theme.textPrimary(), textScale(1f));
    }
}
