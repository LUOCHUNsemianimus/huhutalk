package com.huhutalk.client.render;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.mixin.EntityRenderDispatcherPortraitAccessor;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;

/**
 * 私聊女仆「极高性能」前摄画路：只把活体女仆模型与固定背景画进已有 Feed 靶，
 * 不调用 {@code GameRenderer.renderLevel}，因此不重渲染世界、不发额外世界 pass。
 *
 * <h2>复用</h2>
 * <ul>
 *   <li>靶：调用方 {@link VideoCallView.Feed} 已持有的持久 {@link TextureTarget}；
 *       本类绝不新建渲染靶，也不做 CPU 读回、截图或磁盘保存。</li>
 *   <li>姿态：{@link MaidVideoCamera} 的探针结果。探针只跑 CPU 姿势/挂点，
 *       世界路径与这里共用同一份镜头位置，因此前摄构图保持一致；探针不可用时退回
 *       以女仆头部为目标的固定人物构图，仍不触碰世界。</li>
 *   <li>口型/动作：渲染期间把主体登记为 {@link #isRenderingSubject(Entity)}，
 *       既有的 {@link VideoCallView#isMaidCamera(Entity)} 作用域会为这只女仆打开持机、
 *       口型与通话动作，渲染结束后立即清空，不污染下一帧或旁边女仆。</li>
 * </ul>
 *
 * <h2>状态隔离</h2>
 * 相机坐标先用 double 求相对位移，视图从局部原点看 target-eye，位置平移只由 dispatcher
 * 的相对实参承担一次；固定背景直接在已绑定的输出靶上清颜色/深度，不使用会读取自身
 * clearChannels 的 {@code RenderTarget.clear}。保存/恢复双 framebuffer 绑定、viewport、
 * 清屏色、scissor、混合/深度/颜色/剔除状态、投影与模型视图栈，以及 dispatcher 的
 * cameraOrientation 与 renderShadow 原值；异常直接抛给 {@link VideoCallView} 的既有失败分支，<b>绝不</b>在失败时
 * 退回整世界渲染。渲染结束统一把输出靶 alpha 置为不透明，避免 GUI 丢弃天空/雾像素。
 */
final class VideoCallPortrait {
    /** 与真实女仆前摄相同的竖向广角。 */
    private static final float FOV_DEGREES = 88.0F;
    private static final float FAR_PLANE = 512.0F;
    private static final float DEFAULT_NEAR_PLANE = 0.05F;
    /** 固定背景色（深灰蓝），不随世界/天气/光影变化。 */
    private static final float BACKDROP_R = 0.055F;
    private static final float BACKDROP_G = 0.070F;
    private static final float BACKDROP_B = 0.095F;
    /** 无探针时的固定人物构图：相机放在脸前，距离按身高缩放。 */
    private static final float FALLBACK_DISTANCE_PER_HEIGHT = 0.62F;
    private static final float FALLBACK_MIN_DISTANCE = 0.55F;
    /** 构图对准的身高比例（脸/上胸）。 */
    private static final float FALLBACK_FACE_HEIGHT = 0.86F;
    /** 复用 {@code GL_COLOR_WRITEMASK} 查询缓冲，避免人物画路每帧分配直接内存。 */
    private static final ByteBuffer COLOR_MASK = BufferUtils.createByteBuffer(4);

    /** 本帧真正作为极高性能画路主体的女仆；只在 {@link #render} 内非空。 */
    private static LivingEntity renderingSubject;

    private VideoCallPortrait() {
    }

    /** 极高性能人物画路是否正在画这只女仆；供口型/持机作用域判断。 */
    static boolean isRenderingSubject(Entity entity) {
        return entity != null && entity == renderingSubject;
    }

    /** 是否正在出图；供页面/诊断读取。 */
    static boolean isRendering() {
        return renderingSubject != null;
    }

    /** 页面/模式/世界切换时清空作用域，不保留旧主体。 */
    static void reset() {
        renderingSubject = null;
    }

    static boolean replacesShadedCamera(boolean group, boolean maid) {
        return !HuhuTalkClientSettings.isVideoShadersEnabled(group, maid)
                && IrisShaderCompat.isShaderPackInUse();
    }

