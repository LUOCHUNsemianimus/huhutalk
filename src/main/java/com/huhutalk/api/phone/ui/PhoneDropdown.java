package com.huhutalk.api.phone.ui;

import com.huhutalk.client.theme.ThemeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.function.IntConsumer;

/**
 * 点击展开的下拉选择器。形态与内置「SOS 工作模式」一致：
 * 收起时是一个圆角框（当前项 + 右侧 ▼），点开后在其<b>下方</b>列出选项，滚动或点击选择。
 *
 * <h2>⚠ 展开时会画到自己的矩形之外</h2>
 * 展开的列表绘制在控件<b>下方</b>，高度是 {@link #expandedHeight()}。因此：
 * <ol>
 *   <li>页面布局要为它<b>额外预留</b> {@link #expandedHeight()} 的高度
 *       （{@link PhoneRow} 的 {@code extraHeight()} 已经处理了这一点）；</li>
 *   <li>它必须<b>最后渲染</b>，否则会被后面的行盖住。</li>
 * </ol>
 *
 * <pre>{@code
 * PhoneDropdown dd = new PhoneDropdown()
 *         .options("种地", "伐木", "采石")
 *         .selected(index)
 *         .onChange(i -> send(i));
 * PhoneRow row = PhoneRow.of("工作模式", dd).bounds(0, y, w, rowH);
 * }</pre>
 */
public final class PhoneDropdown extends PhoneWidget {

    /** 展开时最多同时显示多少行 */
    public static final int VISIBLE_ROWS = 5;
    /** 每行高度（像素，随字体倍率缩放） */
    private static final int ROW_HEIGHT_PX = 14;
    /** 收起态框体高度（像素，随字体倍率缩放） */
    private static final int BOX_HEIGHT_PX = 20;
    /** 文字左右留白 */
    private static final int PAD_PX = 6;

    private String[] options = new String[0];
    private int selected = 0;
    /** 开合动画状态：目标开合、当前进度与可见高度都由它统一持有 */
    private final PhoneDropdownAnimation animation = new PhoneDropdownAnimation();
    private IntConsumer onChanged;
    private Integer boxBg;
    private Integer boxText;
    private Integer listBg;
    private Integer highlightBg;

    /** 设置选项（会重置选中项为 0，除非之前选中仍在范围内）。 */
    public PhoneDropdown options(String... values) {
        this.options = values == null ? new String[0] : values.clone();
        if (selected >= options.length) {
            selected = 0;
        }
        return this;
    }

    /** 设为选中项（自动钳制）；<b>不</b>触发回调。 */
    public PhoneDropdown selected(int index) {
        if (options.length == 0) {
            this.selected = 0;
        } else {
            this.selected = Math.max(0, Math.min(index, options.length - 1));
        }
        return this;
    }

    public int selected() {
        return selected;
    }

    /** 当前选中项的显示文本；无选项时为空串。 */
    public String selectedText() {
        return (selected >= 0 && selected < options.length) ? options[selected] : "";
    }

    /** 目标开合状态（收起动画播放期间仍返回 false）。 */
    public boolean expanded() {
        return animation.isOpen();
    }

    /** 程序化开合（不会触发 {@link #onChange}）；默认走共用开合动画。 */
    public PhoneDropdown setExpanded(boolean open) {
        animation.setOpen(open);
        return this;
    }

    /** 立即结束当前开合动画，停在目标状态（控件已不可见时用，避免空跑补间）。 */
    public PhoneDropdown finishExpansion() {
        animation.reset(animation.isOpen());
        return this;
    }

    /** 当前开合进度 0..1；供自检页等展示中间态。 */
    public float expansionProgress() {
        return animation.progress();
    }

    /** 是否仍在开合补间中。 */
    public boolean animating() {
        return animation.isAnimating();
    }

    /** 用户选中某项时回调。 */
    public PhoneDropdown onChange(IntConsumer listener) {
        this.onChanged = listener;
        return this;
    }

    /** 自定义配色；不设则取主题的 {@code cardBg} / {@code textPrimary} / {@code accentSoft}。 */
    public PhoneDropdown colors(int boxBg, int boxText, int listBg, int highlightBg) {
        this.boxBg = boxBg;
        this.boxText = boxText;
        this.listBg = listBg;
        this.highlightBg = highlightBg;
        return this;
    }

    /** 每行高度。 */
    public int rowHeight() {
        return PhoneText.px(ROW_HEIGHT_PX);
    }

    /**
     * 展开时列表占用的额外高度。开合动画中返回<b>当前可见高度</b>，
     * 因此 {@link PhoneRow} 的布局与页面滚动边界会跟着动画平滑变化；收起结束为 0。
     */
    public int expandedHeight() {
        return animation.visibleHeight(fullExpandedHeight());
    }

