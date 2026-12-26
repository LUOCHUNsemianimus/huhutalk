package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.render.CallIcon;
import com.huhutalk.phone.PhoneOverlay;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Scripted video participants. This page has no camera, microphone or connection. */
public final class DemoVideoPage extends PhonePage {
    private final DemoSpacePages owner;
    private final List<String> members;
    private Runnable hangUp;

    DemoVideoPage(DemoSpacePages owner, List<String> members, Runnable hangUp) {
        this.owner = owner;
        this.members = List.copyOf(members);
        this.hangUp = hangUp;
    }

    public boolean belongsTo(DemoSpacePages owner) { return this.owner == owner; }

    @Override protected String title() { return PhoneText.tr("gui.huhutalk.chat.tool_video_call"); }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int width, int height, float partialTick) {
        int bar = PhoneText.px(22);
        int columns = members.size() > 1 ? 2 : 1;
        int rows = (members.size() + columns - 1) / columns;
        int tileHeight = Math.max(1, (height - bar) / rows);
        int tileWidth = Math.max(1, width / columns);
        float scale = PhoneText.scale(0.9F);
        boolean modern = ChatPage.modern();
        if (modern) VideoCallControls.backdrop(g, x, y, width, height);
        else g.fill(x, y, x + width, y + height, 0xFF1B1920);
        for (int index = 0; index < members.size(); index++) {
            int left = x + tileWidth * (index % columns);
            int top = y + tileHeight * (index / columns);
            g.fill(left + 1, top + 1, left + tileWidth - 1, top + tileHeight - 1, 0xFF392D40);
            String label = PhoneText.truncate(font(), members.get(index), tileWidth - 4, scale);
            PhoneText.drawCenteredIn(g, font(), label, left, top, tileWidth, tileHeight, 0xFFFFFFFF, scale);
        }
        if (modern) {
            VideoCallControls.button(g, font(), PhoneText.tr("gui.huhutalk.group_video.end_call"),
                    CallIcon.HANGUP, x, y + height - bar, width, bar, VideoCallControls.HANGUP, scale);
            return;
        }
        g.fill(x + 1, y + height - bar, x + width - 1, y + height - 1, 0xFF953A49);
        PhoneText.drawCenteredIn(g, font(), PhoneText.tr("gui.huhutalk.group_video.end_call"),
                x, y + height - bar, width, bar, 0xFFFFFFFF, scale);
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || action != GLFW.GLFW_PRESS
                || y < contentViewHeight() - PhoneText.px(22)) return false;
        PhoneOverlay.popPage();
        return true;
    }

    @Override public void onClose() {
        if (hangUp == null) return;
        Runnable action = hangUp;
        hangUp = null;
        action.run();
    }
}
