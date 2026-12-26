package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.GuiGraphics;

final class SpaceForwardLayout {
    interface Avatar {
        void draw(int x, int y, int size);
    }

    private SpaceForwardLayout() {}

    static void draw(SpacePhonePage page, GuiGraphics g, int x, int y, int width, int height,
                     String name, Avatar avatar, boolean enabled) {
        int pad = page.pad();
        int innerWidth = Math.max(0, width - 2 * pad);
        if (innerWidth == 0) return;
        int size = Math.min(height - pad, innerWidth / 3);
        if (size > 0) avatar.draw(x + pad, y + (height - size) / 2, size);
        int textOffset = size > 0 ? size + pad : 0;
        int textWidth = Math.max(0, innerWidth - textOffset);
        float scale = page.topBarTextScale();
        var colors = page.uiColors();
        var font = page.uiFont();
        String label = PhoneText.truncate(font, name, textWidth, scale);
        PhoneText.drawLeftIn(g, font, label, x + pad + textOffset, y, textWidth, height,
                0, enabled ? colors.textPrimary() : colors.textSecondary(), scale);
        g.fill(x + pad, y + height - 1, x + width - pad, y + height, colors.divider());
    }
}