    /**
     * 把通话人物画进调用方已有输出靶。
     *
     * @return 离屏 pass 正常完成时为 true；主体/世界不合法时为 false。
     *         渲染异常不吞，由调用方按既有失败分支退避并释放画面。
     */
    static boolean render(Minecraft mc, TextureTarget output, LivingEntity entity,
                          DeltaTracker deltaTracker, CameraFrame camera, String metricsSegment,
                          String feedName, boolean playerPreview) {
        if (mc == null || output == null || entity == null || deltaTracker == null
                || mc.level == null || entity.level() != mc.level
                || entity.isRemoved() || !entity.isAlive()) {
            return false;
        }
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
        CameraFrame frame = camera == null ? defaultCamera(entity, partialTick) : camera;
        if (frame == null) {
            return false;
        }

        // 相机放在局部原点：view 只负责朝向，位置全部交给 dispatcher 的相对实参。
        // 直接用世界坐标 lookAt 会在实参已经是 entity-eye 的情况下再平移一次 eye；
        // 方向先用 double 求差再转 float，远离世界原点时仍保留相对构图精度。
        double dirX = frame.targetX() - frame.eyeX();
        double dirY = frame.targetY() - frame.eyeY();
        double dirZ = frame.targetZ() - frame.eyeZ();
        Matrix4f projection = new Matrix4f().perspective(
                (float) Math.toRadians(FOV_DEGREES),
                (float) output.width / (float) output.height,
                frame.nearPlane(), FAR_PLANE);
        Matrix4f view = new Matrix4f().lookAt(
                new Vector3f(0.0F, 0.0F, 0.0F),
                new Vector3f((float) dirX, (float) dirY, (float) dirZ),
                new Vector3f(0.0F, 1.0F, 0.0F));
        if (Float.isFinite(frame.roll()) && frame.roll() != 0.0F) {
            // 手机横滚只旋转相机空间，不改变观察目标。
            view.rotateZ((float) Math.toRadians(-frame.roll()));
        }
        Quaternionf orientation = new Quaternionf().rotationYXZ(
                (float) -Math.toRadians(frame.yaw()),
                (float) Math.toRadians(frame.pitch()), 0.0F);

        final EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        final MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
        final Matrix4fStack modelView = RenderSystem.getModelViewStack();
        final int[] oldViewport = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, oldViewport);
        // 同时保存 read/draw 两个绑定，不能只记 GL_FRAMEBUFFER_BINDING。
        final int oldReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        final int oldDrawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        final float[] oldClearColor = new float[4];
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, oldClearColor);
        final float[] oldDepthClear = new float[1];
        GL11.glGetFloatv(GL11.GL_DEPTH_CLEAR_VALUE, oldDepthClear);
        final boolean oldScissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        final int[] oldScissorBox = new int[4];
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, oldScissorBox);
        final boolean oldDepthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        final int oldDepthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        final boolean oldDepthWriteMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        final boolean oldBlendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
        final int oldBlendSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        final int oldBlendDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        final int oldBlendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        final int oldBlendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        final boolean oldCullEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, COLOR_MASK);
        final boolean oldColorMaskR = COLOR_MASK.get(0) != 0;
        final boolean oldColorMaskG = COLOR_MASK.get(1) != 0;
        final boolean oldColorMaskB = COLOR_MASK.get(2) != 0;
        final boolean oldColorMaskA = COLOR_MASK.get(3) != 0;
        final float[] oldShaderColor = RenderSystem.getShaderColor().clone();
        final boolean oldRenderShadow = ((EntityRenderDispatcherPortraitAccessor) dispatcher)
                .huhutalk$shouldRenderShadow();
        final Quaternionf oldCameraOrientation = dispatcher.cameraOrientation();

        RenderSystem.backupProjectionMatrix();
        boolean pushedModelView = false;
        boolean rendered = false;
        renderingSubject = entity;
        try {
            output.bindWrite(true);
            // scissor 会裁掉 glClear；必须在清屏前隔离，否则固定背景只覆盖上一段裁切区域。
            RenderSystem.disableScissor();
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.depthMask(true);
            RenderSystem.clearDepth(1.0D);
            RenderSystem.clearColor(BACKDROP_R, BACKDROP_G, BACKDROP_B, 1.0F);
            // 不能依赖 output.clear：NeoForge 的 RenderTarget.clear 会重新使用靶自己的
            // clearChannels，先 set RenderSystem clearColor 无效。这里在已绑定靶上直接清颜色和深度。
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);

            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
            modelView.pushMatrix();
            pushedModelView = true;
            // Matrix4fStack.clear 会把栈深度归零，finally 的 popMatrix 会抛异常；必须用 identity。
            modelView.identity();
            modelView.mul(view);
            RenderSystem.applyModelViewMatrix();

            Lighting.setupForEntityInInventory();
            dispatcher.overrideCameraOrientation(orientation);
            dispatcher.setRenderShadow(false);

            double relX = Mth.lerp(partialTick, entity.xo, entity.getX()) - frame.eyeX();
            double relY = Mth.lerp(partialTick, entity.yo, entity.getY()) - frame.eyeY();
            double relZ = Mth.lerp(partialTick, entity.zo, entity.getZ()) - frame.eyeZ();
            float entityYaw = Mth.lerp(partialTick, entity.yRotO, entity.getYRot());
            PoseStack pose = new PoseStack();
            dispatcher.render(entity, relX, relY, relZ, entityYaw, partialTick, pose,
                    bufferSource, LightTexture.FULL_BRIGHT);
            bufferSource.endBatch();
            SelfieCameraTarget.makeColorOpaque(output);
            rendered = true;
        } finally {
            renderingSubject = null;
            if (pushedModelView) {
                modelView.popMatrix();
                RenderSystem.applyModelViewMatrix();
            }
            RenderSystem.restoreProjectionMatrix();

            // dispatcher 是跨 pass 共享对象：恢复调用前的真实值，而不是写死 true/当前主相机。
            dispatcher.setRenderShadow(oldRenderShadow);
            dispatcher.overrideCameraOrientation(oldCameraOrientation);

            // 混合/深度/颜色/剔除/清屏色/视口/scissor 全部按调用前快照恢复。
            RenderSystem.setShaderColor(oldShaderColor[0], oldShaderColor[1],
                    oldShaderColor[2], oldShaderColor[3]);
            if (oldBlendEnabled) {
                RenderSystem.enableBlend();
            } else {
                RenderSystem.disableBlend();
            }
            RenderSystem.blendFuncSeparate(oldBlendSrcRgb, oldBlendDstRgb,
                    oldBlendSrcAlpha, oldBlendDstAlpha);
            if (oldDepthEnabled) {
                RenderSystem.enableDepthTest();
            } else {
                RenderSystem.disableDepthTest();
            }
            RenderSystem.depthFunc(oldDepthFunc);
            RenderSystem.depthMask(oldDepthWriteMask);
            RenderSystem.colorMask(oldColorMaskR, oldColorMaskG, oldColorMaskB, oldColorMaskA);
            if (oldCullEnabled) {
                RenderSystem.enableCull();
            } else {
                RenderSystem.disableCull();
            }
            RenderSystem.clearDepth(oldDepthClear[0]);
            RenderSystem.clearColor(oldClearColor[0], oldClearColor[1],
                    oldClearColor[2], oldClearColor[3]);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldReadFramebuffer);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDrawFramebuffer);
            if (oldViewport[2] > 0 && oldViewport[3] > 0) {
                RenderSystem.viewport(oldViewport[0], oldViewport[1], oldViewport[2], oldViewport[3]);
            }
            if (oldScissorEnabled) {
                RenderSystem.enableScissor(oldScissorBox[0], oldScissorBox[1],
                        oldScissorBox[2], oldScissorBox[3]);
            } else {
                RenderSystem.disableScissor();
            }
            Lighting.setupFor3DItems();
        }

        if (rendered && feedName != null && VideoCallMetrics.isEnabled()) {
            // 人物画路不是世界 pass：worldTarget 就是 Feed 自己的输出靶，不借用主靶。
            String path = "portrait/entity-offscreen";
            if (metricsSegment != null) {
                VideoCallMetrics.enterVideoWindow(metricsSegment, playerPreview, path, false,
                        output.width, output.height, output.width, output.height, 0, 0, 0, 0);
            }
            VideoCallMetrics.recordFeedRendered(feedName, path, false,
                    output.width, output.height, output.width, output.height, 0, 0, 0, 0);
        }
        return rendered;
    }

    /**
     * 优先使用手部相机探针的世界镜头；没有可用探针（例如 Bedrock 模型）时，
     * 以女仆头部为目标生成固定人物构图。两者都不读取世界方块/实体。
     */
    static CameraFrame lookAlong(double x, double y, double z, float yaw, float pitch,
                                 float roll, float nearPlane) {
        Vec3 direction = Vec3.directionFromRotation(pitch, yaw);
        double targetX = x + direction.x;
        double targetY = y + direction.y;
        double targetZ = z + direction.z;
        if (!Double.isFinite(targetX) || !Double.isFinite(targetY) || !Double.isFinite(targetZ)) {
            return null;
        }
        return new CameraFrame(x, y, z, targetX, targetY, targetZ, yaw, pitch, roll, nearPlane);
    }

    private static CameraFrame defaultCamera(LivingEntity entity, float partialTick) {
        double x = Mth.lerp(partialTick, entity.xo, entity.getX());
        double y = Mth.lerp(partialTick, entity.yo, entity.getY());
        double z = Mth.lerp(partialTick, entity.zo, entity.getZ());
        double headY = y + entity.getBbHeight() * FALLBACK_FACE_HEIGHT;
        float yaw = Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot);
        float pitch = 0.0F;
        Vec3 facing = Vec3.directionFromRotation(pitch, yaw);
        double distance = Math.max(FALLBACK_MIN_DISTANCE,
                entity.getBbHeight() * FALLBACK_DISTANCE_PER_HEIGHT);
        double eyeX = x + facing.x * distance;
        double eyeY = headY + facing.y * distance;
        double eyeZ = z + facing.z * distance;
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)) {
            return null;
        }
        return new CameraFrame(eyeX, eyeY, eyeZ, x, headY, z, yaw + 180.0F, pitch, 0.0F,
                DEFAULT_NEAR_PLANE);
    }

    /** 一次人物出图的相机位置/朝向；只在本帧内部使用。 */
    record CameraFrame(double eyeX, double eyeY, double eyeZ,
                       double targetX, double targetY, double targetZ,
                       float yaw, float pitch, float roll, float nearPlane) {
    }
}
