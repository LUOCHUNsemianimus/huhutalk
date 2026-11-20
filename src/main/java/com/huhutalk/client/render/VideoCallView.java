package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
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
    /** 单调时钟每秒纳秒数；限速档按主帧起始时刻排下一帧，不因慢帧补跑。 */
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    /** 出图异常后的固定退避，保证下一周期不再连续失败。 */
    private static final long FAILURE_BACKOFF = 1_000_000_000L;
    /** 固定 Feed 标识：窗口归属和逐路观测都只认这两个名字，不扫描实体或历史。 */
    static final String FEED_MAID = "video_call_maid";
    static final String FEED_PLAYER = "video_call_player";
    private static final Feed MAID = new Feed(FEED_MAID, 320, 480);
    private static final Feed PLAYER = new Feed(FEED_PLAYER, 160, 240);
    private static VideoCallPage currentPage;
    private static ClientLevel currentLevel;
    private static EntityMaid subject;
    private static long nextFrame;
    /**
     * 出图异常后的独立截止时刻。正常限速可能被档位切换复位、
     * 无限制档也没有 period，因此异常退避必须自己保存，不能复用 nextFrame。
     */
    private static long failureDeadline;
    private static boolean renderingMaid;
    /** 上一帧采用的画面档位/帧率，用于切换时立刻释放禁用画路并复位调度。 */
    private static boolean lastRealistic;
    private static int lastFps;
    private static boolean frameProfileInitialized;

    private VideoCallView() {}

    /**
     * 当前是否处于可见视频预览状态。update 与诊断主帧窗口共用这一条判定，
     * 避免空闲/通话分段各自复制另一套页面与遮挡条件。
     */
    static boolean isVideoCallActive(Minecraft mc) {
        return mc.level != null && mc.player != null && mc.getCameraEntity() == mc.player
                && !mc.noRender && !mc.isPaused()
                && (mc.screen == null || mc.screen instanceof PhoneInputScreen)
                && PhoneOverlay.isVisible()
                && !(PhoneOverlay.isModelScreen() && !PhoneOverlay.hasModelScreen())
                && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && page.hasActiveVideo();
    }

    public static void update(DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (!isVideoCallActive(mc)) {
            reset(mc);
            return;
        }
        VideoCallPage page = (VideoCallPage) PhoneOverlay.getCurrentPage();
        if (page != currentPage || mc.level != currentLevel) {
            reset(mc);
            currentPage = page;
            currentLevel = mc.level;
        }

        boolean realistic = page.usesRealisticVideoLayout();
        int fps = HuhuTalkClientSettings.getVideoCallFps();
        // 模式/档位切换必须发生在限速早退之前：立即释放已禁用画路并清掉旧调度，
        // 否则从真实切到性能后玩家主画面还要等旧女仆窗口的下一个限速周期。
        if (!frameProfileInitialized || realistic != lastRealistic || fps != lastFps) {
            frameProfileInitialized = true;
            lastRealistic = realistic;
            lastFps = fps;
            nextFrame = 0L;
        }
        if (!realistic) {
            // 性能档：不探针、不查找女仆、不分配/更新女仆 FBO，也不保留女仆空位。
            subject = null;
            if (MAID.close(mc)) {
                PhoneOverlay.requestRedraw();
            }
        }

        long frameStart = System.nanoTime();
        // 异常退避先于正常限速：所有档位（含无限制）共用同一个截止时刻；
        // 上面的档位切换只复位 nextFrame，不清除这里的期限，因此切画面/帧率也不会提前重试。
        if (failureDeadline != 0L && frameStart - failureDeadline < 0L) {
            return;
        }
        long period = fps > 0 ? NANOS_PER_SECOND / fps : 0L;
        if (period > 0L && nextFrame != 0L && frameStart - nextFrame < 0L) {
            return;
        }
        // 诊断只在开启时构造分段标签；关闭时保持这条热路径零额外字符串/查询。
        String uiSegment = null;
        if (VideoCallMetrics.isEnabled()) {
            uiSegment = page.getClass().getSimpleName() + '/' + page.callMaidId()
                    + "/mode=" + (realistic ? "realistic" : "performance")
                    + ",fps=" + (fps > 0 ? Integer.toString(fps) : "unlimited");
        }
        // 按帧起始预算调度：慢帧不补跑，避免耗时被再次加在固定周期后形成帧率上限。
        boolean failed = false;
        // 真实档女仆缺位时，玩家路是当帧唯一实际出图分支；noMaid 必须记进该分支打开的窗口。
        boolean missingMaid = false;
        try {
            if (realistic) {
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
                    missingMaid = true;
                } else {
                    // 前置挂点探针在计时之外；maidRenderMs 只包住本 Feed 的实际离屏出图。
                    MaidVideoCamera.probe(mc, subject, deltaTracker);
                    renderingMaid = true;
                    long maidStart = VideoCallMetrics.beginMaidFrame();
                    boolean maidRendered = false;
                    try {
                        maidRendered = MAID.render(mc, subject, deltaTracker, uiSegment, true);
                    } finally {
                        renderingMaid = false;
                        VideoCallMetrics.endMaidFrame(maidStart, maidRendered);
                    }
                }
            }
            // 玩家路始终存在：真实档是女仆主画面上的小窗，性能档就是主画面。
            // 真实档女仆已开启视频窗口时玩家不重复计段（避免同一窗口来回切换），
            // 但仍以固定 Feed 标识记录玩家小窗自己的实际分支与尺寸。
            String playerSegment = realistic && subject != null ? null : uiSegment;
            long playerStart = VideoCallMetrics.beginPlayerFrame();
            boolean playerRendered = false;
            try {
                playerRendered = PLAYER.render(mc, mc.player, deltaTracker, playerSegment, realistic);
            } finally {
                VideoCallMetrics.endPlayerFrame(playerStart, playerRendered);
            }
            // PLAYER.render 已按本帧实际分支打开/延续窗口，再计缺女仆次数，避免每帧重开分段。
            if (missingMaid) {
                VideoCallMetrics.recordNoMaid();
            }
        } catch (RuntimeException exception) {
            // 建靶等失败可能发生在任何出图分支之前；补一个失败段，保证计数有窗口承载。
            if (uiSegment != null && !VideoCallMetrics.hasVideoWindow()) {
                VideoCallMetrics.enterVideoWindow(uiSegment, realistic, "feedError");
            }
            VideoCallMetrics.recordPreviewFailure();
            LogUtils.getLogger().warn("[HuhuTalk] Video preview failed", exception);
            MAID.close(mc);
            PLAYER.close(mc);
            failed = true;
        } finally {
            if (failed) {
                // 异常退避独立于正常限速：所有档位都至少停一秒，并且不被档位切换清掉。
                failureDeadline = System.nanoTime() + FAILURE_BACKOFF;
            } else {
                failureDeadline = 0L;
            }
            // 正常限速照旧按帧起始排下一帧；无限制档不设 nextFrame，每主帧每路最多一次。
            nextFrame = period > 0L ? frameStart + period : 0L;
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

    /** 性能档的玩家主画面：与女仆主画面一样铺满取景框，不画女仆空位。 */
    public static boolean drawPlayerMain(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && PLAYER.draw(graphics, x, y, w, h, true, true);
    }

    private static void reset(Minecraft mc) {
        VideoCallMetrics.reset("window-reset");
        MaidVideoCamera.reset();
        MAID.close(mc);
        PLAYER.close(mc);
        currentPage = null;
        currentLevel = null;
        subject = null;
        nextFrame = 0;
        failureDeadline = 0;
        frameProfileInitialized = false;
    }

    private static final class Feed {
        private final String name;
        private final ResourceLocation texture;
        private final int width;
        private final int height;
        private TextureTarget target;
        /** 诊断创建/释放对账序号；创建时由 VideoCallMetrics 分配，关闭时原样传回。 */
        private long targetSerial;
        private boolean ready;

        Feed(String name, int width, int height) {
            this.name = name;
            this.texture = ResourceLocation.fromNamespaceAndPath("huhutalk", name);
            this.width = width;
            this.height = height;
        }

        boolean render(Minecraft mc, Entity entity, DeltaTracker deltaTracker,
                       String metricsSegment, boolean playerPreview) {
            if (target == null) {
                target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
                targetSerial = VideoCallMetrics.recordTargetCreated(name, width, height, true);
                mc.getTextureManager().register(texture, new AbstractTexture() {
                    @Override public int getId() { return target.getColorTextureId(); }
                    @Override public void load(ResourceManager manager) {}
                    @Override public void close() {}
                });
            }
            boolean rendered = SelfieCameraTarget.renderVideoFrame(
                    target, entity, deltaTracker, metricsSegment, playerPreview, name);
            if (rendered) {
                ready = true;
            }
            return rendered;
        }

        boolean draw(GuiGraphics graphics, int x, int y, int w, int h, boolean mirror, boolean cover) {
            if (!ready || w <= 0 || h <= 0) {
                return false;
            }
            if (cover) {
                float scale = Math.max((float) w / width, (float) h / height);
                int sourceW = Math.max(1, Math.min(width, Math.round(w / scale)));
                int sourceH = Math.max(1, Math.min(height, Math.round(h / scale)));
                // 铺满主框时沿用调用方的镜像方向：玩家主画面与玩家小窗同向，女仆主画面仍不镜像。
                float u = mirror ? (width + sourceW) / 2f : (width - sourceW) / 2f;
                int sourceWidth = mirror ? -sourceW : sourceW;
                graphics.blit(texture, x, y, w, h, u,
                        (height + sourceH) / 2f, sourceWidth, -sourceH, width, height);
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
            VideoCallMetrics.recordTargetReleased(targetSerial, name, width, height, true, "feed-close");
            targetSerial = 0L;
            target = null;
            mc.getMainRenderTarget().bindWrite(true);
            return true;
        }
    }
}
