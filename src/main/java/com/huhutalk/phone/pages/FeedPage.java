package com.huhutalk.phone.pages;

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

    @Override protected void renderTopBarExtras(GuiGraphics graphics, int x, int y, int w, int barHeight, int textY) {
        topAction(graphics, tr("privacy.title"), x, textY, w, true, SpaceClient.available());
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !SpaceClient.available() || x < width() * 0.65) return false;
        PhoneOverlay.pushPage(new SpacePrivacySettingsPage());
        return true;
    }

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

    @Override int listHeaderHeight() {
        return MaidModPresence.isLoaded() ? maidSpacesTop() + controlHeight() : composeTop() + controlHeight();
    }

    @Override void drawListHeader(GuiGraphics g, int x, int y, int w) {
        var player = Minecraft.getInstance().player;
        int pad = pad();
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
