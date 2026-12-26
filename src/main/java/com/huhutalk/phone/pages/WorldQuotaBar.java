package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.theme.ColorScheme;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Four choices with the current server setting highlighted. */
final class WorldQuotaBar extends PhoneWidget {
    private static final String[] LABELS = {"SAVE", "DAILY", "ACTIVE", "CUSTOM"};
    private final ColorScheme colors;
    private final int selected;
    private final IntConsumer select;

    WorldQuotaBar(ColorScheme colors, int selected, boolean enabled, IntConsumer select) {
        this.colors = colors;
        this.selected = selected;
        this.select = select;
        setEnabled(enabled);
    }

    @Override public LayoutHint layoutHint() { return LayoutHint.STACKED; }
    @Override public int preferredHeight(Font font) { return PhoneText.px(26); }

    private int edge(int index) {
        return x() + width() * index / LABELS.length;
    }

    @Override public void render(GuiGraphics graphics, int originX, int originY) {
        Font font = Minecraft.getInstance().font;
        int top = originY + y();
        for (int i = 0; i < LABELS.length; i++) {
            int left = originX + edge(i);
            int segment = edge(i + 1) - edge(i);
            if (segment <= 1) continue;
            int fill = i == selected ? colors.accentSoftActive()
                    : enabled() ? colors.accentSoft() : colors.cardBg();
            graphics.fill(left, top, left + segment - 1, top + height(), fill);
            float scale = PhoneText.scale(.82f);
            String label = PhoneText.truncate(font, GroupBudgetPage.tr(LABELS[i]), segment - 1, scale);
            PhoneText.drawCenteredIn(graphics, font, label, left, top, segment - 1, height(),
                    enabled() ? colors.textPrimary() : colors.textSecondary(), scale);
        }
    }

    @Override public boolean mousePressed(double px, double py, int button) {
        if (!enabled() || !isPrimaryPress(button) || !hit(px, py)) return false;
        for (int i = 0; i < LABELS.length; i++) {
            if (px < edge(i + 1)) {
                select.accept(i);
                return true;
            }
        }
        return false;
    }
}
