package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhonePage;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

final class ContactInfoPage extends PhonePage {
    private static final String[] ACTIONS = {"call", "file", "message"};
    private final SpaceSubject contact;
    private final String savedName;

    ContactInfoPage(SpaceSubject contact, String savedName) {
        this.contact = contact;
        this.savedName = savedName;
    }

    @Override public void onOpen() {
        if (isMaid() && !MaidAvatarManager.hasAvatar(contact.id()) && !MaidAvatarManager.isCapturing(contact.id())) {
            MaidAvatarManager.captureIfLoaded(contact.id());
        }
    }

    @Override protected String title() { return label("info"); }
    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override
    protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {
        PhoneText.drawCenteredIn(g, font(), "⚙", x + gearX(), y, w - gearX(), h,
                colors().topBarText(), topBarTextScale());
    }

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || x < gearX() || x >= width() || y < 0) return false;
        PhoneOverlay.pushPage(new ContactSettingsPage(contact, name()));
        return true;
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        int cover = Math.min(actionsY() / 2, PhoneText.px(64));
        int avatar = Math.min(Math.min(w / 4, cover), PhoneText.px(40));
        g.fillGradient(x, y, x + w, y + cover, colors().accent(), colors().cardBg());
        int avatarY = cover - avatar / 2;
        SpaceDisplay.avatar(g, contact, x + (w - avatar) / 2, y + avatarY, avatar, colors().textMuted());
        int nameY = avatarY + avatar + pad();
        drawLabel(g, name(), x + pad(), y + nameY, w - 2 * pad(), rowHeight());
        for (int i = 0; i < ACTIONS.length; i++) {
            int left = actionX(i);
            drawButton(g, label(ACTIONS[i]), x + left, y + actionsY(), actionX(i + 1) - left - pad());
        }
    }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action)) return false;
        for (int i = 0; i < ACTIONS.length; i++) {
            int left = actionX(i);
            if (!hit(left, actionsY(), actionX(i + 1) - left - pad(), rowHeight(), x, y)) continue;
            ChatPage chat = isMaid() ? new ChatPage(contact.id(), name())
                    : new ChatPage(UUID.fromString(contact.id()), name());
            PhoneOverlay.pushPage(i == 0 ? chat.showCallTools() : chat);
            if (i == 1) chat.openFileTransfer();
            return true;
        }
        return false;
    }

    private String name() { return SpaceDisplay.name(contact, savedName); }
    private boolean isMaid() { return contact.kind() == SpaceSubject.Kind.MAID; }
    private int pad() { return PhoneText.px(6); }
    private int rowHeight() { return topBarLineHeight() + 2 * pad(); }
    private int gearX() { return width() - PhoneText.px(28); }
    private int actionsY() { return Math.max(0, contentViewHeight() - rowHeight() - pad()); }
    private int actionX(int index) { return pad() + index * (width() - pad()) / ACTIONS.length; }

    private void drawButton(GuiGraphics g, String text, int x, int y, int w) {
        PhoneShapes.fillRoundedRect(g, x, y, w, rowHeight(), pad(), colors().cardBg());
        drawLabel(g, text, x, y, w, rowHeight());
    }

    private void drawLabel(GuiGraphics g, String text, int x, int y, int w, int h) {
        float scale = Math.min(topBarTextScale(), (float) Math.max(1, w - pad()) / Math.max(1, font().width(text)));
        PhoneText.drawCenteredIn(g, font(), text, x, y, w, h, colors().textPrimary(), scale);
    }

    static String label(String key) { return PhoneText.tr("gui.huhutalk.contact." + key); }

    private static boolean primary(int button, int action) {
        return button == GLFW.GLFW_MOUSE_BUTTON_LEFT && action == GLFW.GLFW_PRESS;
    }
}