    /** 完全展开时列表的总高度（不受动画影响）。 */
    private int fullExpandedHeight() {
        return Math.min(VISIBLE_ROWS, options.length) * rowHeight();
    }

    @Override
    public LayoutHint layoutHint() {
        return LayoutHint.STACKED;
    }

    @Override
    public int preferredWidth(Font font) {
        return 0; // 撑满可用宽度
    }

    @Override
    public int preferredHeight(Font font) {
        return PhoneText.px(BOX_HEIGHT_PX);
    }

    @Override
    public void render(GuiGraphics g, int originX, int originY) {
        int w = width();
        int h = height();
        if (w <= 0 || h <= 0) {
            return;
        }
        Font font = Minecraft.getInstance().font;
        int x = originX + x();
        int y = originY + y();

        int bg = boxBg != null ? boxBg : ThemeManager.getActive().cardBg();
        int text = boxText != null ? boxText : ThemeManager.getActive().textPrimary();
        int list = listBg != null ? listBg : ThemeManager.getActive().cardBg();
        int hi = highlightBg != null ? highlightBg : ThemeManager.getActive().accentSoft();

        // 收起态框体
        int radius = Math.min(6, h / 2);
        PhoneShapes.fillRoundedRect(g, x, y, w, h, radius, bg);
        int arrowWidth = Math.min(PhoneText.px(14), Math.max(1, w / 3));
        drawOption(g, font, selectedText(), x, y, w - arrowWidth, h, text);
        PhoneText.drawCenteredIn(g, font, animation.isOpen() ? "▲" : "▼",
                x + w - arrowWidth, y, arrowWidth, h,
                ThemeManager.getActive().accent(), Math.min(PhoneText.scale(0.6f), arrowWidth / 8f));

        // 展开态列表（画在自己的矩形之外，调用方必须最后渲染它）。
        // 高度取动画的可见高度；只绘制完整可见的行，绘制与命中共用 visibleRows。
        int totalRows = Math.min(VISIBLE_ROWS, options.length);
        int listH = animation.visibleHeight(totalRows * rowHeight());
        if (listH <= 0 || totalRows == 0) {
            return;
        }
        int rowH = rowHeight();
        int rows = animation.visibleRows(rowH, totalRows);
        int listTop = y + h;
        PhoneShapes.fillRoundedRect(g, x, listTop, w, listH, radius, list);
        for (int i = 0; i < rows; i++) {
            int rowY = listTop + i * rowH;
            if (i == selected) {
                PhoneShapes.fillRoundedRect(g, x + 1, rowY, w - 2, rowH, Math.min(4, rowH / 2), hi);
            }
            drawOption(g, font, options[i], x, rowY, w, rowH, text);
        }
    }

    private static void drawOption(GuiGraphics g, Font font, String label, int x, int y, int w, int h, int color) {
        if (w <= 0) return;
        int pad = Math.min(PhoneText.px(PAD_PX), w / 6);
        float scale = Math.min(PhoneText.scale(1.0f), (w - 2f * pad) / Math.max(1, font.width(label)));
        scale = Math.min(scale, h / (float) font.lineHeight);
        PhoneText.draw(g, font, label, x + pad, y + (h - PhoneText.height(font, scale)) / 2f, color, scale);
    }

    @Override
    public boolean mousePressed(double px, double py, int button) {
        if (!enabled() || !isPrimaryPress(button)) {
            return false;
        }
        if (animation.isOpen()) {
            int index = listIndexAt(px, py);
            if (index >= 0) {
                animation.setOpen(false);
                select(index);
                return true;
            }
            if (hit(px, py)) {
                animation.setOpen(false);
                return true;
            }
            return false;
        }
        if (hit(px, py)) {
            animation.setOpen(true);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double delta) {
        if (!animation.isOpen() || options.length == 0) {
            return false;
        }
        int next = Math.max(0, Math.min(selected + (delta > 0 ? 1 : -1), options.length - 1));
        if (next != selected) {
            select(next);
        }
        return true; // 展开时吃掉滚轮，避免同时把页面滚了
    }

    /** 点落在展开列表的第几行；不在则 -1。 */
    private int listIndexAt(double px, double py) {
        if (!animation.isOpen() || options.length == 0) {
            return -1;
        }
        int rowH = rowHeight();
        int rows = animation.visibleRows(rowH, Math.min(VISIBLE_ROWS, options.length));
        int listTop = y() + height();
        if (px < x() || px >= x() + width()) {
            return -1;
        }
        if (py < listTop || py >= listTop + rows * rowH) {
            return -1;
        }
        return (int) ((py - listTop) / rowH);
    }

    private void select(int index) {
        if (index < 0 || index >= options.length || index == selected) {
            return;
        }
        selected = index;
        if (onChanged != null) {
            onChanged.accept(index);
        }
    }
}
