package com.huhutalk.client.render;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.PixelInterleavedSampleModel;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** One pending JPEG and one decoded frame, both scoped to the media generation. */
public final class PlayerCallRemoteVideoTexture {
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "huhutalk-call-video-decoder");
        thread.setDaemon(true);
        return thread;
    });
    private static final PlayerCallRemoteVideoTexture PRIVATE = new PlayerCallRemoteVideoTexture(false);
    private static final Map<Actor, PlayerCallRemoteVideoTexture> GROUP = new HashMap<>();
    private static UUID groupCall;
    private static long sequence;

    private final Object lock = new Object();
    private final PlayerCallVideoCadence cadence = new PlayerCallVideoCadence();
    /** 本路画面来自群通话还是私聊；决定接收解码节流读哪一份帧率配置。 */
    private final boolean group;
    private BufferedImage decoded;
    private long revision;
    private boolean decoding;
    private long generation = -1;
    private UUID call;
    private ResourceLocation location;
    private DynamicTexture texture;
    private int width, height;
    private long installedFrames;

    private PlayerCallRemoteVideoTexture(boolean group) {
        this.group = group;
    }

    /** Called on the render thread before phone rendering. */
    public static void update() {
        updateGroup();
        var state = PlayerCallClient.snapshot();
        long current = PlayerCallMediaClient.generation();
        if (Minecraft.getInstance().level == null || !PlayerCallMediaClient.available() || state == null
                || state.phase() != PlayerCallState.Phase.CONNECTED || state.kind() != PlayerCallState.Kind.VIDEO) {
            PRIVATE.clearFeed();
            return;
        }
        if (current != PRIVATE.generation || !state.callId().equals(PRIVATE.call)) {
            PRIVATE.clearFeed();
            PRIVATE.generation = current;
            PRIVATE.call = state.callId();
        }
        PRIVATE.updateFeed(() -> PlayerCallMediaClient.pollJpeg(current));
    }

    private static void updateGroup() {
        UUID current = GroupVideoClient.callId();
        if (!java.util.Objects.equals(groupCall, current)) {
            clearGroup();
            groupCall = current;
        }
        var player = Minecraft.getInstance().player;
        if (player == null || current == null) return;
        var visible = GroupVideoClient.visibleMembers().stream().map(member -> member.actor())
                .filter(actor -> !actor.equals(Actor.player(player.getUUID()))).toList();
        GROUP.entrySet().removeIf(entry -> {
            if (visible.contains(entry.getKey())) return false;
            entry.getValue().clearFeed();
            return true;
        });
        for (Actor id : visible) {
            var feed = GROUP.computeIfAbsent(id, ignored -> new PlayerCallRemoteVideoTexture(true));
            feed.updateFeed(() -> GroupVideoClient.pollJpeg(id));
        }
    }

    private void updateFeed(Supplier<byte[]> pollJpeg) {
        synchronized (lock) {
            long now = System.nanoTime();
            int fps = group
                    ? HuhuTalkClientSettings.getGroupVideoCallFps()
                    : HuhuTalkClientSettings.getVideoCallFps();
            if (!decoding && cadence.ready(now, fps)) {
                byte[] jpeg = pollJpeg.get();
                if (jpeg != null) {
                    long token = revision;
                    cadence.captured(now);
                    decoding = true;
                    DECODER.execute(() -> decode(jpeg, token));
                }
            }
            if (decoded != null) {
                install(decoded);
                decoded.flush();
                decoded = null;
            }
        }
    }

    private void decode(byte[] jpeg, long token) {
        try {
            BufferedImage image = PlayerCallVideoCodec.decode(jpeg);
            synchronized (lock) {
                if (token == revision) {
                    if (decoded != null) decoded.flush();
                    decoded = image;
                } else {
                    image.flush();
                }
            }
        } catch (IOException exception) {
            // Invalid remote frames are discarded; the last valid frame remains visible.
        } finally {
            synchronized (lock) { decoding = false; }
        }
    }

    // JPEG normally decodes to packed BGR. Preserve ColorModel conversion for other layouts.
    private static byte[] packedBgr(BufferedImage image) {
        if (image.getType() != BufferedImage.TYPE_3BYTE_BGR || image.getClass() != BufferedImage.class
                || !image.getColorModel().getColorSpace().isCS_sRGB()) return null;
        var raster = image.getRaster();
        if (raster.getParent() != null || raster.getSampleModelTranslateX() != 0
                || raster.getSampleModelTranslateY() != 0
                || !(raster.getSampleModel() instanceof PixelInterleavedSampleModel layout)
                || layout.getPixelStride() != 3 || layout.getScanlineStride() != image.getWidth() * 3
                || layout.getNumBands() != 3 || layout.getOffset(0, 0, 0) != 2
                || layout.getOffset(0, 0, 1) != 1 || layout.getOffset(0, 0, 2) != 0
                || !(raster.getDataBuffer() instanceof DataBufferByte buffer)
                || buffer.getNumBanks() != 1 || buffer.getOffset() != 0) return null;
        byte[] data = buffer.getData();
        return data.length >= (long) layout.getScanlineStride() * image.getHeight() ? data : null;
    }

    static void copyPixels(BufferedImage image, NativeImage pixels) {
        int w = image.getWidth(), h = image.getHeight();
        byte[] bgr = packedBgr(image);
        if (bgr != null) {
            int i = 0;
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                int blue = bgr[i++] & 255, green = bgr[i++] & 255, red = bgr[i++] & 255;
                pixels.setPixelRGBA(x, y, 0xff000000 | blue << 16 | green << 8 | red);
            }
            return;
        }
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int rgb = image.getRGB(x, y);
            pixels.setPixelRGBA(x, y, 0xff000000 | (rgb & 255) << 16 | (rgb & 0xff00) | (rgb >> 16 & 255));
        }
    }

    private void install(BufferedImage image) {
        int w = image.getWidth(), h = image.getHeight();
        NativeImage pixels = new NativeImage(w, h, false);
        copyPixels(image, pixels);
        if (texture == null || width != w || height != h) {
            release();
            texture = new DynamicTexture(pixels);
            location = ResourceLocation.fromNamespaceAndPath("huhutalk", "player_call/remote_" + (++sequence));
            Minecraft.getInstance().getTextureManager().register(location, texture);
            width = w; height = h;
        } else {
            texture.setPixels(pixels);
            texture.upload();
        }
        installedFrames++;
        PhoneScreenTarget.markDirty();
    }

    private void clearFeed() {
        synchronized (lock) {
            generation = -1;
            call = null;
            revision++;
            cadence.reset();
            if (decoded != null) {
                decoded.flush();
                decoded = null;
            }
        }
        release();
    }

    private void release() {
        if (location != null) Minecraft.getInstance().getTextureManager().release(location);
        location = null;
        texture = null;
        width = height = 0;
    }

    private static void clearGroup() {
        GROUP.values().forEach(PlayerCallRemoteVideoTexture::clearFeed);
        GROUP.clear();
        groupCall = null;
    }

    public static void clear() {
        PRIVATE.clearFeed();
        clearGroup();
    }

    public static boolean drawGroup(UUID call, Actor source, GuiGraphics graphics, int x, int y, int w, int h) {
        var feed = call != null && call.equals(groupCall) ? GROUP.get(source) : null;
        return feed != null && feed.draw(graphics, x, y, w, h);
    }

    public static boolean drawPrivate(UUID call, GuiGraphics graphics, int x, int y, int w, int h) {
        return location(call) != null && PRIVATE.draw(graphics, x, y, w, h);
    }

    private boolean draw(GuiGraphics graphics, int x, int y, int w, int h) {
        if (location == null || w <= 0 || h <= 0) return false;
        float scale = Math.max((float) w / width, (float) h / height);
        int sw = Math.clamp(Math.round(w / scale), 1, width);
        int sh = Math.clamp(Math.round(h / scale), 1, height);
        graphics.blit(location, x, y, w, h, (width - sw) / 2f, (height - sh) / 2f, sw, sh, width, height);
        return true;
    }

    public static ResourceLocation location(UUID id) {
        return id != null && id.equals(PRIVATE.call) ? PRIVATE.location : null;
    }
    public static int width() { return PRIVATE.width; }
    public static int height() { return PRIVATE.height; }
}
