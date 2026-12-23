package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.lang.ref.WeakReference;

public class FeedPage extends SpaceTimelinePage {
    private static Bookmark bookmark;
    private final WeakReference<ClientPacketListener> openedConnection;
    private final WeakReference<ClientLevel> openedLevel;

    private record Bookmark(WeakReference<ClientPacketListener> connection,
                            WeakReference<ClientLevel> level, ScrollPosition scroll) {}

    public FeedPage() {
        super(null);
        var mc = Minecraft.getInstance();
        openedConnection = new WeakReference<>(mc.getConnection());
        openedLevel = new WeakReference<>(mc.level);
        if (bookmark != null && mc.getConnection() != null && bookmark.connection().get() == mc.getConnection()
                && bookmark.level().get() == mc.level) {
            loadScrollPosition(bookmark.scroll());
        }
    }

    public void coverForDemo() {
        detachForDemo();
    }

    public void closeIfDemoCovered() {
        if (demoCovered) onClose();
    }

    @Override void clear() {
        super.clear();
        var mc = Minecraft.getInstance();
        if (mc.getConnection() != null && openedConnection.get() == mc.getConnection()
                && openedLevel.get() == mc.level) {
            bookmark = new Bookmark(openedConnection, openedLevel, scrollPosition());
        }
    }

    @Override void sessionChanged() {
        super.sessionChanged();
        bookmark = null;
    }

    @Override protected boolean showBackButton() { return false; }

    @Override protected String title() { return PhoneText.tr("gui.huhutalk.feed.title"); }

    @Override String emptyLabel() { return PhoneText.tr("gui.huhutalk.feed.empty"); }

    private int identityHeight() { return Math.max(controlHeight(), PhoneText.px(26)); }

    private int composeTop() { return 2 * pad() + identityHeight(); }

    private int maidSpacesTop() { return composeTop() + controlHeight() + pad(); }

    private int headerButtonWidth() { return (width() - 3 * pad()) / 2; }

    private int navClearance() {
        return Math.round(font().lineHeight * PhoneText.scale(1.5f))
                + Math.round(font().lineHeight * PhoneText.scale(0.25f)) + pad();
    }

    @Override protected int bottomInset() { return navClearance(); }

    private int modernIdentitySize() { return Math.min(controlHeight(), width() / 5); }

    private int modernSpaceWidth() {
        boolean maid = MaidModPresence.isLoaded();
        int remaining = width() - modernIdentitySize() - (maid ? 4 : 3) * pad();
        return Math.max(0, remaining / (maid ? 2 : 1));
    }

    private int composeWidth(int w) {
        return Math.min(w / 2, PhoneText.width(font(), tr("new_post"), topBarTextScale()) + 2 * pad());
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!ChatPage.modern()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        int h = topBarHeight();
        int buttonWidth = composeWidth(w);
        int inset = Math.max(1, pad() / 2);
        int left = w - pad() - buttonWidth;
        g.fill(x, y, x + w, y + h, ModernInbox.paper());
        g.fill(x, y + h - 1, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        String shown = PhoneText.truncate(font(), title(), Math.max(0, left - 2 * pad()), topBarTextScale());
        ModernInk.draw(g, font(), shown, x + pad(), y + (h - lineHeight()) / 2, 0xFF382635, topBarTextScale());
        boolean available = current() && SpaceClient.available();
        int ink = available ? 0xFFFFFFFF : 0xFF806876;
        PhoneShapes.fillRoundedRect(g, x + left, y + inset, buttonWidth, h - 2 * inset,
                pad(), available ? ModernInbox.rose() : 0xFFF1E8EC);
        float scale = topBarTextScale();
        String label = PhoneText.truncate(font(), tr("new_post"), Math.max(0, buttonWidth - pad()), scale);
        ModernInk.draw(g, font(), label, x + left + (buttonWidth - PhoneText.width(font(), label, scale)) / 2,
                y + (h - lineHeight()) / 2, ink, scale);
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!ChatPage.modern() || !primary(button, action)) return false;
        int w = composeWidth(width());
        int inset = Math.max(1, pad() / 2);
        if (!hit(width() - pad() - w, inset, w, topBarHeight() - 2 * inset, x, y)) return false;
        if (current() && SpaceClient.available()) PhoneOverlay.pushPage(new ComposePostPage(this));
        return true;
    }

