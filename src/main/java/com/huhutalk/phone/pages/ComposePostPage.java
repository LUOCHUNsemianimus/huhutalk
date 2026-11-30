package com.huhutalk.phone.pages;

import com.huhutalk.HuhuTalk;
import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneTextArea;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.PlayerStickerCatalog;
import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.client.space.SpaceImagePicker;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession.State;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.network.S2CSpacePacket.Published;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

final class ComposePostPage extends SpacePhonePage {
    private final FeedPage feed;
    private final PhoneTextArea body = new PhoneTextArea().maxLength(SpaceModels.MAX_TEXT_LENGTH)
            .visibleLines(4).placeholder(tr("body")).onCommit(this::bodyEdited);
    private PlayerVisibility visibility = PlayerVisibility.PUBLIC;
    private List<String> gallery;
    private List<PlayerStickerCatalog.Entry> stickers;
    private int editorScroll;
    // A draft may supply a path selector; the default opens the native dialog.
    private Function<String, Path> localImagePath;
    private Attachment attachment;
    private SpaceDisplay.Texture preview;
    private final List<DraftPhoto> photos = new ArrayList<>();
    private final PlayerVoiceRecorder recorder = new PlayerVoiceRecorder();
    private final PhoneVoicePlayer player = new PhoneVoicePlayer(this, ref ->
            CompletableFuture.failedFuture(new IllegalStateException("Space draft has no remote audio")));
    private State previewState = State.IDLE;
    private Capture capture = Capture.IDLE;
    private Attempt attempt;
    private boolean publishing;
    private String status = "";

    ComposePostPage(FeedPage feed) { this.feed = feed; }

    private enum Capture { IDLE, RECORDING, FINALIZING }
    private record Attachment(MediaKind kind, byte[] bytes, VoiceMessageRef voice) {}
    private record DraftPhoto(String albumKey, byte[] bytes, SpaceDisplay.Texture texture) {}
    private record Attempt(SpaceClient.Draft draft, String body, PlayerVisibility visibility, Attachment attachment,
                           List<byte[]> photos) {}

    private int previewHeight() { return Math.min(width() - 2 * pad(), layoutPx(68)); }
    private int bodyEnd() { return pad() + body.preferredHeight(font()); }
    private int visibilityTop() { return bodyEnd() + pad(); }
    private int imageTop() { return visibilityTop() + controlHeight() + pad(); }
    private SpaceImageGrid photoGrid() {
        return SpaceImageGrid.layout(photos.size(), width() - 2 * pad(), Math.max(1, pad() / 2), previewHeight());
    }

    private int galleryTop() {
        int height = preview == null ? photoGrid().height() : previewHeight();
        return imageTop() + (height == 0 ? 0 : height + pad());
    }
    private int row(int index) { return galleryTop() + index * (controlHeight() + pad()); }
    private boolean selecting() { return gallery != null || stickers != null; }
    private int selectionSize() { return gallery != null ? gallery.size() : stickers.size(); }
    private int tile() { return Math.max(1, (width() - 4 * pad()) / 3); }

    @Override protected boolean showBackButton() { return false; }

    @Override protected void renderTopBarExtras(GuiGraphics g, int x, int y, int w, int h, int textY) {
        topAction(g, tr(selecting() ? "back_editor" : "cancel"), x, textY, w, false, true);
        if (gallery != null) {
            topAction(g, tr("image_position", photos.size(), SpaceModels.MAX_POST_IMAGES), x, textY, w, true, true);
        } else if (!selecting()) {
            topAction(g, tr(publishing ? "publishing" : "publish"), x, textY, w, true, canPublish());
        }
    }

    @Override protected boolean onTopBarClick(double x, double y, int button, int action) {
        if (!primary(button, action) || y < 0) return false;
        if (x < width() / 2.0 || gallery != null) onBack();
        else if (!selecting() && canPublish()) publish();
        return true;
    }

    @Override protected void onBack() {
        if (!selecting()) PhoneOverlay.popPage();
        else {
            gallery = null;
            stickers = null;
            setScrollOffset(editorScroll);
            dirty();
        }
    }

    @Override public boolean onBackPressed() {
        onBack();
        return true;
    }

    @Override protected int contentHeight() {
        if (selecting()) return pad() + Math.max(controlHeight(), ((selectionSize() + 2) / 3) * (tile() + pad()));
        return row(attachment == null ? 3 : 4) + (status.isEmpty() ? 0 : controlHeight() + pad());
    }

