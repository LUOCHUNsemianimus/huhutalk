package com.huhutalk.phone.pages;

import com.huhutalk.client.theme.ThemeManager;
import net.minecraft.client.gui.Font;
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
    private enum Shortcut {
        FILE(18, "file_transfer.title"), MESSAGE(10, "nav.messages"),
        VOICE(17, "player_call.voice"), VIDEO(16, "chat.tool_video_call");

        final int icon;
        final String key;

        Shortcut(int icon, String key) {
            this.icon = icon;
            this.key = "gui.huhutalk." + key;
        }
    }

    private static final Shortcut[] NARROW = {Shortcut.FILE, Shortcut.MESSAGE, Shortcut.VOICE, Shortcut.VIDEO};
    private static final Shortcut[] WIDE = {Shortcut.FILE, Shortcut.VOICE, Shortcut.VIDEO, Shortcut.MESSAGE};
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
    private ModernTopAction.Rect actionRect(Font font, int w, int h) {
        return ModernTopAction.gearRect(font, w, h, BACK_HIT_WIDTH);
    }

    @Override
    protected int modernTopBarExtrasWidth(Font font, int w, int h) {
        return actionRect(font, w, h).reservedWidth(w);
    }

    @Override protected int pageBackground() {
        return ChatPage.modern() ? ModernProfile.background() : super.pageBackground();
    }

    @Override protected int topBarBackground() { return BRAND_TOPBAR_BG; }

    @Override
    protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {
        if (usesModernTopBar()) {
            ModernTopAction.drawGear(g, font(), x, y, actionRect(font(), w, h),
                    coverDrawer.active() ? ModernTopAction.DISABLED : ThemeManager.modern(ModernTopAction.ACCENT));
            return;
        }
        PhoneText.drawCenteredIn(g, font(), "⚙", x + gearX(), y, w - gearX(), h,
                colors().topBarText(), topBarTextScale());
    }

    @Override
    protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || (usesModernTopBar() ? !actionRect(font(), width(), topBarHeight()).contains(x, y)
                : x < gearX() || x >= width() || y < 0)) return false;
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
            drawModernDetails(g, x, y, w);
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
                {
                    drawButton(g, label(ACTIONS[i]), x + left, y + actionsY(), actionX(i + 1) - left - pad());
                }
            }
        }
        if (showArchive()) drawButton(g, ConversationArchivePage.tr("title"),
                x + pad(), y + archiveY(), w - 2 * pad());
        drawPreviews(g, x, originY, h);
        coverDrawer.render(g, font(), colors(), x, originY, w, h, controlHeight(), manageable(),
                photo != null, photo != null, (left, top, pictureW, pictureH) -> {
                    if (photo != null) albumPicture(g, photo, left, top, pictureW, pictureH, true);
                });
    }

    private boolean showArchive() { return !isMaid() && ConversationArchivePage.available(); }

    @Override int spaceTop() { return archiveY() + (showArchive() ? rowHeight() + pad() : 0); }

    private int columns() { return width() < PhoneText.px(230) ? 2 : 4; }
    private Shortcut[] shortcuts() { return columns() == 2 ? NARROW : WIDE; }
    private int shortcutHeight() { return Math.max(PhoneText.px(32), rowHeight() + PhoneText.px(9)); }
    private int shortcutX(int column) { return pad() + column * (width() - pad()) / columns(); }
    private int shortcutWidth(int column) { return shortcutX(column + 1) - shortcutX(column) - pad(); }
    private int shortcutY(int index) { return modernActionsY() + index / columns() * (shortcutHeight() + pad()); }
    private int archiveY() {
        return ChatPage.modern() ? shortcutY(3) + shortcutHeight() + pad()
                + (callsAvailable() ? 0 : PhoneText.px(16)) : actionsY() + rowHeight();
    }

    private int avatarSize() { return Math.min(width() / 3, PhoneText.px(47)); }
    private int nameCenter() { return coverHeight() + avatarSize() / 2 + PhoneText.px(10); }
    private String signature() { return profile == null ? "" : profile.details().signature(); }
    private int modernActionsY() {
        return nameCenter() + PhoneText.px(12 + (isMaid() ? 28 : 0) + (signature().isBlank() ? 0 : 14));
    }

    private boolean callsAvailable() {
        return isMaid() ? com.huhutalk.integration.maid.MaidModPresence.isLoaded()
                : VideoCallControls.hasServerChannel() && com.huhutalk.client.voice.PlayerCallClient.available();
    }

    private void drawModernDetails(GuiGraphics g, int x, int y, int w) {
        int size = avatarSize();
        ModernProfile.avatar(g, contact, name(), x + (w - size) / 2, y + coverHeight() - size / 2, size);
        int center = y + nameCenter();
        ModernProfile.center(g, name(), x + pad(), center, w - 2 * pad(), 1.17f, ModernInbox.ink());
        if (isMaid()) {
            String work = com.huhutalk.client.MaidStatusCache.get(contact.id());
            ModernProfile.card(g, x + pad(), center + PhoneText.px(9), w - 2 * pad(), PhoneText.px(22));
            ModernInbox.line(g, work.isBlank() ? "…" : work, x + 2 * pad(),
                    center + PhoneText.px(20), w - 4 * pad(), .85f, ModernInbox.muted());
            center += PhoneText.px(28);
        }
        if (!signature().isBlank()) ModernProfile.center(g, signature().replace('\n', ' '),
                x + pad(), center + PhoneText.px(13), w - 2 * pad(), .85f, ModernInbox.muted());
        boolean available = callsAvailable();
        Shortcut[] entries = shortcuts();
        for (int i = 0; i < entries.length; i++) {
            int col = i % columns();
            Shortcut entry = entries[i];
            ModernProfile.action(g, x + shortcutX(col), y + shortcutY(i), shortcutWidth(col), shortcutHeight(),
                    entry.icon, PhoneText.tr(entry.key), entry == Shortcut.MESSAGE,
                    available || entry == Shortcut.FILE || entry == Shortcut.MESSAGE);
        }
        if (!available) ModernProfile.center(g, PhoneText.tr("gui.huhutalk.player_call.unsupported"),
                x + pad(), y + archiveY() - PhoneText.px(8), w - 2 * pad(), .8f, ModernInbox.muted());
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
        if (showArchive() && hit(pad(), scrollY(archiveY()), width() - 2 * pad(), rowHeight(), x, y)) {
            var scope = new com.huhutalk.common.chat.ConversationArchive.Scope(
                    com.huhutalk.common.chat.ConversationArchive.Kind.PLAYER, contact.id());
            PhoneOverlay.pushPage(new ConversationArchivePage(scope, name(), null));
            return true;
        }
        if (clickPreviews(x, y)) return true;
        if (ChatPage.modern()) {
            Shortcut[] entries = shortcuts();
            for (int i = 0; i < entries.length; i++) {
                int col = i % columns();
                if (!hit(shortcutX(col), scrollY(shortcutY(i)), shortcutWidth(col), shortcutHeight(), x, y)) continue;
                openShortcut(entries[i]);
                return true;
            }
            return false;
        }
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

    private void openShortcut(Shortcut shortcut) {
        if (shortcut == Shortcut.VOICE || shortcut == Shortcut.VIDEO) {
            if (!callsAvailable()) return;
            boolean video = shortcut == Shortcut.VIDEO;
            if (isMaid()) {
                var page = new MaidCallPage(contact.id(), name());
                PhoneOverlay.pushPage(page);
                page.dialFromChat(video);
            } else {
                var page = new PlayerCallPage(UUID.fromString(contact.id()), name());
                PhoneOverlay.pushPage(page);
                page.dialFromChat(video);
            }
            return;
        }
        String displayName = SpaceDisplay.name(contact, savedName);
        ChatPage chat = isMaid() ? new ChatPage(contact.id(), displayName)
                : new ChatPage(UUID.fromString(contact.id()), displayName);
        PhoneOverlay.pushPage(chat);
        if (shortcut == Shortcut.FILE) PhoneOverlay.pushPage(new FileTransferPage(chat));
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
