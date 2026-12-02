package com.huhutalk.client.render;

import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Places the front video lens just beyond the player's extended hand. */
public final class PlayerVideoCamera {
    private static final double ARM_REACH = 0.84;

    private PlayerVideoCamera() {}

    public static Pose pose(BlockGetter level, AbstractClientPlayer player, float partialTick) {
        HumanoidArm arm = SelfieCameraTarget.selfieArm(player);
        if (arm == null) arm = player.getMainArm();
        float bodyYaw = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
        float headYaw = Mth.rotLerp(partialTick, player.yHeadRotO, player.yHeadRot);
        float pitch = Mth.clamp(player.getViewXRot(partialTick), -55.0F, 55.0F);
        Vec3 forward = Vec3.directionFromRotation(pitch, headYaw);
        Vec3 handSide = Vec3.directionFromRotation(0.0F, bodyYaw + (arm == HumanoidArm.RIGHT ? 90.0F : -90.0F));
        double scale = player.getScale();
        Vec3 eyes = player.getEyePosition(partialTick);
        Vec3 face = eyes.add(handSide.scale(scale * 0.05)).add(0.0, -scale * 0.15, 0.0);
        Vec3 reach = handheldReach(forward, handSide, scale);
        Vec3 lens = face.add(reach);
        double distance = reach.length();

        // Leave room for the near plane as well as the centre ray.
        double fraction = 1.0;
        for (int corner = 0; corner <= 8; corner++) {
            Vec3 offset = corner == 8 ? Vec3.ZERO : new Vec3((corner & 1) == 0 ? -0.09 : 0.09,
                    (corner & 2) == 0 ? -0.09 : 0.09, (corner & 4) == 0 ? -0.09 : 0.09);
            Vec3 start = face.add(offset);
            var hit = level.clip(new ClipContext(start, lens.add(offset), ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, player));
            if (hit.getType() != HitResult.Type.MISS) {
                fraction = Math.min(fraction, (hit.getLocation().distanceTo(start) - 0.02) / distance);
            }
        }
        if (fraction * distance < scale * 0.24) {
            return null; // The vanilla detached collision fallback already ran.
        }
        lens = face.add(reach.scale(fraction));
        Vec3 look = face.subtract(lens);
        float yaw = (float) Math.toDegrees(Mth.atan2(-look.x, look.z));
        float lookPitch = (float) -Math.toDegrees(Mth.atan2(look.y, look.horizontalDistance()));
        return new Pose(lens, yaw, lookPitch);
    }

    static Vec3 handheldReach(Vec3 forward, Vec3 handSide, double scale) {
        // A turned head can align forward with the body's hand side. Keep the reach at arm's length.
        return forward.scale(0.78).add(handSide.scale(0.29)).add(0.0, -0.14, 0.0)
                .normalize().scale(scale * ARM_REACH);
    }

    public record Pose(Vec3 position, float yaw, float pitch) {}
}
