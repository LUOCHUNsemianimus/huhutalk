package com.huhutalk.client.voice;

import com.huhutalk.api.phone.demo.DemoPhoneHost.CallDisplay;
import com.huhutalk.phone.pages.DemoSpacePages;
import net.minecraft.client.gui.GuiGraphics;

/** Presentation for the mounted session notification. */
public record DemoCallOverlay(DemoSpacePages owner, CallDisplay display, String name, String detail,
                              Avatar avatar, Runnable accept, Runnable reject) {
    @FunctionalInterface
    public interface Avatar {
        void draw(GuiGraphics g, int x, int y, int size);
    }
}
