package com.huhutalk.client.render;

import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.integration.maid.client.MaidSelfieClientHooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public final class MaidGroupSelfieCamera {
    static final float FOV = 76;
    private static final double[] TURNS = {0, 45, -45, 90, -90, 135, -135, 180};

    private MaidGroupSelfieCamera() {}

    // Composition parameters follow the v1.2.2 local NeoForge reference (57cad05).
    private static final int DIRECTIONS = 16;
    private static final double VERTICAL = Math.tan(Math.toRadians(FOV / 2)) * 0.75;
    private static final double HORIZONTAL = VERTICAL * SelfieCameraTarget.IMAGE_WIDTH
            / SelfieCameraTarget.IMAGE_HEIGHT;

    static Pose find(Minecraft mc, Entity subject, float tick, MaidSelfieFraming framing, int roll) {
        if (!(subject instanceof LivingEntity maid) || !MaidSelfieClientHooks.canPose(mc, maid)) return null;
        boolean ownerInShot = framing == MaidSelfieFraming.GROUP;
        List<LivingEntity> actors = new ArrayList<>();
        actors.add(maid);
        if (ownerInShot) {
            if (!MaidSelfieClientHooks.canPose(mc, mc.player) || mc.player.isInvisible()
                    || mc.player.distanceToSqr(maid) > MaidSelfieFraming.GROUP_MAX_DISTANCE
                    * MaidSelfieFraming.GROUP_MAX_DISTANCE) return null;
            actors.add(mc.player);
        } else {
            actors.addAll(MaidSelfieClientHooks.companions(mc, maid));
        }
        var actual = actors.stream().map(actor -> actor.getBoundingBox()
                .move(actor.getPosition(tick).subtract(actor.position()))).toList();
        Vec3 origin = actual.get(0).getCenter();
        Vec3 across = actual.size() == 1 ? Vec3.ZERO : actual.get(1).getCenter().subtract(origin);
        Vec3 facing = Vec3.directionFromRotation(0, ownerInShot ? mc.player.yBodyRot : maid.getYHeadRot());
        Vec3 direction = new Vec3(-across.z, 0, across.x).normalize();
        if (direction.lengthSqr() == 0) direction = facing;
        if (direction.dot(facing) < 0) direction = direction.reverse();
        Vec3 center = origin.add(ownerInShot ? across.scale(0.5) : Vec3.ZERO).add(0, 0.18, 0);
        double separation = across.horizontalDistance();
        if (!ownerInShot || separation <= 3) {
            Pose arranged = search(mc.level, actors, actual, center, direction, roll, 2.15, true);
            if (arranged != null || !ownerInShot) return arranged;
        }
        return search(mc.level, actors, actual, center, direction, roll, Math.max(2.4, separation * 0.65), false);
    }

    private static Pose search(Level level, List<LivingEntity> actors, List<AABB> actual,
                               Vec3 center, Vec3 heading, int roll, double distance, boolean arrange) {
        for (int i = 0; i < DIRECTIONS; i++) {
            int turn = i % 2 == 0 ? -i / 2 : (i + 1) / 2;
            Vec3 direction = heading.yRot((float) (turn * Math.PI * 2 / DIRECTIONS));
            List<AABB> bounds = arrange ? formation(level, actors, actual, center, direction) : actual;
            if (bounds.isEmpty()) continue;
            for (double height : new double[]{0.3, 0.85, 0}) {
                for (int step = 0; step < 4; step++) {
                    Vec3 camera = center.add(direction.scale(distance + 0.7 * step)).add(0, height, 0);
                    Vec3 forward = center.subtract(camera).normalize();
                    if (!level.hasChunkAt(BlockPos.containing(camera))
                            || !blocksClear(level, actors.get(0), new AABB(camera, camera).inflate(0.12))
                            || !visible(level, actors, actual, bounds, camera, forward, roll)) continue;
                    Map<Entity, Actor> placements = new HashMap<>();
                    for (int j = 0; j < actors.size(); j++) {
                        var actor = actors.get(j);
                        var box = bounds.get(j);
                        var facing = lookAt(eye(actor, box), camera, 0, 0, 0);
                        placements.put(actor, new Actor(box.getCenter().subtract(actual.get(j).getCenter()),
                                facing.yaw(), facing.pitch()));
                    }
                    return new Pose(lookAt(camera, center, 0, 0, roll), Map.copyOf(placements), new HashSet<>());
                }
            }
        }
        return null;
    }

    private static List<AABB> formation(Level level, List<LivingEntity> actors, List<AABB> actual,
                                        Vec3 center, Vec3 direction) {
        double[] lateral = switch (actors.size()) {
            case 3 -> new double[]{-0.59, -0.20, 0.56};
            case 2 -> new double[]{-0.37, 0.37};
            default -> new double[]{0};
        };
        double[] depth = actors.size() == 3 ? new double[]{0.21, -0.57, 0.01} : new double[]{0.06, -0.06};
        Vec3 right = new Vec3(-direction.z, 0, direction.x);
        List<AABB> slots = new ArrayList<>();
        double base = actual.get(0).minY;
        for (int i = 0; i < actors.size(); i++) {
            AABB original = actual.get(i);
            Vec3 delta = center.add(right.scale(lateral[i])).add(direction.scale(depth[i]))
                    .subtract(original.getCenter());
            AABB footprint = original.move(delta.x, 0, delta.z);
            LivingEntity actor = actors.get(i);
            AABB stand = null;
            for (double y : new double[]{footprint.minY, base, base + 0.5, base - 0.5, base + 1, base - 1}) {
                AABB candidate = footprint.move(0, y - footprint.minY, 0);
                if (Math.abs(y - base) <= 1 && level.hasChunkAt(BlockPos.containing(candidate.getCenter()))
                        && blocksClear(level, actor, candidate)
                        && !blocksClear(level, actor, candidate.move(0, -0.1, 0))) {
                    stand = candidate;
                    break;
                }
            }
            if (stand == null || slots.stream().anyMatch(stand::intersects)
                    || !level.getEntities(actor, stand, other -> other instanceof LivingEntity
                            && other.isAlive() && !actors.contains(other)).isEmpty()) return List.of();
            slots.add(stand);
        }
        return slots;
    }

    private static boolean blocksClear(Level level, Entity actor, AABB box) {
        return !level.getBlockCollisions(actor, box).iterator().hasNext();
    }

    private static boolean visible(Level level, List<LivingEntity> actors, List<AABB> actual, List<AABB> bounds,
                                   Vec3 camera, Vec3 forward, int roll) {
        for (int i = 0; i < actors.size(); i++) {
            LivingEntity actor = actors.get(i);
            AABB box = bounds.get(i);
            Vec3 head = eye(actor, box);
            if (!fitsFrame(box, camera, forward, roll)
                    || !clearSight(level, actor, camera, eye(actor, actual.get(i)))
                    || !clearSight(level, actor, camera, head)
                    || !clearSight(level, actor, camera, box.getCenter())) return false;
            for (int j = 0; j < bounds.size(); j++) {
                if (j != i && bounds.get(j).inflate(0.04).clip(camera, head).isPresent()) return false;
            }
        }
        return true;
    }

    private static Vec3 eye(LivingEntity entity, AABB box) {
        Vec3 center = box.getCenter();
        return new Vec3(center.x, box.minY + entity.getEyeHeight(), center.z);
    }

    private static boolean clearSight(Level level, Entity actor, Vec3 camera, Vec3 target) {
        for (var mode : List.of(ClipContext.Block.VISUAL, ClipContext.Block.COLLIDER)) {
            if (level.clip(new ClipContext(camera, target, mode, ClipContext.Fluid.NONE, actor))
                    .getType() != HitResult.Type.MISS) return false;
        }
        return true;
    }

    static boolean fitsFrame(AABB box, Vec3 camera, Vec3 forward, int roll) {
        Vec3 right = new Vec3(forward.z, 0, -forward.x).normalize();
        Vec3 up = forward.cross(right);
        double cos = Math.cos(Math.toRadians(roll));
        double sin = Math.abs(Math.sin(Math.toRadians(roll)));
        for (double x : new double[]{box.minX, box.maxX}) {
            for (double y : new double[]{box.minY, box.maxY}) {
                for (double z : new double[]{box.minZ, box.maxZ}) {
                    Vec3 corner = new Vec3(x, y, z).subtract(camera);
                    double depth = corner.dot(forward);
                    double horizontal = Math.abs(corner.dot(right));
                    double vertical = Math.abs(corner.dot(up));
                    if (depth <= 0.1 || horizontal * cos + vertical * sin > HORIZONTAL * depth
                            || vertical * cos + horizontal * sin > VERTICAL * depth) return false;
                }
            }
        }
        return true;
    }

    public record Actor(Vec3 offset, float yaw, float pitch) {}

    record Pose(MaidVideoCamera.View lens, Map<Entity, Actor> actors, Set<Entity> rendered) {}

    static MaidVideoCamera.View solo(Minecraft mc, Entity subject, Vec3 focus, double yaw,
                                    MaidSelfieFraming framing, VideoCameraAngles angles) {
        boolean auto = framing == MaidSelfieFraming.SCENIC;
        double best = -1;
        Vec3 selected = null;
        double distance = framing.isScenic() ? 1.35 : 1.8;
        for (double turn : auto ? TURNS : new double[]{0}) {
            double heading = yaw + Math.toRadians(turn);
            Vec3 camera = focus.add(-Math.sin(heading) * distance, 0.35, Math.cos(heading) * distance);
            if (!clear(mc, subject, focus, camera)) continue;
            Vec3 background = focus.add(focus.subtract(camera).normalize().scale(12));
            double depth = trace(mc, subject, focus, background).getLocation().distanceToSqr(focus);
            if (depth > best) {
                selected = camera;
                best = depth;
            }
        }
        return selected == null ? null : lookAt(selected, focus, angles.yaw(), angles.pitch(), angles.roll());
    }

    private static MaidVideoCamera.View lookAt(Vec3 camera, Vec3 focus, int yaw, int pitch, int roll) {
        Vec3 look = focus.subtract(camera);
        return new MaidVideoCamera.View(camera, yaw + (float) Math.toDegrees(Math.atan2(-look.x, look.z)),
                pitch - (float) Math.toDegrees(Math.atan2(look.y, look.horizontalDistance())), roll);
    }

    private static boolean clear(Minecraft mc, Entity subject, Vec3 from, Vec3 to) {
        return trace(mc, subject, from, to).getType() == HitResult.Type.MISS;
    }

    private static HitResult trace(Minecraft mc, Entity subject, Vec3 from, Vec3 to) {
        return mc.level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, subject));
    }
}
