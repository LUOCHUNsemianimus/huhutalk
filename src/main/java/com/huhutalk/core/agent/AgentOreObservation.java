package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 只读、有界的首铁资源发现扫描。只读取女仆附近已经加载的区块，不触发区块加载、
 * 不遍历全服，也不写入任何世界或目标状态。
 *
 * <p>每个被检查的方块都来自 {@code ServerChunkCache.getChunkNow} 返回的区块，因此读到的是
 * 原始已加载方块状态。候选方块与女仆眼睛之间的视线只使用同样的非加载型区块读取：逐格检查
 * 保守空气通道，任意非空气阻挡都会拒绝该样本，不会透视遮挡后的资源。视线无法确认的方块
 * 直接省略且不计入任何模型可见计数；只有采样位置所在区块未加载时才计入缺失。</p>
 *
 * <p>扫描只覆盖原版首块铁锭所需的白名单：原木、原版石头/圆石/深板岩、工作台/熔炉和
 * 现有铁矿。结果只代表“当前服务端已加载状态中可见的方块”，不代表可达、可挖、归属或已获得。</p>
 */
final class AgentOreObservation {

    /** 水平扫描半径（格），与现有的附近观察保持同一量级。 */
    static final int HORIZONTAL_RADIUS = 4;
    /** 垂直扫描半径（格），覆盖女仆脚下与头顶附近的少量矿脉。 */
    static final int VERTICAL_RADIUS = 4;
    /** 单次最多读取的方块位置数（显式上界；当前半径下为 441）。 */
    static final int MAX_POSITIONS = 512;
    /** 单次最多返回的可见铁矿样本数。 */
    static final int MAX_RESULTS = 6;
    /** 单次最多返回的可见原木样本数。 */
    static final int MAX_LOGS = 3;
    /** 单次最多返回的可见石头样本数。 */
    static final int MAX_STONE = 3;
    /** 单次最多返回的可见工作台/熔炉样本数。 */
    static final int MAX_STATIONS = 2;
    /** 单条视线最多推进的方块格数，防止异常长视线放大成本。 */
    static final int MAX_LOS_STEPS = 24;

    private AgentOreObservation() {
    }

    record Sample(String id, BlockPos position) {
    }

    record Scan(int positionsInspected, int chunksRead, int unloadedPositions, boolean scanTruncated,
                boolean resultsTruncated, boolean partial, List<Sample> samples) {
    }

    /** 首铁白名单里的非铁矿可见样本；{@code kind} 为 {@code log}/{@code stone}/{@code station}。 */
    record ResourceSample(String kind, String id, BlockPos position) {
    }

    record ResourceScan(int positionsInspected, int chunksRead, int unloadedPositions,
                        boolean scanTruncated, boolean ironTruncated, boolean resourcesTruncated,
                        List<Sample> ores, List<ResourceSample> resources) {

        Scan ironScan() {
            return new Scan(positionsInspected, chunksRead, unloadedPositions, scanTruncated,
                    ironTruncated, ironTruncated || unloadedPositions > 0 || scanTruncated,
                    ores);
        }

        boolean partial() {
            return unloadedPositions > 0 || scanTruncated || ironTruncated || resourcesTruncated;
        }
    }

    /**
     * 扫描女仆附近的已加载铁矿方块。调用方必须已经确认女仆与原点所在区块可用；
     * 本方法仍会逐采样位置检查区块，避免把未加载区块的读取当作观察。
     */
    static Scan scan(ServerLevel level, BlockPos origin, Vec3 eye) {
        return scanResources(level, origin, eye).ironScan();
    }

    /**
     * 一次有界扫描同时收集铁矿与首铁白名单资源，避免为每类资源重复遍历同一体积。
     * 候选方块仍必须满足与眼睛之间的保守空气通道。
     */
    static ResourceScan scanResources(ServerLevel level, BlockPos origin, Vec3 eye) {
        List<Sample> ores = new ArrayList<>();
        List<ResourceSample> resources = new ArrayList<>();
        Set<Long> chunks = new HashSet<>();
        int positions = 0;
        int unloaded = 0;
        int logs = 0;
        int stones = 0;
        int stations = 0;
        boolean scanTruncated = false;
        boolean ironTruncated = false;
        boolean resourcesTruncated = false;

        scan:
        for (int dy = -VERTICAL_RADIUS; dy <= VERTICAL_RADIUS; dy++) {
            int y = origin.getY() + dy;
            if (level.isOutsideBuildHeight(y)) {
                continue;
            }
            for (int dx = -HORIZONTAL_RADIUS; dx <= HORIZONTAL_RADIUS; dx++) {
                for (int dz = -HORIZONTAL_RADIUS; dz <= HORIZONTAL_RADIUS; dz++) {
                    if (dx * dx + dz * dz > HORIZONTAL_RADIUS * HORIZONTAL_RADIUS) {
                        continue;
                    }
                    if (positions >= MAX_POSITIONS) {
                        scanTruncated = true;
                        break scan;
                    }
                    BlockPos pos = new BlockPos(origin.getX() + dx, y, origin.getZ() + dz);
                    LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                    if (chunk == null) {
                        // 未加载区块不读取、不加载；该采样位置信息不完整。
                        unloaded++;
                        continue;
                    }
                    positions++;
                    chunks.add(chunk.getPos().toLong());
                    BlockState state = chunk.getBlockState(pos);

                    if (state.is(BlockTags.IRON_ORES)) {
                        if (!isVisible(level, eye, pos)) {
                            continue;
                        }
                        if (ores.size() >= MAX_RESULTS) {
                            ironTruncated = true;
                            continue;
                        }
                        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                        ores.add(new Sample(id, pos.immutable()));
                        continue;
                    }

                    String kind;
                    if (state.is(BlockTags.LOGS)) {
                        kind = "log";
                        if (logs >= MAX_LOGS) {
                            resourcesTruncated = true;
                            continue;
                        }
                    } else if (isVanillaStone(state)) {
                        kind = "stone";
                        if (stones >= MAX_STONE) {
                            resourcesTruncated = true;
                            continue;
                        }
                    } else if (state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE)) {
                        kind = "station";
                        if (stations >= MAX_STATIONS) {
                            resourcesTruncated = true;
                            continue;
                        }
                    } else {
                        continue;
                    }
                    if (!isVisible(level, eye, pos)) {
                        continue;
                    }
                    String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    resources.add(new ResourceSample(kind, id, pos.immutable()));
                    if ("log".equals(kind)) {
                        logs++;
                    } else if ("stone".equals(kind)) {
                        stones++;
                    } else {
                        stations++;
                    }
                }
            }
        }

