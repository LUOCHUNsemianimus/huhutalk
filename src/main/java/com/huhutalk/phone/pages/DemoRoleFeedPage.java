package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

/** One timeline for the cast, with the bound role's profile on the same page stack. */
final class DemoRoleFeedPage extends SpaceTimelinePage {
    private SpaceSubject viewer;

    DemoRoleFeedPage(SpaceSubject viewer, DemoSpacePages demo) {
        super(null, demo);
        this.viewer = viewer;
    }

    void setViewer(SpaceSubject viewer) {
        this.viewer = viewer;
        dirty();
    }

    @Override protected String title() { return PhoneText.tr("gui.huhutalk.feed.title"); }
    @Override String emptyLabel() { return PhoneText.tr("gui.huhutalk.feed.empty"); }
    @Override protected boolean showBackButton() { return PhoneOverlay.isInSubPage(); }
    @Override protected int bottomInset() {
        return PhoneOverlay.isInChatApp() ? Math.round(font().lineHeight * PhoneText.scale(1.75f)) + pad() : 0;
    }
    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (!ChatPage.modern() || showBackButton()) {
            super.renderTopBar(g, x, y, w);
            return;
        }
        int h = topBarHeight();
        g.fill(x, y, x + w, y + h, ModernInbox.paper());
        g.fill(x, y + h - 1, x + w, y + h, com.huhutalk.client.theme.ThemeManager.modern(0xFFE8DDE3));
        float scale = topBarTextScale();
        String label = PhoneText.truncate(font(), title(), Math.max(0, w - 2 * pad()), scale);
        ModernInk.draw(g, font(), label, x + pad(), y + (h - lineHeight()) / 2, ModernInbox.ink(), scale);
    }

    @Override int listHeaderHeight() { return controlHeight() + 2 * pad(); }

    @Override void drawListHeader(GuiGraphics graphics, int x, int y, int width) {
        pill(graphics, displayName(viewer) + " ›", x + pad(), y + pad(), width - 2 * pad(), controlHeight(), true);
    }

    @Override boolean clickListHeader(double x, double y) {
        if (!hit(pad(), pad(), width() - 2 * pad(), controlHeight(), x, y)) return false;
        PhoneOverlay.pushPage(new AuthorSpacePage(viewer, demo));
        return true;
    }
}
