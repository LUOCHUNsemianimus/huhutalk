package com.huhutalk.phone.pages;

import java.util.function.IntConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Edits a single draft value. The existing section save action still owns the write. */
final class ScheduleNumberScreen extends Screen {
    private final int min, max;
    private final IntConsumer change;
    private String text;
    private EditBox input;
    private Button apply;

    ScheduleNumberScreen(String label, int value, int min, int max, IntConsumer change) {
        super(Component.literal(label));
        this.min = min;
        this.max = max;
        this.change = change;
        text = Integer.toString(value);
    }

    @Override protected void init() {
        int w = Math.min(224, width - 24), x = (width - w) / 2, y = height / 2 - 16;
        input = addRenderableWidget(new EditBox(font, x, y, w, 20, title));
        input.setMaxLength(12);
        input.setValue(text);
        input.moveCursorToEnd(false);
        input.setHighlightPos(0);
        setInitialFocus(input);
        int half = (w - 6) / 2;
        apply = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> accept())
                .bounds(x, y + 42, half, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(x + half + 6, y + 42, half, 20).build());
        input.setResponder(value -> {
            text = value;
            apply.active = valid();
        });
        apply.active = valid();
    }

    private boolean valid() {
        try {
            int value = Integer.parseInt(text.strip());
            return value >= min && value <= max;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private void accept() {
        if (!valid()) return;
        change.accept(Integer.parseInt(text.strip()));
        onClose();
    }

    @Override public boolean keyPressed(int key, int scan, int mods) {
        if (input.isFocused() && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            accept();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override public void render(GuiGraphics g, int x, int y, float tick) {
        super.render(g, x, y, tick);
        g.drawCenteredString(font, title, width / 2, height / 2 - 36, 0xFFFFFFFF);
        String range = GroupChatPage.tr("scene.range", min, max);
        g.drawCenteredString(font, range, width / 2, height / 2 + 13, valid() ? 0xFFFADCE8 : 0xFFFF8585);
    }

    @Override public boolean isPauseScreen() { return false; }
}
