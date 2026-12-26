package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;

import java.util.function.IntFunction;

final class ChatItemBubble {
    private static final int PADDING = 6;
    private static final int GAP = 6;
    private static final float LABEL_SCALE = .7f;

    private ChatItemBubble() {}

    record Metrics(int left, int width, int shown, int icon, int padding, String summary, String status) {}

    static int height(Font font) {
        return 17 + iconSize(font) + 2 * textStep(font);
    }

    private static int iconSize(Font font) {
        return Math.max(8, 2 * (textStep(font) - 1));
    }

    private static int textStep(Font font) {
        return Math.max(1, (int) (font.lineHeight * PhoneText.scale(1f))) + 1;
    }

    static int shown(int count, int width, int padding, int icon, int gap) {
        return Math.min(count, Math.min(3, Math.max(0, (width - 2 * padding + gap) / (icon + gap))));
    }

    static int padding(int width) {
        return Math.min(PADDING, (width - 1) / 2);
    }

    static int fittingIcon(int width, int preferredIcon) {
        return Math.min(preferredIcon, width - 2 * padding(width));
    }

    static Metrics measure(Font font, int x, int width, boolean own, int inset, int count, int total,
                           String status, int captionWidth) {
        int edge = Math.min(inset, Math.max(0, (width - 1) / 2));
        int available = Math.max(1, width - 2 * edge);
        int pad = padding(available);
        int icon = fittingIcon(available, iconSize(font));
        int visible = shown(count, available, pad, icon, GAP);
        int hidden = total - visible;
        String summary = hidden > 0 ? PhoneText.tr("gui.huhutalk.chat.and_more_files", hidden) : "";
        int icons = visible * icon + Math.max(0, visible - 1) * GAP;
        int labels = Math.max(PhoneText.width(font, summary, LABEL_SCALE),
                PhoneText.width(font, status, LABEL_SCALE));
        int body = Math.max(icon, Math.max(icons, labels)) + 2 * pad;
        int bubbleWidth = Math.min(available, Math.max(body, captionWidth));
        return new Metrics(ChatPage.textBubbleLeft(x, width, bubbleWidth, own, edge),
                bubbleWidth, visible, icon, pad, summary, status);
    }

    static void draw(GuiGraphics g, Font font, Metrics metrics, int top, int fill, int summaryInk,
                     int stateInk, IntFunction<ItemStack> preview) {
        int height = height(font);
        PhoneShapes.fillRoundedRect(g, metrics.left(), top, metrics.width(), height,
                Math.max(2, height / 5), fill);
        int left = metrics.left() + metrics.padding();
        int icon = metrics.icon();
        int iconTop = top + 6 + (iconSize(font) - icon) / 2;
        for (int i = 0; i < metrics.shown(); i++) {
            int iconLeft = left + i * (icon + GAP);
            ItemStack stack = preview.apply(i);
            PhoneShapes.fillRoundedRect(g, iconLeft, iconTop, icon, icon, 4, 0x33000000);
            if (stack.isEmpty()) continue;
            g.pose().pushPose();
            try {
                g.pose().translate(iconLeft, iconTop, 0);
                g.pose().scale(icon / 16f, icon / 16f, 1);
                g.renderItem(stack, 0, 0);
            } finally {
                g.pose().popPose();
            }
            if (stack.getCount() > 1) {
                String count = String.valueOf(stack.getCount());
                float countWidth = font.width(count) * .6f;
                if (countWidth <= icon) {
                    PhoneText.draw(g, font, count, iconLeft + icon - countWidth, iconTop - 2, 0xFFFFFFFF, .6f);
                }
            }
        }
        int labelWidth = metrics.width() - 2 * metrics.padding();
        int labelY = top + 10 + iconSize(font);
        PhoneText.draw(g, font, PhoneText.truncate(font, metrics.summary(), labelWidth, LABEL_SCALE),
                left, labelY, summaryInk, LABEL_SCALE);
        PhoneText.draw(g, font, PhoneText.truncate(font, metrics.status(), labelWidth, LABEL_SCALE),
                left, labelY + textStep(font), stateInk, LABEL_SCALE);
    }
}
