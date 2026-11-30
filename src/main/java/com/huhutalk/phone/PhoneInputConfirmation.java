package com.huhutalk.phone;

import org.lwjgl.glfw.GLFW;

/** One confirmation per input screen session, shared by keyboard and send-button handlers. */
public final class PhoneInputConfirmation {
    private boolean confirmed;

    public boolean keyPressed(int keyCode, Runnable action) {
        // Windows GLFW filters the IME's VK_PROCESSKEY before delivering key events.
        // Committed IME text continues through the screen's charTyped callback.
        if (keyCode != GLFW.GLFW_KEY_ENTER && keyCode != GLFW.GLFW_KEY_KP_ENTER) return false;
        confirm(action);
        return true;
    }

    public void confirm(Runnable action) {
        if (confirmed) return;
        confirmed = true;
        action.run();
    }
}
