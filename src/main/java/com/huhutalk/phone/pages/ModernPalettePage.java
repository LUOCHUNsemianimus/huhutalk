package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneSlider;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.theme.ModernPalette;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Changes remain local until Apply. */
public final class ModernPalettePage extends PhonePage {
    private String selected = HuhuTalkClientSettings.getModernPaletteId();
    private int custom = HuhuTalkClientSettings.getModernCustomRgb();
    private String cachedId = "";
    private int cachedRgb = -1, buttonColor, bubbleColor, previewBackground, previewCard, selectionColor;
    private int cachedColumns = 0, cachedWidth = -1, cachedPad = -1, cachedGap = -1;
    private final PhoneSlider[] sliders = {new PhoneSlider(), new PhoneSlider(), new PhoneSlider()};
    private final SliderGesture sliderGesture = new SliderGesture(sliders);

    public ModernPalettePage() {
        for (int i = 0; i < sliders.length; i++) {
            final int shift = 16 - i * 8;
            sliders[i].setValue((custom >> shift & 255) / 255.0).onChange(v -> {
                custom = (custom & ~(255 << shift)) | ((int)Math.round(v * 255) << shift);
            });
        }
    }
    private int px(int n) { return PhoneText.px(n); }
    private String tr(String key) { return PhoneText.tr("gui.huhutalk.palette." + key); }
    @Override protected String title() { return tr("title"); }
    @Override protected int pageBackground() { return com.huhutalk.client.theme.ThemeManager.modern(0xFFF7F2F5); }
    private float scale() { return PhoneText.scale(.9f); }
    private int line() { return PhoneText.height(font(), scale()); }
    private int row() { return Math.max(px(25), line() + px(12)); }
    private int pad() { return px(10); }
    private int gap() { return px(5); }
    private int columns() {
        int w = width(), p = pad(), g = gap();
        if (cachedColumns == 0 || w != cachedWidth || p != cachedPad || g != cachedGap) {
            int longest = 0;
            for (String id : ModernPalette.IDS) longest = Math.max(longest, PhoneText.width(font(), tr(id), scale()));
            cachedColumns = (w - 2 * p - g) / 2 >= longest + px(30) ? 2 : 1;
            cachedWidth = w; cachedPad = p; cachedGap = g;
        }
        return cachedColumns;
    }
    private int tileWidth() { return (width() - 2 * pad() - (columns() - 1) * gap()) / columns(); }
    private int tileY(int i) { return headerHeight() + (i / columns()) * (row() + gap()); }
    private int headerHeight() { return 2 * (line() + px(5)) + px(8); }
    private int afterTiles() { return headerHeight() + ((ModernPalette.IDS.length + columns() - 1) / columns()) * (row() + gap()); }
    private boolean editingCustom() { return selected.equals("custom"); }
    private int previewY() { return afterTiles() + (editingCustom() ? line() + px(9) + 3 * row() : 0); }
    private int previewHeight() { return 2 * row() + px(12); }
    private int buttonY(int i) { return previewY() + previewHeight() + gap() + i * (row() + gap()); }
    @Override protected int contentHeight() { return buttonY(2) + row() + px(10); }
    private void layoutSliders() {
        int x = pad() + px(46);
        int w = Math.max(1, width() - pad() - px(6) - x);
        for (int i = 0; i < 3; i++) sliders[i].bounds(x, scrollY(afterTiles() + line() + px(9) + i * row()), w, row());
    }
    private void text(GuiGraphics g, String s, int x, int y, int w, int h, int color) {
        float size = Math.min(scale(), Math.max(.01f, (w - px(4)) / (font().width(s) + 1f)));
        ModernInk.draw(g, font(), s, x + px(2), y + (h - PhoneText.height(font(), size)) / 2, color, size);
    }
    private void updatePreview() {
        int rgb = ModernPalette.color(selected, custom);
        if (selected.equals(cachedId) && rgb == cachedRgb) return;
        cachedId = selected; cachedRgb = rgb;
        ModernPalette palette = new ModernPalette(rgb);
        buttonColor = selected.equals("pearl_pink") ? 0xFFA63058 : palette.accent();
        bubbleColor = selected.equals("pearl_pink") ? 0xFFAE395F : palette.accent();
        previewBackground = selected.equals("pearl_pink") ? 0xFFF7F2F5 : palette.map(0xFFF7F2F5);
        previewCard = selected.equals("pearl_pink") ? 0xFFFFFCFD : palette.map(0xFFFFFCFD);
        selectionColor = selected.equals("pearl_pink") ? 0xFFE4D3DE : palette.map(0xFFE4D3DE);
    }
    @Override protected void renderContent(GuiGraphics g, int ox, int oy, int w, int h, float tick) {
        cachedColumns = 0;
        int pad = pad(), line = line();
        updatePreview();
        String applied = HuhuTalkClientSettings.getModernPaletteId();
        text(g, tr("current") + ": " + tr(applied), ox + pad, oy + scrollY(px(3)), w - 2 * pad, line + px(3), 0xFF544A50);
        text(g, tr("draft") + ": " + tr(selected), ox + pad, oy + scrollY(line + px(8)), w - 2 * pad, line + px(3), 0xFF302A30);
        for (int i = 0; i < ModernPalette.IDS.length; i++) {
            String id = ModernPalette.IDS[i];
            int left = pad + (i % columns()) * (tileWidth() + gap()), top = tileY(i), tw = tileWidth();
            boolean chosen = id.equals(selected);
            PhoneShapes.fillRoundedRect(g, ox + left, oy + scrollY(top), tw, row(), px(6), chosen ? selectionColor : 0xFFFFFFFF);
            PhoneShapes.fillRoundedRect(g, ox + left + px(5), oy + scrollY(top) + (row() - px(14))/2, px(14), px(14), px(4), ModernPalette.color(id, custom) | 0xFF000000);
            text(g, tr(id) + (chosen ? " ✓" : ""), ox + left + px(22), oy + scrollY(top), tw - px(24), row(), 0xFF302A30);
        }
        if (editingCustom()) {
            text(g, String.format("#%06X", custom), ox + pad, oy + scrollY(afterTiles()), w - 2 * pad, line + px(5), 0xFF302A30);
            layoutSliders();
            for (int i = 0; i < 3; i++) {
                int top = afterTiles() + line + px(9) + i * row();
                text(g, "RGB".substring(i, i + 1) + " " + (custom >> (16 - i * 8) & 255), ox + pad, oy + scrollY(top), px(42), row(), 0xFF302A30);
                sliders[i].render(g, ox, oy);
            }
        }
        updatePreview();
        int py = oy + scrollY(previewY());
        PhoneShapes.fillRoundedRect(g, ox + pad, py, w - 2 * pad, previewHeight(), px(6), previewBackground);
        PhoneShapes.fillRoundedRect(g, ox + pad + gap(), py + gap(), w - 2 * (pad + gap()), row(), px(6), previewCard);
        text(g, tr("preview_button"), ox + pad + gap(), py + gap(), w - 2 * (pad + gap()), row(), 0xFF302A30);
        PhoneShapes.fillRoundedRect(g, ox + pad + gap(), py + gap() + row() + px(2), w - 2 * (pad + gap()), row(), px(6), bubbleColor);
        text(g, tr("preview_bubble"), ox + pad + gap(), py + gap() + row() + px(2), w - 2 * (pad + gap()), row(), 0xFFFFFFFF);
        String[] keys = {"apply", "cancel", "reset"};
        for (int i = 0; i < keys.length; i++) {
            int by = oy + scrollY(buttonY(i));
            PhoneShapes.fillRoundedRect(g, ox + pad, by, w - 2 * pad, row(), px(6), i == 0 ? buttonColor : 0xFFFFFFFF);
            text(g, tr(keys[i]), ox + pad + gap(), by, w - 2 * (pad + gap()), row(), i == 0 ? 0xFFFFFFFF : 0xFF302A30);
        }
    }
    private boolean inContentView(double x, double y) {
        return SliderGesture.inContentView(x, y, width(), contentViewHeight());
    }

