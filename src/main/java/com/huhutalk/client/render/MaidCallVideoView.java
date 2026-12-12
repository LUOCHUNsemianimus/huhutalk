package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.settings.HuhuTalkClientSettings.VideoCallQuality;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.MaidCallPage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.logging.LogUtils;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.client.event.ViewportEvent;

public final class MaidCallVideoView {
    private static final int WIDTH = 320;
    private static final int HEIGHT = 480;
    private static final Feed MAID = new Feed("maid");
    private static final Feed LOCAL = new Feed("local");
    private static MaidCallPage visible;
    private static String callId;
    private static VideoCallQuality quality;
    private static EntityMaid subject;
    private static long resolveAt;

    private MaidCallVideoView() {}

    public static void update(Minecraft mc, float partialTick) {
        var page = activePage();
        if (page == null || mc.level == null || mc.player == null) {
            clear(mc);
            return;
        }
        String currentCall = VoiceCallClient.connectedCallId();
        VideoCallQuality currentQuality = HuhuTalkClientSettings.getVideoCallQuality();
        if (visible != page || !Objects.equals(callId, currentCall) || quality != currentQuality) {
            clear(mc);
            visible = page;
            callId = currentCall;
            quality = currentQuality;
            PhoneOverlay.requestRedraw();
        }
        if (mc.isPaused() || mc.noRender || SelfieCameraTarget.isRendering() || mc.getCameraEntity() != mc.player) return;
        long now = System.nanoTime();
        if (subject == null || !subject.isAlive() || subject.level() != mc.level || subject.isRemoved()) {
            subject = null;
            MAID.hasFrame = false;
            if (now - resolveAt >= 0) {
                resolveAt = now + 250_000_000L;
                for (Entity entity : mc.level.entitiesForRendering()) {
                    if (entity instanceof EntityMaid maid && entity instanceof StableIdProvider stable
                            && page.callMaidId().equals(stable.getStableId()) && maid.isAlive() && maid.isOwnedBy(mc.player)) {
                        subject = maid;
                        break;
                    }
                }
            }
        }
        int fps = HuhuTalkClientSettings.getVideoCallFps();
        boolean playerRear = page.playerRearCamera();
        boolean maidRear = VoiceCallClient.maidRearCamera();
        boolean changed = false;
        if (showsLocal(playerRear, quality)) {
            changed = LOCAL.update(mc, mc.player, playerRear, VideoCallPortrait.replacesShadedCamera(false, false),
                    partialTick, now, fps);
        } else if (LOCAL.target != null) {
            LOCAL.clear(mc);
            changed = true;
        }
        if (subject != null) changed |= MAID.update(mc, subject, maidRear, maidPortrait(maidRear, quality),
                partialTick, now, fps);
        if (changed) PhoneOverlay.requestRedraw();
    }

    static boolean isPrivateVideoMaid(String maidId) {
        MaidCallPage page = activePage();
        return page != null && page.callMaidId().equals(maidId);
    }

    private static MaidCallPage activePage() {
        if (!PhoneOverlay.isVisible() || !(PhoneOverlay.getCurrentPage() instanceof MaidCallPage page)
                || page.isVoiceCall() || VoiceCallClient.connectedCallId() == null
                || !Objects.equals(page.callMaidId(), VoiceCallClient.maidId())) return null;
        return page;
    }

    private static boolean showsLocal(boolean rear, VideoCallQuality mode) {
        return mode == VideoCallQuality.REALISTIC || (mode == VideoCallQuality.PERFORMANCE && rear);
    }

    private static boolean maidPortrait(boolean rear, VideoCallQuality mode) {
        return (!rear && mode == VideoCallQuality.ULTRA_PERFORMANCE)
                || VideoCallPortrait.replacesShadedCamera(false, true);
    }

    private static boolean matchesFrame(MaidCallPage page) {
        return page == visible && page == activePage() && Objects.equals(callId, VoiceCallClient.connectedCallId())
                && quality == HuhuTalkClientSettings.getVideoCallQuality();
    }

    public static boolean drawMaid(MaidCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        boolean rear = VoiceCallClient.maidRearCamera();
        return matchesFrame(page) && MAID.rear == rear && MAID.portrait == maidPortrait(rear, quality)
                && MAID.draw(graphics, x, y, w, h);
    }

