package com.huhutalk.phone.pages;


import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

final class SettingsSearchScreen extends Screen {
    private final java.util.function.Consumer<String> submit;
    private EditBox input;
    private String text;

    SettingsSearchScreen(String query, java.util.function.Consumer<String> submit) {
        super(Component.literal(SettingsGuide.tr("search")));
        this.text = query;
        this.submit = submit;
    }

    @Override protected void init() {
        int w = Math.min(260,width-24), x = (width-w)/2, y = height/2-16;
        input = addRenderableWidget(new EditBox(font,x,y,w,20,title));
        input.setMaxLength(64);
        input.setValue(text);
        input.setResponder(v -> text = v);
        setInitialFocus(input);
        int half = (w-6)/2;
        addRenderableWidget(Button.builder(Component.literal(SettingsGuide.tr("find")), b -> accept())
                .bounds(x,y+26,half,20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL,b -> onClose()).bounds(x+half+6,y+26,half,20).build());
    }

    private void accept() {
        onClose();
        submit.accept(text.strip());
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
    }
    @Override public boolean isPauseScreen() { return false; }
}
