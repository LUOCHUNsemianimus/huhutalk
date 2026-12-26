package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

abstract class ProfileOverviewPage extends ProfileMediaPage {
    @Override
    public final boolean slidesFromLeft() {
        return true;
    }

    private record PostPhoto(UUID postId, Image image) {}

    private static final int PREVIEW_LIMIT = 4;
    private final List<PostPhoto> spacePhotos = new ArrayList<>();
    private boolean postReading;
    private boolean postDone;
    private long postCursor;
    private long postAt;

    ProfileOverviewPage(SpaceSubject subject) { super(subject); }

    abstract int spaceTop();

    final int albumTop() { return spaceTop() + mediaHeight(spacePhotos.size()) + pad(); }

    final int previewsBottom() { return albumTop() + mediaHeight(albumCount()) + pad(); }

    final void drawPreviews(GuiGraphics g, int x, int y, int h) {
        drawMediaRow(g, x, y, h, spaceTop(), spacePhotos.size(), false);
        drawMediaRow(g, x, y, h, albumTop(), albumCount(), true);
    }

    final boolean clickPreviews(double x, double y) {
        if (hit(pad(), scrollY(spaceTop()), width() - 2 * pad(), mediaHeight(spacePhotos.size()), x, y)) {
            PhoneOverlay.pushPage(new AuthorSpacePage(subject, null, true));
            return true;
        }
        if (SpaceClient.profileAlbumAvailable()
                && hit(pad(), scrollY(albumTop()), width() - 2 * pad(), mediaHeight(albumCount()), x, y)) {
            PhoneOverlay.pushPage(new ProfileAlbumPage(subject, ProfileAlbumPage.Mode.ALBUM));
            return true;
        }
        return false;
    }

    @Override void clear() {
        super.clear();
        resetPosts();
    }

    @Override void changed() {
        super.changed();
        if (!postReading) resetPosts();
        else postRefresh = true;
    }

    private boolean postRefresh;

    private void resetPosts() {
        spacePhotos.clear();
        postReading = postDone = postRefresh = false;
        postCursor = postAt = 0;
    }

    @Override void update(long now) {
        super.update(now);
        if (postDone || postReading || now < postAt) return;
        postReading = true;
        postAt = now + REQUEST_GAP;
        request(SpaceClient.author(subject, postCursor, 12), result -> {
            postReading = false;
            if (postRefresh) {
                resetPosts();
                return;
            }
            if (retryable(result)) return;
            if (result instanceof S2CSpacePacket.Posts posts) {
                for (var view : posts.page().entries()) {
                    var post = view.post();
                    for (var image : post.images()) {
                        if (spacePhotos.size() == PREVIEW_LIMIT) break;
                        if (!image.sticker()) spacePhotos.add(new PostPhoto(post.id(), image));
                    }
                    if (spacePhotos.size() == PREVIEW_LIMIT) break;
                }
                postCursor = posts.page().nextCursor();
                postDone = postCursor == 0 || spacePhotos.size() == PREVIEW_LIMIT;
            } else {
                postDone = true;
            }
        });
    }

    private int tile() { return Math.max(1, (width() - 7 * pad()) / PREVIEW_LIMIT); }
    private List<ProfileAlbum.Photo> featuredPhotos() {
        if (profile == null) return List.of();
        return profile.details().featured().stream().limit(PREVIEW_LIMIT)
                .flatMap(id -> profile.photos().stream().filter(photo -> id.equals(photo.id()))).toList();
    }

    private int albumCount() { return featuredPhotos().size(); }
    private int mediaHeight(int count) { return controlHeight() + (count == 0 ? 0 : tile() + pad()); }
    private void drawMediaRow(GuiGraphics g, int x, int y, int h, int logical, int count, boolean album) {
        int top = scrollY(logical);
        int height = mediaHeight(count);
        if (top >= h || top + height <= 0) return;
        int width = width() - 2 * pad();
        int left = x + pad();
        if (ChatPage.modern()) ModernProfile.card(g, left, y + top, width, height);
        else PhoneShapes.fillRoundedRect(g, left, y + top, width, height, pad(), colors().cardBg());
        String label = tr(album ? "profile.featured" : "profile.space");
        int lineY = y + top + (controlHeight() - lineHeight()) / 2;
        if (ChatPage.modern()) {
            int cy = y + top + controlHeight()/2;
            ModernInbox.icon(g, album ? 2 : 12, left+2*pad(), cy, PhoneText.px(12), ModernInbox.rose(), "•");
            ModernInbox.line(g, label, left+4*pad(), cy, width-7*pad(), .95f, ModernInbox.ink());
            ModernInbox.icon(g, 15, left+width-2*pad(), cy, PhoneText.px(10), ModernInbox.rose(), "›");
        } else {
            PhoneText.draw(g, font(), label, left + pad(), lineY, colors().textPrimary(), topBarTextScale());
            PhoneText.draw(g, font(), "›", left + width - 2 * pad(), lineY, colors().textSecondary(), topBarTextScale());
        }
        if (top + controlHeight() >= h || top + controlHeight() + tile() <= 0) return;
        var featured = album ? featuredPhotos() : List.<ProfileAlbum.Photo>of();
        for (int i = 0; i < count; i++) {
            int tileX = left + pad() + i * (tile() + pad());
            int tileY = y + top + controlHeight();
            if (album) albumPicture(g, featured.get(i), tileX, tileY, tile(), tile(), false);
            else {
                var photo = spacePhotos.get(i);
                postPicture(g, photo.postId(), photo.image(), tileX, tileY, tile());
            }
        }
    }

}