    @Override protected void renderContent(GuiGraphics g, int x, int y, int w, int h, float tick) {
        if (!current()) {
            message(g, tr("unavailable"), x, y, w, h);
            return;
        }
        if (selecting()) {
            drawGallery(g, x, y, w, h);
            return;
        }
        int pad = pad();
        int wide = w - 2 * pad;
        body.setEnabled(!publishing);
        body.bounds(pad, scrollY(pad), wide, body.preferredHeight(font()));
        body.render(g, x, y);
        pill(g, tr(visibility == PlayerVisibility.PUBLIC ? "post_public" : "post_private"),
                x + pad, y + scrollY(visibilityTop()), wide, controlHeight(), !publishing);
        if (preview != null) preview.draw(g, x + pad, y + scrollY(imageTop()), wide, previewHeight());
        var tiles = photoGrid().tiles();
        for (int i = 0; i < tiles.size(); i++) {
            var tile = tiles.get(i);
            int left = x + pad + tile.x();
            int top = y + scrollY(imageTop()) + tile.y();
            var texture = photos.get(i).texture();
            if (tiles.size() == 1) texture.draw(g, left, top, tile.width(), tile.height());
            else texture.drawCover(g, left, top, tile.width(), tile.height());
            int remove = removeButtonSize(tile);
            pill(g, "×", left + tile.width() - remove, top, remove, remove, !publishing && capture == Capture.IDLE);
        }
        int half = (wide - pad) / 2;
        boolean choose = !publishing && capture == Capture.IDLE;
        pill(g, tr("choose_image"), x + pad, y + scrollY(row(0)), half, controlHeight(), choose);
        pill(g, tr("choose_local"), x + 2 * pad + half, y + scrollY(row(0)), half, controlHeight(), choose);
        pill(g, tr("choose_sticker"), x + pad, y + scrollY(row(1)), wide, controlHeight(), choose);
        if (capture == Capture.IDLE) {
            pill(g, tr("record_voice"), x + pad, y + scrollY(row(2)), wide, controlHeight(), !publishing);
        } else {
            pill(g, tr(capture == Capture.RECORDING ? "finish_voice" : "finishing_voice"),
                    x + pad, y + scrollY(row(2)), half, controlHeight(), capture == Capture.RECORDING);
            pill(g, tr("cancel_recording"), x + 2 * pad + half, y + scrollY(row(2)), half, controlHeight(), true);
        }
        if (attachment != null) {
            if (attachment.voice() != null) {
                pill(g, SpacePostCards.voiceLabel(attachment.voice(), previewState), x + pad,
                        y + scrollY(row(3)), half, controlHeight(), choose);
            }
            int left = attachment.voice() == null ? pad : 2 * pad + half;
            pill(g, tr("remove_media"), x + left, y + scrollY(row(3)),
                    attachment.voice() == null ? wide : half, controlHeight(), choose);
        }
        if (!status.isEmpty()) {
            message(g, status, x, y + scrollY(row(attachment == null ? 3 : 4)), w, controlHeight());
        }
    }

    private void drawGallery(GuiGraphics g, int x, int y, int w, int h) {
        if (selectionSize() == 0) {
            message(g, tr(gallery == null ? "empty_stickers" : "empty_gallery"), x, y, w, h);
            return;
        }
        int tile = tile();
        int step = tile + pad();
        int first = Math.max(0, scrollOffset() / step * 3);
        for (int i = first; i < selectionSize(); i++) {
            int left = pad() + i % 3 * step;
            int top = scrollY(pad() + i / 3 * step);
            if (top >= h) break;
            if (top + tile <= 0) continue;
            if (stickers != null) {
                var sticker = stickers.get(i);
                PhoneImages.drawCover(g, sticker.loc(), x + left, y + top, tile, tile, sticker.w(), sticker.h());
                continue;
            }
            String key = gallery.get(i);
            var texture = PhotoLibrary.getOrLoadTexture(key);
            if (texture == null) {
                pill(g, "×", x + left, y + top, tile, tile, false);
                continue;
            }
            int[] dim = PhotoLibrary.getTextureSize(key);
            PhoneImages.drawCover(g, texture, x + left, y + top, tile, tile, dim[0], dim[1]);
            int selected = albumIndex(key);
            if (selected >= 0) {
                int badge = Math.min(tile, controlHeight());
                pill(g, Integer.toString(selected + 1), x + left + tile - badge, y + top, badge, badge, true);
            }
        }
    }

