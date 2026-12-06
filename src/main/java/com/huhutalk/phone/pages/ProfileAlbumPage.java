package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class ProfileAlbumPage extends ProfileMediaPage {
    enum Mode { ALBUM, COVER, MAID_POST }

    private final Mode mode;
    private final PhoneTextArea body = new PhoneTextArea().visibleLines(2).maxLength(SpaceModels.MAX_TEXT_LENGTH)
            .placeholder(tr("body"));
    private UUID selected;
    private boolean confirmingDelete;
    private boolean alsoInAlbum;
    private List<String> gallery;
    private byte[] draftPhoto;
    private SpaceDisplay.Texture draftPreview;
    private SpaceClient.Draft draft;

    ProfileAlbumPage(SpaceSubject subject, Mode mode) {
        super(subject);
        this.mode = mode;
    }

    @Override protected String title() {
        return tr(switch (mode) {
            case ALBUM -> "profile.album";
            case COVER -> "profile.cover";
            case MAID_POST -> "new_post";
        });
    }

    @Override public boolean onBackPressed() {
        if (!(writing || selected != null || gallery != null)) return false;
        onBack();
        return true;
    }

    @Override protected void onBack() {
        if (writing) return;
        if (selected != null || gallery != null) {
            selected = null;
            gallery = null;
            confirmingDelete = false;
            profileStatus = "";
            setScrollOffset(0);
        } else {
            PhoneOverlay.popPage();
        }
        dirty();
    }

    private int step() { return controlHeight() + pad(); }
    private int tile() { return Math.max(1, (width() - 4 * pad()) / 3); }
    private int previewHeight() { return Math.min(contentViewHeight() / 2, 2 * tile()); }
    private int galleryTop() { return controls().size() * step() + pad(); }
    private int bodyTop() { return 2 * pad() + previewHeight(); }
    private int postControlsTop() { return bodyTop() + body.preferredHeight(font()) + pad(); }
    private boolean maid() { return subject.kind() == SpaceSubject.Kind.MAID; }
    private ProfileAlbum.Photo selection() {
        if (profile == null || selected == null) return null;
        return profile.photos().stream().filter(photo -> selected.equals(photo.id())).findFirst().orElse(null);
    }

    private record Control(String label, Runnable action) {}

    private List<Control> controls() {
        if (gallery != null || !manageable()) return List.of();
        var controls = new ArrayList<Control>();
        var photo = selection();
        if (photo != null) {
            var details = profile.details();
            if (mode == Mode.COVER) {
                controls.add(new Control(tr("profile.use_cover"), () -> setCover(photo.id())));
            } else {
                boolean featured = details.featured().contains(photo.id());
                if (featured || details.featured().size() < ProfileAlbum.MAX_FEATURED) {
                    controls.add(new Control(tr(featured ? "profile.unfeature" : "profile.feature"), () -> {
                        var photos = new ArrayList<>(details.featured());
                        if (featured) photos.remove(photo.id());
                        else photos.add(photo.id());
                        write(SpaceClient.saveProfile(subject, new ProfileAlbum.Details(details.name(),
                                details.signature(), details.cover(), photos)));
                    }));
                }
                controls.add(new Control(tr(confirmingDelete ? "profile.confirm_delete" : "delete"), () -> {
                    if (confirmingDelete) {
                        selected = null;
                        confirmingDelete = false;
                        setScrollOffset(0);
                        write(SpaceClient.removeAlbumPhoto(subject, photo.id()));
                    } else confirmingDelete = true;
                }));
            }
            return controls;
        }
        if (mode == Mode.MAID_POST && draftPhoto != null) {
            if (profile.maidPublishing()) {
                controls.add(new Control(tr(alsoInAlbum ? "profile.also_album_on" : "profile.also_album_off"),
                        () -> alsoInAlbum = !alsoInAlbum));
            }
            controls.add(new Control(tr("publish"), this::publishMaidPost));
            controls.add(new Control(tr("profile.choose_again"), this::clearDraft));
            return controls;
        }
        controls.add(new Control(tr("profile.local"), this::chooseLocal));
        controls.add(new Control(tr("profile.captures"), this::showCaptures));
        if (mode == Mode.COVER && cover() != null) {
            controls.add(new Control(tr("profile.clear_cover"), () -> setCover(null)));
        }
        if (mode == Mode.ALBUM && maid()) {
            controls.add(new Control(tr(profile.maidPublishing() ? "profile.maid_on" : "profile.maid_off"),
                    () -> write(SpaceClient.setMaidAlbumPublishing(subject, !profile.maidPublishing()))));
        }
        return controls;
    }

    @Override protected int contentHeight() {
        int length = gallery != null ? gallery.size() : profile == null || mode == Mode.MAID_POST ? 0 : profile.photos().size();
        return controlsTop() + controls().size() * step()
                + (selection() == null ? (length + 2) / 3 * (tile() + pad()) : 0)
                + ((writing || !profileStatus.isEmpty() || profile == null || length == 0) ? step() : 0);
    }

    private int controlsTop() {
        if (selection() != null) return previewHeight() + 2 * pad();
        return draftPhoto != null ? postControlsTop() : pad();
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float partialTick) {
        beginPictures();
        if (profile == null) {
            message(g, profileMessage(), x, y + pad(), w, controlHeight());
            return;
        }
        var photo = selection();
        if (photo != null) {
            albumPicture(g, photo, x + pad(), y + scrollY(pad()), w - 2 * pad(), previewHeight(), true);
        } else if (draftPreview != null) {
            draftPreview.draw(g, x + pad(), y + scrollY(pad()), w - 2 * pad(), previewHeight());
            body.bounds(pad(), scrollY(bodyTop()), w - 2 * pad(), body.preferredHeight(font()));
            body.render(g, x, y);
        }
        int top = controlsTop();
        for (var control : controls()) {
            pill(g, control.label(), x + pad(), y + scrollY(top), w - 2 * pad(), controlHeight(), !writing);
            top += step();
        }
        if (photo == null && draftPhoto == null) {
            if (gallery != null) {
                drawGallery(g, x, y, h, gallery.size());
                top += (gallery.size() + 2) / 3 * (tile() + pad());
                if (gallery.isEmpty()) message(g, tr("profile.no_captures"), x, y + scrollY(top), w, controlHeight());
            } else if (mode != Mode.MAID_POST) {
                drawGallery(g, x, y, h, profile.photos().size());
                top += (profile.photos().size() + 2) / 3 * (tile() + pad());
                if (profile.photos().isEmpty() && profileStatus.isEmpty()) {
                    message(g, tr("profile.empty"), x, y + scrollY(top), w, controlHeight());
                }
            }
        }
        if (writing || !profileStatus.isEmpty()) {
            message(g, writing ? tr("privacy.saving") : profileStatus, x, y + scrollY(top), w, controlHeight());
        }
    }

    private void drawGallery(GuiGraphics g, int x, int y, int height, int count) {
        for (int i = 0; i < count; i++) {
            int left = tileX(i);
            int top = scrollY(tileY(i));
            int size = tile();
            if (top + size <= 0 || top >= height) continue;
            if (gallery == null) {
                var photo = profile.photos().get(i);
                albumPicture(g, photo, x + left, y + top, size, size, false);
                if (profile.details().featured().contains(photo.id())) {
                    message(g, "★", x + left, y + top, Math.min(size, controlHeight()), controlHeight());
                }
            } else {
                String key = gallery.get(i);
                var texture = PhotoLibrary.getOrLoadTexture(key);
                if (texture == null) continue;
                int[] dim = PhotoLibrary.getTextureSize(key);
                PhoneImages.drawCover(g, texture, x + left, y + top, size, size, dim[0], dim[1]);
            }
        }
    }

    private int tileX(int index) { return pad() + index % 3 * (tile() + pad()); }
    private int tileY(int index) { return galleryTop() + index / 3 * (tile() + pad()); }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!primary(button, action) || !current() || writing || profile == null) return false;
        if (draftPhoto != null && edit(body, x, y, button)) return true;
        int top = controlsTop();
        for (var control : controls()) {
            if (hit(pad(), scrollY(top), width() - 2 * pad(), controlHeight(), x, y)) {
                control.action().run();
                dirty();
                return true;
            }
            top += step();
        }
        if (selection() != null || draftPhoto != null || (gallery == null && mode == Mode.MAID_POST)) return false;
        int count = gallery == null ? profile.photos().size() : gallery.size();
        for (int i = 0; i < count; i++) {
            if (!hit(tileX(i), scrollY(tileY(i)), tile(), tile(), x, y)) continue;
            if (gallery == null) {
                selected = profile.photos().get(i).id();
                confirmingDelete = false;
                setScrollOffset(0);
            } else {
                byte[] original = PhotoLibrary.readBytes(gallery.get(i));
                if (original == null) profileStatus = tr("image_invalid");
                else usePhoto(PhotoLibrary.downscalePng(original, 480));
            }
            dirty();
            return true;
        }
        return false;
    }

    private void chooseLocal() {
        try {
            byte[] png = SpaceImagePicker.choose(tr("profile.local"));
            if (png != null) usePhoto(png);
        } catch (IOException ex) {
            profileStatus = tr("image_invalid");
        }
    }

    private void showCaptures() {
        gallery = PhotoLibrary.listGallery();
        profileStatus = "";
        setScrollOffset(0);
    }

    private void usePhoto(byte[] png) {
        gallery = null;
        setScrollOffset(0);
        if (png == null) {
            profileStatus = tr("image_invalid");
            return;
        }
        profileStatus = "";
        draft = SpaceClient.newDraft();
        if (mode == Mode.MAID_POST) {
            try {
                draftPreview = SpaceDisplay.Texture.load(png);
                draftPhoto = png;
            } catch (IOException ex) {
                profileStatus = tr("image_invalid");
            }
            return;
        }
        if (mode == Mode.ALBUM) {
            write(SpaceClient.publishAlbumPhoto(subject, draft, png));
            return;
        }
        String hash = VoiceUploadProtocol.sha256Hex(png);
        var previous = profile.photos().stream().map(ProfileAlbum.Photo::id).toList();
        writing = true;
        request(SpaceClient.publishAlbumPhoto(subject, draft, png), result -> {
            writing = false;
            acceptProfile(result);
            if (result instanceof S2CSpacePacket.Profile) {
                var matching = profile.photos().stream().filter(photo -> photo.image().sha256().equals(hash)).toList();
                var uploaded = matching.stream().filter(photo -> !previous.contains(photo.id())).findFirst()
                        .or(() -> matching.stream().findFirst());
                if (uploaded.isPresent()) setCover(uploaded.get().id());
                else profileStatus = tr("failed");
            }
        });
    }

    private void setCover(UUID id) {
        var details = profile.details();
        writing = true;
        request(SpaceClient.saveProfile(subject, new ProfileAlbum.Details(details.name(), details.signature(),
                id, details.featured())), result -> {
            writing = false;
            acceptProfile(result);
            if (result instanceof S2CSpacePacket.Profile) PhoneOverlay.popPage();
        });
    }

    private void publishMaidPost() {
        closeEditor(true);
        writing = true;
        request(SpaceClient.publishMaidPhotoPost(subject, draft, body.value().strip(), draftPhoto,
                alsoInAlbum && profile.maidPublishing()),
                result -> {
                    writing = false;
                    if (result instanceof S2CSpacePacket.Published) PhoneOverlay.popPage();
                    else profileStatus = error(result);
                });
    }

    private void clearDraft() {
        closeEditor();
        if (draftPreview != null) draftPreview.release();
        draftPreview = null;
        draftPhoto = null;
        draft = null;
    }

    @Override void clear() {
        super.clear();
        clearDraft();
        selected = null;
        gallery = null;
        confirmingDelete = alsoInAlbum = false;
        body.value("");
    }
}
