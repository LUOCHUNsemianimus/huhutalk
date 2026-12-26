package com.huhutalk.client.render;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * 背景自拍的有界选景：只在客户端已加载区块内比较女仆身后的 8 个朝向。
 *
 * <p>以当前身体朝向的反方向为候选索引 0，再每 45° 生成其余候选。每个方向发射
 * 7 条 VISUAL 射线（五条水平、两条高低），射线长度先按已加载区块边界做有界步进收短，
 * 再做一次 {@link BlockGetter#clip(ClipContext)}。2.5 格内的近墙扣分；3 格以上的可见
 * 中景随距离逐渐加分并在 16 格饱和，露天空/未加载区域不加分。最高分与当前方向很接近时
 * 保持索引 0，避免每次拍照都小幅转向。</p>
 */
final class MaidSelfieScenery {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int DIRECTIONS = 8;
    /** 身后取景的最远距离。 */
    private static final double MAX_DISTANCE = 32.0D;
    /** 小于该距离视为贴脸近墙，整组水平射线也确认被挡时才扣分。 */
    private static final double NEAR_WALL_DISTANCE = 2.5D;
    /** 中景奖励在此距离饱和。 */
    private static final double MIDGROUND_SATURATION_DISTANCE = 16.0D;
    /** 中景方向单条射线最多贡献的分数。 */
    private static final double MIDGROUND_MAX_SCORE = 3.0D;
    /** 射线长度按整格有界步进，绝不为选景加载区块或跨越未加载边界。 */
    private static final double LOADED_STEP = 1.0D;
    /**
     * 三条主水平射线之外，再补两条中间方向射线覆盖走道斜侧壁和开口，
     * 便于把“有墙的窄通道”与“整面近墙”区分开。
     */
    private static final float[] HORIZONTAL_YAW_OFFSETS = {-30.0F, -15.0F, 0.0F, 15.0F, 30.0F};
    /** 两条纵向射线的相对俯仰。 */
    private static final float[] VERTICAL_PITCH_OFFSETS = {12.0F, -12.0F};
    /** 分数接近当前方向时的保持阈值。 */
    private static final double CURRENT_DIRECTION_MARGIN = 0.75D;

    private MaidSelfieScenery() {
    }

    /**
     * 选择相对当前身体朝向的背景方向索引（0..7，每 45°；0 表示不转身）。
     * 无法读取世界时返回 -1，由调用方保持原身体朝向。
     */
    static int selectDirection(EntityMaid maid) {
        if (maid == null || maid.level() == null || !maid.isAlive() || maid.isRemoved()) {
            return -1;
        }
        Level level = maid.level();
        Vec3 eye = maid.getEyePosition();
        // 索引 0 = 当前身体朝向的反方向（身后），之后每 45°；不量化原始 yaw。
        float baseBackgroundYaw = maid.yBodyRot + 180.0F;
        double[] scores = new double[DIRECTIONS];
        int best = 0;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < DIRECTIONS; i++) {
            scores[i] = scoreDirection(level, maid, eye, baseBackgroundYaw + i * 45.0F);
            if (scores[i] > bestScore) {
                bestScore = scores[i];
                best = i;
            }
        }
        // 分数很接近时保持索引 0：选景只做有界微调，不追逐噪声。
        int chosen = bestScore <= scores[0] + CURRENT_DIRECTION_MARGIN ? 0 : best;
        LOGGER.debug("[HuhuTalk/Selfie] scenery current=0 chosen={} scores={}", chosen, scores);
        return chosen;
    }

    /** 单个背景方向整组射线的累计分数；近天花板/侧壁要由整组确认才扣分。 */
    private static double scoreDirection(Level level, EntityMaid maid, Vec3 eye, float directionYaw) {
        int horizontalCount = HORIZONTAL_YAW_OFFSETS.length;
        int totalRays = horizontalCount + VERTICAL_PITCH_OFFSETS.length;
        double[] distances = new double[totalRays];
        int index = 0;
        for (float yawOffset : HORIZONTAL_YAW_OFFSETS) {
            distances[index++] = hitDistance(level, maid, eye, directionYaw + yawOffset, 0.0F);
        }
        for (float pitchOffset : VERTICAL_PITCH_OFFSETS) {
            distances[index++] = hitDistance(level, maid, eye, directionYaw, pitchOffset);
        }
        int nearCount = 0;
        for (double distance : distances) {
            if (distance >= 0.0D && distance < NEAR_WALL_DISTANCE) {
                nearCount++;
            }
        }
        // 中线被挡，或整组多数射线都被挡，才把近距命中当作背景墙。
        double centerDistance = distances[horizontalCount / 2];
        boolean centerBlocked = centerDistance >= 0.0D && centerDistance < NEAR_WALL_DISTANCE;
        boolean groupWall = centerBlocked || nearCount * 2 > totalRays;

        double score = 0.0D;
        for (int i = 0; i < totalRays; i++) {
            double distance = distances[i];
            if (distance < 0.0D) {
                // 露天空/未知：不加分，也不冒充候选地标。
                continue;
            }
            if (distance < NEAR_WALL_DISTANCE) {
                // 只有整组确认是墙时才扣；单条近天花板/侧壁不拖累开阔通道。
                if (groupWall) {
                    score += nearWallPenalty(distance);
                }
                continue;
            }
            score += midgroundScore(distance);
        }
        return score;
    }

    /** 近墙单条约 -2 到 -4：越贴脸扣得越多。 */
    private static double nearWallPenalty(double distance) {
        return -(2.0D + (NEAR_WALL_DISTANCE - distance) * 0.8D);
    }

    /** 3 格以上的可见中景随距离增加，16 格饱和在约 3 分。 */
    private static double midgroundScore(double distance) {
        double progress = Math.min(1.0D,
                (distance - NEAR_WALL_DISTANCE) / (MIDGROUND_SATURATION_DISTANCE - NEAR_WALL_DISTANCE));
        return MIDGROUND_MAX_SCORE * Math.max(0.0D, progress);
    }

    /** 单条射线到首个可见方块的距离；天空、未知或空气返回 -1。 */
    private static double hitDistance(Level level, EntityMaid maid, Vec3 eye,
                                      float yawDegrees, float pitchDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        double pitch = Math.toRadians(pitchDegrees);
        double horizontal = Math.cos(pitch);
        Vec3 direction = new Vec3(-Math.sin(yaw) * horizontal,
                Math.sin(pitch), Math.cos(yaw) * horizontal);
        Vec3 end = loadedRayEnd(level, eye, direction, MAX_DISTANCE);
        if (end == null) {
            return -1.0D;
        }
        BlockHitResult hit = level.clip(new ClipContext(
                eye, end, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, maid));
        if (hit.getType() == HitResult.Type.MISS) {
            return -1.0D;
        }
        BlockPos pos = hit.getBlockPos();
        if (level.getBlockState(pos).isAir()) {
            return -1.0D;
        }
        return hit.getLocation().distanceTo(eye);
    }

    /**
     * 把射线截止到已加载区块边界：先确认起点区块已加载，再按整格步进，
     * 遇到第一个未加载位置立即停止；不触发区块请求，不做多次世界渲染。
     */
    private static Vec3 loadedRayEnd(Level level, Vec3 from, Vec3 direction, double maxDistance) {
        if (!level.hasChunkAt(BlockPos.containing(from))) {
            return null;
        }
        double lastLoaded = -1.0D;
        for (double distance = LOADED_STEP; distance <= maxDistance; distance += LOADED_STEP) {
            Vec3 point = from.add(direction.scale(distance));
            BlockPos pos = BlockPos.containing(point);
            if (!level.hasChunkAt(pos)) {
                break;
            }
            lastLoaded = distance;
        }
        return lastLoaded < 0.0D ? null : from.add(direction.scale(lastLoaded));
    }
}
