package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.util.UUID;

final class ContactInfoPage extends ProfileOverviewPage {
    private static final String[] ACTIONS = {"call", "message"};
    private final SpaceSubject contact;
    private final String savedName;
    private final ImageActionDrawer coverDrawer = new ImageActionDrawer("cover");

    ContactInfoPage(SpaceSubject contact, String savedName) {
        super(contact);
        this.contact = contact;
        this.savedName = savedName;
    }

    @Override void update(long now) {
        super.update(now);
        if (isMaid() && !MaidAvatarManager.hasAvatar(contact.id()) && !MaidAvatarManager.isCapturing(contact.id())) {
            MaidAvatarManager.captureIfLoaded(contact.id());
        }
    }

    @Override void clear() {
        super.clear();
        coverDrawer.reset();
    }

    @Override public boolean onBackPressed() {
        if (!coverDrawer.back()) return false;
        dirty();
        return true;
    }

    @Override protected void onBack() {
        if (!onBackPressed()) super.onBack();
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        return coverDrawer.active() || super.mouseScrolled(x, y, delta);
    }

    @Override boolean survivesSessionChange() { return true; }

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
        if (coverDrawer.active()) return true;
        PhoneOverlay.pushPage(new SpacePrivacySettingsPage());
        return true;
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        beginPictures();
        int originY = y;
        y += scrollY(0);
        int cover = coverHeight();
        int avatar = Math.min(Math.min(w / 4, cover), PhoneText.px(40));
        g.fillGradient(x, y, x + w, y + cover, colors().accent(), colors().cardBg());
        var photo = cover();
        if (photo != null) albumPicture(g, photo, x, y, w, cover, false);
        int avatarY = cover - avatar / 2;
        SpaceDisplay.avatar(g, contact, x + (w - avatar) / 2, y + avatarY, avatar, colors().textMuted());
        int nameY = avatarY + avatar + pad();
        drawLabel(g, name(), x + pad(), y + nameY, w - 2 * pad(), rowHeight());
        if (profile != null && !profile.details().signature().isBlank() && nameY + 2 * rowHeight() <= actionsY()) {
            drawLabel(g, profile.details().signature(), x + pad(), y + nameY + rowHeight(), w - 2 * pad(), rowHeight());
        }
        for (int i = 0; i < ACTIONS.length; i++) {
            int left = actionX(i);
            {
                drawButton(g, label(ACTIONS[i]), x + left, y + actionsY(), actionX(i + 1) - left - pad());
            }
        }
        if (showArchive()) drawButton(g, ConversationArchivePage.tr("title"),
                x + pad(), y + actionsY() + rowHeight(), w - 2 * pad());
        drawPreviews(g, x, originY, h);
        coverDrawer.render(g, font(), colors(), x, originY, w, h, controlHeight(), manageable(),
                photo != null, photo != null, (left, top, pictureW, pictureH) -> {
                    if (photo != null) albumPicture(g, photo, left, top, pictureW, pictureH, true);
                });
    }

    private boolean showArchive() { return !isMaid() && ConversationArchivePage.available(); }

    @Override int spaceTop() { return actionsY() + rowHeight() * (showArchive() ? 2 : 1) + pad(); }
    @Override protected int contentHeight() { return previewsBottom(); }

    @Override
    protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || y < 0 || y >= contentViewHeight()) return false;
        boolean onCover = hit(0, scrollY(0), width(), coverHeight(), x, y);
        if (coverDrawer.active()) {
            if (x < 0 || x >= width()) return true;
            var photo = cover();
            coverDrawer.click(y, contentViewHeight(), controlHeight(), onCover, manageable(), photo != null, photo != null,
                    () -> PhoneOverlay.pushPage(new ProfileAlbumPage(contact, ProfileAlbumPage.Mode.COVER)),
                    () -> request(SpaceClient.albumPhoto(contact, photo), result ->
                            ImageActionDrawer.download(result instanceof S2CSpacePacket.ImageData data
                                    ? data.png() : null)));
            dirty();
            return true;
        }
        if (onCover) {
            coverDrawer.open();
            dirty();
            return true;
        }
        if (showArchive() && hit(pad(), scrollY(actionsY() + rowHeight()), width() - 2 * pad(), rowHeight(), x, y)) {
            var scope = new com.huhutalk.common.chat.ConversationArchive.Scope(
                    com.huhutalk.common.chat.ConversationArchive.Kind.PLAYER, contact.id());
            PhoneOverlay.pushPage(new ConversationArchivePage(scope, name(), null));
            return true;
        }
        if (clickPreviews(x, y)) return true;
        for (int i = 0; i < ACTIONS.length; i++) {
            int left = actionX(i);
            if (!hit(left, scrollY(actionsY()), actionX(i + 1) - left - pad(), rowHeight(), x, y)) continue;
            ChatPage chat = isMaid() ? new ChatPage(contact.id(), SpaceDisplay.name(contact, savedName))
                    : new ChatPage(UUID.fromString(contact.id()), SpaceDisplay.name(contact, savedName));
            if (i == 0) {
                PhoneOverlay.pushPage(isMaid() ? new MaidCallPage(contact.id(), name())
                        : new PlayerCallPage(UUID.fromString(contact.id()), name()));
            } else {
                PhoneOverlay.pushPage(chat);
            }
            return true;
        }
        return false;
    }

    private String name() {
        return profile == null || profile.details().name().isBlank()
                ? SpaceDisplay.name(contact, savedName) : profile.details().name();
    }
    private boolean isMaid() { return contact.kind() == SpaceSubject.Kind.MAID; }
    private int rowHeight() { return topBarLineHeight() + 2 * pad(); }
    private int gearX() { return width() - PhoneText.px(28); }
    private int coverHeight() { return Math.min(PhoneText.px(64), contentViewHeight() / 4); }
    private int actionsY() { return coverHeight() + 2 * rowHeight() + pad(); }
    private int actionX(int index) { return pad() + index * (width() - pad()) / ACTIONS.length; }

    private void drawButton(GuiGraphics g, String text, int x, int y, int w) {
        PhoneShapes.fillRoundedRect(g, x, y, w, rowHeight(), pad(), colors().cardBg());
        drawLabel(g, text, x, y, w, rowHeight());
    }

    private void drawLabel(GuiGraphics g, String text, int x, int y, int w, int h) {
        float scale = Math.min(topBarTextScale(), (float) Math.max(1, w - pad()) / Math.max(1, font().width(text)));
        PhoneText.drawCenteredIn(g, font(), text, x, y, w, h, colors().textPrimary(), scale);
    }

    static String label(String key) {
        return PhoneText.tr(switch (key) {
            case "call" -> "gui.huhutalk.forge_groups.call";
            case "message" -> "gui.huhutalk.nav.messages";
            default -> "gui.huhutalk.space.profile.title";
        });
    }

}
