package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneDropdown;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneStepper;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneSwitch;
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
        private int pad;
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
        private boolean emphasized;
        private boolean formButton;
        private boolean fullWidth;
        private boolean secondary;
        private boolean largeStepper;
        private Runnable editNumber;
        private int numberHeight;
        private double fraction = -1;

        Row usage(long used, int limit) {
            if (limit > 0) fraction = Math.max(0, Math.min(1, (double) used / limit));
            return this;
        }

        Row numberEditor(Runnable edit) {
            editNumber = edit;
            return this;
        }

        boolean editAt(double px, double py) {
            if (!enabled || editNumber == null || !hitRect(valueX, valueY - SpaceSettingsLayout.px(4),
                    valueWidth, numberHeight, px, py)) return false;
            editNumber.run();
            return true;
        }

        Row largeStepper() {
            largeStepper = true;
            return this;
        }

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
            return x + pad;
        }

        /** 动作行胶囊上边界（内容坐标）。 */
        int actionY() {
            return y + px(ROW_V_PAD_PX);
        }

        int actionWidth() {
            return Math.max(1, width - 2 * pad);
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

    static Row emphasis(String label) {
        Row row = text(label);
        row.emphasized = true;
        return row;
    }

    static Row formButton(String label, Runnable action, boolean primary) {
        Row button = action(label, action);
        button.formButton = true;
        button.secondary = !primary;
        return button;
    }

    static Row fullWidthButton(String label, Runnable action, boolean primary) {
        Row button = formButton(label, action, primary);
        button.fullWidth = true;
        return button;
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
    private record Box(Group group, List<FormattedCharSequence> heading, int titleY, int titleX, int cardX, int cardY, int cardW, int cardH) {
    }

    /**
     * 整页布局结果。<b>渲染、内容高度和命中都读这一份</b>：
     * {@code totalHeight} 是未滚动的逻辑总高，每行的 y 已换算为内容坐标。
     */
    static final class Layout {
        private final List<Box> boxes = new ArrayList<>();
        private final List<Row> rows = new ArrayList<>();
        private int totalHeight;
        private boolean modern;

        int totalHeight() {
            return totalHeight;
        }

        List<Row> rows() {
            return rows;
        }
    }

    static Layout layout(Font font, int phoneWidth, int scrollOffset, List<Group> groups) {
        return layout(font, phoneWidth, scrollOffset, groups, false);
    }

    // Only group management opts in. Hit testing and drawing use the same wrapped geometry.
    static Layout groupLayout(Font font, int phoneWidth, int scrollOffset, List<Group> groups) {
        return layout(font, phoneWidth, scrollOffset, groups, ChatPage.modern());
    }

    private static Layout layout(Font font, int phoneWidth, int scrollOffset, List<Group> groups, boolean modern) {
        boolean compact = SpaceSettingsMetrics.compact(phoneWidth, px(128));
        int cardX = px(compact ? 4 : SIDE_PAD_PX);
        int pad = px(compact ? 4 : ROW_PAD_PX);
        int titleX = compact ? cardX + pad : px(TITLE_PAD_PX);
        int cardW = SpaceSettingsMetrics.innerWidth(phoneWidth, cardX);
        Layout out = new Layout();
        out.modern = modern;
        int y = px(TOP_PAD_PX);

        for (Group group : groups) {
            int titleY = -1;
            List<FormattedCharSequence> heading = List.of();
            if (group.title() != null && !group.title().isBlank()) {
                titleY = scrollY(y, scrollOffset);
                float scale = PhoneText.scale(GROUP_SCALE);
                if (modern || compact) {
                    int room = phoneWidth - 2 * titleX;
                    heading = font.split(Component.literal(group.title()), Math.max(1, (int) (room / scale)));
                }
                y += Math.max(1, heading.size()) * PhoneText.height(font, scale) + px(TITLE_GAP_PX);
            }

            int cardTop = y;
            List<Row> rows = group.rows();
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (modern && row.formButton) {
                    int count = buttonCount(font, rows, i, cardW, pad);
                    if (count > 1) {
                        int gap = px(4);
                        int span = cardW - 2 * pad + gap;
                        int height = 0;
                        for (int j = 0; j < count; j++) {
                            Row button = rows.get(i + j);
                            int left = j * span / count;
                            int width = (j + 1) * span / count - left - gap;
                            layoutRow(button, font, cardX + left, scrollY(y, scrollOffset), width + 2 * pad, pad, true, compact);
                            height = Math.max(height, button.height);
                            out.rows.add(button);
                        }
                        for (int j = 0; j < count; j++) rows.get(i + j).height = height;
                        i += count - 1;
                        y += height;
                        continue;
                    }
                }
                layoutRow(row, font, cardX, scrollY(y, scrollOffset), cardW, pad, modern, compact);
                y += row.height();
                if (modern && row.fraction >= 0) y += px(8);
                // 下拉展开的列表位于组内行与行之间：占位高度用同一游标推开后续行，
                // 同时计入卡片底色，卡内后续行与卡片底边才不会错位。
                y += row.extraHeight();
                out.rows.add(row);
            }
            out.boxes.add(new Box(group, heading, titleY, titleX, cardX, scrollY(cardTop, scrollOffset), cardW, y - cardTop));

            if (!group.notes().isEmpty()) {
                y += px(NOTE_GAP_PX);
                for (Row note : group.notes()) {
                    layoutRow(note, font, cardX, scrollY(y, scrollOffset), cardW, pad, modern, compact);
                    y += note.height();
                    out.rows.add(note);
                }
            }
            y += px(SECTION_GAP_PX);
        }
        out.totalHeight = y;
        return out;
    }

    // Pack only adjacent actions from one section. Long translations keep their own row.
    private static int buttonCount(Font font, List<Row> rows, int first, int width, int pad) {
        int widest = px(28);
        int count = 0;
        for (int i = first; i < rows.size() && count < 3; i++) {
            Row row = rows.get(i);
            if (!row.formButton || row.fullWidth) break;
            widest = Math.max(widest, PhoneText.width(font, row.label.get(), PhoneText.scale(ACTION_SCALE)) + px(8));
            if ((count + 1) * widest + count * px(4) > width - 2 * pad) break;
            count++;
        }
        return Math.max(1, count);
    }

    private static int scrollY(int logicalY, int scrollOffset) {
        return logicalY - scrollOffset;
    }

    private static void layoutRow(Row row, Font font, int x, int y, int width, int pad, boolean modern, boolean compact) {
        row.x = x;
        row.y = y;
        row.width = width;

        row.pad = pad;
        int vpad = px(ROW_V_PAD_PX);
        float textScale = row.note ? PhoneText.scale(NOTE_SCALE) : PhoneText.scale(1.0f);
        int innerW = SpaceSettingsMetrics.innerWidth(width, pad);

        if (row.actionRow && (modern || row.fullWidth)) {
            float scale = PhoneText.scale(ACTION_SCALE);
            row.lines = font.split(Component.literal(row.label.get()), Math.max(1, (int) ((innerW - px(8)) / scale)));
            row.height = 2 * vpad + Math.max(px(row.formButton ? 21 : 18), row.lines.size() * PhoneText.height(font, scale) + px(6));
            return;
        }
        int widgetW = row.widget != null ? Math.max(1, row.widget.preferredWidth(font)) : 0;
        int widgetH = row.widget != null ? Math.max(1, row.widget.preferredHeight(font)) : 0;
        int valueW = row.value != null ? PhoneText.width(font, row.value.get(), PhoneText.scale(1.0f)) : 0;
        if (modern && row.largeStepper) {
            widgetW = Math.max(widgetW, px(14));
            widgetH = 2 * widgetW + px(2);
            if (row.editNumber != null) {
                valueW = Math.max(px(25), valueW + px(8));
                row.numberHeight = PhoneText.height(font, PhoneText.scale(1f)) + px(8);
            }
        }
        int lineH = PhoneText.height(font, PhoneText.scale(1.0f));
        int controlH = Math.max(widgetH, lineH);
        // 滑块/下拉这类控件自报 STACKED：标签占一行，控件占满下一行整宽。
        // 开关与 stepper 仍是「标签在左、控件右对齐」，坐标保持与互动节奏页一致。
        if (row.widget != null && row.widget.layoutHint() == PhoneWidget.LayoutHint.STACKED) {
            int valueGap = valueW > 0 ? px(compact ? 3 : WIDGET_GAP_PX) : 0;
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
                ? (modern ? px(11) : Math.max(1, PhoneText.width(font, NAV_ARROW, PhoneText.scale(1.0f)))) : 0;
        int valueGap = valueW > 0 ? px(compact ? 3 : WIDGET_GAP_PX) : 0;
        if (row.navigation || row.widget == null && row.value != null) {
            // 左标签、右侧摘要与箭头一起量一次：放不下时先让标签换行，仍不足就改成上下两行。
            row.valueLines = List.of();
            int valueRoom = Math.max(1, innerW - arrowW - valueGap);
            int minLabel = px(compact ? 34 : modern ? 68 : MIN_LABEL_PX);
            boolean stackValue = valueW > 0
                    && innerW - arrowW - valueGap - valueW < minLabel;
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
                : widgetW + px(compact ? 3 : WIDGET_GAP_PX) + valueW + valueGap;
        // 窄屏放不下「标签 + 数值 + 控件」时改为上下排布，文字与控件不互相重叠。
        boolean wrapped = row.widget != null && innerW - reserved < px(compact ? 34 : MIN_LABEL_PX);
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
            if (!box.heading().isEmpty()) {
                float scale = PhoneText.scale(GROUP_SCALE);
                int top = originY + box.titleY();
                for (var line : box.heading()) {
                    if (layout.modern) ModernInk.draw(g, font, line, originX + box.titleX(), top, ModernInbox.rose(), scale);
                    else PhoneText.draw(g, font, line, originX + box.titleX(), top, colors.textMuted(), scale);
                    top += PhoneText.height(font, scale);
                }
            } else if (group.title() != null && !group.title().isBlank() && box.titleY() >= 0) {
                PhoneText.draw(g, font, group.title(), originX + box.titleX(),
                        originY + box.titleY(), colors.textMuted(), PhoneText.scale(GROUP_SCALE));
            }
            if (box.cardH() > 0 && layout.modern) {
                ModernProfile.card(g, originX + box.cardX(), originY + box.cardY(), box.cardW(), box.cardH());
            } else if (box.cardH() > 0) {
                PhoneShapes.fillRoundedRect(g, originX + box.cardX(), originY + box.cardY(),
                        box.cardW(), box.cardH(), px(CARD_RADIUS_PX), colors.cardBg());
            }

            List<Row> rows = group.rows();
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (layout.modern && row.fraction >= 0) {
                    int left = originX + row.x + px(10), top = originY + row.y + row.height;
                    int width = Math.max(1, row.width - px(20)), height = px(3);
                    PhoneShapes.fillRoundedRect(g, left, top, width, height, height / 2, com.huhutalk.client.theme.ThemeManager.modern(0xFFF3E5EB));
                    int filled = (int)Math.round(width * row.fraction);
                    if (filled > 0) PhoneShapes.fillRoundedRect(g, left, top, filled, height,
                            Math.min(filled, height) / 2, ModernInbox.rose());
                }
                if (i < rows.size() - 1 && row.y() != rows.get(i + 1).y()) {
                    // 分隔线落在展开列表的下方（即下一行的起点），不横穿下拉选项。
                    int dividerY = originY + row.y() + row.height() + row.extraHeight()
                            + (layout.modern && row.fraction >= 0 ? px(8) : 0);
                    g.fill(originX + box.cardX() + px(DIVIDER_PAD_PX), dividerY,
                            originX + box.cardX() + box.cardW() - px(DIVIDER_PAD_PX), dividerY + 1,
                            layout.modern ? 0xFFF0E8ED : colors.divider());
                }
                if (row.extraHeight() > 0) {
                    overlays.add(row);
                    continue;
                }
                drawRow(g, font, row, originX, originY, colors, layout.modern);
            }
        }
        // 说明排在卡片之后，不参与卡片底色与分隔线。
        for (Box box : layout.boxes) {
            for (Row note : box.group().notes()) {
                drawRow(g, font, note, originX, originY, colors, layout.modern);
            }
        }
        for (Row overlay : overlays) {
            drawRow(g, font, overlay, originX, originY, colors, layout.modern);
        }
    }

    private static void drawRow(GuiGraphics g, Font font, Row row, int originX, int originY,
                                ColorScheme colors, boolean modern) {
        int x = originX + row.x();
        int y = originY + row.y();
        int pad = row.pad;

        if (row.actionRow) {
            int buttonX = row.actionX();
            int buttonY = row.actionY();
            int buttonW = row.actionWidth();
            int buttonH = row.actionHeight();
            if (modern || row.fullWidth) {
                int left = originX + buttonX, top = originY + buttonY;
                int background = modern
                        ? !row.enabled ? 0xFFEFE9ED : row.secondary
                            ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED) : ModernInbox.rose()
                        : row.enabled ? colors.accentSoft() : colors.neutralBg();
                int foreground = modern
                        ? !row.enabled ? ModernInbox.muted() : row.secondary ? ModernInbox.rose() : -1
                        : row.enabled ? colors.textPrimary() : colors.neutralText();
                PhoneShapes.fillRoundedRect(g, left, top, buttonW, buttonH, modern ? px(5) : buttonH / 2,
                        background);
                float scale = PhoneText.scale(ACTION_SCALE);
                int lineHeight = PhoneText.height(font, scale);
                int ty = top + (buttonH - row.lines.size() * lineHeight) / 2;
                for (var line : row.lines) {
                    float tx = left + (buttonW - font.width(line) * scale) / 2f;
                    if (modern) ModernInk.draw(g, font, line, tx, ty, foreground, scale);
                    else PhoneText.draw(g, font, line, tx, ty, foreground, scale);
                    ty += lineHeight;
                }
                return;
            }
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
        if (modern) color = row.note || !row.enabled ? ModernInbox.muted() : row.emphasized ? ModernInbox.rose() : ModernInbox.ink();
        int lineH = PhoneText.height(font, textScale);
        int labelH = row.lines.size() * lineH;
        // 叠放时标签贴行顶，值/控件在下方；否则在整行里垂直居中。
        int lineY = row.stacked ? y + px(ROW_V_PAD_PX) : y + (row.height() - labelH) / 2;
        for (FormattedCharSequence line : row.lines) {
            if (modern) ModernInk.draw(g, font, line, x + pad, lineY, color, textScale * .92f);
            else PhoneText.draw(g, font, line, x + pad, lineY, color, textScale);
            lineY += lineH;
        }

        if (modern) {
            drawModernControl(g, font, row, originX, originY);
            return;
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

    private static void drawModernControl(GuiGraphics g, Font font, Row row, int ox, int oy) {
        boolean enabled = row.enabled && (row.widget == null || row.widget.enabled());
        int ink = enabled ? ModernInbox.rose() : ModernInbox.muted();
        int y = oy + row.valueY;
        float scale = PhoneText.scale(1f);
        if (!row.valueLines.isEmpty()) {
            for (var line : row.valueLines) {
                ModernInk.draw(g, font, line, ox + row.valueX, y, ink, scale);
                y += PhoneText.height(font, scale);
            }
        } else if (row.value != null && row.valueWidth > 0) {
            if (row.editNumber != null) {
                PhoneShapes.fillRoundedRect(g, ox + row.valueX, y - px(4), row.valueWidth,
                        row.numberHeight, px(4), com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED));
                int offset = (row.valueWidth - PhoneText.width(font, row.value.get(), scale)) / 2;
                ModernInk.draw(g, font, row.value.get(), ox + row.valueX + offset, y, ink, scale);
            } else ModernInk.draw(g, font, row.value.get(), ox + row.valueX, y, ink, scale);
        }
        if (row.navigation) {
            ModernInbox.icon(g, 15, ox + row.x + row.width - row.pad, oy + row.y + row.height / 2,
                    px(11), ink, "›");
        }
        if (row.widget == null) return;
        int x = ox + row.widget.x(), top = oy + row.widget.y();
        int w = row.widget.width(), h = row.widget.height();
        if (row.widget instanceof PhoneDropdown dropdown && !dropdown.expanded() && !dropdown.animating()) {
            int arrow = px(12);
            PhoneShapes.fillRoundedRect(g, x, top, w, h, Math.min(h / 3, px(5)),
                    enabled ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E9F1) : 0xFFEFE9ED);
            ModernInbox.line(g, dropdown.selectedText(), x + px(5), top + h / 2, w - arrow - px(9), .84f, ink);
            ModernInbox.icon(g, 14, x + w - arrow / 2 - px(3), top + h / 2, arrow, ink, "⌄");
        } else if (row.widget instanceof PhoneSlider slider) {
            int cy = top + h / 2, radius = px(5), thick = px(3);
            int fill = (int) Math.round(w * slider.value());
            PhoneShapes.fillRoundedRect(g, x, cy - thick/2, w, thick, thick/2, com.huhutalk.client.theme.ThemeManager.modern(0xFFECDDE5));
            if (fill > 0) PhoneShapes.fillRoundedRect(g, x, cy - thick/2, fill, thick, Math.min(thick,fill)/2, ink);
            PhoneShapes.fillRoundedRect(g, x + fill - radius, cy - radius, 2*radius, 2*radius, radius, ink);
            int dot = px(3);
            PhoneShapes.fillRoundedRect(g, x + fill - dot, cy - dot, 2*dot, 2*dot, dot, ModernInbox.paper());
        } else if (row.widget instanceof PhoneStepper) {
            for (int i = 0; i < 2; i++) {
                int ty = top + i * (h - w);
                PhoneShapes.fillRoundedRect(g, x, ty, w, w, w / 3, enabled ? com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED) : 0xFFEFE9ED);
                int cx = x + w / 2, cy = ty + w / 2, d = Math.max(1, w / 4);
                g.fill(cx - d, cy, cx + d + 1, cy + 1, ink);
                if (i == 0) g.fill(cx, cy - d, cx + 1, cy + d + 1, ink);
            }
        } else if (row.widget instanceof PhoneSwitch toggle) {
            int track = toggle.value() ? (enabled ? ModernInbox.rose() : 0xFFC295A6)
                    : (enabled ? 0xFFACA0AB : 0xFFD7CFD4);
            PhoneShapes.fillRoundedRect(g, x, top, w, h, h / 2, track);
            int knob = Math.max(1, h - 2);
            PhoneShapes.fillRoundedRect(g, toggle.value() ? x + w - h + 1 : x + 1, top + 1, knob, knob, knob / 2, -1);
        } else {
            row.widget.render(g, ox, oy);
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

    static void renderGroupActions(GuiGraphics g, Font font, int originX, int originY, int phoneWidth,
                                   int viewHeight, ColorScheme colors, String cancel, String save,
                                   boolean cancelEnabled, boolean saveEnabled) {
        if (!ChatPage.modern()) {
            renderActions(g, font, originX, originY, phoneWidth, viewHeight, colors, cancel, save,
                    cancelEnabled, saveEnabled);
            return;
        }
        Actions a = actions(phoneWidth, viewHeight);
        g.fill(originX, originY + viewHeight, originX + phoneWidth,
                originY + viewHeight + actionsHeight(), ModernProfile.background());
        modernAction(g, font, originX + a.cancelX(), originY + a.y(), a.buttonWidth(), a.height(),
                cancel, cancelEnabled, false);
        modernAction(g, font, originX + a.saveX(), originY + a.y(), a.buttonWidth(), a.height(),
                save, saveEnabled, true);
    }

    private static void modernAction(GuiGraphics g, Font font, int x, int y, int width, int height,
                                     String label, boolean enabled, boolean primary) {
        int background = !enabled ? 0xFFEFE9ED : primary ? ModernInbox.rose() : com.huhutalk.client.theme.ThemeManager.modern(0xFFF9E3ED);
        int color = !enabled ? ModernInbox.muted() : primary ? 0xFFFFFFFF : ModernInbox.rose();
        PhoneShapes.fillRoundedRect(g, x, y, width, height, height / 2, background);
        float scale = PhoneText.scale(ACTION_SCALE);
        String shown = PhoneText.truncate(font, label, Math.max(0, width - 2 * px(4)), scale);
        ModernInk.draw(g, font, shown, x + (width - PhoneText.width(font, shown, scale)) / 2,
                y + (height - PhoneText.height(font, scale)) / 2, color, scale);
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
