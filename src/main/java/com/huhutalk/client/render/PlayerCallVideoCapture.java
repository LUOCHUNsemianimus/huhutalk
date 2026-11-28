package com.huhutalk.client.render;

import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

/** Captures the existing world frame before HUD and phone composition. */
public final class PlayerCallVideoCapture {
    private static final int WIDTH = 320, HEIGHT = 480;
    private static final long INTERVAL = TimeUnit.MILLISECONDS.toNanos(110);
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final ExecutorService ENCODER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "huhutalk-player-video");
        thread.setDaemon(true);
        return thread;
    });
    private static TextureTarget target;
    private static long lastFrame;

    private PlayerCallVideoCapture() { }

    private static boolean active() {
        var state = PlayerCallClient.snapshot();
        return Minecraft.getInstance().level != null && PlayerCallMediaClient.available() && state != null
                && state.phase() == PlayerCallState.Phase.CONNECTED && state.kind() == PlayerCallState.Kind.VIDEO;
    }

    /** Called on the client thread even when no world frame is rendered. */
    public static void tick() {
        if (!active() && target != null) {
            TextureTarget old = target;
            target = null;
            lastFrame = 0;
            RenderSystem.recordRenderCall(old::destroyBuffers);
        }
    }

    public static void capture() {
        if (!active() || SelfieCameraTarget.isRendering()) return;
        long now = System.nanoTime();
        if (now - lastFrame < INTERVAL || !BUSY.compareAndSet(false, true)) return;
        long generation = PlayerCallMediaClient.generation();
        boolean submitted = false;
        try {
            RenderTarget source = Minecraft.getInstance().getMainRenderTarget();
            int width = source.viewWidth, height = source.viewHeight;
            if (width <= 0 || height <= 0) return;
            ByteBuffer pixels = readFrame(source, width, height);
            lastFrame = now;
            ENCODER.execute(() -> encode(pixels, generation));
            submitted = true;
        } finally {
            if (!submitted) BUSY.set(false);
        }
    }

    private static ByteBuffer readFrame(RenderTarget source, int width, int height) {
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int packBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        int rowLength = GL11.glGetInteger(GL11.GL_PACK_ROW_LENGTH);
        int skipRows = GL11.glGetInteger(GL11.GL_PACK_SKIP_ROWS);
        int skipPixels = GL11.glGetInteger(GL11.GL_PACK_SKIP_PIXELS);
        int[] viewport = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (target == null) target = new TextureTarget(WIDTH, HEIGHT, false, Minecraft.ON_OSX);
            int cropWidth = Math.min(width, Math.max(1, height * WIDTH / HEIGHT));
            int cropHeight = Math.min(height, Math.max(1, width * HEIGHT / WIDTH));
            int x = (width - cropWidth) / 2, y = (height - cropHeight) / 2;
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source.frameBufferId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId);
            GL30.glBlitFramebuffer(x, y, x + cropWidth, y + cropHeight, 0, 0, WIDTH, HEIGHT,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            GL11.glReadPixels(0, 0, WIDTH, HEIGHT, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            return pixels;
        } finally {
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, rowLength);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, skipRows);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, skipPixels);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
            RenderSystem.bindTexture(texture);
            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
            else GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
    }

    private static void encode(ByteBuffer pixels, long generation) {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        try {
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    int offset = ((HEIGHT - 1 - y) * WIDTH + x) * 4;
                    int rgb = (pixels.get(offset) & 255) << 16 | (pixels.get(offset + 1) & 255) << 8
                            | pixels.get(offset + 2) & 255;
                    image.setRGB(x, y, rgb);
                }
            }
            PlayerCallMediaClient.publishJpeg(generation, PlayerCallVideoCodec.encode(image));
        } catch (IOException e) {
            LOGGER.warn("[HuhuTalk] Player call video encoding failed", e);
        } finally {
            image.flush();
            BUSY.set(false);
        }
    }
}
