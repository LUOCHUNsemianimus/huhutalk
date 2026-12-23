package com.huhutalk.client.render;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.client.voice.PlayerCallClient;
import com.huhutalk.client.voice.PlayerCallMediaClient;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import com.huhutalk.phone.PhoneOverlay;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

/** Captures the existing world frame before HUD and phone composition. */
public final class PlayerCallVideoCapture {
    private static final int WIDTH = 320, HEIGHT = 480;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final Semaphore MAID_ENCODER_SLOTS = new Semaphore(4);
    private static final Set<UUID> PENDING_MAID_FRAMES = ConcurrentHashMap.newKeySet();
    private static final ExecutorService MAID_ENCODER = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "huhutalk-group-maid-video");
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService ENCODER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "huhutalk-player-video");
        thread.setDaemon(true);
        return thread;
    });
    private static TextureTarget target, selfieTarget;
    // Only the render thread updates this reference. BUSY covers readback and the
    // entire asynchronous encode, so the next capture cannot overwrite its input.
    private static ByteBuffer readback;
    private static long facingRevision;
    private static final PlayerCallVideoCadence CADENCE = new PlayerCallVideoCadence();
    private static UUID callId;
    private static boolean rear;
    private static boolean portrait;
    private static ResourceLocation previewTexture;
    private static long textureSequence, previewRevision = -1;
    private static UUID previewCall;

    private PlayerCallVideoCapture() { }

    private static UUID activeCall() {
        if (Minecraft.getInstance().level == null) return null;
        if (GroupVideoClient.callId() != null && !GroupVideoClient.isActiveVoice() && GroupVideoClient.available()) return GroupVideoClient.callId();
        var state = PlayerCallClient.snapshot();
        return PlayerCallMediaClient.available() && state != null
                && state.phase() == PlayerCallState.Phase.CONNECTED && state.kind() == PlayerCallState.Kind.VIDEO
                ? state.callId() : null;
    }

    private static void reconcileFacing() {
        UUID current = activeCall();
        UUID groupCall = GroupVideoClient.callId();
        boolean sourceChanged = !java.util.Objects.equals(callId, current);
        boolean usePortrait = current != null
                && VideoCallPortrait.replacesShadedCamera(current.equals(groupCall), false);
        if (sourceChanged) {
            // An in-flight encoder keeps its own reference until it finishes.
            readback = null;
            callId = current;
            // 新通话（或回到无通话）按当前设置决定初始朝向：只有当前 call UUID 就是群通话
            // 的 UUID 时才借用「群视频默认使用游戏视角」；私聊与无呼叫保持原来的前摄初始化。
            rear = defaultRearForNewCall(current, groupCall,
                    HuhuTalkClientSettings.isGroupVideoDefaultRear());
        }
        if (sourceChanged || portrait != usePortrait) {
            portrait = usePortrait;
            facingRevision++;
            previewCall = null;
            CADENCE.reset();
        }
    }

    /**
     * 新通话的初始朝向判定（纯函数，便于固定测试覆盖选源条件）。
     * <p>
     * {@code current == groupCallId} 才说明这是群视频；私聊、无呼叫或群 UUID 不匹配时
     * 一律回到既有的前摄初始化。开关关闭时行为与改造前一致。
     */
    static boolean defaultRearForNewCall(UUID current, UUID groupCallId, boolean groupDefaultRear) {
        return groupDefaultRear && current != null && current.equals(groupCallId);
    }

    public static boolean isRear() {
        reconcileFacing();
        return rear;
    }

    public static void toggleFacing() {
        reconcileFacing();
        if (callId != null) {
            rear = !rear;
            facingRevision++;
            previewCall = null;
            CADENCE.reset();
        }
    }

    /** Called on the client thread even when no world frame is rendered. */
    public static void tick() {
        reconcileFacing();
        if (callId == null) {
            TextureTarget old = target, oldSelfie = selfieTarget;
            ResourceLocation oldTexture = previewTexture;
            target = null;
            selfieTarget = null;
            previewTexture = null;
            previewCall = null;
            if (old != null) RenderSystem.recordRenderCall(() -> {
                if (oldTexture != null) Minecraft.getInstance().getTextureManager().release(oldTexture);
                old.destroyBuffers();
            });
            if (oldSelfie != null) RenderSystem.recordRenderCall(oldSelfie::destroyBuffers);
        }
    }

    public static void captureFront(DeltaTracker deltaTracker) {
        capture(false, deltaTracker);
    }

    public static void captureRear() {
        capture(true, null);
    }

    /**
     * Resolves the send-side capture cadence from the shared video FPS setting.
     * <p>
     * 15/30/60 pass through unchanged so the capture loop stops re-rendering and
     * re-reading frames above the selected tier. The "unlimited" setting (0) keeps
     * the original network send ceiling of 60 FPS: this limit protects the call
     * transport (and the encoder queue) from being flooded, and it is unrelated to
     * local display rate, so unlimited remote-receive/display behavior is unchanged.
     */
    static int sendFps(int videoCallFps) {
        return videoCallFps == 0 ? 60 : videoCallFps;
    }

    private static void capture(boolean wantRear, DeltaTracker deltaTracker) {
        reconcileFacing();
        Minecraft mc = Minecraft.getInstance();
        if (callId == null || usesMainView(rear, portrait) != wantRear || SelfieCameraTarget.isRendering()) return;
        if (!wantRear && (mc.player == null || mc.getCameraEntity() != mc.player || mc.noRender)) return;
        long now = System.nanoTime();
        // 发送档位按当前活动通话类型取：群通话读群专用配置，私聊保持原私聊配置。
        // 两边的 0（无限制）仍统一走 sendFps 的 60 FPS 网络发送保护。
        int videoFps = callId.equals(GroupVideoClient.callId())
                ? HuhuTalkClientSettings.getGroupVideoCallFps()
                : HuhuTalkClientSettings.getVideoCallFps();
        if (!CADENCE.ready(now, sendFps(videoFps))
                || !BUSY.compareAndSet(false, true)) return;
        long generation = PlayerCallMediaClient.generation(), revision = facingRevision;
        UUID capturedCall = callId;
        boolean submitted = false;
        try {
            RenderTarget source;
            if (wantRear) {
                source = mc.getMainRenderTarget();
            } else {
                if (selfieTarget == null) selfieTarget = new TextureTarget(WIDTH, HEIGHT, true, Minecraft.ON_OSX);
                boolean rendered;
                if (portrait) {
                    rendered = VideoCallPortrait.render(mc, selfieTarget, mc.player, deltaTracker,
                            null, null, null, false);
                } else if (callId.equals(GroupVideoClient.callId())) {
                    rendered = SelfieCameraTarget.renderVideoFrame(selfieTarget, mc.player, deltaTracker, null, false, null);
                } else {
                    rendered = SelfieCameraTarget.renderPlayerVideoFrame(selfieTarget, deltaTracker, null, null, false);
                }
                if (!rendered) return;
                source = selfieTarget;
            }
            int width = source.viewWidth, height = source.viewHeight;
            if (width <= 0 || height <= 0) return;
            ByteBuffer pixels = readFrame(source, width, height);
            previewCall = capturedCall;
            previewRevision = revision;
            PhoneOverlay.requestRedraw();
            CADENCE.captured(now);
            ENCODER.execute(() -> {
                try {
                    encode(pixels, generation, revision, capturedCall);
                } finally {
                    BUSY.set(false);
                }
            });
            submitted = true;
        } finally {
            if (!submitted) BUSY.set(false);
        }
    }

    static boolean usesMainView(boolean rear, boolean portrait) {
        return rear && !portrait;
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
        java.nio.ByteBuffer colorMask = BufferUtils.createByteBuffer(4);
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, colorMask);
        try {
            if (target == null) {
                target = new TextureTarget(WIDTH, HEIGHT, false, Minecraft.ON_OSX);
                TextureTarget registeredTarget = target;
                previewTexture = ResourceLocation.fromNamespaceAndPath("huhutalk", "player_call/local_" + (++textureSequence));
                Minecraft.getInstance().getTextureManager().register(previewTexture, new AbstractTexture() {
                    @Override public int getId() { return registeredTarget.getColorTextureId(); }
                    @Override public void load(ResourceManager manager) {}
                    @Override public void close() {}
                });
            }
            int cropWidth = Math.min(width, Math.max(1, height * WIDTH / HEIGHT));
            int cropHeight = Math.min(height, Math.max(1, width * HEIGHT / WIDTH));
            int x = (width - cropWidth) / 2, y = (height - cropHeight) / 2;
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source.frameBufferId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target.frameBufferId);
            GL30.glBlitFramebuffer(x, y, x + cropWidth, y + cropHeight, 0, 0, WIDTH, HEIGHT,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
            SelfieCameraTarget.makeColorOpaque(target);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, target.frameBufferId);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            if (readback == null) readback = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
            ByteBuffer pixels = readback.clear();
            GL11.glReadPixels(0, 0, WIDTH, HEIGHT, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            return pixels;
        } finally {
            RenderSystem.colorMask(colorMask.get(0) != 0, colorMask.get(1) != 0,
                    colorMask.get(2) != 0, colorMask.get(3) != 0);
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

    public static boolean drawLocalPreview(GuiGraphics graphics, int x, int y, int w, int h) {
        return drawLocalPreview(graphics, x, y, w, h, false);
    }

    public static boolean drawLocalPreview(GuiGraphics graphics, int x, int y, int w, int h, boolean cover) {
        reconcileFacing();
        if (callId == null || !callId.equals(previewCall) || previewRevision != facingRevision
                || previewTexture == null || target == null || w <= 0 || h <= 0) return false;
        if (cover) {
            int sw = Math.clamp(Math.round((float) HEIGHT * w / h), 1, WIDTH);
            int sh = Math.clamp(Math.round((float) WIDTH * h / w), 1, HEIGHT);
            graphics.blit(previewTexture, x, y, w, h, rear ? (WIDTH - sw) / 2f : (WIDTH + sw) / 2f,
                    (HEIGHT + sh) / 2f, rear ? sw : -sw, -sh, WIDTH, HEIGHT);
            return true;
        }
        int drawW = Math.min(w, Math.max(1, h * WIDTH / HEIGHT));
        int drawH = Math.min(h, Math.max(1, w * HEIGHT / WIDTH));
        graphics.blit(previewTexture, x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH,
                rear ? 0F : WIDTH, HEIGHT, rear ? WIDTH : -WIDTH, -HEIGHT, WIDTH, HEIGHT);
        return true;
    }

    static boolean hasGroupMaidEncoderCapacity() {
        return MAID_ENCODER_SLOTS.availablePermits() > 0;
    }

    static boolean canEncodeGroupMaid(UUID maid) {
        return !PENDING_MAID_FRAMES.contains(maid);
    }

    static void encodeGroupMaid(NativeImage pixels, UUID call, UUID maid, boolean portrait) {
        if (!MAID_ENCODER_SLOTS.tryAcquire()) {
            pixels.close();
            return;
        }
        if (!PENDING_MAID_FRAMES.add(maid)) {
            MAID_ENCODER_SLOTS.release();
            pixels.close();
            return;
        }
        MAID_ENCODER.execute(() -> {
            try (pixels) {
                var image = new BufferedImage(pixels.getWidth(), pixels.getHeight(), BufferedImage.TYPE_INT_RGB);
                try {
                    int[] row = new int[image.getWidth()];
                    for (int y = 0; y < image.getHeight(); y++) {
                        for (int x = 0; x < row.length; x++) {
                            int abgr = pixels.getPixelRGBA(x, y);
                            row[x] = (abgr & 255) << 16 | (abgr & 0xff00) | (abgr >> 16 & 255);
                        }
                        image.setRGB(0, y, row.length, 1, row, 0, row.length);
                    }
                    byte[] jpeg = PlayerCallVideoCodec.encode(image);
                    Minecraft.getInstance().execute(() -> {
                        if (portrait == VideoCallPortrait.replacesShadedCamera(true, true)) {
                            GroupVideoClient.publishMaidJpeg(call, maid, jpeg);
                        }
                    });
                } finally {
                    image.flush();
                }
            } catch (IOException failure) {
                LOGGER.warn("HuhuTalk group maid camera JPEG encoding failed", failure);
            } finally {
                PENDING_MAID_FRAMES.remove(maid);
                MAID_ENCODER_SLOTS.release();
            }
        });
    }

    private static void encode(ByteBuffer pixels, long generation, long revision, UUID capturedCall) {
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
            byte[] jpeg = PlayerCallVideoCodec.encode(image);
            Minecraft.getInstance().execute(() -> {
                reconcileFacing();
                if (revision != facingRevision || !capturedCall.equals(callId)) return;
                if (capturedCall.equals(GroupVideoClient.callId())) {
                    GroupVideoClient.publishJpeg(capturedCall, jpeg);
                } else if (PlayerCallMediaClient.publishJpeg(generation, jpeg)) {
                    // Publish and drain together on the client thread, so a facing switch cannot
                    // leave a previous-facing JPEG waiting in the transport queue.
                    PlayerCallMediaClient.tick();
                }
            });
        } catch (IOException e) {
            LOGGER.warn("[HuhuTalk] Player call video encoding failed", e);
        } finally {
            image.flush();
        }
    }
}
