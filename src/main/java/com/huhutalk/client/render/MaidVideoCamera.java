package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.EntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.renderer.entity.GeckoEntityMaidRenderer;
import com.github.tartaricacid.touhoulittlemaid.client.resource.CustomPackLoader;
import com.github.tartaricacid.touhoulittlemaid.client.resource.pojo.MaidModelInfo;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.GeoReplacedEntityRenderer;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.huhutalk.integration.maid.mixin.targets.EntityMaidVideoRendererAccessor;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.client.voice.VoiceCallClient;
import org.joml.Quaternionf;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;

import java.util.Optional;

/**
 * 女仆视频通话的“手部相机”。
 *
 * <p>只服务 {@link VideoCallView} 的女仆视频支路：在离屏世界 pass 之前，用真实的
 * TLM {@code GeoReplacedEntityRenderer} 同一 partial tick 做一次 CPU 姿势探针，
 * 读取 {@code RightHandLocator}/{@code Head} 的世界坐标；随后把 {@code Camera.setup}
 * 的结果改到右手原点并看向脸。普通女仆拍照、玩家自拍/PiP 和主相机都不走这里。</p>
 *
 * <p>探针调用原渲染器但会在 {@code setCustomAnimations} 之后、任何几何提交之前取消，
 * 因此不会增加世界 pass、不会写顶点/纹理，也没有 GPU 读回。上一帧的探针结果与
 * 人物/世界绑定；挂点无效、被方块阻挡或人物不一致时返回 null，调用方保留原有安全镜头。</p>
 */
public final class MaidVideoCamera {
    /** 光心沿手臂伸展方向（RightHandLocator 本地 -Y）挪到手机机身外侧镜头位置（格）。 */
    private static final double HAND_LENS_OFFSET = 0.17D;
    /** 光心相对挂点向上避开袖口的抬高（格）。 */
    private static final double CUFF_CLEARANCE = 0.21D;
    /** 光心沿屏幕右方向移到手掌侧缘，让手/袖落在画面左下而嘴部居中（格）。 */
    private static final double HAND_EDGE_SHIFT = 0.20D;
    private static final String WINE_FOX_MODEL_ID = "geckolib:winefox";
    /** 头骨 pivot 与脸中心的经验差（模型单位，1 单位 = 1/16 格）。 */
    private static final float HEAD_LIFT_UNITS = 3.0F;
    /** 瞄准点再向脸前方（模型本地 -Z）挪一点，避免视线落在头骨中心。 */
    private static final double FACE_FRONT_OFFSET = 0.02D;
    /** 手到脸的有效距离；超出视为模型/姿势异常并回退。 */
    private static final double MIN_HAND_HEAD_DISTANCE = 0.03D;
    private static final double MAX_HAND_HEAD_DISTANCE = 4.0D;
    private static final long LIVE_POSE_HOLD_NANOS = 250_000_000L;

    // The observed turn spikes reached 350–400 deg/s. Limit catch-up to 10 degrees
    // after a stalled render while passing through slower, continuous aiming.
    private static final float LIVE_PITCH_RATE = 100.0F;
    private static final long LIVE_PITCH_MAX_STEP_NANOS = 100_000_000L;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final MaidRearCameraAvoidance REAR = new MaidRearCameraAvoidance();

    private static boolean probeActive;
    private static EntityMaid probeSubject;
    private static double probeOriginX;
    private static double probeOriginY;
    private static double probeOriginZ;
    private static Pose pose;
    private static Entity boundSubject;
    private static Object boundLevel;
    private static Pose lastLivePose;
    private static EntityMaid lastLiveSubject;
    private static Object lastLiveLevel;
    private static VideoCameraAngles lastLiveAngles;
    private static long lastLiveAt;
    private static String lastLiveCall;
    private static Pose rawLivePose;
    private static float lastRelativePitch;

    private MaidVideoCamera() {}

    /** 探针是否正在执行；供渲染 mixin 与口型/手臂姿势判断使用。 */
    public static boolean isProbeActive() {
        return probeActive;
    }

    /** 当前探针主体；普通渲染帧为 null。 */
    public static boolean isProbeSubject(Entity entity) {
        return probeActive && entity != null && entity == probeSubject;
    }

