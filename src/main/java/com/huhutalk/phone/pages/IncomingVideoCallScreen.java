package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.voice.PlayerIncomingCallUi;
import com.huhutalk.client.voice.PlayerIncomingCallUi.IncomingCall;
import com.huhutalk.phone.pages.VideoCallControls.Button;
import com.huhutalk.phone.pages.VideoCallControls.Icon;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** The phone's lock-screen presentation of one verified incoming video call. */
public final class IncomingVideoCallScreen {
    private IncomingVideoCallScreen() {}

    public static void render(GuiGraphics g, IncomingCall call, int x, int y, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        int avatar = Math.max(1, width * 2 / 5);
        int nameHeight = Math.max(1, width / 6);
        int gap = Math.max(1, width / 14);
        int top = y + (height - avatar - gap - nameHeight) / 2;
        call.drawAvatar(g, x + (width - avatar) / 2, top, avatar);
        float scale = PhoneText.scale(1.15f);
        String label = PhoneText.truncate(mc.font, call.name(false), Math.max(1, width - 2 * gap), scale);
        PhoneText.drawCenteredIn(g, mc.font, label, x, top + avatar + gap, width, nameHeight, 0xFFFFFFFF, scale);
        boolean pending = call.answering();
        button(width, height, true).draw(g, x, y, Icon.ANSWER, pending ? VideoCallControls.DISABLED : 0xFF248657, false);
        button(width, height, false).draw(g, x, y, Icon.HANGUP, pending ? VideoCallControls.DISABLED : VideoCallControls.HANGUP, false);
    }

    public static void click(int width, int height, double x, double y, int mouseButton, int action) {
        if (mouseButton != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return;
        if (button(width, height, true).hit(x, y)) PlayerIncomingCallUi.accept();
        else if (button(width, height, false).hit(x, y)) PlayerIncomingCallUi.reject();
    }

    private static Button button(int width, int height, boolean accept) {
        return VideoCallControls.bottomButton(width, height, Math.max(1, width / 4),
                Math.max(1, width / 9), Math.max(1, width / 9), 2, accept ? 0 : 1);
    }
}
