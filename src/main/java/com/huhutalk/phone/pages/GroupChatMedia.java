package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneImages;
import com.huhutalk.api.phone.ui.PhoneShapes;
import com.huhutalk.api.phone.ui.PhoneText;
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
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.core.voice.VoiceException;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Page-owned, bounded display cache for resources read through group history. */
final class GroupChatMedia {
    private static final int MAX_THUMBNAILS = 8;
    private final GroupChatPage page;
    private final UUID group;
    private final PhoneVoicePlayer voice;
    private final Map<Long, String> images = new LinkedHashMap<>(MAX_THUMBNAILS, 0.75f, true);
    private CompletableFuture<byte[]> read;
    private Message playing;
    private VoiceMessageRef voiceRef;
    private byte[] voiceBytes;

    GroupChatMedia(GroupChatPage page, UUID group) {
        this.page = page;
        this.group = group;
        this.voice = new PhoneVoicePlayer(page, ref -> GroupMediaClient.read(group, playing));
    }

    static int height(Message message) {
        return message.type() == MessageType.IMAGE || message.type() == MessageType.STICKER ? PhoneText.px(58) : 0;
    }

    private static int imageWidth(int width) {
        return Math.min(Math.max(1, width / 2), PhoneText.px(92));
    }

    static boolean hitImage(Message message, double x, double y, int width, boolean own) {
        int size = imageWidth(width);
        int left = ChatPage.textBubbleLeft(0, width, size, own);
        return y >= 0 && y < height(message) && x >= left && x < left + size;
    }

    void draw(GuiGraphics g, Font font, Message message, int x, int y, int width, boolean own) {
        int h = height(message);
        if (h > 0) {
            int w = imageWidth(width);
            int left = ChatPage.textBubbleLeft(x, width, w, own);
            String key = images.get(message.sequence());
            var texture = key == null ? null : PhotoLibrary.getOrLoadTexture(key);
            PhoneShapes.fillRoundedRect(g, left, y, w, h, PhoneText.px(4), 0xFFF5E9EF);
            if (texture != null) {
                int[] dimensions = PhotoLibrary.getTextureSize(key);
                PhoneImages.drawFit(g, texture, left, y, w, h, dimensions[0], dimensions[1]);
            } else {
                PhoneText.drawCenteredIn(g, font, GroupChatPage.tr("media.load"), left, y, w, h,
                        0xFF6D5963, PhoneText.scale(0.78f));
            }
        } else if (message.equals(playing)) {
            var state = voice.stateFor(voiceRef);
            if (state == VoicePlaybackSession.State.PLAYING || state == VoicePlaybackSession.State.PAUSED) {
                int left = own ? x + width - PhoneText.px(10) : x + PhoneText.px(2);
                PhoneText.draw(g, font, state == VoicePlaybackSession.State.PLAYING ? "Ⅱ" : "▶",
                        left, y - PhoneText.px(10), 0xFF6D5963, PhoneText.scale(0.8f));
            }
        }
    }

    void open(Message message) {
        if (message.equals(playing)) {
            voice.togglePreview(voiceRef, voiceBytes);
            PhoneScreenTarget.markDirty();
            return;
        }
        if (images.containsKey(message.sequence()) || read != null) return;
        var request = GroupMediaClient.read(group, message);
        read = request;
        request.whenComplete((bytes, failure) -> {
            if (read != request) return;
            read = null;
            if (!page.canShowMedia(message)) return;
            try {
                if (failure != null) page.groupMediaFailed();
                else if (message.type() == MessageType.VOICE) play(message, bytes);
                else addImage(message.sequence(), bytes);
            } catch (IllegalArgumentException | ArchiveException | VoiceException invalid) {
                page.groupMediaFailed();
            }
            PhoneScreenTarget.markDirty();
        });
    }

    private void play(Message message, byte[] bytes) {
        var audio = VoiceAudioInfo.parseWav(bytes);
        voiceRef = new VoiceMessageRef(message.attachment().toString(), VoiceUploadProtocol.sha256Hex(bytes),
                bytes.length, audio.durationMillis(), group.toString());
        playing = message;
        voiceBytes = bytes;
        voice.togglePreview(voiceRef, bytes);
    }

    private void addImage(long sequence, byte[] bytes) {
        ArchiveAssetStore.validatePngBytes(bytes);
        String key = PhotoLibrary.registerCaptured(PhotoLibrary.downscalePng(bytes, 512));
        if (key == null || PhotoLibrary.getOrLoadTexture(key) == null) {
            if (key != null) PhotoLibrary.releaseCaptured(key);
            page.groupMediaFailed();
            return;
        }
        images.put(sequence, key);
        if (images.size() > MAX_THUMBNAILS) {
            var oldest = images.entrySet().iterator();
            PhotoLibrary.releaseCaptured(oldest.next().getValue());
            oldest.remove();
        }
    }

    void clear() {
        var pending = read;
        read = null;
        if (pending != null) pending.cancel(false);
        images.values().forEach(PhotoLibrary::releaseCaptured);
        images.clear();
        voice.reset();
        playing = null;
        voiceBytes = null;
        voiceRef = null;
    }
}
