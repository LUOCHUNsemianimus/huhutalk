package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.logging.LogUtils;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.Entity;

/** Renders visible call previews on this client. Audio stays in the existing call session. */
public final class VideoCallView {
    private static final long FRAME_INTERVAL = 100_000_000L;
    private static final Feed MAID = new Feed("video_call_maid", 320, 480);
    private static final Feed PLAYER = new Feed("video_call_player", 160, 240);
    private static VideoCallPage currentPage;
    private static ClientLevel currentLevel;
    private static EntityMaid subject;
    private static long nextFrame;
    private static boolean renderingMaid;

    private VideoCallView() {}

    public static void update(DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.getCameraEntity() != mc.player
                || mc.noRender || mc.isPaused()
                || (mc.screen != null && !(mc.screen instanceof PhoneInputScreen))
                || !PhoneOverlay.isVisible()
                || (PhoneOverlay.isModelScreen() && !PhoneOverlay.hasModelScreen())
                || !(PhoneOverlay.getCurrentPage() instanceof VideoCallPage page)
                || !page.hasActiveVideo()) {
            reset(mc);
            return;
        }
        if (page != currentPage || mc.level != currentLevel) {
            reset(mc);
            currentPage = page;
            currentLevel = mc.level;
        }
        if (!page.showsPlayerVideo() && PLAYER.close(mc)) {
            PhoneOverlay.requestRedraw();
        }
        long now = System.nanoTime();
        if (nextFrame != 0 && now - nextFrame < 0) {
            return;
        }
        // Schedule from the end, so a slow world pass cannot force continuous rendering.
        try {
            String stableId = page.callMaidId();
            if (subject == null || !matches(subject, stableId, mc)) {
                subject = null;
                for (Entity entity : mc.level.entitiesForRendering()) {
                    if (entity instanceof EntityMaid maid && matches(maid, stableId, mc)) {
                        subject = maid;
                        break;
                    }
                }
            }
            if (subject == null) {
                MAID.close(mc);
            } else {
                MaidVideoCamera.probe(mc, subject, deltaTracker);
                renderingMaid = true;
                try {
                    MAID.render(mc, subject, deltaTracker);
                } finally {
                    renderingMaid = false;
                }
            }
            if (page.showsPlayerVideo()) {
                PLAYER.render(mc, mc.player, deltaTracker);
            }
        } catch (RuntimeException exception) {
            LogUtils.getLogger().warn("[HuhuTalk] Video preview failed", exception);
            MAID.close(mc);
            PLAYER.close(mc);
            now = System.nanoTime() + 1_000_000_000L;
        } finally {
            nextFrame = Math.max(now, System.nanoTime()) + FRAME_INTERVAL;
            PhoneOverlay.requestRedraw();
        }
    }

    private static boolean matches(EntityMaid maid, String stableId, Minecraft mc) {
        return maid.level() == mc.level && !maid.isRemoved() && maid.isAlive()
                && maid.isOwnedBy(mc.player) && maid instanceof StableIdProvider provider
                && stableId.equals(provider.getStableId());
    }

    public static boolean isMaidCamera(Entity entity) {
        if (entity == null) {
            return false;
        }
        // 探针也要应用同一份手臂/头部姿势；它不进行世界绘制，只用于读挂点。
        return MaidVideoCamera.isProbeSubject(entity)
                || (renderingMaid && entity == SelfieCameraTarget.selfiePassSubject());
    }

    public static boolean drawMaid(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && MAID.draw(graphics, x, y, w, h, false, true);
    }

    public static boolean drawPlayer(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && PLAYER.draw(graphics, x, y, w, h, true, false);
    }

    private static void reset(Minecraft mc) {
        MaidVideoCamera.reset();
        MAID.close(mc);
        PLAYER.close(mc);
        currentPage = null;
        currentLevel = null;
        subject = null;
        nextFrame = 0;
    }

    private static final class Feed {
        private final ResourceLocation texture;
        private final int width;
        private final int height;
        private TextureTarget target;
        private boolean ready;

        Feed(String name, int width, int height) {
            this.texture = ResourceLocation.fromNamespaceAndPath("huhutalk", name);
            this.width = width;
            this.height = height;
        }

        void render(Minecraft mc, Entity entity, DeltaTracker deltaTracker) {
            if (target == null) {
                target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
                mc.getTextureManager().register(texture, new AbstractTexture() {
                    @Override public int getId() { return target.getColorTextureId(); }
                    @Override public void load(ResourceManager manager) {}
                    @Override public void close() {}
                });
            }
            SelfieCameraTarget.renderVideoFrame(target, entity, deltaTracker);
            ready = true;
        }

        boolean draw(GuiGraphics graphics, int x, int y, int w, int h, boolean mirror, boolean cover) {
            if (!ready || w <= 0 || h <= 0) {
                return false;
            }
            if (cover) {
                float scale = Math.max((float) w / width, (float) h / height);
                int sourceW = Math.max(1, Math.min(width, Math.round(w / scale)));
                int sourceH = Math.max(1, Math.min(height, Math.round(h / scale)));
                graphics.blit(texture, x, y, w, h, (width - sourceW) / 2f,
                        (height + sourceH) / 2f, sourceW, -sourceH, width, height);
                return true;
            }
            int drawW = Math.min(w, Math.max(1, h * width / height));
            int drawH = Math.min(h, Math.max(1, w * height / width));
            graphics.blit(texture, x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH,
                    mirror ? width : 0F, height, mirror ? -width : width, -height, width, height);
            return true;
        }

        boolean close(Minecraft mc) {
            if (target == null) {
                return false;
            }
            ready = false;
            mc.getTextureManager().release(texture);
            target.destroyBuffers();
            target = null;
            mc.getMainRenderTarget().bindWrite(true);
            return true;
        }
    }
}
