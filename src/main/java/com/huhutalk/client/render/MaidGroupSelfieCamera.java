package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.voice.MaidSelfieFraming;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finds a detached camera and render-only positions for a portrait photo. */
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

    static Pose find(Minecraft mc, EntityMaid maid, DeltaTracker deltaTracker, int roll, boolean includePlayer) {
        var player = mc.player;
        var level = mc.level;
        if (player == null || level == null || !maid.isOwnedBy(player)
                || !validActor(mc, level, maid) || (includePlayer && (player.isInvisible() || !validActor(mc, level, player)))) {
            return null;
        }

        List<LivingEntity> people = new ArrayList<>();
        people.add(maid);
        if (includePlayer) {
            people.add(player);
        } else {
            double radius = 4.0D;
            double ownerRange = MaidSelfieFraming.GROUP_MAX_DISTANCE;
            level.getEntitiesOfClass(EntityMaid.class, maid.getBoundingBox().inflate(radius), other ->
                            other != maid && other.isOwnedBy(player) && !other.isHomeModeEnable()
                                    && !other.isOrderedToSit() && !other.isMaidInSittingPose()
                                    && other.distanceToSqr(maid) <= radius * radius
                                    && other.distanceToSqr(player) <= ownerRange * ownerRange
                                    && validActor(mc, level, other))
                    .stream().sorted(Comparator.<EntityMaid>comparingDouble(player::distanceToSqr)
                            .thenComparingDouble(maid::distanceToSqr)
                            .thenComparing(Entity::getUUID)).limit(2).forEach(people::add);
        }
        List<AABB> actual = people.stream().map(person -> interpolatedBounds(level, person, deltaTracker)).toList();
        Vec3 across = people.size() > 1 ? actual.get(1).getCenter().subtract(actual.getFirst().getCenter()) : Vec3.ZERO;
        Vec3 facing = Vec3.directionFromRotation(0.0F, includePlayer ? player.yBodyRot : maid.getYHeadRot());
        Vec3 side = new Vec3(-across.z, 0.0D, across.x).normalize();
        if (side.lengthSqr() == 0.0D) {
            side = facing;
        } else if (side.dot(facing) < 0.0D) {
            side = side.scale(-1.0D);
        }
        Vec3 center = includePlayer ? actual.getFirst().getCenter().lerp(actual.get(1).getCenter(), 0.5D)
                : actual.getFirst().getCenter();
        center = center.add(0, 0.18D, 0);
        double separation = Math.hypot(across.x, across.z);

        if (!includePlayer || separation <= 3.0D) {
            Pose close = findPose(level, people, actual, center, side, roll, true, 2.15D);
            if (close != null || !includePlayer) {
                return close;
            }
        }
        // Keep the existing nearby player photo available even on terrain without two adjacent feet positions.
        return findPose(level, people, actual, center, side, roll, false, Math.max(2.4D, separation * 0.65D));
    }

    private static boolean validActor(Minecraft mc, Level level, LivingEntity actor) {
        return actor.level() == level && actor.isAlive() && !actor.isRemoved() && !actor.isSpectator()
                && !actor.isInvisibleTo(mc.player) && !actor.isPassenger() && !actor.isSleeping()
                && canRender(mc, level, actor);
    }

    private static Pose findPose(Level level, List<LivingEntity> people, List<AABB> actual, Vec3 center,
                                 Vec3 side, int roll, boolean arrange, double nearDistance) {
        for (int i = 0; i < DIRECTIONS; i++) {
            int step = (i % 2 == 0 ? -i : i + 1) / 2;
            Vec3 direction = side.yRot((float) (step * 2.0D * Math.PI / DIRECTIONS));
            Vec3 right = new Vec3(-direction.z, 0, direction.x);
            List<AABB> bounds = arrange ? arrange(level, people, actual, center, right, direction) : actual;
            if (bounds.isEmpty()) {
                continue;
            }
            for (double height : HEIGHT_OFFSETS) {
                for (int distanceStep = 0; distanceStep < 4; distanceStep++) {
                    Vec3 camera = center.add(direction.scale(nearDistance + distanceStep * 0.7D)).add(0, height, 0);
                    Vec3 forward = center.subtract(camera).normalize();
                    if (!hasClearance(level, people.getFirst(), camera)
                            || !fitsSubjects(level, people, actual, bounds, camera, forward, roll)) {
                        continue;
                    }
                    Map<Entity, Actor> actors = new HashMap<>();
                    for (int index = 0; index < people.size(); index++) {
                        LivingEntity person = people.get(index);
                        AABB box = bounds.get(index);
                        Vec3 eye = eye(person, box);
                        Vec3 look = camera.subtract(eye);
                        actors.put(person, new Actor(box.getCenter().subtract(actual.get(index).getCenter()),
                                yaw(look), pitch(look)));
                    }
                    return new Pose(camera, yaw(forward), pitch(forward), roll, people.getFirst(),
                            Map.copyOf(actors), new HashSet<>());
                }
            }
        }
        return null;
    }

    private static List<AABB> arrange(Level level, List<LivingEntity> people, List<AABB> actual,
                                      Vec3 center, Vec3 right, Vec3 direction) {
        int size = people.size();
        double[] slots = switch (size) {
            case 3 -> new double[]{-0.59D, -0.20D, 0.56D};
            case 2 -> new double[]{-0.37D, 0.37D};
            default -> new double[]{0.0D};
        };
        double[] depth = size == 3 ? new double[]{0.21D, -0.57D, 0.01D}
                : new double[]{0.06D, -0.06D};
        List<AABB> placed = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            var person = people.get(i);
            AABB original = actual.get(i);
            Vec3 anchor = center.add(right.scale(slots[i])).add(direction.scale(depth[i]));
            Vec3 oldCenter = original.getCenter();
            AABB footprint = original.move(anchor.x - oldCenter.x, 0, anchor.z - oldCenter.z);
            AABB stand = standAt(level, person, footprint, actual.getFirst().minY);
            if (stand == null || placed.stream().anyMatch(box -> box.intersects(stand))
                    || !level.getEntities(person, stand, other -> other instanceof LivingEntity
                            && !people.contains(other) && other.isAlive()).isEmpty()) {
                return List.of();
            }
            placed.add(stand);
        }
        return placed;
    }

    private static AABB standAt(Level level, LivingEntity actor, AABB footprint, double baseY) {
        for (double y : new double[]{footprint.minY, baseY, baseY + 0.5D, baseY - 0.5D, baseY + 1, baseY - 1}) {
            if (Math.abs(y - baseY) > 1.0D) continue;
            AABB stand = footprint.move(0, y - footprint.minY, 0);
            if (level.hasChunkAt(BlockPos.containing(stand.getCenter()))
                    && level.noBlockCollision(actor, stand)
                    && !level.noBlockCollision(actor, stand.move(0, -0.10D, 0))) {
                return stand;
            }
        }
        return null;
    }

    private static boolean fitsSubjects(Level level, List<LivingEntity> people, List<AABB> actual,
                                        List<AABB> bounds, Vec3 camera, Vec3 forward, int roll) {
        for (int i = 0; i < people.size(); i++) {
            LivingEntity person = people.get(i);
            AABB box = bounds.get(i);
            Vec3 head = eye(person, box);
            if (!fitsFrame(box, camera, forward, roll)
                    || !clearRay(level, person, camera, eye(person, actual.get(i)))
                    || !clearRay(level, person, camera, head)
                    || !clearRay(level, person, camera, box.getCenter())) {
                return false;
            }
            for (int j = 0; j < bounds.size(); j++) {
                if (i != j && bounds.get(j).inflate(0.04D).clip(camera, head).isPresent()) return false;
            }
        }
        return true;
    }

    private static Vec3 eye(LivingEntity actor, AABB bounds) {
        Vec3 center = bounds.getCenter();
        return new Vec3(center.x, bounds.minY + actor.getEyeHeight(), center.z);
    }

    private static float yaw(Vec3 look) {
        return (float) Math.toDegrees(Math.atan2(-look.x, look.z));
    }

    private static float pitch(Vec3 look) {
        return (float) Math.toDegrees(Math.atan2(-look.y, look.horizontalDistance()));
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

    private static boolean clearRay(Level level, Entity subject, Vec3 camera, Vec3 target) {
        return level.clip(new ClipContext(camera, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, subject))
                .getType() == HitResult.Type.MISS
                && level.clip(new ClipContext(camera, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, subject))
                .getType() == HitResult.Type.MISS;
    }

    public record Actor(Vec3 offset, float yaw, float pitch) {}

    public record Pose(Vec3 position, float yaw, float pitch, float roll, Entity photographer,
                       Map<Entity, Actor> actors, Set<Entity> rendered) {
        boolean allRendered() {
            return rendered.containsAll(actors.keySet());
        }
    }
}
