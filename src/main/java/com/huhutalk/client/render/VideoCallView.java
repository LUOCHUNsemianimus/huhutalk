package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.phone.PhoneInputScreen;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.huhutalk.client.voice.GroupVideoClient;
import com.huhutalk.network.GroupVideoPayloads.MaidCamera;
import net.minecraft.client.Screenshot;
import com.mojang.logging.LogUtils;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

import java.util.Objects;
import java.util.UUID;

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
    private static TextureTarget groupMaidTarget;
    private static final GroupMaidFrameSchedule GROUP_MAID_FRAMES = new GroupMaidFrameSchedule();
    private static UUID groupMaidCall;
    /** 上一帧采用的画面档位/帧率，用于切换时立刻释放禁用画路并复位调度。 */
    private static HuhuTalkClientSettings.VideoCallQuality lastQuality;
    private static int lastFps;
    private static boolean frameProfileInitialized;
    /**
     * 普通女仆自拍的一次性快照作用域：只在 {@link #renderMaidSnapshot} 的探针与世界 pass
     * 内为 true，且用 {@link #snapshotSubject} 实体身份限定。独立于实时视频页面，不开启
     * 通话、不写通话 cue，也不会让旁边的女仆误入视频持机/隐藏手机分支。
     */
    private static boolean maidSnapshot;
    private static EntityMaid snapshotSubject;
    /** 本次快照的取景预设/相对滚转；只在该快照作用域内有效。 */
    private static MaidSelfieFraming snapshotFraming;
    private static int snapshotRoll;
    private static MaidGroupSelfieCamera.Pose groupSnapshotPose;

    private VideoCallView() {}

    /** One-shot pose and expression hooks apply only to the subjects selected for this photo. */
    static boolean isMaidSnapshot(Entity entity) {
        return entity != null && ((maidSnapshot && entity == snapshotSubject)
                || (groupSnapshotPose() != null && groupSnapshotPose.actors().containsKey(entity)));
    }

    /** 本次背景自拍快照使用的真实前摄 FOV；普通自拍返回 0，表示沿用原默认。 */
    static float snapshotFov() {
        return maidSnapshot && snapshotFraming != null && snapshotFraming.isScenic()
                ? snapshotFraming.fov() : 0.0F;
    }

    public static MaidGroupSelfieCamera.Pose groupSnapshotPose() {
        return SelfieCameraTarget.isRendering() ? groupSnapshotPose : null;
    }

    /**
     * 本次快照要叠加到前摄上的角度；实时视频始终为 ZERO。普通自拍快照的预设角度为零，
     * 但每张的 roll 增量同样生效；没有角度时仍返回 ZERO。
     */
    static VideoCameraAngles snapshotAngles() {
        return maidSnapshot && snapshotFraming != null
                ? snapshotFraming.angles(snapshotRoll) : VideoCameraAngles.ZERO;
    }

    static boolean isMaidSnapshotSubject(Entity entity) {
        return entity instanceof EntityMaid;
    }

    static boolean renderMaidSnapshotSubject(Entity entity, DeltaTracker deltaTracker, TextureTarget output,
                                             MaidSelfieFraming framing, int roll) {
        return entity instanceof EntityMaid maid
                && renderMaidSnapshot(maid, deltaTracker, output, framing, roll);
    }

    /**
     * 普通女仆自拍的一次性快照入口：与视频通话女仆主画面复用同一只手部前摄。
     * <p>
     * 顺序与实时视频一致：先 {@link MaidVideoCamera#probe} 取本帧手臂/头部标准持机位，
     * 读不到有效位姿就直接失败（绝不退回外部第三人称机位）；随后
     * {@link SelfieCameraTarget#renderVideoFrame} 把同一世界 pass 渲染进调用方输出靶。
     * {@code metricsSegment}/{@code feedName} 都传 {@code null}，因此完全跳过视频诊断窗口。
     * <p>
     * {@code finally} 清除快照主体、作用域 flag 与探针结果，不触碰实时视频页面的页面/靶/调度状态。
     */
    static boolean renderMaidSnapshot(EntityMaid maid, DeltaTracker deltaTracker, TextureTarget output,
                                      MaidSelfieFraming framing, int roll) {
        if (maid == null || output == null || framing == null || maidSnapshot || groupSnapshotPose != null) {
            return false;
        }
        if (framing == MaidSelfieFraming.GROUP || framing == MaidSelfieFraming.MAIDS) {
            Minecraft mc = Minecraft.getInstance();
            groupSnapshotPose = MaidGroupSelfieCamera.find(mc, maid, deltaTracker,
                    MaidSelfieFraming.clampRoll(roll), framing == MaidSelfieFraming.GROUP);
            if (groupSnapshotPose == null) {
                LogUtils.getLogger().debug("[HuhuTalk/Selfie] No visible group camera position");
                return false;
            }
            try {
                // Keep the local player as the detached camera entity so the world pass can draw its model.
                return SelfieCameraTarget.renderVideoFrame(output, mc.player, deltaTracker, null, false, null)
                        && groupSnapshotPose.allRendered();
            } finally {
                groupSnapshotPose = null;
            }
        }
        MaidVideoCamera.reset();
        maidSnapshot = true;
        snapshotSubject = maid;
        snapshotFraming = framing;
        snapshotRoll = MaidSelfieFraming.clampRoll(roll);
        Rotation savedRotation = null;
        int direction = -1;
        try {
            if (framing.isScenic()) {
                // 只按一次请求取景：索引是相对当前身体朝向的 45° 步进，0 表示不转身。
                direction = MaidSelfieScenery.selectDirection(maid);
                if (direction > 0) {
                    savedRotation = applyRotation(maid,
                            Mth.wrapDegrees(maid.yBodyRot + direction * 45.0F));
                }
            }
            MaidVideoCamera.probe(Minecraft.getInstance(), maid, deltaTracker);
            if (MaidVideoCamera.cameraPose(maid) == null && savedRotation != null) {
                // 选景方向取不到有效手部前摄时，只恢复原身体朝向再探针一次，仍只渲染一张。
                restoreRotation(maid, savedRotation);
                savedRotation = null;
                // debug 必须反映实际采用的原始朝向，而不是被回退掉的候选。
                direction = 0;
                MaidVideoCamera.probe(Minecraft.getInstance(), maid, deltaTracker);
            }
            if (MaidVideoCamera.cameraPose(maid) == null) {
                LogUtils.getLogger().debug("[HuhuTalk/Selfie] No front camera pose for model {} and framing {}",
                        maid.getModelId(), framing.id());
                return false;
            }
            LogUtils.getLogger().debug("[HuhuTalk/Selfie] snapshot framing={} direction={} fov={} roll={}",
                    framing.id(), direction, framing.isScenic() ? framing.fov() : 0.0F, snapshotRoll);
            return SelfieCameraTarget.renderVideoFrame(output, maid, deltaTracker, null, false, null);
        } finally {
            if (savedRotation != null) {
                restoreRotation(maid, savedRotation);
            }
            maidSnapshot = false;
            snapshotSubject = null;
            snapshotFraming = null;
            snapshotRoll = 0;
            MaidVideoCamera.reset();
        }
    }

    /**
     * 仅在本次快照内原地旋转取景主体的身体/头部 yaw 与上一帧值；
     * 返回快照，退出时由 {@link #restoreRotation} 全量恢复。
     */
    private static Rotation applyRotation(EntityMaid maid, float yaw) {
        Rotation old = new Rotation(maid.yBodyRot, maid.yBodyRotO, maid.yHeadRot, maid.yHeadRotO,
                maid.getYRot(), maid.yRotO);
        maid.yBodyRot = yaw;
        maid.yBodyRotO = yaw;
        maid.yHeadRot = yaw;
        maid.yHeadRotO = yaw;
        maid.setYRot(yaw);
        maid.yRotO = yaw;
        return old;
    }

    private static void restoreRotation(EntityMaid maid, Rotation rotation) {
        maid.yBodyRot = rotation.bodyRot();
        maid.yBodyRotO = rotation.bodyRotO();
        maid.yHeadRot = rotation.headRot();
        maid.yHeadRotO = rotation.headRotO();
        maid.setYRot(rotation.yRot());
        maid.yRotO = rotation.yRotO();
    }

    private record Rotation(float bodyRot, float bodyRotO, float headRot, float headRotO,
                            float yRot, float yRotO) {}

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
                && !page.isPlayerCall()
                && !page.isGroupCall()
                && page.hasActiveVideo();
    }

    public static void update(DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (!isVideoCallActive(mc)) {
            MaidCallExpression.sampleFrame(false);
            reset(mc);
            return;
        }
        VideoCallPage page = (VideoCallPage) PhoneOverlay.getCurrentPage();
        if (page != currentPage || mc.level != currentLevel) {
            reset(mc);
            currentPage = page;
            currentLevel = mc.level;
        }

        MaidCallExpression.sampleFrame(true);
        HuhuTalkClientSettings.VideoCallQuality quality = HuhuTalkClientSettings.getVideoCallQuality();
        boolean realistic = quality == HuhuTalkClientSettings.VideoCallQuality.REALISTIC;
        boolean ultraPerformance = quality == HuhuTalkClientSettings.VideoCallQuality.ULTRA_PERFORMANCE;
        boolean playerPreview = !ultraPerformance && page.showsPlayerVideo();
        int fps = HuhuTalkClientSettings.getVideoCallFps();
        // 模式/档位切换必须发生在限速早退之前：立即释放已禁用画路并清掉旧调度。
        // 真实档常驻玩家小窗。性能档只在选用后摄时显示小窗，极高性能档完全隐藏本机自拍预览。
        if (!frameProfileInitialized || quality != lastQuality || fps != lastFps) {
            if (frameProfileInitialized && quality != lastQuality) {
                MaidVideoCamera.reset();
                VideoCallPortrait.reset();
            }
            frameProfileInitialized = true;
            lastQuality = quality;
            lastFps = fps;
            nextFrame = 0L;
        }
        if (!playerPreview && PLAYER.close(mc)) {
            PhoneOverlay.requestRedraw();
        }

        boolean maidRear = VoiceCallClient.maidRearCamera();
        boolean playerRear = page.playerRearCamera();
        boolean maidPortrait = (ultraPerformance && !maidRear)
                || VideoCallPortrait.replacesShadedCamera(false, true);
        boolean playerPortrait = playerPreview && VideoCallPortrait.replacesShadedCamera(false, false);
        boolean maidFacingChanged = MAID.setFacing(maidRear);
        if (maidFacingChanged) {
            MaidVideoCamera.reset();
            MaidVideoCamera.resetRear();
            VideoCallPortrait.reset();
        }
        boolean playerFacingChanged = PLAYER.setFacing(playerRear);
        boolean maidPathChanged = MAID.setPortrait(maidPortrait);
        boolean playerPathChanged = PLAYER.setPortrait(playerPortrait);
        if (maidFacingChanged || playerFacingChanged || maidPathChanged || playerPathChanged) {
            VideoCallMetrics.reset("camera-change");
            nextFrame = 0L;
            PhoneOverlay.requestRedraw();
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
                    + "/mode=" + quality.id()
                    + ",fps=" + (fps > 0 ? Integer.toString(fps) : "unlimited");
        }
        // 按帧起始预算调度：慢帧不补跑，避免耗时被再次加在固定周期后形成帧率上限。
        boolean failed = false;
        // 真实档女仆缺位时，玩家小窗是当帧唯一实际出图分支；noMaid 必须记进该分支打开的窗口。
        boolean missingMaid = false;
        try {
            // 两档都以女仆为主画面。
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
                MaidVideoCamera.reset();
                MaidVideoCamera.resetRear();
                // 女仆未加载/不在本维度时释放旧画面，页面显示既有“画面不可用”占位；
                // 绝不用玩家画面冒充女仆主画面。返回后下一帧重新查找并恢复出图。
                MAID.close(mc);
                missingMaid = true;
            } else {
                // 前置挂点探针在计时之外；maidRenderMs 只包住本 Feed 的实际离屏出图。
                // 极高性能档的前摄也复用同一探针镜头，女仆后摄仍保留真实世界视角。
                long probeStart = !maidRear && VideoCallMetrics.isEnabled() ? System.nanoTime() : 0L;
                if (!maidRear) MaidVideoCamera.probe(mc, subject, deltaTracker);
                else MaidVideoCamera.reset();
                long probeNanos = probeStart == 0L ? 0L : System.nanoTime() - probeStart;
                renderingMaid = true;
                long maidStart = VideoCallMetrics.beginMaidFrame();
                boolean maidRendered = false;
                try {
                    maidRendered = maidPortrait
                            ? MAID.renderPortrait(mc, subject, deltaTracker,
                                    maidPortraitCamera(subject), uiSegment, playerPreview)
                            : MAID.render(mc, subject, deltaTracker, uiSegment, playerPreview);
                } finally {
                    renderingMaid = false;
                    VideoCallMetrics.endMaidFrame(maidStart, maidRendered);
                    if (maidRendered && probeStart != 0L) VideoCallMetrics.recordProbe(probeNanos);
                }
            }
            if (playerPreview) {
                // 玩家路始终是女仆主画面上的小窗。女仆已开启视频窗口时玩家不重复计段
                // （避免同一窗口来回切换），但仍以固定 Feed 标识记录小窗自己的实际分支与尺寸。
                String playerSegment = subject != null ? null : uiSegment;
                long playerStart = VideoCallMetrics.beginPlayerFrame();
                boolean playerRendered = false;
                try {
                    playerRendered = playerPortrait
                            ? PLAYER.renderPortrait(mc, mc.player, deltaTracker, null, playerSegment, true)
                            : PLAYER.render(mc, mc.player, deltaTracker, playerSegment, true);
                } finally {
                    VideoCallMetrics.endPlayerFrame(playerStart, playerRendered);
                }
            }
            // PLAYER.render / MAID.render 已按本帧实际分支打开/延续窗口，再计缺女仆次数，
            // 避免每帧重开分段。
            if (missingMaid) {
                // 小窗关闭且缺女仆时补一个独立 noMaid 段，供 noMaidUpdates 计数。
                if (uiSegment != null && !VideoCallMetrics.hasVideoWindow()) {
                    VideoCallMetrics.enterVideoWindow(uiSegment, realistic, "noMaid");
                }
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

    public static void updateGroupMaidCameras(DeltaTracker deltaTracker) {
        var mc = Minecraft.getInstance();
        var cameras = GroupVideoClient.cameras();
        UUID call = GroupVideoClient.callId();
        if (!Objects.equals(call, groupMaidCall)) {
            GROUP_MAID_FRAMES.clear();
            groupMaidCall = call;
        }
        if (call == null || mc.level == null || mc.player == null || cameras.isEmpty()) {
            if (groupMaidTarget != null) {
                groupMaidTarget.destroyBuffers();
                groupMaidTarget = null;
                mc.getMainRenderTarget().bindWrite(true);
            }
            GROUP_MAID_FRAMES.clear();
            return;
        }
        if (mc.isPaused() || mc.noRender || SelfieCameraTarget.isRendering()) return;
        boolean portrait = HuhuTalkClientSettings.isGroupVideoBestPerformance()
                || VideoCallPortrait.replacesShadedCamera(true, true);
        GROUP_MAID_FRAMES.beginFrame(cameras, System.nanoTime(), HuhuTalkClientSettings.getGroupVideoCallFps());
        while (PlayerCallVideoCapture.hasGroupMaidEncoderCapacity()) {
            var camera = GROUP_MAID_FRAMES.next();
            if (camera == null) break;
            if (PlayerCallVideoCapture.canEncodeGroupMaid(camera.maid())) {
                captureGroupMaid(mc, deltaTracker, call, camera, portrait);
            }
        }
    }

    private static void captureGroupMaid(Minecraft mc, DeltaTracker deltaTracker, UUID call,
                                         MaidCamera camera, boolean portrait) {
        if (!(mc.level.getEntity(camera.entity()) instanceof EntityMaid maid) || !maid.getUUID().equals(camera.entityId())
                || !matches(maid, camera.maid().toString(), mc)) {
            GROUP_MAID_FRAMES.backOff(camera, FAILURE_BACKOFF);
            return;
        }
        try {
            if (groupMaidTarget == null) groupMaidTarget = new TextureTarget(320, 480, true, Minecraft.ON_OSX);
            MaidVideoCamera.probe(mc, maid, deltaTracker);
            renderingMaid = true;
            boolean rendered = portrait
                    ? VideoCallPortrait.render(mc, groupMaidTarget, maid, deltaTracker,
                            maidPortraitCamera(maid), null, null, false)
                    : SelfieCameraTarget.renderVideoFrame(groupMaidTarget, maid, deltaTracker, null, false, null);
            if (rendered) {
                PlayerCallVideoCapture.encodeGroupMaid(Screenshot.takeScreenshot(groupMaidTarget),
                        call, camera.maid(), portrait);
                GROUP_MAID_FRAMES.captured(camera);
            } else {
                GROUP_MAID_FRAMES.backOff(camera, FAILURE_BACKOFF);
            }
        } catch (RuntimeException failure) {
            GROUP_MAID_FRAMES.backOff(camera, FAILURE_BACKOFF);
            LogUtils.getLogger().warn("HuhuTalk group maid camera render failed", failure);
        } finally {
            renderingMaid = false;
            mc.getMainRenderTarget().bindWrite(true);
        }
    }

    private static VideoCallPortrait.CameraFrame maidPortraitCamera(EntityMaid maid) {
        MaidVideoCamera.Pose pose = MaidVideoCamera.cameraPose(maid);
        return pose == null ? null : VideoCallPortrait.lookAlong(
                pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch(), pose.roll(), pose.nearPlane());
    }

    private static boolean matches(EntityMaid maid, String stableId, Minecraft mc) {
        return maid.level() == mc.level && !maid.isRemoved() && maid.isAlive()
                && maid.isOwnedBy(mc.player) && maid instanceof StableIdProvider provider
                && stableId.equals(provider.getStableId());
    }

    public static boolean isRenderingMaidFeed() {
        return renderingMaid && SelfieCameraTarget.isRendering()
                && SelfieCameraTarget.selfiePassSubject() instanceof EntityMaid;
    }

    public static boolean isMaidCamera(Entity entity) {
        if (entity == null || SelfieCameraTarget.isRearVideoPass()) {
            return false;
        }
        // 探针也要应用同一份手臂/头部姿势；它不进行世界绘制，只用于读挂点。
        // 实时视频用当前离屏 Feed；普通女仆自拍快照用同一次 pass 的主体身份，
        // 两者都只在“本帧真正作为女仆相机主体”时成立，旁边的女仆不受影响。
        return MaidVideoCamera.isProbeSubject(entity)
                || (renderingMaid && entity == SelfieCameraTarget.selfiePassSubject())
                || (maidSnapshot && entity == snapshotSubject)
                // 极高性能人物画路只在本帧真正绘制这只女仆时打开通话主体作用域。
                || VideoCallPortrait.isRenderingSubject(entity);
    }

    public static boolean isMaidRearCamera(Entity entity) {
        return renderingMaid && SelfieCameraTarget.isRearVideoPass()
                && entity != null && entity == subject && entity == SelfieCameraTarget.selfiePassSubject();
    }

    public static boolean drawMaid(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && MAID.rear == VoiceCallClient.maidRearCamera() && MAID.draw(graphics, x, y, w, h, false, true);
    }

    public static boolean drawPlayer(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && PLAYER.rear == page.playerRearCamera() && PLAYER.draw(graphics, x, y, w, h, !PLAYER.rear, false);
    }

    /**
     * 保留的玩家主画面绘制入口，仅供旧附属模组兼容；新的 {@link VideoCallPage} 两档画面
     * 均以女仆为主画面，不再调用本方法。调用方仍需自行保证玩家路已启用。
     */
    public static boolean drawPlayerMain(VideoCallPage page, GuiGraphics graphics, int x, int y, int w, int h) {
        return page == currentPage && PLAYER.draw(graphics, x, y, w, h, true, true);
    }

    private static void reset(Minecraft mc) {
        VideoCallMetrics.reset("window-reset");
        MaidVideoCamera.reset();
        MaidVideoCamera.resetRear();
        VideoCallPortrait.reset();
        MAID.close(mc);
        PLAYER.close(mc);
        currentPage = null;
        currentLevel = null;
        subject = null;
        nextFrame = 0;
        failureDeadline = 0;
        frameProfileInitialized = false;
        lastQuality = null;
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
        private boolean rear;
        private boolean portrait;

        boolean setFacing(boolean value) {
            if (rear == value) return false;
            rear = value;
            ready = false;
            return true;
        }

        boolean setPortrait(boolean value) {
            if (portrait == value) return false;
            portrait = value;
            ready = false;
            return true;
        }

        Feed(String name, int width, int height) {
            this.name = name;
            this.texture = ResourceLocation.fromNamespaceAndPath("huhutalk", name);
            this.width = width;
            this.height = height;
        }

        boolean render(Minecraft mc, Entity entity, DeltaTracker deltaTracker,
                       String metricsSegment, boolean playerPreview) {
            ensureTarget(mc);
            boolean rendered = this == PLAYER
                    ? SelfieCameraTarget.renderPlayerVideoFrame(target, deltaTracker, metricsSegment, name, rear)
                    : SelfieCameraTarget.renderVideoFrame(
                            target, entity, deltaTracker, metricsSegment, playerPreview, name, rear);
            if (rendered) {
                ready = true;
            }
            return rendered;
        }

        /**
         * 极高性能前摄：复用同一个持久靶，只画活体女仆与固定背景。
         * 不走 {@code SelfieCameraTarget} 的整世界 pass，也没有任何 CPU 读回/保存。
         */
        boolean renderPortrait(Minecraft mc, net.minecraft.world.entity.LivingEntity entity,
                               DeltaTracker deltaTracker, VideoCallPortrait.CameraFrame camera,
                               String metricsSegment, boolean playerPreview) {
            ensureTarget(mc);
            boolean rendered = VideoCallPortrait.render(mc, target, entity, deltaTracker, camera,
                    metricsSegment, name, playerPreview);
            if (rendered) {
                ready = true;
            }
            return rendered;
        }

        /** 惰性创建本 Feed 唯一的持久靶并注册纹理；两档画路共用，切换档位不重建。 */
        private void ensureTarget(Minecraft mc) {
            if (target != null) {
                return;
            }
            target = new TextureTarget(width, height, true, Minecraft.ON_OSX);
            targetSerial = VideoCallMetrics.recordTargetCreated(name, width, height, true);
            mc.getTextureManager().register(texture, new AbstractTexture() {
                @Override public int getId() { return target.getColorTextureId(); }
                @Override public void load(ResourceManager manager) {}
                @Override public void close() {}
            });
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
            rear = false;
            ready = false;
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
