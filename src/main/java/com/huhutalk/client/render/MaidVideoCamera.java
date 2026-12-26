package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.client.resource.CustomPackLoader;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.geo.animated.AnimatedGeoModel;
import com.github.tartaricacid.touhoulittlemaid.geckolib3.util.RenderUtils;
import com.huhutalk.client.voice.MaidMouthRenderer;
import com.huhutalk.common.voice.MaidVideoCalibration;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.mixin.EntityMaidVideoRendererAccessor;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

public final class MaidVideoCamera {
    private static final VertexConsumer DISCARD_VERTICES = new VertexConsumer() {
        @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
        @Override public VertexConsumer color(int red, int green, int blue, int alpha) { return this; }
        @Override public VertexConsumer uv(float u, float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public void endVertex() {}
        @Override public void defaultColor(int red, int green, int blue, int alpha) {}
        @Override public void unsetDefaultColor() {}
    };
    private static final MultiBufferSource POSE_ONLY_BUFFERS = renderType -> DISCARD_VERTICES;

    private static Probe probe;
    private static final MaidRearCameraAvoidance REAR = new MaidRearCameraAvoidance();

    static int scenery(Entity subject) { return subject instanceof EntityMaid maid ? MaidSelfieScenery.selectDirection(maid) : -1; }
    static void resetRear() { REAR.reset(); }

    static View avoidWall(Entity maid, View view) {
        var level = maid.level();
        var eye = view.position();
        float yaw = view.yaw(), pitch = view.pitch();
        var offset = REAR.update(level, maid, com.huhutalk.client.voice.VoiceCallClient.connectedCallId(), System.nanoTime(), candidate -> {
            float probePitch = Mth.clamp(pitch + candidate.pitch(), -90.0F, 90.0F);
            Vec3 end = eye.add(Vec3.directionFromRotation(probePitch, yaw + candidate.yaw())
                    .scale(MaidRearCameraAvoidance.PROBE_DISTANCE));
            if (!level.hasChunkAt(net.minecraft.core.BlockPos.containing(end))) return 0.0;
            var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, maid));
            return hit.getType() == HitResult.Type.MISS
                    ? MaidRearCameraAvoidance.PROBE_DISTANCE : hit.getLocation().distanceTo(eye);
        });
        return new View(eye, yaw + offset.yaw(), Mth.clamp(pitch + offset.pitch(), -90f, 90f), view.roll());
    }


    private MaidVideoCamera() {}

    static View sample(Minecraft mc, Entity subject, float tick, boolean rear, VideoCameraAngles angles) {
        if (!(subject instanceof EntityMaid maid) || !MaidVideoCalibration.usesSharedWineFoxPose(maid.getModelId())) {
            return null;
        }
        var renderer = mc.getEntityRenderDispatcher().getRenderer(maid);
        if (!(renderer instanceof EntityMaidVideoRendererAccessor access)) return null;
        var info = CustomPackLoader.MAID_MODELS.getInfo(maid.getModelId()).orElse(null);
        if (info == null || !info.isGeckoModel()) return null;
        var gecko = access.huhutalk$videoRenderer();
        var animated = gecko.getAnimatableEntity(maid);
        var previousInfo = animated.getMaidInfo();
        Vec3 origin = new Vec3(Mth.lerp(tick, maid.xo, maid.getX()),
                Mth.lerp(tick, maid.yo, maid.getY()), Mth.lerp(tick, maid.zo, maid.getZ()))
                .add(renderer.getRenderOffset(maid, tick));
        Probe current = new Probe(maid, origin, rear, angles);
        probe = current;
        try (var scope = MaidMouthRenderer.openScope()) {
            animated.setMaidInfo(info);
            gecko.render(maid, maid.getYRot(), tick, new PoseStack(), POSE_ONLY_BUFFERS, LightTexture.FULL_BRIGHT);
        } finally {
            probe = null;
            animated.setMaidInfo(previousInfo);
        }
        return current.view;
    }

    public static boolean isProbing(EntityMaid maid) {
        return probe != null && probe.subject == maid;
    }

    public static void capture(EntityMaid maid, AnimatedGeoModel model, PoseStack stack,
                               float width, float height) {
        Probe current = probe;
        if (model == null || model.rightHandBones().isEmpty() || model.headBones().isEmpty()) return;
        PoseStack hand = locatorBase(stack, width, height);
        PoseStack head = locatorBase(stack, width, height);
        if (RenderUtils.prepMatrixForLocator(hand, model.rightHandBones())
                || RenderUtils.prepMatrixForLocator(head, model.headBones())
                || !MaidVideoPhoneRig.align(hand, head.last().pose())) return;
        Vector3f lens = MaidVideoPhoneRig.lens(hand.last().pose(), current.rear);
        Vec3 position = current.origin.add(lens.x, lens.y, lens.z);
        var face = head.last().pose().transformPosition(new Vector3f(0, 0.125F, -3.55F / 16));
        Vec3 target = current.origin.add(face.x, face.y, face.z);
        double distance = position.distanceTo(target);
        if (!Double.isFinite(distance) || distance < 0.03 || distance > 4
                || maid.level().clip(new ClipContext(target, position, ClipContext.Block.VISUAL,
                        ClipContext.Fluid.NONE, maid)).getType() != HitResult.Type.MISS) return;
        Vector3f direction = hand.last().pose().transformDirection(new Vector3f(0, 0, current.rear ? -1 : 1));
        float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z)) + current.angles.yaw();
        float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, Math.hypot(direction.x, direction.z)));
        current.view = new View(position, yaw, Mth.clamp(pitch - current.angles.pitch(), -90, 90),
                current.angles.roll());
    }

    private static PoseStack locatorBase(PoseStack source, float width, float height) {
        PoseStack local = new PoseStack();
        local.last().pose().set(source.last().pose());
        local.translate(0, 0.01F, 0);
        local.scale(width, height, width);
        return local;
    }

    public record View(Vec3 position, float yaw, float pitch, float roll) {}

    private static final class Probe {
        final EntityMaid subject;
        final Vec3 origin;
        final boolean rear;
        final VideoCameraAngles angles;
        View view;

        Probe(EntityMaid subject, Vec3 origin, boolean rear, VideoCameraAngles angles) {
            this.subject = subject;
            this.origin = origin;
            this.rear = rear;
            this.angles = angles;
        }
    }
}
