package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.core.social.AutonomyService;
import com.huhutalk.core.social.AutonomyService.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import java.util.List;

/** A local timeline row; it never enters the group's message history. */
final class AutonomyNotice {
    private AutonomyNotice() {}
    private static String tr(String key) { return PhoneText.tr("gui.huhutalk.autonomy.notice." + key); }
    private static float scale() { return PhoneText.scale(.8f); }
    private static int gap() { return PhoneText.px(5); }
    private static int line(Font font) { return PhoneText.height(font, scale()) + PhoneText.px(3); }
    private static List<FormattedCharSequence> wrap(Font font, String text, int width) {
        return font.split(Component.literal(text), Math.max(1, (int)(width / scale())));
    }
    static boolean world(Notice n) { return n == Notice.WORLD_CALLS || n == Notice.WORLD_EVENTS || n == Notice.WORLD_RESERVE; }
    static boolean allowed(State s, Notice n, int button) {
        if (button < 1 || s == null || s.notice() != n || n == Notice.PAYMENT_OTHER || AutonomyClient.pending()) return false;
        return AutonomyService.eligible(action(n, button), s);
    }
    static Action action(Notice n, int button) {
        return world(n) ? (button == 1 ? Action.RESET_WORLD : Action.UNLIMIT_WORLD)
                : (button == 1 ? Action.RESET_MINE : Action.UNLIMIT_MINE);
    }
    private static String description(Notice n, State s) {
        return tr(n.name().toLowerCase(java.util.Locale.ROOT)) + (n == Notice.WORLD_EVENTS ? " " + tr("event_reason") : "") + ((allowed(s, n, 1) || allowed(s, n, 2)) ? "" : " " + tr(world(n) ? "world_disabled" : "payment_disabled"));
    }
    private static String label(int i, Notice n) {
        return tr(i == 0 ? "dismiss" : i == 1 ? "reset" : world(n) ? "unlimit_world" : "unlimit_mine");
    }
    private static int textHeight(Font f, String text, int w) { return wrap(f, text, w).size() * line(f); }
    private static int buttonHeight(Font f, String text, int w) { return textHeight(f, text, w - 2 * gap()) + 2 * gap(); }
    static int height(Font f, int width, Notice n, State s) {
        int w = Math.max(1, width - 4 * gap());
        int h = 2 * gap() + textHeight(f, description(n, s), w);
        for (int i = 0; i < 3; i++) h += gap() + buttonHeight(f, label(i, n), w);
        return h + gap();
    }
    static void draw(GuiGraphics g, Font f, int x, int y, int width, Notice n, State s) {
        int inset = gap(), w = Math.max(1, width - 4 * inset), left = x + 2 * inset;
        PhoneShapes.fillRoundedRect(g, x + inset, y, width - 2 * inset, height(f, width, n, s) - inset, inset,
                ChatPage.modern() ? ModernInbox.paper() : 0xFFF4E9ED);
        int cy = y + inset;
        for (var part : wrap(f, description(n, s), w)) { PhoneText.draw(g, f, part, left, cy, 0xFF55434C, scale()); cy += line(f); }
        for (int i = 0; i < 3; i++) {
            cy += inset;
            String label = label(i, n); int bh = buttonHeight(f, label, w);
            PhoneShapes.fillRoundedRect(g, left, cy, w, bh, inset, i == 0 || allowed(s, n, i) ? 0xFFFFFFFF : 0xFFE1DADD);
            int ly = cy + inset;
            for (var part : wrap(f, label, w - 2 * inset)) {
                PhoneText.drawCenteredIn(g, f, part, left + inset, ly, w - 2 * inset, line(f),
                        i == 0 || allowed(s, n, i) ? 0xFF55434C : 0xFF9B9095, scale()); ly += line(f);
            }
            cy += bh;
        }
    }
    static int hit(Font f, int width, int top, double x, double y, Notice n, State s) {
        int inset = gap(), w = Math.max(1, width - 4 * inset);
        if (x < 2 * inset || x >= 2 * inset + w) return -1;
        int cy = top + inset + textHeight(f, description(n, s), w);
        for (int i = 0; i < 3; i++) {
            cy += inset; int h = buttonHeight(f, label(i, n), w);
            if (y >= cy && y < cy + h) return i;
            cy += h;
        }
        return -1;
    }
}
