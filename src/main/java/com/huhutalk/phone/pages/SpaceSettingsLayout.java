package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneWidget;
import com.huhutalk.client.theme.ColorScheme;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 空间设置类子页共用的小布局：分组标题 + 共享圆角卡片 + 卡内细分隔线 + 组下说明 +
 * 底部固定动作条。
 *
 * <p>互动节奏页先落地这套形态，随机点赞页随后直接复用。这里只放「位置/高度/命中」这一层，
 * 不碰网络、保存草稿或业务状态；页面自己把当前草稿交给 {@link Row}，每帧重新排一次即可。
 *
 * <p><b>绘制、内容高度和命中共用同一份 {@link Layout}</b>：{@link #layout} 产出的行 y
 * 已经是内容坐标（含滚动），渲染与命中（{@link Actions#hit}、{@link Row#widget()}）使用同一批矩形。
 */
final class SpaceSettingsLayout {

    /** 卡片左右外边距（基准像素） */
    static final int SIDE_PAD_PX = 8;
    /** 行内左右留白 */
    static final int ROW_PAD_PX = 10;
    /** 行内上下留白 */
    static final int ROW_V_PAD_PX = 6;
    /** 标签与右侧控件、数值之间的间距 */
    static final int WIDGET_GAP_PX = 6;
    /** 分组标题到卡片 */
    static final int TITLE_GAP_PX = 4;
    /** 卡片/说明与下一个分组之间 */
    static final int SECTION_GAP_PX = 12;
    /** 卡片底到组下说明 */
    static final int NOTE_GAP_PX = 3;
    /** 内容区顶部留白 */
    static final int TOP_PAD_PX = 8;
    /** 分组标题左边距 */
    static final int TITLE_PAD_PX = 12;
    /** 卡片圆角 */
    static final int CARD_RADIUS_PX = 8;
    /** 卡内分隔线距卡片左右边 */
    static final int DIVIDER_PAD_PX = 10;
    /** 窄屏下标签至少保留的可读宽度；不足时改为上下排布 */
    static final int MIN_LABEL_PX = 44;

    /** 分组标题缩放 */
    static final float GROUP_SCALE = 0.8f;
    /** 说明文字缩放 */
    static final float NOTE_SCALE = 0.85f;
    /** 动作行/固定按钮文字缩放 */
    static final float ACTION_SCALE = 0.9f;
    /** 导航行右侧箭头；与数值之间沿用 {@link #WIDGET_GAP_PX}。 */
    private static final String NAV_ARROW = "›";

    /** 底部固定动作条：按钮高度与上下留白 */
    private static final int ACTION_BUTTON_H_PX = 28;
    private static final int ACTION_TOP_PAD_PX = 7;
    private static final int ACTION_BOTTOM_PAD_PX = 8;
    private static final int ACTION_SIDE_PAD_PX = 8;
    private static final int ACTION_GAP_PX = 8;

    /** {@link Actions#hit} 的返回值。 */
    static final int ACTION_NONE = 0;
    static final int ACTION_CANCEL = 1;
    static final int ACTION_SAVE = 2;

    private SpaceSettingsLayout() {
    }

    private static int px(int pixels) {
        return PhoneText.px(pixels);
    }

    /** 一行：可换行标签 + 可选右侧数值/控件，或说明文字，或可点击动作。 */
    static final class Row {
        private final Supplier<String> label;
        private final Supplier<String> value;
        private final PhoneWidget widget;
        private final Runnable action;
        private final boolean note;
        private final boolean actionRow;
        private final boolean navigation;

        private List<FormattedCharSequence> lines = List.of();
        private int x;
        private int y;
        private int width;
        private int height;
        private int valueX;
        private int valueY;
        private int valueWidth;
        /** 导航行摘要换行后的各行；为空时按单行摘要绘制。 */
        private List<FormattedCharSequence> valueLines = List.of();
        /** 窄屏下「标签在上、值/控件在下」的排布；绘制标签时必须贴着行顶，不能整行居中。 */
        private boolean stacked;
        /** 禁用行不响应点击，并用弱化色绘制，避免把旧摘要当成可提交入口。 */
        private boolean enabled = true;

        private Row(Supplier<String> label, Supplier<String> value, PhoneWidget widget,
                    Runnable action, boolean note, boolean actionRow, boolean navigation) {
            this.label = label;
            this.value = value;
            this.widget = widget;
            this.action = action;
            this.note = note;
            this.actionRow = actionRow;
            this.navigation = navigation;
        }

        int x() {
            return x;
        }

        int y() {
            return y;
        }

        int width() {
            return width;
        }

        int height() {
            return height;
        }

        PhoneWidget widget() {
            return widget;
        }

        Runnable action() {
            return action;
        }

        boolean enabled() {
            return enabled;
        }

        Row enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /** 动作行胶囊左边界（内容坐标）。 */
        int actionX() {
            return x + px(ROW_PAD_PX);
        }

        /** 动作行胶囊上边界（内容坐标）。 */
        int actionY() {
            return y + px(ROW_V_PAD_PX);
        }

        int actionWidth() {
            return Math.max(1, width - 2 * px(ROW_PAD_PX));
        }

        int actionHeight() {
            return Math.max(1, height - 2 * px(ROW_V_PAD_PX));
        }

        /**
         * 控件展开时占用的额外高度（当前只有下拉列表）。这段高度与行高使用同一逻辑游标，
         * 既推开后续行，也计入卡片底色与内容总高，保证卡片底边和滚动范围同步。
         */
        int extraHeight() {
            return widget instanceof PhoneDropdown dropdown ? dropdown.expandedHeight() : 0;
        }

        /**
         * 行命中。动作行只认绘制出来的胶囊矩形，与 {@link #drawRow} 共用同一组
         * {@link #actionX()}/{@link #actionY()}/{@link #actionWidth()}/{@link #actionHeight()}；
         * 其余行沿用整行矩形。
         */
        boolean hit(double px, double py) {
            if (!enabled) {
                return false;
            }
            if (actionRow) {
                return hitRect(actionX(), actionY(), actionWidth(), actionHeight(), px, py);
            }
            return hitRect(x, y, width, height, px, py);
        }
    }

    /** 一个分组：低对比度标题 + 共享卡片行 + 卡片下方说明。 */
    record Group(String title, List<Row> rows, List<Row> notes) {
    }

    static Row note(String text) {
        return new Row(() -> text, null, null, null, true, false, false);
    }

    static Row note(Supplier<String> text) {
        return new Row(text, null, null, null, true, false, false);
    }

    static Row control(String label, String value, PhoneWidget widget) {
        return new Row(() -> label, () -> value, widget, null, false, false, false);
    }

    static Row control(String label, Supplier<String> value, PhoneWidget widget) {
        return new Row(() -> label, value, widget, null, false, false, false);
    }

    static Row control(String label, PhoneWidget widget) {
        return new Row(() -> label, null, widget, null, false, false, false);
    }

    /**
     * 带整行动作的控件行：点控件本身走控件，点行内其它位置走 {@code action}。
     * 随机点赞的开关行用它补上「整行都可点」。
     */
    static Row control(String label, PhoneWidget widget, Runnable action) {
        return new Row(() -> label, null, widget, action, false, false, false);
    }

    /** 卡片内只显示当前数值的一行（没有右侧控件）。 */
    static Row text(String label) {
        return new Row(() -> label, null, null, null, false, false, false);
    }

    static Row action(String label, Runnable action) {
        return new Row(() -> label, null, null, action, false, true, false);
    }

    /** 子页导航行：右侧可带摘要，末尾固定画一个 ›；整行可点。 */
    static Row nav(String label, Runnable action) {
        return new Row(() -> label, null, null, action, false, false, true);
    }

    /** 带右侧摘要的子页导航行，例如「随机点赞  已开启 ›」。 */
    static Row nav(String label, Supplier<String> value, Runnable action) {
        return new Row(() -> label, value, null, action, false, false, true);
    }

    static Group group(String title, List<Row> rows, List<Row> notes) {
        return new Group(title, rows, notes);
    }

    /** 一个分组在内容坐标里的落位。 */
    private record Box(Group group, int titleY, int cardX, int cardY, int cardW, int cardH) {
    }

    /**
     * 整页布局结果。<b>渲染、内容高度和命中都读这一份</b>：
     * {@code totalHeight} 是未滚动的逻辑总高，每行的 y 已换算为内容坐标。
     */
    static final class Layout {
        private final List<Box> boxes = new ArrayList<>();
        private final List<Row> rows = new ArrayList<>();
        private int totalHeight;

        int totalHeight() {
            return totalHeight;
        }

        List<Row> rows() {
            return rows;
        }
    }

    static Layout layout(Font font, int phoneWidth, int scrollOffset, List<Group> groups) {
        int cardX = px(SIDE_PAD_PX);
        int cardW = Math.max(1, phoneWidth - 2 * cardX);
        Layout out = new Layout();
        int y = px(TOP_PAD_PX);

        for (Group group : groups) {
            int titleY = -1;
            if (group.title() != null && !group.title().isBlank()) {
                titleY = scrollY(y, scrollOffset);
                y += PhoneText.height(font, PhoneText.scale(GROUP_SCALE)) + px(TITLE_GAP_PX);
            }

            int cardTop = y;
            for (Row row : group.rows()) {
                layoutRow(row, font, cardX, scrollY(y, scrollOffset), cardW);
                y += row.height();
                // 下拉展开的列表位于组内行与行之间：占位高度用同一游标推开后续行，
                // 同时计入卡片底色，卡内后续行与卡片底边才不会错位。
                y += row.extraHeight();
                out.rows.add(row);
            }
            out.boxes.add(new Box(group, titleY, cardX, scrollY(cardTop, scrollOffset), cardW, y - cardTop));

            if (!group.notes().isEmpty()) {
                y += px(NOTE_GAP_PX);
                for (Row note : group.notes()) {
                    layoutRow(note, font, cardX, scrollY(y, scrollOffset), cardW);
                    y += note.height();
                    out.rows.add(note);
                }
            }
            y += px(SECTION_GAP_PX);
        }
        out.totalHeight = y;
        return out;
    }

    private static int scrollY(int logicalY, int scrollOffset) {
        return logicalY - scrollOffset;
    }

    private static void layoutRow(Row row, Font font, int x, int y, int width) {
        row.x = x;
        row.y = y;
        row.width = width;

        int pad = px(ROW_PAD_PX);
        int vpad = px(ROW_V_PAD_PX);
        float textScale = row.note ? PhoneText.scale(NOTE_SCALE) : PhoneText.scale(1.0f);
        int innerW = Math.max(1, width - 2 * pad);

        int widgetW = row.widget != null ? Math.max(1, row.widget.preferredWidth(font)) : 0;
        int widgetH = row.widget != null ? Math.max(1, row.widget.preferredHeight(font)) : 0;
        int valueW = row.value != null ? PhoneText.width(font, row.value.get(), PhoneText.scale(1.0f)) : 0;
        int lineH = PhoneText.height(font, PhoneText.scale(1.0f));
        int controlH = Math.max(widgetH, lineH);
        // 滑块/下拉这类控件自报 STACKED：标签占一行，控件占满下一行整宽。
        // 开关与 stepper 仍是「标签在左、控件右对齐」，坐标保持与互动节奏页一致。
        if (row.widget != null && row.widget.layoutHint() == PhoneWidget.LayoutHint.STACKED) {
            int valueGap = valueW > 0 ? px(WIDGET_GAP_PX) : 0;
            int wrapW = Math.max(1, innerW - valueGap - valueW);
            row.lines = font.split(Component.literal(row.label.get()),
                    Math.max(1, (int) (wrapW / textScale)));
            int labelH = row.lines.size() * PhoneText.height(font, textScale);
            row.valueWidth = valueW;
            row.valueX = x + width - pad - valueW;
            // 数值与标签同一行（贴行顶），控件在下方占满整宽。
            row.valueY = y + vpad;
            int controlTop = y + vpad + labelH + px(WIDGET_GAP_PX);
            row.height = (controlTop - y) + widgetH + vpad;
            row.widget.bounds(x + pad, controlTop, innerW, widgetH);
            row.stacked = true;
            return;
        }
        // 导航行右侧固定保留「摘要 + ›」的宽度，标签在剩余宽度内换行。
        int arrowW = row.navigation
                ? Math.max(1, PhoneText.width(font, NAV_ARROW, PhoneText.scale(1.0f))) : 0;
        int valueGap = valueW > 0 ? px(WIDGET_GAP_PX) : 0;
        if (row.navigation || row.widget == null && row.value != null) {
            // 左标签、右侧摘要与箭头一起量一次：放不下时先让标签换行，仍不足就改成上下两行。
            row.valueLines = List.of();
            int valueRoom = Math.max(1, innerW - arrowW - valueGap);
            boolean stackValue = valueW > 0
                    && innerW - arrowW - valueGap - valueW < px(MIN_LABEL_PX);
            int labelWrap = stackValue ? innerW
                    : Math.max(1, innerW - arrowW - valueGap - valueW);
            row.lines = font.split(Component.literal(row.label.get()),
                    Math.max(1, (int) (labelWrap / textScale)));
            int labelH = row.lines.size() * PhoneText.height(font, textScale);
            row.valueWidth = valueW;
            row.stacked = stackValue;
            if (stackValue) {
                // 摘要自己也可能超过右栏宽度：在可用宽度内继续换行，保证两项数值都完整显示。
                row.valueLines = font.split(Component.literal(row.value.get()),
                        Math.max(1, (int) (valueRoom / textScale)));
                int valueH = row.valueLines.size() * lineH;
                int valueTop = y + vpad + labelH + px(WIDGET_GAP_PX);
                row.height = (valueTop - y) + valueH + vpad;
                row.valueX = x + width - pad - arrowW - valueGap - valueRoom;
                row.valueY = valueTop;
            } else {
                row.height = labelH + 2 * vpad;
                int arrowX = x + width - pad - arrowW;
                row.valueX = arrowX - valueGap - valueW;
                row.valueY = y + (row.height - lineH) / 2;
            }
            return;
        }

        int reserved = row.widget == null ? 0
                : widgetW + px(WIDGET_GAP_PX) + (valueW > 0 ? valueW + px(WIDGET_GAP_PX) : 0);
        // 窄屏放不下「标签 + 数值 + 控件」时改为上下排布，文字与控件不互相重叠。
        boolean wrapped = row.widget != null && innerW - reserved < px(MIN_LABEL_PX);
        int wrapW = wrapped ? innerW : Math.max(1, innerW - reserved);

        row.lines = font.split(Component.literal(row.label.get()),
                Math.max(1, (int) (wrapW / textScale)));
        int labelH = row.lines.size() * PhoneText.height(font, textScale);
        row.valueWidth = valueW;
        row.stacked = wrapped;

        if (row.widget == null) {
            row.height = labelH + 2 * vpad;
            return;
        }

        if (wrapped) {
            int controlTop = y + vpad + labelH + px(WIDGET_GAP_PX);
            row.height = (controlTop - y) + controlH + vpad;
            int widgetX = x + width - pad - widgetW;
            row.widget.bounds(widgetX, controlTop + (controlH - widgetH) / 2, widgetW, widgetH);
            row.valueX = widgetX - valueGap - valueW;
            row.valueY = controlTop + (controlH - lineH) / 2;
        } else {
            row.height = Math.max(labelH, controlH) + 2 * vpad;
            int widgetX = x + width - pad - widgetW;
            row.widget.bounds(widgetX, y + (row.height - widgetH) / 2, widgetW, widgetH);
            row.valueX = widgetX - valueGap - valueW;
            row.valueY = y + (row.height - lineH) / 2;
        }
    }

    static void render(GuiGraphics g, Font font, Layout layout, int originX, int originY, ColorScheme colors) {
        // 展开的下拉列表画在自己矩形之外：先记下来，等其它行和说明都画完再最后画，
        // 避免被后续行盖住；展开占位已在 layout() 里推开后续行。
        List<Row> overlays = new ArrayList<>();
        for (Box box : layout.boxes) {
            Group group = box.group();
            if (group.title() != null && !group.title().isBlank() && box.titleY() >= 0) {
                PhoneText.draw(g, font, group.title(), originX + px(TITLE_PAD_PX),
                        originY + box.titleY(), colors.textMuted(), PhoneText.scale(GROUP_SCALE));
            }
            if (box.cardH() > 0) {
                PhoneShapes.fillRoundedRect(g, originX + box.cardX(), originY + box.cardY(),
                        box.cardW(), box.cardH(), px(CARD_RADIUS_PX), colors.cardBg());
            }

            List<Row> rows = group.rows();
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (i < rows.size() - 1) {
                    // 分隔线落在展开列表的下方（即下一行的起点），不横穿下拉选项。
                    int dividerY = originY + row.y() + row.height() + row.extraHeight();
                    g.fill(originX + box.cardX() + px(DIVIDER_PAD_PX), dividerY,
                            originX + box.cardX() + box.cardW() - px(DIVIDER_PAD_PX), dividerY + 1,
                            colors.divider());
                }
                if (row.extraHeight() > 0) {
                    overlays.add(row);
                    continue;
                }
                drawRow(g, font, row, originX, originY, colors);
            }
        }
        // 说明排在卡片之后，不参与卡片底色与分隔线。
        for (Box box : layout.boxes) {
            for (Row note : box.group().notes()) {
                drawRow(g, font, note, originX, originY, colors);
            }
        }
        for (Row overlay : overlays) {
            drawRow(g, font, overlay, originX, originY, colors);
        }
    }

    private static void drawRow(GuiGraphics g, Font font, Row row, int originX, int originY,
                                ColorScheme colors) {
        int x = originX + row.x();
        int y = originY + row.y();
        int pad = px(ROW_PAD_PX);

        if (row.actionRow) {
            int buttonX = row.actionX();
            int buttonY = row.actionY();
            int buttonW = row.actionWidth();
            int buttonH = row.actionHeight();
            PhoneShapes.fillRoundedRect(g, originX + buttonX, originY + buttonY, buttonW, buttonH,
                    buttonH / 2, row.enabled ? colors.accentSoft() : colors.neutralBg());
            PhoneText.drawCenteredIn(g, font, row.label.get(), originX + buttonX, originY + buttonY,
                    buttonW, buttonH, row.enabled ? colors.textPrimary() : colors.neutralText(),
                    PhoneText.scale(ACTION_SCALE));
            return;
        }

        float textScale = row.note ? PhoneText.scale(NOTE_SCALE) : PhoneText.scale(1.0f);
        int color = row.note ? colors.textSecondary()
                : row.enabled ? colors.textPrimary() : colors.textMuted();
        int lineH = PhoneText.height(font, textScale);
        int labelH = row.lines.size() * lineH;
        // 叠放时标签贴行顶，值/控件在下方；否则在整行里垂直居中。
        int lineY = row.stacked ? y + px(ROW_V_PAD_PX) : y + (row.height() - labelH) / 2;
        for (FormattedCharSequence line : row.lines) {
            PhoneText.draw(g, font, line, x + pad, lineY, color, textScale);
            lineY += lineH;
        }

        if (row.navigation || row.widget == null && row.value != null) {
            int valueColor = row.enabled ? colors.textPrimary() : colors.textMuted();
            if (row.value != null && !row.valueLines.isEmpty()) {
                int valueLineY = originY + row.valueY;
                for (FormattedCharSequence line : row.valueLines) {
                    PhoneText.draw(g, font, line, originX + row.valueX, valueLineY,
                            valueColor, PhoneText.scale(1.0f));
                    valueLineY += lineH;
                }
            } else if (row.value != null && row.valueWidth > 0) {
                PhoneText.draw(g, font, row.value.get(), originX + row.valueX,
                        originY + row.valueY, valueColor, PhoneText.scale(1.0f));
            }
            if (row.navigation) {
                int arrowW = Math.max(1, PhoneText.width(font, NAV_ARROW, PhoneText.scale(1.0f)));
                PhoneText.draw(g, font, NAV_ARROW, x + row.width() - pad - arrowW,
                        originY + row.valueY,
                        row.enabled ? colors.textSecondary() : colors.textMuted(), PhoneText.scale(1.0f));
            }
            return;
        }

        if (row.widget != null) {
            if (row.value != null && row.valueWidth > 0) {
                PhoneText.draw(g, font, row.value.get(), originX + row.valueX,
                        originY + row.valueY, colors.textPrimary(), PhoneText.scale(1.0f));
            }
            row.widget.render(g, originX, originY);
        }
    }

    // ==================== 底部固定动作条 ====================

    /** 底部取消/保存按钮的几何（内容坐标，与滚动无关）。 */
    static final class Actions {
        private final int y;
        private final int height;
        private final int cancelX;
        private final int saveX;
        private final int buttonWidth;

        private Actions(int y, int height, int cancelX, int saveX, int buttonWidth) {
            this.y = y;
            this.height = height;
            this.cancelX = cancelX;
            this.saveX = saveX;
            this.buttonWidth = buttonWidth;
        }

        int y() {
            return y;
        }

        int height() {
            return height;
        }

        int cancelX() {
            return cancelX;
        }

        int saveX() {
            return saveX;
        }

        int buttonWidth() {
            return buttonWidth;
        }

        /** @return {@link #ACTION_NONE} / {@link #ACTION_CANCEL} / {@link #ACTION_SAVE} */
        int hit(double x, double y) {
            if (hitRect(cancelX, this.y, buttonWidth, height, x, y)) {
                return ACTION_CANCEL;
            }
            if (hitRect(saveX, this.y, buttonWidth, height, x, y)) {
                return ACTION_SAVE;
            }
            return ACTION_NONE;
        }
    }

    /** 动作条总高（用于 {@code PhonePage#bottomInset()}）。 */
    static int actionsHeight() {
        return px(ACTION_TOP_PAD_PX) + px(ACTION_BUTTON_H_PX) + px(ACTION_BOTTOM_PAD_PX);
    }

    static Actions actions(int phoneWidth, int viewHeight) {
        int pad = px(ACTION_SIDE_PAD_PX);
        int gap = px(ACTION_GAP_PX);
        int buttonW = Math.max(1, (phoneWidth - 2 * pad - gap) / 2);
        int y = viewHeight + px(ACTION_TOP_PAD_PX);
        return new Actions(y, px(ACTION_BUTTON_H_PX), pad, pad + buttonW + gap, buttonW);
    }

    static void renderActions(GuiGraphics g, Font font, int originX, int originY, int phoneWidth,
                              int viewHeight, ColorScheme colors, String cancel, String save,
                              boolean cancelEnabled, boolean saveEnabled) {
        Actions actions = actions(phoneWidth, viewHeight);
        g.fill(originX + px(ACTION_SIDE_PAD_PX), originY + viewHeight,
                originX + phoneWidth - px(ACTION_SIDE_PAD_PX), originY + viewHeight + 1,
                colors.divider());
        drawAction(g, font, originX, originY, actions.cancelX(), actions.y(),
                actions.buttonWidth(), actions.height(), cancel,
                colors.cardBg(), colors.textPrimary(), colors.textMuted(), cancelEnabled);
        drawAction(g, font, originX, originY, actions.saveX(), actions.y(),
                actions.buttonWidth(), actions.height(), save,
                saveEnabled ? colors.accent() : colors.neutralBg(),
                colors.topBarText(), colors.neutralText(), saveEnabled);
    }

    private static void drawAction(GuiGraphics g, Font font, int originX, int originY,
                                   int x, int y, int width, int height, String label,
                                   int background, int textColor, int disabledTextColor,
                                   boolean enabled) {
        PhoneShapes.fillRoundedRect(g, originX + x, originY + y, width, height, height / 2,
                background);
        float scale = PhoneText.scale(ACTION_SCALE);
        String shown = PhoneText.truncate(font, label, Math.max(0, width - 2 * px(4)), scale);
        PhoneText.drawCenteredIn(g, font, shown, originX + x, originY + y, width, height,
                enabled ? textColor : disabledTextColor, scale);
    }

    private static boolean hitRect(int x, int y, int w, int h, double px, double py) {
        return px >= x && px < x + w && py >= y && py < y + h;
    }
}
