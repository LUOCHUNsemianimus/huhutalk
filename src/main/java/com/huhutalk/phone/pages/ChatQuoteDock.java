package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Shared composer quote strip, with a separate trailing cancel cell. */
record ChatQuoteDock(int width, int height) {
    static ChatQuoteDock fit(int width, int height, Quote quote) {
        return fit(width, height, height, quote);
    }

    static ChatQuoteDock fit(int width, int height, int budget, Quote quote) {
        int preferred = quote == null ? 0 : PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(.8f))
                + PhoneText.px(8);
        return layout(width, height, budget, preferred);
    }

    static ChatQuoteDock layout(int width, int height, int budget, int preferred) {
        return new ChatQuoteDock(width, Math.min(preferred, Math.max(0, Math.min(height / 6, budget))));
    }

    int cancelX() { return width - Math.min(width / 2, Math.max(14, height)); }

    boolean contains(double x, double y, int inputY) {
        return x >= 0 && x < width && y >= inputY - height && y < inputY;
    }

    boolean cancelAt(double x, double y, int inputY) {
        return contains(x, y, inputY) && x >= cancelX();
    }

    void render(GuiGraphics g, Font font, int x, int inputY, Quote quote) {
        if (height <= 0 || width <= 0 || quote == null) return;
        int y = inputY - height;
        int split = cancelX();
        int ink = 0xFF503C51;
        float scale = Math.min(PhoneText.scale(.8f), Math.max(1, height - 2) / (float) font.lineHeight);
        g.fill(x, y, x + width, inputY, 0xFFF2DFE7);
        g.fill(x, y, x + width, y + 1, 0xFFD6BBC9);
        g.fill(x + split, y + 1, x + width, inputY, 0xFFEAD1DD);
        String label = (quote.author() + ": " + quote.preview()).replace('\r', ' ').replace('\n', ' ');
        PhoneText.drawLeftIn(g, font, label, x, y, split, height, PhoneText.px(4), ink, scale);
        float cancelScale = Math.min(scale, (width - split) / (float) Math.max(1, font.width("\u00d7")));
        PhoneText.drawCenteredIn(g, font, "\u00d7", x + split, y, width - split, height, ink, cancelScale);
    }
}