        return new ResourceScan(positions, chunks.size(), unloaded, scanTruncated, ironTruncated,
                resourcesTruncated, List.copyOf(ores), List.copyOf(resources));
    }

    /** 只承认首铁白名单里的原版石料，不扩展到任意方块。 */
    static boolean isVanillaStone(BlockState state) {
        return state.is(Blocks.STONE)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.COBBLED_DEEPSLATE);
    }

    private static boolean isVisible(ServerLevel level, Vec3 eye, BlockPos pos) {
        return visibility(level, eye, pos) == Visibility.VISIBLE;
    }

    /**
     * 供近距动作复核“从女仆眼睛到该目标的保守空气通道仍成立”。它复用观察扫描同一套
     * 非加载型区块读取与 bresenham 式推进，不加载区块、不写世界；只有路径最终命中
     * 目标格且中间格全部为空气时才返回 true。
     */
    static boolean isVisibleTarget(ServerLevel level, Vec3 eye, BlockPos target) {
        return visibility(level, eye, target) == Visibility.VISIBLE;
    }

    /**
     * 从眼睛到目标方块中心的保守空气通道。只读取区块自身保存的状态，不调用可能访问
     * 相邻位置的碰撞/形状方法。目标格与起始格不要求为空气，中间格必须全部为空气。
     */
    private static Visibility visibility(ServerLevel level, Vec3 eye, BlockPos target) {
        int x = floor(eye.x);
        int y = floor(eye.y);
        int z = floor(eye.z);
        int targetX = target.getX();
        int targetY = target.getY();
        int targetZ = target.getZ();
        if (x == targetX && y == targetY && z == targetZ) {
            return Visibility.VISIBLE;
        }

        double dx = targetX + 0.5D - eye.x;
        double dy = targetY + 0.5D - eye.y;
        double dz = targetZ + 0.5D - eye.z;
        int stepX = Double.compare(dx, 0.0D);
        int stepY = Double.compare(dy, 0.0D);
        int stepZ = Double.compare(dz, 0.0D);
        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dx);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dy);
        double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dz);
        double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY
                : (stepX > 0 ? (x + 1 - eye.x) / dx : (x - eye.x) / dx);
        double tMaxY = stepY == 0 ? Double.POSITIVE_INFINITY
                : (stepY > 0 ? (y + 1 - eye.y) / dy : (y - eye.y) / dy);
        double tMaxZ = stepZ == 0 ? Double.POSITIVE_INFINITY
                : (stepZ > 0 ? (z + 1 - eye.z) / dz : (z - eye.z) / dz);

        for (int step = 0; step < MAX_LOS_STEPS; step++) {
            double t = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            if (t == Double.POSITIVE_INFINITY || t > 1.0D) {
                return Visibility.UNKNOWN;
            }
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                x += stepX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                y += stepY;
                tMaxY += tDeltaY;
            } else {
                z += stepZ;
                tMaxZ += tDeltaZ;
            }
            if (x == targetX && y == targetY && z == targetZ) {
                return Visibility.VISIBLE;
            }
            if (level.isOutsideBuildHeight(y)) {
                return Visibility.UNKNOWN;
            }
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                return Visibility.UNKNOWN;
            }
            if (!chunk.getBlockState(new BlockPos(x, y, z)).isAir()) {
                return Visibility.OCCLUDED;
            }
        }
        return Visibility.UNKNOWN;
    }

    private static int floor(double value) {
        int truncated = (int) value;
        return value < truncated ? truncated - 1 : truncated;
    }

    private enum Visibility {
        VISIBLE,
        OCCLUDED,
        UNKNOWN
    }
}
