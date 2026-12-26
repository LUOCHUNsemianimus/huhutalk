package com.huhutalk.phone.pages;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.network.S2CSpacePacket;
import net.minecraft.client.gui.GuiGraphics;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

abstract class ProfileMediaPage extends SpacePhonePage {
    private record Picture(UUID id, Image image, boolean album) {}

    final SpaceSubject subject;
    ProfileAlbum.View profile;
    String profileStatus = "";
    boolean writing;
    private boolean refresh = true;
    private boolean reading;
    private boolean downloading;
    private long readAt;
    private long imageAt;
    private final Map<Picture, SpaceDisplay.Texture> textures = new HashMap<>();
    private final Set<Picture> failed = new HashSet<>();
    private final Set<Picture> visible = new LinkedHashSet<>();

    ProfileMediaPage(SpaceSubject subject) {
        this.subject = subject;
    }

    @Override void update(long now) {
        if (SpaceClient.profileAlbumAvailable() && refresh && !reading && !writing && now >= readAt) {
            readAt = now + REQUEST_GAP;
            refresh = false;
            reading = true;
            request(SpaceClient.profile(subject), result -> {
                reading = false;
                refresh = retryable(result);
                if (!refresh && !writing) {
                    if (!(result instanceof S2CSpacePacket.Profile)) profile = null;
                    acceptProfile(result);
                }
            });
        }
        if (!downloading && now >= imageAt) {
            for (Picture picture : visible) {
                if (textures.containsKey(picture) || failed.contains(picture)) continue;
                downloading = true;
                imageAt = now + REQUEST_GAP;
                request(picture.album()
                                ? SpaceClient.albumPhoto(subject, new ProfileAlbum.Photo(picture.id(), picture.image()))
                                : SpaceClient.image(picture.id(), picture.image()),
                        result -> {
                            downloading = false;
                            if (result instanceof S2CSpacePacket.ImageData data) {
                                try {
                                    textures.put(picture, SpaceDisplay.Texture.load(data.png()));
                                } catch (IOException ex) {
                                    failed.add(picture);
                                }
                            } else if (!retryable(result)) {
                                failed.add(picture);
                            }
                        });
                break;
            }
        }
    }

    final void acceptProfile(S2CSpacePacket.Result result) {
        if (result instanceof S2CSpacePacket.Profile receipt) {
            profile = receipt.view();
            profileStatus = "";
        } else {
            profileStatus = error(result);
        }
    }

    final void write(CompletableFuture<S2CSpacePacket.Result> operation) {
        writing = true;
        request(operation, result -> {
            writing = false;
            acceptProfile(result);
        });
    }

    final boolean manageable() { return profile != null && profile.manageable(); }
    final ProfileAlbum.Photo cover() {
        return selectedCover(profile, subject);
    }

    static ProfileAlbum.Photo selectedCover(ProfileAlbum.View profile, SpaceSubject subject) {
        if (profile == null || !subject.equals(profile.subject()) || profile.details().cover() == null) return null;
        return profile.photos().stream().filter(photo -> photo.id().equals(profile.details().cover()))
                .findFirst().orElse(null);
    }

    final String profileMessage() {
        if (!profileStatus.isEmpty()) return profileStatus;
        return tr(SpaceClient.profileAlbumAvailable() ? "loading" : "unavailable");
    }

    final void beginPictures() { visible.clear(); }
    final void albumPicture(GuiGraphics g, ProfileAlbum.Photo photo, int x, int y, int w, int h, boolean fit) {
        picture(g, new Picture(photo.id(), photo.image(), true), x, y, w, h, fit);
    }

    final void postPicture(GuiGraphics g, UUID postId, Image image, int x, int y, int size) {
        picture(g, new Picture(postId, image, false), x, y, size, size, false);
    }

    private void picture(GuiGraphics g, Picture picture, int x, int y, int w, int h, boolean fit) {
        visible.add(picture);
        var texture = textures.get(picture);
        if (texture == null) {
            g.fill(x, y, x + w, y + h, colors().cardBg());
            if (failed.contains(picture)) message(g, tr("unavailable"), x, y, w, h);
        } else if (fit) {
            texture.draw(g, x, y, w, h);
        } else {
            texture.drawCover(g, x, y, w, h);
        }
    }

    @Override void changed() { refresh = true; }

    @Override void clear() {
        profile = null;
        refresh = true;
        reading = writing = downloading = false;
        readAt = imageAt = 0;
        profileStatus = "";
        visible.clear();
        failed.clear();
        textures.values().forEach(SpaceDisplay.Texture::release);
        textures.clear();
    }
}