    private boolean startSliderDrag(double x, double y) {
        return sliderGesture.start(x, y, width(), contentViewHeight(), editingCustom(), this::layoutSliders);
    }

    static final class SliderGesture {
        private final PhoneSlider[] sliders;
        private PhoneSlider activeSlider;

        SliderGesture(PhoneSlider[] sliders) {
            this.sliders = sliders;
        }

        static boolean inContentView(double x, double y, int width, int height) {
            return x >= 0 && x < width && y >= 0 && y < height;
        }

        boolean start(double x, double y, int width, int height, boolean editingCustom, Runnable layout) {
            if (!editingCustom || !inContentView(x, y, width, height)) return false;
            cancel();
            layout.run();
            for (PhoneSlider slider : sliders) {
                if (slider.mousePressed(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)) {
                    activeSlider = slider;
                    return true;
                }
            }
            return false;
        }

        void move(double x, double y) {
            if (activeSlider != null) activeSlider.mouseDragged(x, y);
        }

        boolean end(double x, double y) {
            if (activeSlider == null) return false;
            move(x, y);
            cancel();
            return true;
        }

        void cancel() {
            if (activeSlider == null) return;
            // RGB sliders register only onChange, so releasing clears the grab without changing the draft.
            activeSlider.mouseReleased(0, 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            activeSlider = null;
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        cachedColumns = 0;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        if (action == GLFW.GLFW_RELEASE) {
            return sliderGesture.end(x, y);
        }
        if (action != GLFW.GLFW_PRESS || !inContentView(x, y)) return false;
        if (startSliderDrag(x, y)) return true;
        int ly = logicalY(y);
        for (int i = 0; i < ModernPalette.IDS.length; i++) {
            int left = pad() + (i % columns()) * (tileWidth() + gap());
            if (hit(left, tileY(i), tileWidth(), row(), x, ly)) { selected = ModernPalette.IDS[i]; return true; }
        }
        if (hit(pad(), buttonY(0), width() - 2 * pad(), row(), x, ly)) {
            HuhuTalkClientSettings.setModernPalette(selected, custom); PhoneOverlay.requestRedraw(); PhoneOverlay.popPage(); return true;
        }
        if (hit(pad(), buttonY(1), width() - 2 * pad(), row(), x, ly)) { PhoneOverlay.popPage(); return true; }
        if (hit(pad(), buttonY(2), width() - 2 * pad(), row(), x, ly)) {
            selected = "pearl_pink"; custom = 0xDE7E7E;
            for (int i = 0; i < 3; i++) sliders[i].setValue((custom >> (16 - i * 8) & 255) / 255.0);
            return true;
        }
        return false;
    }
    @Override protected void onContentMoved(double x, double y) {
        sliderGesture.move(x, y);
    }

    @Override protected boolean onDragReorderStart(double x, double y) {
        cachedColumns = 0;
        return startSliderDrag(x, y);
    }

    @Override protected void onDragReorderMove(double x, double y) {
        onContentMoved(x, y);
    }

    @Override protected void onDragReorderEnd(double x, double y) {
        sliderGesture.end(x, y);
    }

    @Override protected void onDragReorderCancel() {
        sliderGesture.cancel();
    }

    @Override public void onClose() {
        sliderGesture.cancel();
    }

    @Override public void onPhoneHidden() {
        sliderGesture.cancel();
    }
}
