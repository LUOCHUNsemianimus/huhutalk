package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.network.GroupVideoPayloads.MaidCamera;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.slf4j.Logger;

public final class GroupMaidVideoCapture {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long FAILURE_BACKOFF = 1_000_000_000L;
    private static final GroupMaidFrameSchedule SCHEDULE = new GroupMaidFrameSchedule();
    private static final Set<MaidCamera> PENDING = ConcurrentHashMap.newKeySet();
    private static final Semaphore SLOTS = new Semaphore(4);
    private static final ExecutorService ENCODER = Executors.newFixedThreadPool(2, work -> {
        Thread thread = new Thread(work, "HuhuTalk group maid video encoder");
        thread.setDaemon(true);
        return thread;
    });
    private static TextureTarget target;
    private static UUID activeCall;
    private static long captureGeneration;
    private static boolean portraitMode;

    private GroupMaidVideoCapture() {}

    public static void update(Minecraft mc, float partialTick) {
        var cameras = GroupVideoClient.maidCameras();
        UUID call = GroupVideoClient.callId();
        if (!Objects.equals(call, activeCall)) {
            SCHEDULE.clear();
            activeCall = call;
            captureGeneration++;
        }
        if (call == null || mc.level == null || mc.player == null || cameras.isEmpty()) {
            SCHEDULE.clear();
            releaseTarget(mc);
            return;
        }
        if (mc.isPaused() || mc.noRender || SelfieCameraTarget.isRendering()
                || mc.getCameraEntity() != mc.player) return;
        boolean portrait = wantsPortrait();
        if (portraitMode != portrait) {
            portraitMode = portrait;
            SCHEDULE.clear();
            captureGeneration++;
            releaseTarget(mc);
        }
        SCHEDULE.beginFrame(cameras, System.nanoTime(), HuhuTalkClientSettings.getGroupVideoCallFps());
        while (SLOTS.availablePermits() > 0) {
            MaidCamera camera = SCHEDULE.next();
            if (camera == null) break;
            if (!PENDING.contains(camera)) capture(mc, partialTick, call, camera);
        }
    }

    private static boolean wantsPortrait() {
        return HuhuTalkClientSettings.isGroupVideoBestPerformance()
                || VideoCallPortrait.replacesShadedCamera(true, true);
    }

    private static void releaseTarget(Minecraft mc) {
        if (target != null) {
            target.destroyBuffers();
            target = null;
            mc.getMainRenderTarget().bindWrite(true);
        }
    }

    private static void capture(Minecraft mc, float partialTick, UUID call, MaidCamera camera) {
        if (!(mc.level.getEntity(camera.entity()) instanceof EntityMaid maid)
                || !camera.entityId().equals(maid.getUUID()) || !maid.isAlive() || !maid.isOwnedBy(mc.player)
                || !(maid instanceof StableIdProvider provider)
                || !camera.maid().toString().equals(provider.getStableId())) {
            SCHEDULE.backOff(camera, FAILURE_BACKOFF);
            return;
        }
        if (!SLOTS.tryAcquire()) return;
        NativeImage pixels = null;
        boolean queued = false;
        try {
            if (target == null) target = new TextureTarget(320, 480, true, Minecraft.ON_OSX);
            boolean rendered = portraitMode
                    ? VideoCallPortrait.Maid.render(mc, target, maid, partialTick, VideoCameraAngles.ZERO)
                    : SelfieCameraTarget.renderMaidCallFrame(target, partialTick, maid, false,
                            VideoCameraAngles.ZERO, false);
            if (!rendered) {
                SCHEDULE.backOff(camera, FAILURE_BACKOFF);
                return;
            }
            NativeImage captured = Screenshot.takeScreenshot(target);
            pixels = captured;
            PENDING.add(camera);
            long generation = captureGeneration;
            ENCODER.execute(() -> encode(mc, captured, call, camera, generation));
            queued = true;
            SCHEDULE.captured(camera);
        } catch (RuntimeException failure) {
            SCHEDULE.backOff(camera, FAILURE_BACKOFF);
            LOGGER.warn("HuhuTalk group maid camera render failed", failure);
        } finally {
            if (!queued) {
                if (pixels != null) pixels.close();
                PENDING.remove(camera);
                SLOTS.release();
            }
            mc.getMainRenderTarget().bindWrite(true);
        }
    }

    private static void encode(Minecraft mc, NativeImage pixels, UUID call, MaidCamera camera, long generation) {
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
                mc.execute(() -> {
                    if (generation == captureGeneration
                            && portraitMode == wantsPortrait()
                            && GroupVideoClient.maidCameras().contains(camera)) {
                        GroupVideoClient.publishMaidJpeg(call, camera.maid(), jpeg);
                    }
                });
            } finally {
                image.flush();
            }
        } catch (IOException failure) {
            LOGGER.warn("HuhuTalk group maid camera JPEG encoding failed", failure);
        } finally {
            PENDING.remove(camera);
            SLOTS.release();
        }
    }
}
