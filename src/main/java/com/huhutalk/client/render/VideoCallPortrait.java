package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;

/** Renders the live call subject into the shared group capture target. */
final class VideoCallPortrait {
    private static Entity maidSubject;

    private VideoCallPortrait() {}

    static boolean isSubject(Entity entity) {
        return maidSubject != null && maidSubject == entity;
    }

    static boolean replacesShadedCamera(boolean group, boolean maid) {
        return !HuhuTalkClientSettings.isVideoShadersEnabled(group, maid)
                && IrisShaderCompat.isShaderPackInUse();
    }

    /** Optional maid renderer. The player portrait never links maid classes. */
    static final class Maid {
        private Maid() {}

        static boolean render(Minecraft mc, TextureTarget target, EntityMaid maid, float tick, VideoCameraAngles angles) {
            return render(mc, target, maid, tick, angles, false);
        }

        static boolean render(Minecraft mc, TextureTarget target, EntityMaid maid, float tick,
                              VideoCameraAngles angles, boolean metrics) {
            long probeStart = metrics ? System.nanoTime() : 0L;
            var sampled = MaidVideoCamera.sample(mc, maid, tick, false, angles);
            if (metrics) VideoCallMetrics.probe(System.nanoTime() - probeStart);
            var camera = sampled == null ? null : new Camera(sampled.position(), sampled.yaw(), sampled.pitch(), sampled.roll());
            var previousSubject = maidSubject;
            maidSubject = maid;
            try (var mouth = MaidMouthRenderer.openScope()) {
                return renderEntity(mc, target, maid, tick, camera);
            } finally {
                maidSubject = previousSubject;
            }
        }
    }

    private record Camera(Vec3 position, float yaw, float pitch, float roll) {}

    static boolean renderPlayer(Minecraft mc, TextureTarget target, float tick) {
        return renderEntity(mc, target, mc.player, tick, null);
    }

    private static <T extends LivingEntity> boolean renderEntity(Minecraft mc, TextureTarget target, T entity,
                                                                 float tick, Camera camera) {
        Vec3 origin = new Vec3(Mth.lerp(tick, entity.xo, entity.getX()),
                Mth.lerp(tick, entity.yo, entity.getY()), Mth.lerp(tick, entity.zo, entity.getZ()));
        if (camera == null) {
            float facing = Mth.rotLerp(tick, entity.yHeadRotO, entity.yHeadRot);
            Vec3 eye = origin.add(0, entity.getBbHeight() * 0.86, 0)
                    .add(Vec3.directionFromRotation(0, facing).scale(Math.max(0.55, entity.getBbHeight() * 0.62)));
            camera = new Camera(eye, facing + 180, 0, 0);
        }
        Matrix4f view = new Matrix4f().rotationX((float) Math.toRadians(camera.pitch()))
                .rotateY((float) Math.toRadians(camera.yaw() + 180));
        // Roll is applied in camera space. Rotation angles remain valid even at vertical pitch.
        view = new Matrix4f().rotationZ((float) Math.toRadians(-camera.roll())).mul(view);
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(88),
                (float) target.width / target.height, 0.05F, 512);
        var dispatcher = mc.getEntityRenderDispatcher();
        var renderer = dispatcher.getRenderer(entity);
        var previousOrientation = dispatcher.cameraOrientation();
        var previousProjection = RenderSystem.getProjectionMatrix();
        var previousSorting = RenderSystem.getVertexSorting();
        var modelView = RenderSystem.getModelViewStack();
        var buffers = mc.renderBuffers().bufferSource();
        var state = new RenderState();

        modelView.pushPose();
        try {
            target.bindWrite(true);
            RenderSystem.disableScissor();
            RenderSystem.colorMask(true, true, true, true);
            RenderSystem.depthMask(true);
            RenderSystem.clearDepth(1);
            RenderSystem.clearColor(0.055F, 0.070F, 0.095F, 1);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.setShaderColor(1, 1, 1, 1);
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
            modelView.last().pose().set(view);
            RenderSystem.applyModelViewMatrix();
            Lighting.setupForEntityInInventory();
            dispatcher.overrideCameraOrientation(new Quaternionf().rotationYXZ(
                    (float) Math.toRadians(-camera.yaw()), (float) Math.toRadians(camera.pitch()), 0));

            // Draw through the live subject renderer, without the dispatcher's world shadows or hitboxes.
            Vec3 relative = origin.subtract(camera.position()).add(renderer.getRenderOffset(entity, tick));
            PoseStack pose = new PoseStack();
            pose.translate(relative.x, relative.y, relative.z);
            try {
                renderer.render(entity, Mth.rotLerp(tick, entity.yRotO, entity.getYRot()),
                        tick, pose, buffers, LightTexture.FULL_BRIGHT);
            } finally {
                buffers.endBatch();
            }
            SelfieCameraTarget.makeColorOpaque(target);
            return true;
        } finally {
            dispatcher.overrideCameraOrientation(previousOrientation);
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(previousProjection, previousSorting);
            Lighting.setupFor3DItems();
            state.restore();
        }
    }

    private static final class RenderState {
        private final int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        private final int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        private final int[] viewport = new int[4];
        private final int[] scissorBox = new int[4];
        private final float[] clear = new float[4];
        private final double clearDepth = GL11.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE);
        private final float[] shaderColor = RenderSystem.getShaderColor().clone();
        private final boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        private final boolean depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        private final int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        private final boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        private final boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        private final boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        private final int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        private final int dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        private final int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        private final int dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        private final boolean[] colorWrite = new boolean[4];

        RenderState() {
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
            GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, clear);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var mask = stack.malloc(4);
                GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
                for (int i = 0; i < colorWrite.length; i++) colorWrite[i] = mask.get(i) != 0;
            }
        }

        void restore() {
            if (depth) RenderSystem.enableDepthTest();
            else RenderSystem.disableDepthTest();
            if (cull) RenderSystem.enableCull();
            else RenderSystem.disableCull();
            if (blend) RenderSystem.enableBlend();
            else RenderSystem.disableBlend();
            if (scissor) RenderSystem.enableScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
            else RenderSystem.disableScissor();
            RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            RenderSystem.depthMask(depthWrite);
            RenderSystem.depthFunc(depthFunc);
            RenderSystem.colorMask(colorWrite[0], colorWrite[1], colorWrite[2], colorWrite[3]);
            RenderSystem.clearDepth(clearDepth);
            RenderSystem.clearColor(clear[0], clear[1], clear[2], clear[3]);
            RenderSystem.setShaderColor(shaderColor[0], shaderColor[1], shaderColor[2], shaderColor[3]);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        }
    }
}
