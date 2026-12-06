package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.voice.DemoCallOverlay;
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
        render(g, x, y, width, height, call.name(false), null, call::drawAvatar, call.answering(), false);
    }

    public static void render(GuiGraphics g, DemoCallOverlay call,
                              int x, int y, int width, int height) {
        render(g, x, y, width, height, call.name(), call.detail(), call.avatar(), false, false);
    }

    static void renderDialing(GuiGraphics g, String maid, String name, boolean video,
                              int x, int y, int width, int height) {
        String kind = PhoneText.tr(video ? "gui.huhutalk.player_call.video" : "gui.huhutalk.player_call.voice");
        String detail = kind + " \u00b7 " + PhoneText.tr("message.huhutalk.voice_call.dialing");
        render(g, x, y, width, height, name, detail,
                (graphics, ax, ay, size) -> com.huhutalk.client.render.PhoneStatusBanner.drawMaidAvatar(
                        graphics, maid, name, ax, ay, size, com.huhutalk.client.theme.ThemeManager.getActive()), false, true);
    }

    static void renderGroupDialing(GuiGraphics g, com.huhutalk.common.chat.GroupChat.Group group,
                                   boolean voice, int x, int y, int width, int height) {
        String kind = PhoneText.tr(voice ? "gui.huhutalk.player_call.voice" : "gui.huhutalk.player_call.video");
        render(g, x, y, width, height, group.name(),
                kind + " · " + PhoneText.tr("message.huhutalk.voice_call.dialing"),
                (graphics, ax, ay, size) -> GroupAvatar.draw(graphics, group, ax, ay, size), false, true);
    }

    static boolean cancelClicked(int width, int height, double x, double y, int mouseButton, int action) {
        return action == GLFW.GLFW_PRESS && (mouseButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT
                || mouseButton == GLFW.GLFW_MOUSE_BUTTON_LEFT && button(width, height, false).hit(x, y));
    }

    private static void render(GuiGraphics g, int x, int y, int width, int height,
                               String name, String detail, DemoCallOverlay.Avatar drawAvatar,
                               boolean pending, boolean outgoing) {
        Minecraft mc = Minecraft.getInstance();
        int avatar = Math.max(1, width * 2 / 5);
        int nameHeight = Math.max(1, width / 6);
        int gap = Math.max(1, width / 14);
        int top = y + (height - avatar - gap - nameHeight) / 2;
        drawAvatar.draw(g, x + (width - avatar) / 2, top, avatar);
        float scale = PhoneText.scale(1.15f);
        String label = PhoneText.truncate(mc.font, name, Math.max(1, width - 2 * gap), scale);
        PhoneText.drawCenteredIn(g, mc.font, label, x, top + avatar + gap, width, nameHeight, 0xFFFFFFFF, scale);
        if (detail != null) {
            String subtitle = PhoneText.truncate(mc.font, detail, Math.max(1, width - 2 * gap), scale);
            PhoneText.drawCenteredIn(g, mc.font, subtitle, x, top + avatar + gap + nameHeight,
                    width, nameHeight, 0xFFE0E0E0, scale);
        }
        if (!outgoing) button(width, height, true).draw(g, x, y, Icon.ANSWER,
                pending ? VideoCallControls.DISABLED : VideoCallControls.ANSWER, false);
        button(width, height, false).draw(g, x, y, Icon.HANGUP, pending ? VideoCallControls.DISABLED : VideoCallControls.HANGUP, false);
    }

    public static void click(int width, int height, double x, double y, int mouseButton, int action) {
        click(width, height, x, y, mouseButton, action, PlayerIncomingCallUi::accept, PlayerIncomingCallUi::reject);
    }

    public static void click(int width, int height, double x, double y, int mouseButton, int action,
                             Runnable accept, Runnable reject) {
        if (mouseButton != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS) return;
        if (button(width, height, true).hit(x, y)) accept.run();
        else if (button(width, height, false).hit(x, y)) reject.run();
    }

    private static Button button(int width, int height, boolean accept) {
        return VideoCallControls.bottomButton(width, height, Math.max(1, width / 4),
                Math.max(1, width / 9), Math.max(1, width / 9), 2, accept ? 0 : 1);
    }
}
