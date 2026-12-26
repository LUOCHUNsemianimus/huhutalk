package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.PhotoLibrary;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Modern gallery visuals, sharing the page's existing input geometry and photo cache. */
final class ModernGalleryUi {
    static final int BG = 0xFF171717;
    private static final int ACCENT = 0xFFFFD56A;
    private ModernGalleryUi() {}

    static void nav(GuiGraphics g, Font font, int x, int y, int w, int h, String title,
                    int bg, boolean delete, int backHitWidth) {
        g.fill(x, y, x + w, y + h, bg);
        int center = y + h / 2;
        int back = x + Math.min(15, PhoneText.px(12));
        if (!ModernInk.icon(g, 5, back, center, Math.min(16, PhoneText.px(13)), 0xFFFFFFFF))
            PhoneText.drawCenteredIn(g, font, "<", x, y, 2 * (back - x), h, 0xFFFFFFFF, PhoneText.scale(1f));
        ModernTopAction.Rect action = delete ? GalleryDeleteButton.rect(font, w, h, backHitWidth) : null;
        int left = x + Math.max(backHitWidth + 1, PhoneText.px(27));
        int reserve = action == null ? 0 : action.reservedWidth(w);
        int right = x + w - Math.max(reserve, PhoneText.px(4));
        float scale = PhoneText.scale(1f);
        String shown = PhoneText.truncate(font, title, Math.max(0, right - left - 2), scale);
        ModernInk.draw(g, font, shown, left, y + (h - PhoneText.height(font, scale)) / 2f, 0xFFF5F5F5, scale);
        if (action != null) GalleryDeleteButton.renderModern(g, font, x, y, action);
    }

    static void cell(GuiGraphics g, Font font, String key, int x, int y, int size, boolean selecting, boolean on) {
        int radius = Math.max(2, size / 12);
        PhoneShapes.fillRoundedRect(g, x, y, size, size, radius, 0xFF393939);
        var texture = PhotoLibrary.getOrLoadTexture(key);
        if (texture != null) {
            int[] d = PhotoLibrary.getTextureSize(key);
            g.flush();
            PhoneImages.drawCover(g, texture, x, y, size, size, d[0], d[1]);
            for (int row = 0; row < radius; row++) {
                int cut = (int)Math.ceil(radius - Math.sqrt(Math.max(0, radius * radius - (radius - row - .5) * (radius - row - .5))));
                g.fill(x, y + row, x + cut, y + row + 1, BG);
                g.fill(x + size - cut, y + row, x + size, y + row + 1, BG);
                g.fill(x, y + size - row - 1, x + cut, y + size - row, BG);
                g.fill(x + size - cut, y + size - row - 1, x + size, y + size - row, BG);
            }
        } else {
            String label = PhoneText.tr("gui.huhutalk.gallery.gone");
            float scale = Math.min(PhoneText.scale(.75f), (size - 4f) / Math.max(1, font.width(label)));
            ModernInk.draw(g, font, label, x + (size - font.width(label) * scale) / 2f, y + (size - font.lineHeight * scale) / 2f, 0xFFCCCCCC, scale);
        }
        if (on) {
            int line = Math.max(1, PhoneText.px(2));
            g.fill(x + radius, y, x + size - radius, y + line, ACCENT);
            g.fill(x + radius, y + size - line, x + size - radius, y + size, ACCENT);
            g.fill(x, y + radius, x + line, y + size - radius, ACCENT);
            g.fill(x + size - line, y + radius, x + size, y + size - radius, ACCENT);
        }
        if (selecting) {
            int dot = Math.min(size - 2, Math.max(8, size / 5));
            int inset = Math.min(3, (size - dot) / 2);
            int dx = x + size - dot - inset;
            int dy = y + inset;
            PhoneShapes.fillRoundedRect(g, dx, dy, dot, dot, dot / 2, on ? ACCENT : 0xAA222222);
            if (on) {
                int c = 0xFF27221A;
                for (int i = 0; i < Math.max(2, dot / 4); i++) g.fill(dx + dot / 4 + i, dy + dot / 2 + i, dx + dot / 4 + i + 2, dy + dot / 2 + i + 2, c);
                for (int i = 0; i < Math.max(2, dot / 3); i++) g.fill(dx + dot / 2 + i, dy + dot * 3 / 4 - i, dx + dot / 2 + i + 2, dy + dot * 3 / 4 - i + 2, c);
            }
        }
    }
}
