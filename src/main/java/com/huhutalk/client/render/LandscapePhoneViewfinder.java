package com.huhutalk.client.render;

import com.huhutalk.phone.pages.ModernCameraControls;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.event.ClientModEvents;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Full-width camera viewfinder for the rotated model screen. */
public final class LandscapePhoneViewfinder {
    private LandscapePhoneViewfinder() {}

    public static void render(GuiGraphics g, Font font, int x, int y, int w, int h,
                              boolean front, String thumbnail) {
        g.fill(x, y, x + w, y + h, 0xFF151515);
        int rail = w / 7;
        int viewW = Math.min(w - 2 * rail, Math.round((h - 4) * 1.5F));
        int viewH = Math.round(viewW / 1.5F);
        if (viewW <= 0 || viewH <= 0) return;
        int left = x + (w - viewW) / 2;
        int top = y + (h - viewH) / 2;
        g.fill(left, top, left + viewW, top + viewH, 0xFF000000);
        if (SelfieCameraTarget.isReady()) {
            SelfieCameraTarget.renderPreview(g, left, top, viewW, viewH);
        } else {
            String hint = PhoneText.tr(SelfieCameraTarget.isFailed()
                    ? (front ? "gui.huhutalk.camera.front_unavailable" : "gui.huhutalk.camera.rear_unavailable")
                    : (front ? "gui.huhutalk.camera.front_preparing" : "gui.huhutalk.camera.rear_preparing"));
            label(g, font, hint, left, top + viewH / 2, viewW);
        }
        drawCorners(g, left, top, viewW, viewH);

        int side = left - x;
        label(g, font, ClientModEvents.PHONE_BACK.getTranslatedKeyMessage().getString(), x, y + h / 5, side);
        if (thumbnail != null && side > 5) {
            var texture = PhotoLibrary.getOrLoadTexture(thumbnail);
            if (texture != null) {
                int size = Math.min(side - 4, h / 4);
                int[] dimensions = PhotoLibrary.getTextureSize(thumbnail);
                PhoneImages.drawCover(g, texture, x + (side - size) / 2, y + h - size - 3,
                        size, size, dimensions[0], dimensions[1]);
            }
        }

        int right = left + viewW;
        int controls = x + w - right;
        int diameter = Math.min(controls - 4, h / 3);
        if (diameter > 4) {
            int buttonX = right + (controls - diameter) / 2;
            int buttonY = y + (h - diameter) / 2;
            PhoneShapes.fillRoundedRect(g, buttonX, buttonY, diameter, diameter, diameter / 2, 0xFFFFFFFF);
            int inner = diameter - 4;
            PhoneShapes.fillRoundedRect(g, buttonX + 2, buttonY + 2, inner, inner, inner / 2, 0xFFBA5454);
            label(g, font, ClientModEvents.PHONE_CLICK.getTranslatedKeyMessage().getString(),
                    buttonX + 2, y + h / 2, inner);
        }
        label(g, font, PhoneText.tr(front ? "gui.huhutalk.camera.front" : "gui.huhutalk.camera.back",
                ClientModEvents.PHONE_CAMERA_FACING.getTranslatedKeyMessage().getString()), right, y + h / 5, controls);
        label(g, font, PhoneText.tr("gui.huhutalk.camera.landscape",
                ClientModEvents.PHONE_CAMERA_ORIENTATION.getTranslatedKeyMessage().getString()), right, y + h * 4 / 5, controls);
    }

    public static void renderModern(GuiGraphics g, Font font, int x, int y, int w, int h,
                                    boolean front, String thumbnail, boolean pressed) {
        g.fill(x, y, x + w, y + h, 0xFF151515);
        int rail = w / 7;
        int viewW = Math.min(w - 2 * rail, Math.round((h - 4) * 1.5F));
        int viewH = Math.round(viewW / 1.5F);
        if (viewW <= 0 || viewH <= 0) return;
        int left = x + (w - viewW) / 2;
        int top = y + (h - viewH) / 2;
        g.fill(left, top, left + viewW, top + viewH, 0xFF000000);
        g.flush();
        if (SelfieCameraTarget.isReady()) {
            SelfieCameraTarget.renderPreview(g, left, top, viewW, viewH);
        } else {
            String hint = PhoneText.tr(SelfieCameraTarget.isFailed()
                    ? (front ? "gui.huhutalk.camera.front_unavailable" : "gui.huhutalk.camera.rear_unavailable")
                    : (front ? "gui.huhutalk.camera.front_preparing" : "gui.huhutalk.camera.rear_preparing"));
            label(g, font, hint, left, top + viewH / 2, viewW);
        }
        ModernCameraControls.landscape(g, font, x, y, w, h,
                left, top, viewW, viewH, front, thumbnail, pressed);
    }

    private static void drawCorners(GuiGraphics graphics, int x, int y, int width, int height) {
        int right = x + width;
        int bottom = y + height;
        int corner = Math.min(PhoneText.px(16), Math.min(width, height) / 2);
        if (corner <= 0) return;
        int stroke = Math.min(PhoneText.px(2), corner);
        int color = 0xCCFFFFFF;
        graphics.fill(x, y, x + corner, y + stroke, color);
        graphics.fill(right - corner, y, right, y + stroke, color);
        graphics.fill(x, bottom - stroke, x + corner, bottom, color);
        graphics.fill(right - corner, bottom - stroke, right, bottom, color);
        graphics.fill(x, y, x + stroke, y + corner, color);
        graphics.fill(right - stroke, y, right, y + corner, color);
        graphics.fill(x, bottom - corner, x + stroke, bottom, color);
        graphics.fill(right - stroke, bottom - corner, right, bottom, color);
    }

    private static void label(GuiGraphics g, Font font, String text, int x, int centerY, int width) {
        int textWidth = Math.max(1, font.width(text));
        float scale = Math.min(PhoneText.scale(0.8F), Math.max(1, width - 4) / (float) textWidth);
        PhoneText.draw(g, font, text, x + (width - textWidth * scale) / 2.0F,
                centerY - font.lineHeight * scale / 2.0F, 0xFFFFFFFF, scale);
    }
}