    @Override protected boolean onContentClick(double x, double y, int button, int action) {
        if (!current() || publishing || !primary(button, action) || y < 0 || y >= contentViewHeight()) return false;
        if (selecting()) return clickGallery(x, logicalY(y));
        body.bounds(pad(), scrollY(pad()), width() - 2 * pad(), body.preferredHeight(font()));
        if (edit(body, x, y, button)) return true;
        int logical = logicalY(y);
        int pad = pad();
        int wide = width() - 2 * pad;
        if (hit(pad, visibilityTop(), wide, controlHeight(), x, logical)) {
            visibility = visibility == PlayerVisibility.PUBLIC ? PlayerVisibility.PRIVATE : PlayerVisibility.PUBLIC;
            edited();
            return true;
        }
        int half = (wide - pad) / 2;
        boolean right = x >= 2 * pad + half;
        if (hit(pad, row(2), wide, controlHeight(), x, logical)) {
            if (capture == Capture.IDLE) startRecording();
            else if (right) cancelRecording();
            else if (capture == Capture.RECORDING) {
                capture = Capture.FINALIZING;
                recorder.finish();
            }
            dirty();
            return true;
        }
        if (capture != Capture.IDLE) return false;
        var grid = photoGrid();
        int index = grid.indexAt(x - pad, logical - imageTop());
        if (index >= 0) {
            var tile = grid.tiles().get(index);
            int size = removeButtonSize(tile);
            if (hit(pad + tile.x() + tile.width() - size, imageTop() + tile.y(), size, size, x, logical)) {
                removePhoto(index);
                return true;
            }
        }
        if (hit(pad, row(0), wide, controlHeight(), x, logical)) {
            if (right) {
                chooseLocal();
                return true;
            }
            player.reset();
            editorScroll = scrollOffset();
            gallery = PhotoLibrary.listGallery();
            setScrollOffset(0);
            return true;
        }
        if (hit(pad, row(1), wide, controlHeight(), x, logical)) {
            player.reset();
            editorScroll = scrollOffset();
            stickers = PlayerStickerCatalog.list(true);
            setScrollOffset(0);
            return true;
        }
        if (attachment != null && hit(pad, row(3), wide, controlHeight(), x, logical)) {
            if (attachment.voice() != null && !right) {
                closeEditor(true);
                if (VoiceAudioFocus.isCallActive()) status = tr("voice_busy");
                else player.togglePreview(attachment.voice(), attachment.bytes());
            } else {
                replaceAttachment(null, null);
            }
            dirty();
            return true;
        }
        return false;
    }

    private boolean clickGallery(double x, double y) {
        int tile = tile();
        int step = tile + pad();
        if (x < pad() || y < pad()) return false;
        int col = (int) (x - pad()) / step;
        int row = (int) (y - pad()) / step;
        int index = row * 3 + col;
        if (col >= 3 || index >= selectionSize()
                || !hit(pad() + col * step, pad() + row * step, tile, tile, x, y)) return false;
        try {
            if (gallery != null) {
                String key = gallery.get(index);
                int selected = albumIndex(key);
                if (selected >= 0) removePhoto(selected);
                else if (photos.size() < SpaceModels.MAX_POST_IMAGES) {
                    byte[] png = PhotoLibrary.downscalePng(PhotoLibrary.readBytes(key), 512);
                    if (!addPhoto(key, png)) onBack();
                }
                return true;
            }
            var location = stickers.get(index).loc();
            try (var stream = Minecraft.getInstance().getResourceManager().open(location)) {
                byte[] png = stream.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
                if (validateImage(png)) {
                    replaceAttachment(new Attachment(MediaKind.STICKER, png, null), SpaceDisplay.Texture.load(png));
                }
            }
        } catch (IOException | ArchiveException error) {
            imageSelectionFailed(error);
        }
        onBack();
        return true;
    }

    private int albumIndex(String key) {
        for (int i = 0; i < photos.size(); i++) {
            if (key.equals(photos.get(i).albumKey())) return i;
        }
        return -1;
    }

    private int removeButtonSize(SpaceImageGrid.Tile tile) {
        return Math.min(controlHeight(), Math.min(tile.width(), tile.height()));
    }

    private void removePhoto(int index) {
        photos.remove(index).texture().release();
        edited();
        dirty();
    }

    private boolean addPhoto(String albumKey, byte[] png) throws IOException {
        if (!validateImage(png)) return false;
        var texture = SpaceDisplay.Texture.load(png);
        if (attachment != null) replaceAttachment(null, null);
        photos.add(new DraftPhoto(albumKey, png, texture));
        edited();
        dirty();
        return true;
    }

