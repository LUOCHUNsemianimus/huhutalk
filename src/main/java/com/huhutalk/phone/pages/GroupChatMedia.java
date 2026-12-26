package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneText;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.client.PhotoLibrary;
import com.huhutalk.client.chat.GroupMediaClient;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.voice.PhoneVoicePlayer;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.core.voice.VoiceException;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Page-owned previews and original bytes, read through group history permissions. */
final class GroupChatMedia {
    private static final int MAX_PREVIEWS = 16;
    private static final long READ_INTERVAL = TimeUnit.MILLISECONDS.toNanos(300);
    private static final long RETRY_DELAY = TimeUnit.SECONDS.toNanos(5);
    private static final int[] LOADING_SIZE = {96, 76};

    private record Preview(String key, byte[] original, int[] size) {}

    private final GroupChatPage page;
    private final UUID group;
    private final PhoneVoicePlayer voice;
    private final java.util.function.Function<UUID, byte[]> demoImage;
    private final LinkedHashMap<UUID, Preview> images = new LinkedHashMap<>(MAX_PREVIEWS, 0.75f, true);
    private final LinkedHashMap<Long, Message> visible = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Long> retryAt = new LinkedHashMap<>();
    private CompletableFuture<byte[]> read;
    private long nextReadAt;
    private Message queuedVoice;
    private Message playing;
    private VoiceMessageRef voiceRef;
    private byte[] voiceBytes;
    private String originalKey;

    GroupChatMedia(GroupChatPage page, UUID group) {
        this(page, group, null);
    }

    GroupChatMedia(GroupChatPage page, UUID group, java.util.function.Function<UUID, byte[]> demoImage) {
        this.page = page;
        this.group = group;
        this.demoImage = demoImage;
        this.voice = new PhoneVoicePlayer(page, ref -> GroupMediaClient.read(group, playing));
    }

    static boolean isImage(Message message) {
        return message.type() == MessageType.IMAGE || message.type() == MessageType.STICKER;
    }

    static int height(Message message) {
        return isImage(message) ? ChatImageLayout.rowHeight(message.type() == MessageType.STICKER) : 0;
    }

    void beginFrame() { visible.clear(); }

    boolean hitImage(Message message, double x, double y, int width, boolean own, int inset) {
        return isImage(message) && imageLayout(message, 0, 0, width, own, inset).contains(x, y);
    }

    private ChatImageLayout imageLayout(Message message, int x, int y, int width, boolean own, int inset) {
        var preview = images.get(message.attachment());
        return ChatImageLayout.fit(x, y, width, own, message.type() == MessageType.STICKER,
                preview == null ? LOADING_SIZE : preview.size(), inset, PhoneText.px(3));
    }

    void draw(GuiGraphics g, Font font, Message message, int x, int y, int width, boolean own,
              int inset, int clipTop, int clipBottom) {
        if (isImage(message)) {
            if (y >= clipBottom || y + height(message) <= clipTop) return;
            var box = imageLayout(message, x, y, width, own, inset);
            if (box.top() + box.height() <= clipTop) return;
            var preview = images.get(message.attachment());
            if (preview == null && demoImage != null) {
                byte[] bytes = demoImage.apply(message.attachment());
                if (bytes != null && addImage(message.attachment(), bytes, PhotoLibrary.downscalePng(bytes, 256))) {
                    preview = images.get(message.attachment());
                    box = imageLayout(message, x, y, width, own, inset);
                }
            }
            if (preview != null) {
                box.draw(g, PhotoLibrary.getOrLoadTexture(preview.key()), preview.size());
            } else {
                if (demoImage == null) visible.put(message.sequence(), message);
                PhoneShapes.fillRoundedRect(g, box.left(), box.top(), box.width(), box.height(),
                        PhoneText.px(4), ChatPage.chatTextFill(own));
                String label = retryAt.containsKey(message.sequence()) ? "media.retry" : "loading";
                PhoneText.drawCenteredIn(g, font, GroupChatPage.label(label), box.left(), box.top(),
                        box.width(), box.height(), ChatPage.bubbleInk(own), PhoneText.scale(0.78f));
            }
        }
    }

    boolean voicePlaying(Message message) {
        return message.equals(playing) && voice.stateFor(voiceRef) == VoicePlaybackSession.State.PLAYING;
    }

    void tick() {
        if (demoImage != null) return;
        long now = System.nanoTime();
        if (read != null || viewing() || now < nextReadAt || !GroupMediaClient.available()) return;
        if (queuedVoice != null) {
            var message = queuedVoice;
            queuedVoice = null;
            if (page.canShowMedia(message)) readVoice(message);
            return;
        }
        var pendingImages = new ArrayList<>(visible.values());
        for (int i = pendingImages.size() - 1; i >= 0; i--) {
            var message = pendingImages.get(i);
            Long retry = retryAt.get(message.sequence());
            if (retry != null && now < retry) continue;
            if (!images.containsKey(message.attachment()) && page.canShowMedia(message)) {
                loadImage(message);
                return;
            }
        }
    }

