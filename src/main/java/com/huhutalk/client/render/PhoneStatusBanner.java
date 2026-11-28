package com.huhutalk.client.render;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.theme.ColorScheme;
import net.minecraft.client.gui.GuiGraphics;

/** Shared background for phone status banners. */
public final class PhoneStatusBanner {
    private PhoneStatusBanner() {}

    public static void render(GuiGraphics graphics, int x, int y, int width, int height, ColorScheme theme) {
        PhoneShapes.fillRoundedRect(graphics, x, y, width, height, PhoneText.px(7),
                0xF2000000 | (theme.cardBg() & 0xFFFFFF));
    }
}
