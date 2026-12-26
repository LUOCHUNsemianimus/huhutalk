package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.IncomingCall;
import com.huhutalk.api.phone.demo.DemoPhoneHost.CallDisplay;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.client.voice.DemoCallOverlay;
import com.huhutalk.client.voice.DemoCallSource;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

public final class DemoCallPages {
    private DemoCallPages() {}

    public static void show(DemoSpacePages owner, DemoCallSource calls, IncomingCall call, Group group) {
        var caller = owner.source.subject(call.callerId());
        String name = owner.name(caller);
        String detail = group == null ? PhoneText.tr("gui.huhutalk.chat.tool_video_call") : group.title();
        var members = group == null ? List.of(name)
                : group.memberIds().stream().map(id -> owner.name(owner.source.subject(id))).toList();
        PhoneOverlay.showDemoCall(new DemoCallOverlay(owner, call.display(), name, detail,
                (g, x, y, size) -> owner.avatar(g, caller, x, y, size, 0xFF765783),
                () -> {
                    if (calls.answer(call)) {
                        PhoneOverlay.openDemoVideo(new DemoVideoPage(owner, members, () -> calls.hangUp(call)));
                        PhoneOverlay.clearDemoCall(owner);
                    }
                },
                () -> {
                    if (calls.reject(call)) PhoneOverlay.clearDemoCall(owner);
                }));
    }

    public static int bannerHeight() { return PhoneText.px(48); }

    public static void renderIncoming(GuiGraphics g, DemoCallOverlay call, int x, int y, int width, int height) {
        int avatar = PhoneText.px(20);
        int top = call.display() == CallDisplay.OVERLAY ? 0 : Math.max(0, (height - bannerHeight()) / 2);
        int edge = PhoneText.px(5);
        var font = Minecraft.getInstance().font;
        float scale = PhoneText.scale(0.85F);
        boolean modern = ChatPage.modern();
        if (modern) {
            VideoCallControls.backdrop(g, x, y, width, height);
            ModernInbox.round(g, x + edge, y + top + edge, avatar,
                    () -> call.avatar().draw(g, x + edge, y + top + edge, avatar));
        } else {
            g.fill(x, y, x + width, y + height, 0xFF302433);
            call.avatar().draw(g, x + edge, y + top + edge, avatar);
        }
        int textX = x + 2 * edge + avatar;
        int textWidth = Math.max(1, width - avatar - 3 * edge);
        PhoneText.draw(g, font, PhoneText.truncate(font, call.name(), textWidth, scale),
                textX, y + top + edge, 0xFFFFFFFF, scale);
        PhoneText.draw(g, font, PhoneText.truncate(font, call.detail(), textWidth, scale),
                textX, y + top + 2 * edge + PhoneText.height(font, scale), 0xFFF2CEDF, scale);
        int buttonTop = y + (call.display() == CallDisplay.OVERLAY ? height : top + bannerHeight()) - PhoneText.px(17);
        int half = width / 2;
        if (modern) {
            VideoCallControls.button(g, font, PhoneText.tr("gui.huhutalk.group_video.join"), CallIcon.ANSWER,
                    x, buttonTop, half, PhoneText.px(16), VideoCallControls.ANSWER, scale);
            VideoCallControls.button(g, font, PhoneText.tr("gui.huhutalk.group_video.decline"), CallIcon.HANGUP,
                    x + half, buttonTop, width - half, PhoneText.px(16), VideoCallControls.HANGUP, scale);
            return;
        }
        g.fill(x + 1, buttonTop, x + half - 1, buttonTop + PhoneText.px(16), 0xFF277A55);
        g.fill(x + half + 1, buttonTop, x + width - 1, buttonTop + PhoneText.px(16), 0xFF953A49);
        PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.group_video.join"),
                x, buttonTop, half, PhoneText.px(16), 0xFFFFFFFF, scale);
        PhoneText.drawCenteredIn(g, font, PhoneText.tr("gui.huhutalk.group_video.decline"),
                x + half, buttonTop, width - half, PhoneText.px(16), 0xFFFFFFFF, scale);
    }

    public static boolean clickIncoming(DemoCallOverlay call, double x, double y, int width, int height,
                                        int button, int action) {
        if (y < 0 || y >= height) return false;
        if (action == GLFW.GLFW_PRESS) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) call.reject().run();
            else if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                int end = call.display() == CallDisplay.OVERLAY ? height
                        : Math.max(0, (height - bannerHeight()) / 2) + bannerHeight();
                if (y >= end - PhoneText.px(17) && y < end) {
                    if (x < width / 2) call.accept().run();
                    else call.reject().run();
                }
            }
        }
        return true;
    }
}