    private void modernSpaceButton(GuiGraphics g, String label, int x, int y, int w, boolean enabled) {
        if (w <= 0) return;
        PhoneShapes.fillRoundedRect(g, x, y, w, controlHeight(), pad(), spaceCardColor());
        float scale = PhoneText.scale(0.9f);
        String shown = PhoneText.truncate(font(), label, Math.max(0, w - pad()), scale);
        ModernInk.draw(g, font(), shown, x + (w - PhoneText.width(font(), shown, scale)) / 2,
                y + (controlHeight() - PhoneText.height(font(), scale)) / 2,
                enabled ? colors().textPrimary() : colors().textSecondary(), scale);
    }

    @Override int listHeaderHeight() {
        if (ChatPage.modern()) return pad() + controlHeight();
        return MaidModPresence.isLoaded() ? maidSpacesTop() + controlHeight() : composeTop() + controlHeight();
    }

    @Override void drawListHeader(GuiGraphics g, int x, int y, int w) {
        var player = Minecraft.getInstance().player;
        int pad = pad();
        if (ChatPage.modern()) {
            int size = modernIdentitySize();
            int avatarTop = pad + (controlHeight() - size) / 2;
            if (player != null) {
                ModernInbox.round(g, x + pad, y + avatarTop, size,
                        () -> SpaceDisplay.avatar(g, SpaceSubject.player(player.getUUID()),
                                x + pad, y + avatarTop, size, colors().textMuted()));
            }
            boolean available = current() && SpaceClient.available();
            int left = 2 * pad + size;
            int buttonWidth = modernSpaceWidth();
            modernSpaceButton(g, tr("my_space"), x + left, y + pad, buttonWidth, available && player != null);
            if (MaidModPresence.isLoaded()) {
                modernSpaceButton(g, tr("maid_spaces"), x + left + buttonWidth + pad, y + pad, buttonWidth, available);
            }
            return;
        }
        if (player != null) {
            var self = SpaceSubject.player(player.getUUID());
            int size = identityHeight();
            SpaceDisplay.avatar(g, self, x + pad, y + pad, size, colors().textMuted());
            float scale = PhoneText.scale(1.0f);
            String name = PhoneText.truncate(font(), SpaceDisplay.name(self), Math.max(0, w - 3 * pad - size), scale);
            PhoneText.draw(g, font(), name, x + 2 * pad + size,
                    y + pad + (size - lineHeight()) / 2, colors().textPrimary(), scale);
        }
        boolean available = current() && SpaceClient.available();
        int half = headerButtonWidth();
        pill(g, tr("my_space"), x + pad, y + composeTop(), half, controlHeight(), available && player != null);
        pill(g, tr("new_post"), x + 2 * pad + half, y + composeTop(), half, controlHeight(), available);
        if (MaidModPresence.isLoaded()) {
            pill(g, tr("maid_spaces"), x + pad, y + maidSpacesTop(), w - 2 * pad, controlHeight(), available);
        }
    }

    @Override boolean clickListHeader(double x, double y) {
        var player = Minecraft.getInstance().player;
        int pad = pad();
        if (ChatPage.modern()) {
            int size = modernIdentitySize();
            if (player != null && hit(pad, pad + (controlHeight() - size) / 2, size, size, x, y)) {
                SelfProfilePage.open();
                return true;
            }
            if (!SpaceClient.available()) return false;
            int left = 2 * pad + size;
            int w = modernSpaceWidth();
            if (player != null && hit(left, pad, w, controlHeight(), x, y)) {
                PhoneOverlay.pushPage(new AuthorSpacePage(SpaceSubject.player(player.getUUID())));
                return true;
            }
            if (MaidModPresence.isLoaded() && hit(left + w + pad, pad, w, controlHeight(), x, y)) {
                PhoneOverlay.pushPage(new SpaceMaidListPage());
                return true;
            }
            return false;
        }
        if (player != null && hit(pad, pad, identityHeight(), identityHeight(), x, y)) {
            SelfProfilePage.open();
            return true;
        }
        if (!SpaceClient.available()) return false;
        int half = headerButtonWidth();
        if (player != null && hit(pad, composeTop(), half, controlHeight(), x, y)) {
            PhoneOverlay.pushPage(new AuthorSpacePage(SpaceSubject.player(player.getUUID())));
            return true;
        }
        if (hit(2 * pad + half, composeTop(), half, controlHeight(), x, y)) {
            PhoneOverlay.pushPage(new ComposePostPage(this));
            return true;
        }
        if (MaidModPresence.isLoaded() && hit(pad, maidSpacesTop(), width() - 2 * pad, controlHeight(), x, y)) {
            PhoneOverlay.pushPage(new SpaceMaidListPage());
            return true;
        }
        return false;
    }
}
