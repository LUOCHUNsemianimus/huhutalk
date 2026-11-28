package com.huhutalk.client.render;

import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** One pending JPEG and one decoded frame, both scoped to the media generation. */
public final class PlayerCallRemoteVideoTexture {
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "huhutalk-call-video-decoder");
        thread.setDaemon(true);
        return thread;
    });
    private static final Object LOCK = new Object();
    private static byte[] pending;
    private static BufferedImage decoded;
    private static long pendingGeneration, decodedGeneration;
    private static boolean decoding;
    private static long generation = -1;
    private static UUID call;
    private static ResourceLocation location;
    private static DynamicTexture texture;
    private static int width, height;
    private static long sequence;
    private PlayerCallRemoteVideoTexture() {}

    /** Called on the render thread before phone rendering. */
    public static void update() {
        var state = PlayerCallClient.snapshot();
        long current = PlayerCallMediaClient.generation();
        if (Minecraft.getInstance().level == null || !PlayerCallMediaClient.available() || state == null
                || state.phase() != PlayerCallState.Phase.CONNECTED || state.kind() != PlayerCallState.Kind.VIDEO) {
            clear();
            return;
        }
        if (current != generation || !state.callId().equals(call)) {
            clear();
            synchronized (LOCK) {
                generation = current;
                call = state.callId();
            }
        }
        byte[] jpeg = PlayerCallMediaClient.pollJpeg(current);
        synchronized (LOCK) {
            if (jpeg != null) {
                pending = jpeg;
                pendingGeneration = current;
                if (!decoding) {
                    decoding = true;
                    DECODER.execute(PlayerCallRemoteVideoTexture::decodeLoop);
                }
            }
            if (decoded != null) {
                BufferedImage image = decoded;
                long token = decodedGeneration;
                decoded = null;
                if (token == current) install(image);
                image.flush();
            }
        }
    }

    private static void decodeLoop() {
        while (true) {
            byte[] jpeg;
            long token;
            synchronized (LOCK) {
                jpeg = pending;
                token = pendingGeneration;
                pending = null;
                if (jpeg == null) { decoding = false; return; }
            }
            try {
                BufferedImage image = PlayerCallVideoCodec.decode(jpeg);
                synchronized (LOCK) {
                    // Continuous input can keep pending occupied. Publish each completed decode.
                    if (token == generation) {
                        if (decoded != null) decoded.flush();
                        decoded = image;
                        decodedGeneration = token;
                    } else image.flush();
                }
            } catch (IOException exception) {
                // Invalid remote frames are discarded; the last valid frame remains visible.
            }
        }
    }

    private static void install(BufferedImage image) {
        int w = image.getWidth(), h = image.getHeight();
        NativeImage pixels = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int rgb = image.getRGB(x, y);
            pixels.setPixelRGBA(x, y, 0xff000000 | (rgb & 255) << 16 | (rgb & 0xff00) | (rgb >> 16 & 255));
        }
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
        PhoneScreenTarget.markDirty();
    }

    public static void clear() {
        synchronized (LOCK) {
            generation = -1; call = null; pending = null;
            if (decoded != null) { decoded.flush(); decoded = null; }
        }
        release();
    }
    private static void release() {
        if (location != null) Minecraft.getInstance().getTextureManager().release(location);
        location = null; texture = null; width = height = 0;
    }
    public static ResourceLocation location(UUID id) { return id != null && id.equals(call) ? location : null; }
    public static int width() { return width; }
    public static int height() { return height; }
}
