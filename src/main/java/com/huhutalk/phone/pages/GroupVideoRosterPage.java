package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.network.GroupVideoPayloads.VisibleLine;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

final class GroupVideoRosterPage extends PhonePage {
    @Override protected int pageBackground() { return 0xFF111116; }

    private static final String KEY = "gui.huhutalk.group_video.";
    private final UUID group;
    private final UUID call;
    private List<Row> renderedRows = List.of();
    private int renderedOffset;

    private record Row(VisibleLine line, List<FormattedCharSequence> text, int top, int buttonTop, int bottom) {}

    GroupVideoRosterPage(UUID group, UUID call) {
        this.group = group;
        this.call = call;
    }

    @Override protected String title() {
        return PhoneText.tr(KEY + "transcript");
    }

    private int pad() {
        return Math.max(2, PhoneText.px(5));
    }

    private int buttonHeight() {
        return Math.max(font().lineHeight + 4, PhoneText.px(22));
    }

    private List<Row> layout(int width) {
        var rows = new ArrayList<Row>();
        int top = pad();
        for (var line : GroupVideoClient.visibleLines(group, call)) {
            var text = font().split(Component.literal(line.text()), Math.max(1, width - 4 * pad()));
            int buttonTop = top + 2 * pad() + text.size() * font().lineHeight;
            int bottom = buttonTop + buttonHeight() + pad();
            rows.add(new Row(line, text, top, buttonTop, bottom));
            top = bottom + pad();
        }
        return rows;
    }

    @Override protected int contentHeight() {
        var rows = layout(width());
        return rows.isEmpty() ? 0 : rows.get(rows.size() - 1).bottom() + pad();
    }

    @Override protected void renderContent(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        renderedRows = layout(width);
        renderedOffset = scrollOffset();
        int pad = pad();
        float scale = PhoneText.scale(0.85F);
        if (renderedRows.isEmpty()) {
            PhoneText.drawCenteredIn(graphics, font(), PhoneText.tr(KEY + "transcript_empty"), x, y, width,
                    buttonHeight(), 0xFFFFFFFF, scale);
            return;
        }

        long quote = GroupVideoClient.selectedQuote(group, call);
        for (var row : renderedRows) {
            int top = row.top() - renderedOffset;
            int bottom = row.bottom() - renderedOffset;
            if (bottom <= 0 || top >= height) continue;
            graphics.fill(x + pad, y + top, x + width - pad, y + bottom, 0xFF282832);
            int textY = y + top + pad;
            for (var text : row.text()) {
                graphics.drawString(font(), text, x + 2 * pad, textY, 0xFFFFFFFF, false);
                textY += font().lineHeight;
            }
            int buttonY = y + row.buttonTop() - renderedOffset;
            boolean selected = quote == row.line().sequence();
            graphics.fill(x + 2 * pad, buttonY, x + width - 2 * pad, buttonY + buttonHeight(),
                    selected ? 0xFF246786 : 0xFF464655);
            PhoneText.drawCenteredIn(graphics, font(), PhoneText.tr(KEY + (selected ? "clear_quote" : "quote")),
                    x + 2 * pad, buttonY, width - 4 * pad, buttonHeight(), 0xFFFFFFFF, scale);
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || x < 2 * pad() || x >= width() - 2 * pad()) return false;
        double logicalY = y + renderedOffset;
        for (var row : renderedRows) {
            if (logicalY >= row.buttonTop() && logicalY < row.buttonTop() + buttonHeight()) {
                return GroupVideoClient.toggleQuote(group, row.line());
            }
        }
        return false;
    }
}
