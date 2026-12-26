package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Stable row space, with the image fitted against its side of the conversation. */
record ChatImageLayout(int left, int top, int width, int height) {
    static int rowHeight(boolean sticker) {
        return PhoneText.px(sticker ? 38 : 76);
    }

    static ChatImageLayout fit(int x, int y, int phoneWidth, boolean own, boolean sticker, int[] source) {
        int inset = PhoneText.px(6);
        return fit(x, y, phoneWidth, own, sticker, source, inset, inset);
    }

    static ChatImageLayout fit(int x, int y, int phoneWidth, boolean own, boolean sticker, int[] source,
                               int inset, int oppositeEdge) {
        inset = Math.min(inset, Math.max(0, phoneWidth - 1));
        int maxWidth = Math.max(1, Math.min(phoneWidth - inset - oppositeEdge, PhoneText.px(sticker ? 38 : 96)));
        int maxHeight = rowHeight(sticker);
        float scale = Math.min((float) maxWidth / source[0], (float) maxHeight / source[1]);
        if (sticker) scale = Math.min(scale, 1.0f);
        int width = Math.max(1, Math.round(source[0] * scale));
        int height = Math.max(1, Math.round(source[1] * scale));
        return new ChatImageLayout(x + (own ? phoneWidth - width - inset : inset), y, width, height);
    }

    boolean contains(double x, double y) {
        return x >= left && x < left + width && y >= top && y < top + height;
    }

    void draw(GuiGraphics graphics, ResourceLocation texture, int[] source) {
        PhoneImages.draw(graphics, texture, left, top, width, height, source[0], source[1]);
    }
}
