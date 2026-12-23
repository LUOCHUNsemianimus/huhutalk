package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.MaidAvatarManager;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.util.UUID;

final class ContactInfoPage extends ProfileOverviewPage {
    private static final String[] ACTIONS = {"call", "file", "message"};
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

    @Override protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : super.pageBackground();
    }

    @Override protected void renderTopBar(GuiGraphics g, int x, int y, int w) {
        if (ChatPage.modern()) ChatPage.drawModernNav(g, font(), x, y, w, topBarHeight(), title(), "", 0, w - gearX());
        else super.renderTopBar(g, x, y, w);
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
        if (coverDrawer.active()) return true;
        ContactSettingsPage.open(contact, savedName, null);
        return true;
    }

    @Override
    protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        beginPictures();
        int originY = y;
        y += scrollY(0);
        int cover = coverHeight();
        int avatar = Math.min(Math.min(w / 4, cover), PhoneText.px(40));
        if (ChatPage.modern()) ModernProfile.cover(g, x, y, w, cover);
        else g.fillGradient(x, y, x + w, y + cover, colors().accent(), colors().cardBg());
        var photo = cover();
        if (photo != null) albumPicture(g, photo, x, y, w, cover, false);
        if (ChatPage.modern()) {
            drawModernDetails(g, x, y, w, cover);
        } else {
            int avatarY = cover - avatar / 2;
            SpaceDisplay.avatar(g, contact, x + (w - avatar) / 2, y + avatarY, avatar, colors().textMuted());
            int nameY = avatarY + avatar + pad();
            drawLabel(g, name(), x + pad(), y + nameY, w - 2 * pad(), rowHeight());
            if (profile != null && !profile.details().signature().isBlank() && nameY + 2 * rowHeight() <= actionsY()) {
                drawLabel(g, profile.details().signature(), x + pad(), y + nameY + rowHeight(), w - 2 * pad(), rowHeight());
            }
            for (int i = 0; i < ACTIONS.length; i++) {
                int left = actionX(i);
                drawButton(g, label(ACTIONS[i]), x + left, y + actionsY(), actionX(i + 1) - left - pad());
            }
        }
        drawPreviews(g, x, originY, h);
        coverDrawer.render(g, font(), colors(), x, originY, w, h, controlHeight(), manageable(),
                photo != null, photo != null, (left, top, pictureW, pictureH) -> {
                    if (photo != null) albumPicture(g, photo, left, top, pictureW, pictureH, true);
                });
    }

    private enum Shortcut { FILE, MESSAGE, VOICE, VIDEO }
    private static final Shortcut[] SHORTCUTS = Shortcut.values();
    private Shortcut shortcut(int i) {
        if (columns() == 2 || i == 0) return SHORTCUTS[i];
        return i == 3 ? Shortcut.MESSAGE : SHORTCUTS[i+1];
    }
    private int columns() { return width() < PhoneText.px(230) ? 2 : 4; }
    private int shortcutH() { return Math.max(PhoneText.px(32), rowHeight() + PhoneText.px(9)); }
    private int shortcutX(int i) { return pad() + i * (width() - pad()) / columns(); }
    private int shortcutY(int i) { return actionsY() + (i / columns()) * (shortcutH() + pad()); }
    private int shortcutW(int col) { return shortcutX(col + 1) - shortcutX(col) - pad(); }
    private boolean callsAvailable() {
        return isMaid() ? com.huhutalk.integration.maid.MaidModPresence.isLoaded()
                : com.huhutalk.client.voice.PlayerCallClient.available();
    }

    private void drawModernDetails(GuiGraphics g, int x, int y, int w, int cover) {
        int top = y + cover;
        int size = Math.min(w / 3, PhoneText.px(47));
        int ax = x + (w - size) / 2;
        ModernProfile.avatar(g, contact, name(), ax, top - size / 2, size);
        int cy = top + size / 2 + PhoneText.px(10);
        ModernProfile.center(g, name(), x+pad(), cy, w-2*pad(), 1.17f, ModernInbox.ink());
        String bio = profile == null ? "" : profile.details().signature();
        if (isMaid()) {
            var info = com.huhutalk.client.MaidListCache.getList().stream()
                    .filter(m -> contact.id().equals(m.stableId())).findFirst().orElse(null);
            String work = com.huhutalk.client.MaidStatusCache.get(contact.id());
            int boxY = cy + PhoneText.px(9);
            ModernProfile.card(g,x+pad(),boxY,w-2*pad(),PhoneText.px(22));
            int end = x+w-2*pad();
            if (info != null) {
                String heart = "♥ " + info.favorabilityLevel();
                int span = PhoneText.width(font(), heart, PhoneText.scale(.88f)) + pad();
                ModernProfile.center(g, heart, end-span, boxY+PhoneText.px(11), span, .88f, ModernInbox.rose());
                end -= span + pad();
                String state = ContactListPage.statusText(info.status());
                work = work.isBlank() ? state : state + " · " + work;
            }
            ModernInbox.line(g, work.isBlank() ? "…" : work, x+2*pad(), boxY+PhoneText.px(11),
                    end-x-2*pad(), .85f, ModernInbox.muted());
            cy += PhoneText.px(28);
        }
        if (!bio.isBlank()) ModernProfile.center(g, bio.replace('\n',' '),x+pad(),cy+PhoneText.px(13),
                w-2*pad(),.85f,ModernInbox.muted());
        boolean available = callsAvailable();
        for (int i = 0; i < SHORTCUTS.length; i++) {
            int col = i % columns();
            Shortcut key = shortcut(i);
            String text = switch (key) {
                case MESSAGE -> label("message");
                case FILE -> label("file");
                case VOICE -> PhoneText.tr("gui.huhutalk.maid_info.action.voice_call");
                case VIDEO -> PhoneText.tr("gui.huhutalk.chat.tool_video_call");
            };
            int icon = switch (key) { case MESSAGE -> 10; case FILE -> 18; case VOICE -> 17; case VIDEO -> 16; };
            ModernProfile.action(g, x+shortcutX(col), y+shortcutY(i), shortcutW(col), shortcutH(),
                    icon, text, key == Shortcut.MESSAGE, available || key == Shortcut.FILE || key == Shortcut.MESSAGE);
        }
        if (!available) ModernProfile.center(g, PhoneText.tr("gui.huhutalk.player_call.unsupported"),
                x+pad(), y+spaceTop()-PhoneText.px(9), w-2*pad(), .8f, ModernInbox.muted());
    }

    @Override int spaceTop() {
        if (ChatPage.modern()) return shortcutY(SHORTCUTS.length-1) + shortcutH() + pad()
                + (callsAvailable() ? 0 : PhoneText.px(15));
        return actionsY() + rowHeight() + pad();
    }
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
        if (clickPreviews(x, y)) return true;
        if (ChatPage.modern()) {
            for (int i = 0; i < SHORTCUTS.length; i++) {
                int col = i % columns();
                if (!hit(shortcutX(col), scrollY(shortcutY(i)), shortcutW(col), shortcutH(), x, y)) continue;
                Shortcut key = shortcut(i);
                if ((key == Shortcut.VOICE || key == Shortcut.VIDEO) && !callsAvailable()) return true;
                ChatPage chat = isMaid() ? new ChatPage(contact.id(), SpaceDisplay.name(contact, savedName))
                        : new ChatPage(UUID.fromString(contact.id()), SpaceDisplay.name(contact, savedName));
                PhoneOverlay.pushPage(chat);
                if (key == Shortcut.FILE) chat.openFileTransfer();
                if (key == Shortcut.VOICE || key == Shortcut.VIDEO) chat.callFromProfile(key == Shortcut.VIDEO);
                return true;
            }
            return false;
        }
        for (int i = 0; i < ACTIONS.length; i++) {
            int left = actionX(i);
            if (!hit(left, scrollY(actionsY()), actionX(i + 1) - left - pad(), rowHeight(), x, y)) continue;
            ChatPage chat = isMaid() ? new ChatPage(contact.id(), SpaceDisplay.name(contact, savedName))
                    : new ChatPage(UUID.fromString(contact.id()), SpaceDisplay.name(contact, savedName));
            PhoneOverlay.pushPage(i == 0 ? chat.showCallTools() : chat);
            if (i == 1) chat.openFileTransfer();
            return true;
        }
        return false;
    }

    private String name() {
        String name = profile == null || profile.details().name().isBlank()
                ? SpaceDisplay.name(contact, savedName) : profile.details().name();
        return isMaid() ? name : NotificationManager.playerDisplayName(UUID.fromString(contact.id()), name);
    }
    private boolean isMaid() { return contact.kind() == SpaceSubject.Kind.MAID; }
    private int rowHeight() { return topBarLineHeight() + 2 * pad(); }
    private int gearX() { return width() - PhoneText.px(28); }
    private int coverHeight() { return Math.min(PhoneText.px(64), contentViewHeight() / 4); }
    private int actionsY() {
        if (!ChatPage.modern()) return coverHeight() + 2 * rowHeight() + pad();
        boolean bio = profile != null && !profile.details().signature().isBlank();
        return coverHeight() + Math.min(width()/3, PhoneText.px(47))/2
                + PhoneText.px(22 + (isMaid() ? 28 : 0) + (bio ? 14 : 0));
    }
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

}