    /**
     * 每帧离屏女仆 pass 之前调用一次：清除旧结果，向真实渲染器发一次仅姿势的探针调用。
     * 该调用在渲染 mixin 的 probe 分支被取消，不输出几何。
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void probe(Minecraft mc, EntityMaid maid, DeltaTracker deltaTracker) {
        boolean liveWineFox = maid != null && !VideoCallView.isMaidSnapshot(maid)
                && WINE_FOX_MODEL_ID.equals(maid.getModelId());
        String stableId = maid instanceof StableIdProvider provider ? provider.getStableId() : null;
        VideoCameraAngles angles = liveWineFox ? VoiceCallClient.videoCameraAngles(stableId) : null;
        String call = VoiceCallClient.connectedCallId();
        boolean trackPitch = liveWineFox && call != null && stableId != null
                && stableId.equals(VoiceCallClient.maidId()) && VideoCameraAngles.ZERO.equals(angles)
                && !VoiceCallClient.maidRearCamera();
        if (!java.util.Objects.equals(trackPitch ? call : null, lastLiveCall)) clearLivePose();
        rawLivePose = null;
        if (!liveWineFox || maid != lastLiveSubject || maid.level() != lastLiveLevel
                || !angles.equals(lastLiveAngles)) {
            clearLivePose();
        }
        probeCurrent(mc, maid, deltaTracker);
        long now = System.nanoTime();
        if (liveWineFox && mc != null && mc.level != null && maid.level() == mc.level
                && !maid.isRemoved() && maid.isAlive()) {
            if (pose != null) {
                if (trackPitch) {
                    rawLivePose = pose;
                    float entityPitch = maid.getViewXRot(deltaTracker.getGameTimeDeltaPartialTick(false));
                    float relative = Mth.wrapDegrees(pose.pitch() - entityPitch);
                    long elapsed = now - lastLiveAt;
                    if (lastLivePose != null && elapsed >= 0 && elapsed <= LIVE_POSE_HOLD_NANOS) {
                        float limit = LIVE_PITCH_RATE * Math.min(elapsed, LIVE_PITCH_MAX_STEP_NANOS) / 1.0E9F;
                        float step = Mth.wrapDegrees(relative - lastRelativePitch);
                        if (Math.abs(step) > limit) {
                            relative = lastRelativePitch + Mth.clamp(step, -limit, limit);
                            float pitch = Mth.clamp(relative + entityPitch, -90.0F, 90.0F);
                            pose = new Pose(pose.x(), pose.y(), pose.z(), pose.yaw(), pitch, pose.roll(),
                                    pose.defaultYaw(), pose.defaultPitch(), pose.nearPlane(),
                                    pose.opticalFaceDistance(), pose.faceAlignmentCosine());
                        }
                    }
                    lastRelativePitch = Mth.wrapDegrees(pose.pitch() - entityPitch);
                }
                lastLiveCall = trackPitch ? call : null;
                lastLivePose = pose;
                lastLiveSubject = maid;
                lastLiveLevel = maid.level();
                lastLiveAngles = angles;
                lastLiveAt = now;
            } else if (lastLivePose != null && now - lastLiveAt >= 0L
                    && now - lastLiveAt <= LIVE_POSE_HOLD_NANOS) {
                pose = lastLivePose;
                boundSubject = maid;
                boundLevel = maid.level();
            } else {
                clearLivePose();
            }
        } else {
            clearLivePose();
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void probeCurrent(Minecraft mc, EntityMaid maid, DeltaTracker deltaTracker) {
        invalidate();
        if (mc == null || mc.level == null || maid == null || deltaTracker == null
                || maid.level() != mc.level || maid.isRemoved() || !maid.isAlive()) {
            return;
        }
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
        EntityRenderer<?> renderer = mc.getEntityRenderDispatcher().getRenderer(maid);
        GeoReplacedEntityRenderer geo;
        Vec3 renderOffset;
        if (renderer instanceof EntityMaidRenderer wrapper) {
            // EntityRenderDispatcher 返回的是包装器；真实 Gecko 渲染器是其内部字段。
            if (maid.isYsmModel()) {
                return;
            }
            Optional<MaidModelInfo> info = CustomPackLoader.MAID_MODELS.getInfo(maid.getModelId());
            if (info.isEmpty() || !info.get().isGeckoModel()) {
                return;
            }
            GeckoEntityMaidRenderer<Mob> gecko =
                    ((EntityMaidVideoRendererAccessor) wrapper).huhutalk$geckoEntityMaidRenderer();
            if (gecko == null || gecko.getAnimatableEntity(maid) == null) {
                return;
            }
            gecko.getAnimatableEntity(maid).setMaidInfo(info.get());
            geo = gecko;
            renderOffset = wrapper.getRenderOffset(maid, partialTick);
        } else if (renderer instanceof GeoReplacedEntityRenderer replaced) {
            geo = replaced;
            renderOffset = ((EntityRenderer) renderer).getRenderOffset(maid, partialTick);
        } else {
            return;
        }
        if (geo.getAnimatableEntity(maid) == null) {
            return;
        }

        double originX = Mth.lerp(partialTick, maid.xo, maid.getX()) + renderOffset.x;
        double originY = Mth.lerp(partialTick, maid.yo, maid.getY()) + renderOffset.y;
        double originZ = Mth.lerp(partialTick, maid.zo, maid.getZ()) + renderOffset.z;

        // 探针在提交任何几何之前取消，因此骨骼矩阵只用相对原点即可；真实世界原点
        // 以双精度暂存，在 captureProbe 里最后补回，避免远端世界坐标的 float 误差。
        PoseStack poseStack = new PoseStack();
        probeOriginX = originX;
        probeOriginY = originY;
        probeOriginZ = originZ;
        probeActive = true;
        probeSubject = maid;
        try {
            geo.render(maid, maid.getYRot(), partialTick, poseStack,
                    mc.renderBuffers().bufferSource(), LightTexture.FULL_BRIGHT);
        } finally {
            probeActive = false;
            probeSubject = null;
        }
    }

    /**
     * 由 {@code MaidMouthGeckoRendererMixin} 在 {@code setCustomAnimations} 之后、
     * 实际几何之前调用。此时骨骼已应用手臂/头部视频姿势；poseStack 是探针的相对原点栈，
     * 再补上 TLM 在真正绘制前才施加的 +0.01 与 {@code render_entity_scale}，
     * 最后用双精度世界原点还原成与画面几何一致的手/脸世界坐标。
     */
    public static void captureProbe(EntityMaid maid, AnimatedGeoModel model, PoseStack poseStack,
                                    float widthScale, float heightScale) {
        if (!probeActive || maid == null || maid != probeSubject || model == null
                || poseStack == null || model.rightHandBones().isEmpty() || model.headBones().isEmpty()) {
            return;
        }
        Matrix4f base = new Matrix4f(poseStack.last().pose());
        base.translate(0.0F, 0.01F, 0.0F);
        base.scale(widthScale, heightScale, widthScale);

        Matrix4f handMatrix = locatorMatrix(base, model, true);
        Matrix4f headMatrix = locatorMatrix(base, model, false);
        Vector3f hand = handMatrix.getTranslation(new Vector3f());
        Vector3f head = headMatrix.getTranslation(new Vector3f());
        // 本地 -Y 沿手臂伸展方向，即手机/镜头所在的外侧；本地 -Z 是脸朝前方向。
        Vector3f reach = handMatrix.transformDirection(new Vector3f(0.0F, -1.0F, 0.0F)).normalize();
        Vector3f faceFront = headMatrix.transformDirection(new Vector3f(0.0F, 0.0F, -1.0F)).normalize();
        if (!finite(hand) || !finite(head) || !finite(reach) || !finite(faceFront)) {
            return;
        }
        // Head 骨 pivot 在颈/头根；向上补到脸中心，随模型渲染缩放一起缩放。
        head.y += HEAD_LIFT_UNITS / 16.0F * heightScale;

        Vec3 handVec = new Vec3(probeOriginX + hand.x, probeOriginY + hand.y, probeOriginZ + hand.z);
        Vec3 headVec = new Vec3(probeOriginX + head.x, probeOriginY + head.y, probeOriginZ + head.z);
        double distance = handVec.distanceTo(headVec);
        if (!Double.isFinite(distance)
                || distance < MIN_HAND_HEAD_DISTANCE || distance > MAX_HAND_HEAD_DISTANCE) {
            return;
        }

        boolean wineFox = WINE_FOX_MODEL_ID.equals(maid.getModelId());
        Vec3 target = headVec.add(faceFront.x * FACE_FRONT_OFFSET,
                faceFront.y * FACE_FRONT_OFFSET, faceFront.z * FACE_FRONT_OFFSET);
        Vec3 camera;
        Vector3f phoneDirection = null;
        Vector3f phoneUp = null;
        boolean adjusted = false;
        float defaultYaw = Float.NaN;
        float defaultPitch = Float.NaN;
        if (wineFox) {
            PoseStack phoneStack = new PoseStack();
            phoneStack.last().pose().set(handMatrix);
            MaidVideoPhoneRig.apply(phoneStack, headMatrix);
            Vector3f defaultForward = phoneStack.last().pose().transformDirection(new Vector3f(0, 0, 1)).normalize();
            defaultYaw = (float) Math.toDegrees(Math.atan2(-defaultForward.x, defaultForward.z));
            defaultPitch = (float) -Math.toDegrees(Math.atan2(defaultForward.y,
                    Math.hypot(defaultForward.x, defaultForward.z)));
            // 普通女仆自拍快照与通话无关：快照用本次取景预设，实时视频才读活跃通话偏移；
            // 两者都复用同一个物理手机 rig，绝不把自拍角度写回通话相机。
            VideoCameraAngles angles;
            if (VideoCallView.isMaidSnapshot(maid)) {
                angles = VideoCallView.snapshotAngles();
            } else {
                String stableId = maid instanceof StableIdProvider provider ? provider.getStableId() : null;
                angles = VoiceCallClient.videoCameraAngles(stableId);
            }
            adjusted = !angles.equals(VideoCameraAngles.ZERO);
            if (adjusted) {
                MaidVideoPhoneRig.applyOffsets(phoneStack, angles);
            }
            phoneUp = phoneStack.last().pose().transformDirection(new Vector3f(0, 1, 0)).normalize();
            Vector3f optical = phoneStack.last().pose().transformPosition(new Vector3f(0.0F, 0.095F, 0.019F));
            camera = new Vec3(probeOriginX + optical.x, probeOriginY + optical.y, probeOriginZ + optical.z);
            phoneDirection = phoneStack.last().pose().transformDirection(new Vector3f(0, 0, 1)).normalize();
        } else {
            Vec3 lens = handVec.add(reach.x * HAND_LENS_OFFSET,
                    reach.y * HAND_LENS_OFFSET + CUFF_CLEARANCE, reach.z * HAND_LENS_OFFSET);
            Vec3 look = target.subtract(lens);
            double lookHorizontal = Math.sqrt(look.x * look.x + look.z * look.z);
            if (!(lookHorizontal > 1.0E-6D)) return;
            Vec3 screenRight = new Vec3(-look.z / lookHorizontal, 0.0D, look.x / lookHorizontal);
            camera = lens.add(screenRight.x * HAND_EDGE_SHIFT, 0.0D, screenRight.z * HAND_EDGE_SHIFT);
        }
        if (!Double.isFinite(camera.x) || !Double.isFinite(camera.y) || !Double.isFinite(camera.z)
                || blocked(maid, headVec, camera)) {
            return;
        }

        double dx = wineFox ? phoneDirection.x : target.x - camera.x;
        double dy = wineFox ? phoneDirection.y : target.y - camera.y;
        double dz = wineFox ? phoneDirection.z : target.z - camera.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Mth.atan2(-dx, dz) * (180.0D / Math.PI));
        float pitch = (float) (-Mth.atan2(dy, horizontal) * (180.0D / Math.PI));
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;
        }
        if (!wineFox) {
            defaultYaw = yaw;
            defaultPitch = pitch;
        }
        float roll = 0.0F;
        if (adjusted) {
            Quaternionf cameraRotation = new Quaternionf().rotationYXZ(
                    (float) Math.PI - (float) Math.toRadians(yaw), -(float) Math.toRadians(pitch), 0.0F);
            Vector3f left = cameraRotation.transform(new Vector3f(-1, 0, 0));
            Vector3f up = cameraRotation.transform(new Vector3f(0, 1, 0));
            roll = (float) Math.toDegrees(Math.atan2(-phoneUp.dot(left), phoneUp.dot(up)));
            if (!Float.isFinite(roll)) return;
        }
        // 非酒狐的物理前摄沿用旧光心/有效性检测，只在快照上叠加与酒狐 rig 等义的 yaw/pitch/roll。
        if (!wineFox) {
            VideoCameraAngles snapshotAngles = VideoCallView.snapshotAngles();
            if (!snapshotAngles.equals(VideoCameraAngles.ZERO)) {
                yaw += snapshotAngles.yaw();
                pitch -= snapshotAngles.pitch();
                roll += snapshotAngles.roll();
                if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(roll)) {
                    return;
                }
            }
        }
        // 酒狐使用物理前摄的近面；其他模型保留原有距离自适应近面。
        float nearPlane = wineFox
                ? 0.03F
                : Mth.clamp(0.42F * (float) camera.distanceTo(target), 0.05F, 0.45F);

        Vec3 metricFace = target;
        if (wineFox) {
            Vector3f face = headMatrix.transformPosition(new Vector3f(0.0F, 2.0F / 16.0F, -3.55F / 16.0F));
            metricFace = new Vec3(probeOriginX + face.x, probeOriginY + face.y, probeOriginZ + face.z);
        }
        boundSubject = maid;
        boundLevel = maid.level();
        pose = new Pose(camera.x, camera.y, camera.z, yaw, pitch, roll, defaultYaw, defaultPitch, nearPlane,
                camera.distanceTo(metricFace), camera.subtract(metricFace).normalize().dot(
                        new Vec3(faceFront.x, faceFront.y, faceFront.z)));
        LOGGER.debug("[HuhuTalk/Video] hand=({}, {}, {}) head=({}, {}, {}) camera=({}, {}, {}) yaw={} pitch={}",
                handVec.x, handVec.y, handVec.z, headVec.x, headVec.y, headVec.z,
                camera.x, camera.y, camera.z, yaw, pitch);
    }

    /** 当前帧可用的相机位姿；主体/世界不匹配或探针失败时为 null（调用方回退安全镜头）。 */
    public static Pose cameraPose(Entity subject) {
        Pose current = pose;
        if (current == null || subject == null || subject != boundSubject
                || subject.level() != boundLevel) {
            return null;
        }
        return current;
    }

    public static RearLook rearLook(BlockGetter level, Entity maid, Vec3 eye, float yaw, float pitch) {
        var offset = REAR.update(level, maid, VoiceCallClient.connectedCallId(), System.nanoTime(), candidate -> {
            float probePitch = Mth.clamp(pitch + candidate.pitch(), -90.0F, 90.0F);
            Vec3 end = eye.add(Vec3.directionFromRotation(probePitch, yaw + candidate.yaw())
                    .scale(MaidRearCameraAvoidance.PROBE_DISTANCE));
            BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, maid));
            return hit.getType() == HitResult.Type.MISS
                    ? MaidRearCameraAvoidance.PROBE_DISTANCE : hit.getLocation().distanceTo(eye);
        });
        return new RearLook(yaw + offset.yaw(), Mth.clamp(pitch + offset.pitch(), -90.0F, 90.0F));
    }

    static void resetRear() {
        REAR.reset();
    }

    public record RearLook(float yaw, float pitch) {}

    /** 页面/世界/视频关闭时清空，避免下一段通话读到旧手部坐标。 */
    public static void reset() {
        invalidate();
        clearLivePose();
        probeActive = false;
        probeSubject = null;
    }

    private static void clearLivePose() {
        lastLivePose = null;
        lastLiveSubject = null;
        lastLiveLevel = null;
        lastLiveAngles = null;
        lastLiveAt = 0L;
        lastLiveCall = null;
        rawLivePose = null;
    }

    private static void invalidate() {
        pose = null;
        boundSubject = null;
        boundLevel = null;
        probeOriginX = 0.0D;
        probeOriginY = 0.0D;
        probeOriginZ = 0.0D;
    }

    private static Matrix4f locatorMatrix(Matrix4f base, AnimatedGeoModel model, boolean rightHand) {
        PoseStack stack = new PoseStack();
        stack.last().pose().set(base);
        if (rightHand) {
            RenderUtils.prepMatrixForLocator(stack, model.rightHandBones());
        } else {
            RenderUtils.prepMatrixForLocator(stack, model.headBones());
        }
        return stack.last().pose();
    }

    private static boolean blocked(EntityMaid maid, Vec3 head, Vec3 eye) {
        if (maid.level() == null) {
            return true;
        }
        BlockHitResult hit = maid.level().clip(new ClipContext(
                head, eye, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, maid));
        return hit.getType() != HitResult.Type.MISS
                && hit.getLocation().distanceToSqr(head) < head.distanceToSqr(eye) - 1.0E-4D;
    }

    private static boolean finite(Vector3f vector) {
        return Float.isFinite(vector.x) && Float.isFinite(vector.y) && Float.isFinite(vector.z);
    }

    /** 世界坐标下的最终相机位置与朝向（yaw/pitch 为 Minecraft 角度）及手部镜头近裁剪面。 */
    public record Pose(double x, double y, double z, float yaw, float pitch, float roll, float defaultYaw, float defaultPitch, float nearPlane,
                       double opticalFaceDistance, double faceAlignmentCosine) {}
}