    void open(Message message) {
        if (isImage(message)) {
            var preview = images.get(message.attachment());
            if (preview == null) {
                retryAt.remove(message.sequence());
            } else {
                originalKey = PhotoLibrary.registerCaptured(preview.original());
                if (originalKey != null && PhotoLibrary.getOrLoadTexture(originalKey) == null) {
                    closeViewer();
                    page.groupMediaFailed();
                }
            }

        } else if (message.equals(playing)) {
            voice.togglePreview(voiceRef, voiceBytes);
        } else {
            queuedVoice = message;
        }
        PhoneScreenTarget.markDirty();
    }

    private void loadImage(Message message) {
        nextReadAt = System.nanoTime() + READ_INTERVAL;
        var request = GroupMediaClient.read(group, message);
        read = request;
        request.thenApplyAsync(bytes -> {
            ArchiveAssetStore.validatePngBytes(bytes);
            return PhotoLibrary.downscalePng(bytes, 256);
        }, Util.backgroundExecutor()).whenComplete((thumbnail, failure) -> Minecraft.getInstance().execute(() -> {
            if (read != request) return;
            read = null;
            if (!page.canShowMedia(message)) return;
            if (failure != null || !addImage(message.attachment(), request.join(), thumbnail)) {
                retryAt.put(message.sequence(), System.nanoTime() + RETRY_DELAY);
                if (retryAt.size() > MAX_PREVIEWS) retryAt.remove(retryAt.keySet().iterator().next());
            } else {
                retryAt.remove(message.sequence());
            }
            PhoneScreenTarget.markDirty();
        }));
    }

    private void readVoice(Message message) {
        nextReadAt = System.nanoTime() + READ_INTERVAL;
        var request = GroupMediaClient.read(group, message);
        read = request;
        request.whenComplete((bytes, failure) -> {
            if (read != request) return;
            read = null;
            if (!page.canShowMedia(message)) return;
            try {
                if (failure != null) page.groupMediaFailed();
                else play(message, bytes);
            } catch (IllegalArgumentException | VoiceException invalid) {
                page.groupMediaFailed();
            }
            PhoneScreenTarget.markDirty();
        });
    }

    private void play(Message message, byte[] bytes) {
        var audio = VoiceAudioInfo.parse(bytes);
        voiceRef = new VoiceMessageRef(message.attachment().toString(), VoiceUploadProtocol.sha256Hex(bytes),
                bytes.length, audio.durationMillis(), group.toString());
        playing = message;
        voiceBytes = bytes;
        voice.togglePreview(voiceRef, bytes);
    }

    private boolean addImage(UUID attachment, byte[] original, byte[] thumbnail) {
        String key = PhotoLibrary.registerCaptured(thumbnail);
        if (key == null || PhotoLibrary.getOrLoadTexture(key) == null) {
            if (key != null) PhotoLibrary.discardCaptured(key);
            return false;
        }
        images.put(attachment, new Preview(key, original, PhotoLibrary.getTextureSize(key)));
        if (images.size() > MAX_PREVIEWS) {
            UUID oldest = images.keySet().iterator().next();
            PhotoLibrary.discardCaptured(images.remove(oldest).key());
        }
        return true;
    }

    boolean viewing() { return originalKey != null; }

    void drawViewer(GuiGraphics g, Font font, int x, int y, int w, int h, int closeHeight) {
        g.fill(x, y, x + w, y + h, 0xFF231D25);
        int[] size = PhotoLibrary.getTextureSize(originalKey);
        int inset = PhoneText.px(5);
        PhoneImages.drawFit(g, PhotoLibrary.getOrLoadTexture(originalKey), x + inset, y + inset,
                w - 2 * inset, h - closeHeight - 2 * inset, size[0], size[1]);
        PhoneText.drawCenteredIn(g, font, GroupChatPage.label("media.close"),
                x, y + h - closeHeight, w, closeHeight, 0xFFFFFFFF, PhoneText.scale(0.9f));
    }

    boolean closeViewer() {
        if (!viewing()) return false;
        PhotoLibrary.discardCaptured(originalKey);
        originalKey = null;
        PhoneScreenTarget.markDirty();
        return true;
    }

    void clear() {
        var pending = read;
        read = null;
        if (pending != null) pending.cancel(false);
        closeViewer();
        images.values().forEach(preview -> PhotoLibrary.discardCaptured(preview.key()));
        images.clear();
        visible.clear();
        retryAt.clear();
        queuedVoice = null;
        voice.reset();
        playing = null;
        voiceBytes = null;
        voiceRef = null;
    }
}