    private void chooseLocal() {
        closeEditor(true);
        player.reset();
        if (photos.size() >= SpaceModels.MAX_POST_IMAGES) {
            status = tr("image_limit", SpaceModels.MAX_POST_IMAGES);
            dirty();
            return;
        }
        try {
            String title = tr("choose_local");
            byte[] selected = localImagePath == null
                    ? SpaceImagePicker.choose(title) : SpaceImagePicker.choose(title, localImagePath);
            if (selected != null && current() && SpaceClient.available()) addPhoto(null, selected);
        } catch (IOException | RuntimeException | LinkageError error) {
            imageSelectionFailed(error);
        }
        dirty();
    }

    private boolean validateImage(byte[] selected) throws IOException {
        if (selected == null || selected.length == 0) throw new IOException("Selected space image is empty");
        if (selected.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            status = tr("image_large");
            return false;
        }
        ArchiveAssetStore.validatePngBytes(selected);
        return true;
    }

    private void imageSelectionFailed(Throwable error) {
        HuhuTalk.LOGGER.warn("Could not read selected space image", error);
        status = tr("image_invalid");
    }

    private void replaceAttachment(Attachment next, SpaceDisplay.Texture texture) {
        player.reset();
        previewState = State.IDLE;
        if (preview != null) preview.release();
        photos.forEach(photo -> photo.texture().release());
        photos.clear();
        attachment = next;
        preview = texture;
        edited();
    }

    private void startRecording() {
        closeEditor(true);
        player.reset();
        status = "";
        if (recorder.start(new PlayerVoiceRecorder.Listener() {
            @Override public void onAudio(byte[] wav) {
                recorded(wav);
            }

            @Override public void onFailure(PlayerVoiceRecorder.Failure failure) {
                capture = Capture.IDLE;
                if (!current()) return;
                status = tr(switch (failure) {
                    case BUSY, CALL_ACTIVE -> "voice_busy";
                    case NO_DEVICE, DEVICE_ERROR -> "voice_device";
                    case NO_SAMPLES -> "voice_empty";
                });
                dirty();
            }
        })) capture = Capture.RECORDING;
        else status = tr("voice_busy");
    }

    private void recorded(byte[] wav) {
        capture = Capture.IDLE;
        if (!current()) return;
        long duration = VoiceAudioInfo.parseWav(wav).durationMillis();
        var ref = new VoiceMessageRef("space-draft", VoiceUploadProtocol.sha256Hex(wav),
                wav.length, duration, "space");
        replaceAttachment(new Attachment(MediaKind.VOICE, wav, ref), null);
        dirty();
    }

    private void cancelRecording() {
        recorder.cancel();
        capture = Capture.IDLE;
    }

    @Override void update(long now) {
        if (capture != Capture.IDLE && (VoiceAudioFocus.isCallActive()
                || GLFW.glfwGetWindowAttrib(Minecraft.getInstance().getWindow().getWindow(), GLFW.GLFW_FOCUSED) == 0)) {
            cancelRecording();
            dirty();
        }
        State next = attachment == null ? State.IDLE : player.stateFor(attachment.voice());
        if (next != previewState) {
            previewState = next;
            dirty();
        }
    }

    private void bodyEdited(String text) {
        if (attempt == null || !attempt.body().equals(text)) edited();
        dirty();
    }

    private void edited() {
        attempt = null;
        status = "";
    }

    private boolean canPublish() {
        return current() && !publishing && capture == Capture.IDLE && (!body.value().isBlank() || attachment != null || !photos.isEmpty());
    }

    private void publish() {
        closeEditor(true);
        String text = body.value();
        if (attempt == null) {
            attempt = new Attempt(SpaceClient.newDraft(), text, visibility, attachment,
                    photos.stream().map(DraftPhoto::bytes).toList());
        }
        player.reset();
        publishing = true;
        status = "";
        var media = attempt.attachment();
        var publication = media == null
                ? SpaceClient.publishGallery(attempt.draft(), attempt.visibility(), attempt.body(), attempt.photos())
                : SpaceClient.publish(attempt.draft(), attempt.visibility(), attempt.body(), media.kind(), media.bytes());
        request(publication, result -> {
            publishing = false;
            if (result instanceof Published published) {
                PhoneOverlay.popPage();
                if (feed.current()) feed.showPublished(published.post());
            } else {
                status = error(result);
            }
        });
    }

    @Override void invalidate() {
        cancelRecording();
        player.reset();
        publishing = false;
        status = tr("retry_publish");
    }

    @Override void clear() {
        closeEditor();
        body.value("");
        attempt = null;
        gallery = null;
        stickers = null;
        visibility = PlayerVisibility.PUBLIC;
        cancelRecording();
        replaceAttachment(null, null);
        publishing = false;
        status = "";
        setScrollOffset(0);
    }
}
