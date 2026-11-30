package com.huhutalk.client.render;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Selects a detached world camera for this pair on the current render frame. */
public final class MaidGroupSelfieCamera {
    static final float FOV = 76.0F;
    private static final double FRAME_MARGIN = 0.75D;
    private static final double VERTICAL_LIMIT = Math.tan(Math.toRadians(FOV / 2.0D)) * FRAME_MARGIN;
    private static final double HORIZONTAL_LIMIT = VERTICAL_LIMIT
            * SelfieCameraTarget.IMAGE_WIDTH / SelfieCameraTarget.IMAGE_HEIGHT;
    private static final double CAMERA_CLEARANCE = 0.12D;
    private static final int DIRECTIONS = 16;
    private static final double[] HEIGHT_OFFSETS = {0.30D, 0.85D, 0.0D};

    private MaidGroupSelfieCamera() {}

    static Pose find(Minecraft mc, Entity maid, DeltaTracker deltaTracker, int roll) {
        var player = mc.player;
        var level = mc.level;
        if (player == null || level == null || player.level() != level || maid.level() != level
                || !player.isAlive() || player.isSpectator() || player.isInvisible()
                || maid.isInvisibleTo(player) || !canRender(mc, level, player) || !canRender(mc, level, maid)) {
            return null;
        }

        AABB maidBounds = interpolatedBounds(level, maid, deltaTracker);
        AABB playerBounds = interpolatedBounds(level, player, deltaTracker);
        Vec3 across = playerBounds.getCenter().subtract(maidBounds.getCenter());
        Vec3 center = maidBounds.getCenter().lerp(playerBounds.getCenter(), 0.5D)
                .add(0.0D, 0.08D, 0.0D);
        Vec3 facing = Vec3.directionFromRotation(0.0F, maid.getYHeadRot())
                .add(Vec3.directionFromRotation(0.0F, player.getYHeadRot()));
        Vec3 side = new Vec3(-across.z, 0.0D, across.x).normalize();
        if (side.lengthSqr() == 0.0D) {
            side = Vec3.directionFromRotation(0.0F, maid.getYHeadRot());
        }
        if (side.dot(facing) < 0.0D) {
            side = side.scale(-1.0D);
        }

        double nearDistance = Math.max(2.4D, Math.hypot(across.x, across.z) * 0.65D);
        for (int i = 0; i < DIRECTIONS; i++) {
            // Alternate to either side of the initial broadside view before trying the back.
            int step = (i % 2 == 0 ? -i : i + 1) / 2;
            Vec3 direction = side.yRot((float) (step * 2.0D * Math.PI / DIRECTIONS));
            for (double height : HEIGHT_OFFSETS) {
                for (int distanceStep = 0; distanceStep < 4; distanceStep++) {
                    double distance = nearDistance + distanceStep * 1.1D;
                    Vec3 position = center.add(direction.scale(distance)).add(0.0D, height, 0.0D);
                    Vec3 forward = center.subtract(position).normalize();
                    if (fitsFrame(maidBounds, position, forward, roll)
                            && fitsFrame(playerBounds, position, forward, roll)
                            && hasClearance(level, player, position)
                            && visible(level, maid, position, maidBounds, playerBounds)
                            && visible(level, player, position, playerBounds, maidBounds)) {
                        float yaw = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
                        float pitch = (float) Math.toDegrees(Math.atan2(-forward.y, forward.horizontalDistance()));
                        return new Pose(position, yaw, pitch, roll);
                    }
                }
            }
        }
        return null;
    }

    private static boolean canRender(Minecraft mc, Level level, Entity subject) {
        BlockPos block = subject.blockPosition();
        return level.hasChunkAt(block)
                && (level.isOutsideBuildHeight(block.getY()) || mc.levelRenderer.isSectionCompiled(block));
    }

    private static AABB interpolatedBounds(Level level, Entity subject, DeltaTracker deltaTracker) {
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(subject));
        return subject.getBoundingBox().move(subject.getPosition(partialTick).subtract(subject.position()));
    }

    private static boolean fitsFrame(AABB bounds, Vec3 camera, Vec3 forward, int roll) {
        Vec3 right = new Vec3(forward.z, 0.0D, -forward.x).normalize();
        Vec3 up = forward.cross(right);
        double tilt = Math.toRadians(roll);
        double cos = Math.cos(tilt);
        double absSin = Math.abs(Math.sin(tilt));
        for (double x : new double[]{bounds.minX, bounds.maxX}) {
            for (double y : new double[]{bounds.minY, bounds.maxY}) {
                for (double z : new double[]{bounds.minZ, bounds.maxZ}) {
                    Vec3 point = new Vec3(x, y, z).subtract(camera);
                    double depth = point.dot(forward);
                    double horizontal = Math.abs(point.dot(right));
                    double vertical = Math.abs(point.dot(up));
                    // Bound the extents after roll while leaving room for model animation and view bob.
                    if (depth <= 0.1D || horizontal * cos + vertical * absSin > depth * HORIZONTAL_LIMIT
                            || vertical * cos + horizontal * absSin > depth * VERTICAL_LIMIT) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean hasClearance(Level level, Entity player, Vec3 position) {
        return level.hasChunkAt(BlockPos.containing(position))
                && level.noBlockCollision(player, new AABB(position, position).inflate(CAMERA_CLEARANCE));
    }

    private static boolean visible(Level level, Entity subject, Vec3 camera, AABB bounds, AABB other) {
        Vec3 center = bounds.getCenter();
        Vec3 head = new Vec3(center.x, bounds.minY + subject.getEyeHeight(), center.z);
        return other.clip(camera, head).isEmpty() && other.clip(camera, center).isEmpty()
                && clearRay(level, subject, camera, head)
                && clearRay(level, subject, camera, center)
                && clearRay(level, subject, camera, center.add(0.0D, -bounds.getYsize() * 0.28D, 0.0D));
    }

    private static boolean clearRay(Level level, Entity subject, Vec3 camera, Vec3 target) {
        return level.clip(new ClipContext(camera, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, subject))
                .getType() == HitResult.Type.MISS
                && level.clip(new ClipContext(camera, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, subject))
                .getType() == HitResult.Type.MISS;
    }

    public record Pose(Vec3 position, float yaw, float pitch, float roll) {}
}
