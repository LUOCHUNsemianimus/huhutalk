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
        if (ChatPage.modern()) {
            modernInvite(g, x, y, width, height, name, detail, drawAvatar, pending, outgoing);
            return;
        }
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

    private static void modernInvite(GuiGraphics g, int x, int y, int w, int h,
                                     String name, String detail, DemoCallOverlay.Avatar avatar,
                                     boolean pending, boolean outgoing) {
        VideoCallControls.backdrop(g, x, y, w, h);
        Button accept = button(w, h, true), reject = button(w, h, false);
        int center = x + w / 2;
        int line = Math.max(1, PhoneText.height(Minecraft.getInstance().font, PhoneText.scale(1.18f)));
        int size = Math.max(1, Math.min(w * 2 / 5, reject.y() - 6 * line));
        int top = y + Math.max(1, (reject.y() - size - 3 * line) / 2);
        if (!outgoing && detail != null && !detail.isBlank() && top - y > 3 * line) {
            VideoCallControls.caption(g, PhoneText.tr("gui.huhutalk.player_call.incoming.title"),
                    x + 4, (y + top) / 2, w - 8, PhoneText.scale(.92f), 0xFFFBE8F2);
        }
        int left = center - size / 2;
        VideoCallControls.portrait(g, left, top, size, () -> avatar.draw(g, left, top, size));
        int cy = top + size + line + size / 9;
        VideoCallControls.caption(g, name, x + 4, cy, w - 8, PhoneText.scale(1.18f), -1);
        String subtitle = detail != null && !detail.isBlank() ? detail : PhoneText.tr("gui.huhutalk.player_call.incoming.title");
        VideoCallControls.caption(g, subtitle, x + 4, cy + line * 3 / 2, w - 8, PhoneText.scale(.88f), 0xFFF5CFE2);
        if (!outgoing) accept.draw(g, x, y, Icon.ANSWER,
                pending ? VideoCallControls.DISABLED : VideoCallControls.ANSWER, false);
        reject.draw(g, x, y, Icon.HANGUP, pending ? VideoCallControls.DISABLED : VideoCallControls.HANGUP, false);
        int bottom = reject.y() + reject.size();
        if (!outgoing && h - bottom >= line) {
            int labelWidth = reject.x() - accept.x();
            int labelY = y + bottom + (h - bottom) / 2;
            ModernProfile.center(g, PhoneText.tr("gui.huhutalk.player_call.incoming.accept"),
                    x + accept.x() + (accept.size() - labelWidth) / 2, labelY, labelWidth, .8f, -1);
            ModernProfile.center(g, PhoneText.tr("gui.huhutalk.player_call.incoming.reject"),
                    x + reject.x() + (reject.size() - labelWidth) / 2, labelY, labelWidth, .8f, -1);
        }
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
