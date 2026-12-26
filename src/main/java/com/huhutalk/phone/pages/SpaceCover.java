package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

final class SpaceCover {
    private final AuthorSpacePage page;
    private final SpaceSubject author;
    private final boolean fromProfile;
    private ProfileAlbum.View profile;
    private ProfileAlbum.Photo photo;
    private SpaceDisplay.Texture texture;
    private boolean refresh = true;
    private boolean pending;
    private boolean attempted;
    private int retries;
    private long readAt;
    private long generation;

    SpaceCover(AuthorSpacePage page, SpaceSubject author, boolean fromProfile) {
        this.page = page;
        this.author = author;
        this.fromProfile = fromProfile;
    }

    void update(long now) {
        if (!ChatPage.modern() || page.demo != null || !SpaceClient.profileAlbumAvailable()) {
            if (profile != null || pending || !refresh) changed();
            return;
        }
        if (pending || now < readAt || (!refresh && (photo == null || attempted))) return;
        readAt = now + TimeUnit.SECONDS.toNanos(1);
        pending = true;
        long requested = generation;
        if (refresh) {
            refresh = false;
            page.request(SpaceClient.profile(author), result -> {
                if (!accept(requested)) return;
                pending = false;
                if (SpacePhonePage.retryable(result) && retries++ < 2) {
                    refresh = true;
                    return;
                }
                retries = 0;
                int oldHeight = height();
                profile = result instanceof S2CSpacePacket.Profile receipt
                        && author.equals(receipt.view().subject()) ? receipt.view() : null;
                photo = ProfileMediaPage.selectedCover(profile, author);
                page.coverResized(oldHeight, height());
            });
        } else {
            attempted = true;
            page.request(SpaceClient.albumPhoto(author, photo), result -> {
                if (!accept(requested)) return;
                pending = false;
                if (result instanceof S2CSpacePacket.ImageData data) {
                    try {
                        texture = SpaceDisplay.Texture.load(data.png());
                    } catch (IOException ex) {
                        discardProfile();
                    }
                } else if (SpacePhonePage.retryable(result) && retries++ < 2) {
                    attempted = false;
                } else {
                    discardProfile();
                }
            });
        }
    }

    private boolean accept(long requested) {
        if (requested != generation) return false;
        if (!ChatPage.modern() || !SpaceClient.profileAlbumAvailable() || !page.current()) {
            changed();
            return false;
        }
        return true;
    }

    void changed() {
        int oldHeight = height();
        clear();
        page.coverResized(oldHeight, height());
    }

    void clear() {
        generation++;
        release();
        profile = null;
        photo = null;
        refresh = true;
        pending = attempted = false;
        retries = 0;
        readAt = 0;
    }

    private void discardProfile() {
        int oldHeight = height();
        clear();
        refresh = false;
        page.coverResized(oldHeight, height());
    }

    private void release() {
        if (texture != null) texture.release();
        texture = null;
    }

    int bannerHeight() {
        return Math.max(page.navHeight() + 1, Math.min(120, Math.max(100, page.coverWidth() / 2)));
    }

    private int bodyBannerHeight() { return bannerHeight() - page.navHeight(); }

    private int avatarSize() { return Math.min(46, Math.max(42, page.coverWidth() / 5)); }

    private ProfileAlbum.View visibleProfile() {
        return page.demo == null && page.current() && SpaceClient.profileAlbumAvailable() ? profile : null;
    }

    String name() {
        var visible = visibleProfile();
        return visible == null || visible.details().name().isBlank()
                ? page.displayName(author) : visible.details().name();
    }

    private String signature() {
        var visible = visibleProfile();
        return visible == null ? "" : visible.details().signature();
    }

    private String action() {
        var visible = visibleProfile();
        if (fromProfile) return "profile.back_to_profile";
        if (visible == null) return "";
        return visible.manageable() ? "profile.cover" : "profile.album";
    }

    private int nameHeight() {
        return PhoneText.height(page.uiFont(), PhoneText.scale(1.12f));
    }

    private int signatureHeight() {
        return signature().isBlank() ? 0 : PhoneText.height(page.uiFont(), PhoneText.scale(.88f));
    }

    private int buttonTop() {
        int pad = page.pad();
        return bodyBannerHeight() + Math.max(avatarSize() / 2 + 2, pad + nameHeight() + signatureHeight()) + pad;
    }

    int height() {
        if (!ChatPage.modern()) return 0;
        return buttonTop() + (action().isEmpty() ? 0 : page.controlHeight() + page.pad());
    }

    void draw(GuiGraphics g, int x, int y, int width) {
        int pad = page.pad();
        int bottom = y + bodyBannerHeight();
        drawBanner(g, x, y - page.navHeight(), width);
        int size = avatarSize();
        int ax = x + pad + 2;
        int ay = bottom - size / 2;
        PhoneShapes.fillRoundedRect(g, ax - 2, ay - 2, size + 4, size + 4, size / 2 + 2, -1);
        String name = name();
        if (page.demo == null) {
            ModernProfile.drawAvatarContent(g, author, name, ax, ay, size);
        } else {
            ModernInbox.round(g, ax, ay, size,
                    () -> page.demo.avatar(g, author, ax, ay, size, page.uiColors().textMuted()));
        }
        int left = ax + size + pad;
        int available = Math.max(1, x + width - pad - left);
        drawText(g, name, left, bottom + pad, available, 1.12f, ModernInbox.ink());
        if (signatureHeight() > 0) {
            drawText(g, signature(), left, bottom + pad + nameHeight(), available, .88f, ModernInbox.ink());
        }
        String action = action();
        if (!action.isEmpty()) {
            page.pill(g, SpacePhonePage.tr(action), x + pad, y + buttonTop(),
                    width - 2 * pad, page.controlHeight(), page.current());
        }
    }

    private void drawText(GuiGraphics g, String label, int x, int y, int width, float factor, int color) {
        var font = page.uiFont();
        float scale = PhoneText.scale(factor);
        ModernInk.draw(g, font, PhoneText.truncate(font, label, width, scale), x, y, color, scale);
    }

    void drawBanner(GuiGraphics g, int x, int y, int w) {
        int h = bannerHeight();
        if (visibleProfile() == null || texture == null) {
            g.fillGradient(x, y, x + w, y + h, 0xFFEBC4D6, 0xFFFFECE4);
        } else {
            texture.drawCover(g, x, y, w, h);
        }
        g.fillGradient(x, y, x + w, y + Math.min(h, page.navHeight() + 24), 0xDC21131E, 0x0021131E);
    }

    boolean click(double x, double y) {
        int pad = page.pad();
        String action = action();
        if (action.isEmpty() || x < pad || x >= page.coverWidth() - pad
                || y < buttonTop() || y >= buttonTop() + page.controlHeight()) return false;
        if (fromProfile) {
            PhoneOverlay.popPage();
        } else {
            var mode = visibleProfile().manageable() ? ProfileAlbumPage.Mode.COVER : ProfileAlbumPage.Mode.ALBUM;
            PhoneOverlay.pushPage(new ProfileAlbumPage(author, mode));
        }
        return true;
    }
}