    public static boolean drawLocal(MaidCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        boolean rear = page.playerRearCamera();
        return matchesFrame(page) && showsLocal(rear, quality) && LOCAL.rear == rear
                && LOCAL.portrait == VideoCallPortrait.replacesShadedCamera(false, false)
                && LOCAL.draw(graphics, x, y, w, h);
    }

    private static void clear(Minecraft mc) {
        if (visible == null) return;
        visible = null;
        callId = null;
        subject = null;
        resolveAt = 0;
        MAID.clear(mc);
        LOCAL.clear(mc);
        mc.getMainRenderTarget().bindWrite(true);
    }

    public static void cameraAngles(ViewportEvent.ComputeCameraAngles event) {
        var view = SelfieCameraTarget.maidVideoView();
        if (view != null) {
            event.setRoll(event.getRoll() + view.roll());
            return;
        }
        if (subject == null || visible == null || !SelfieCameraTarget.usesCallSubject(subject)
                || !SelfieCameraTarget.hasPrivateMaidAngles()) return;
        var angles = VoiceCallClient.videoCameraAngles(visible.callMaidId());
        event.setPitch(event.getPitch() + angles.pitch());
        event.setYaw(event.getYaw() + angles.yaw());
        event.setRoll(event.getRoll() + angles.roll());
    }

    private static final class Feed {
        private final ResourceLocation location;
        private final PlayerCallVideoCadence cadence = new PlayerCallVideoCadence();
        private TextureTarget target;
        private long retryAt;
        private boolean rear;
        private boolean portrait;
        private boolean hasFrame;

        Feed(String name) { location = new ResourceLocation("huhutalk", "maid_call/" + name); }

        boolean update(Minecraft mc, Entity entity, boolean rearFacing, boolean usePortrait,
                       float partialTick, long now, int fps) {
            boolean changed = rear != rearFacing || portrait != usePortrait;
            if (changed) {
                rear = rearFacing;
                portrait = usePortrait;
                cadence.reset();
                retryAt = 0;
                hasFrame = false;
            }
            if (now - retryAt < 0 || !cadence.ready(now, fps)) return changed;
            try {
                if (target == null) {
                    var frame = new TextureTarget(WIDTH, HEIGHT, true, Minecraft.ON_OSX);
                    target = frame;
                    mc.getTextureManager().register(location, new AbstractTexture() {
                        @Override public int getId() { return frame.getColorTextureId(); }
                        @Override public void load(ResourceManager manager) {}
                        @Override public void close() {}
                    });
                }
                boolean rendered;
                if (entity instanceof EntityMaid maid) {
                    var angles = VoiceCallClient.videoCameraAngles(visible.callMaidId());
                    rendered = portrait
                            ? VideoCallPortrait.Maid.render(mc, target, maid, partialTick, angles)
                            : SelfieCameraTarget.renderMaidCallFrame(target, partialTick, maid, rear, angles, true);
                } else {
                    rendered = portrait
                            ? VideoCallPortrait.renderPlayer(mc, target, partialTick)
                            : SelfieCameraTarget.renderCallFrame(target, partialTick, entity, rear);
                }
                if (!rendered) return changed;
                cadence.captured(now);
                hasFrame = true;
                return true;
            } catch (RuntimeException failure) {
                hasFrame = false;
                retryAt = now + 1_000_000_000L;
                LogUtils.getLogger().warn("Could not render HuhuTalk video call feed", failure);
                return true;
            } finally {
                mc.getMainRenderTarget().bindWrite(true);
            }
        }

        boolean draw(GuiGraphics graphics, int x, int y, int w, int h) {
            if (!hasFrame || w <= 0 || h <= 0) return false;
            graphics.blit(location, x, y, w, h, rear ? 0F : WIDTH, HEIGHT,
                    rear ? WIDTH : -WIDTH, -HEIGHT, WIDTH, HEIGHT);
            return true;
        }

        void clear(Minecraft mc) {
            cadence.reset();
            retryAt = 0;
            hasFrame = false;
            if (target != null) {
                mc.getTextureManager().release(location);
                target.destroyBuffers();
                target = null;
            }
        }
    }
}
