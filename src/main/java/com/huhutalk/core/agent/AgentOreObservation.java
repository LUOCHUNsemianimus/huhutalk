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
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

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
                        List<Sample> ores, List<ResourceSample> resources, List<BlockPos> visibleBeds) {

        ResourceScan(int positionsInspected, int chunksRead, int unloadedPositions, boolean scanTruncated,
                     boolean ironTruncated, boolean resourcesTruncated, List<Sample> ores, List<ResourceSample> resources) {
            this(positionsInspected, chunksRead, unloadedPositions, scanTruncated, ironTruncated, resourcesTruncated, ores, resources, List.of());
        }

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
        return scanResources(level, origin, eye, pos -> true);
    }

    static ResourceScan scanResources(ServerLevel level, BlockPos origin, Vec3 eye, Predicate<BlockPos> direction) {
        return scanResources(level, origin, eye, direction, false);
    }

    static ResourceScan scanResources(ServerLevel level, BlockPos origin, Vec3 eye, boolean team) {
        return scanResources(level, origin, eye, pos -> true, team);
    }

    private static ResourceScan scanResources(ServerLevel level, BlockPos origin, Vec3 eye,
                                              Predicate<BlockPos> direction, boolean team) {
        // 先把本体积内所有可见候选收齐，再按与眼睛的距离为每类保留最近样本。这样
        // 扫描顺序不会让先遇到的远处样本占满配额、把更近的可用样本挤掉。
        List<Sample> allOres = new ArrayList<>();
        List<ResourceSample> allResources = new ArrayList<>();
        List<BlockPos> visibleBeds = new ArrayList<>();
        Set<Long> chunks = new HashSet<>();
        int positions = 0;
        int unloaded = 0;
        boolean scanTruncated = false;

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
                    if (!direction.test(pos)) continue;

                    if (state.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                            && isVisibleResource(level, eye, pos)) {
                        visibleBeds.add(pos.immutable());
                    }
                    if (state.is(BlockTags.IRON_ORES)) {
                        if (!isVisibleResource(level, eye, pos)) {
                            continue;
                        }
                        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                        allOres.add(new Sample(id, pos.immutable()));
                        continue;
                    }

                    String kind;
                    if (state.is(BlockTags.LOGS)) {
                        kind = "log";
                    } else if (team && AgentResourceAction.isOre(state)) {
                        kind = "ore";
                    } else if (isVanillaStone(state)) {
                        kind = "stone";
                    } else if (state.is(Blocks.CRAFTING_TABLE) || state.is(Blocks.FURNACE)) {
                        kind = "station";
                    } else {
                        continue;
                    }
                    boolean visible = "station".equals(kind) ? isVisibleTarget(level, eye, pos)
                            : isVisibleResource(level, eye, pos);
                    if (!visible) continue;
                    String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    allResources.add(new ResourceSample(kind, id, pos.immutable()));
                }
            }
        }

        allOres.sort(nearestSample(eye));
        boolean ironTruncated = allOres.size() > MAX_RESULTS;
        List<Sample> ores = List.copyOf(allOres.subList(0,
                Math.min(allOres.size(), MAX_RESULTS)));

        boolean resourcesTruncated = false;
        List<ResourceSample> resources = new ArrayList<>();
        resourcesTruncated |= appendNearest(resources, allResources, "log", MAX_LOGS, eye);
        resourcesTruncated |= appendNearest(resources, allResources, "stone", MAX_STONE, eye);
        resourcesTruncated |= appendNearest(resources, allResources, "station", MAX_STATIONS, eye);

        if (team) resourcesTruncated |= appendNearest(resources, allResources, "ore", MAX_RESULTS, eye);

        return new ResourceScan(positions, chunks.size(), unloaded, scanTruncated, ironTruncated,
                resourcesTruncated, ores, List.copyOf(resources), List.copyOf(visibleBeds));
    }

    private static Comparator<Sample> nearestSample(Vec3 eye) {
        return Comparator
                .comparingDouble((Sample sample) -> eye.distanceToSqr(
                        Vec3.atCenterOf(sample.position())))
                .thenComparing(sample -> sample.position().asLong());
    }

    /** 每类只保留最近的可见样本；返回该类是否因配额被截断。 */
    private static boolean appendNearest(List<ResourceSample> destination,
                                         List<ResourceSample> candidates, String kind, int max,
                                         Vec3 eye) {
        List<ResourceSample> group = new ArrayList<>();
        for (ResourceSample candidate : candidates) {
            if (kind.equals(candidate.kind())) {
                group.add(candidate);
            }
        }
        group.sort(Comparator
                .comparingDouble((ResourceSample sample) -> eye.distanceToSqr(
                        Vec3.atCenterOf(sample.position())))
                .thenComparing(sample -> sample.position().asLong()));
        destination.addAll(group.subList(0, Math.min(group.size(), max)));
        return group.size() > max;
    }

    /** 只承认首铁白名单里的原版石料，不扩展到任意方块。 */
    static boolean isVanillaStone(BlockState state) {
        return state.is(Blocks.STONE)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.COBBLED_DEEPSLATE);
    }

    // Try the center first, then one inset point toward each face. Every traversed cell
    // still has to be loaded and open; no target behind a fully blocking wall is exposed.
    static boolean isVisibleResource(ServerLevel level, Vec3 eye, BlockPos target) {
        if (isVisibleTarget(level, eye, target)) return true;
        Vec3 center = Vec3.atCenterOf(target);
        for (net.minecraft.core.Direction face : net.minecraft.core.Direction.values()) {
            Vec3 point = center.add(face.getStepX() * .35D, face.getStepY() * .35D, face.getStepZ() * .35D);
            if (visibility(level, eye, target, point) == Visibility.VISIBLE) return true;
        }
        return false;
    }

    /**
     * 供近距动作复核“从女仆眼睛到该目标的保守空气通道仍成立”。它复用观察扫描同一套
     * 非加载型区块读取与 bresenham 式推进，不加载区块、不写世界；只有路径最终命中
     * 目标格且中间格全部为空气时才返回 true。
     */
    static boolean isVisibleTarget(ServerLevel level, Vec3 eye, BlockPos target) {
        return visibility(level, eye, target, Vec3.atCenterOf(target)) == Visibility.VISIBLE;
    }

    static boolean isVisibleDistantResource(ServerLevel level, Vec3 eye, BlockPos target) {
        int steps = BlockPos.containing(eye).distManhattan(target);
        Vec3 center = Vec3.atCenterOf(target);
        if (visibility(level, eye, target, center, steps, true) == Visibility.VISIBLE) return true;
        for (net.minecraft.core.Direction face : net.minecraft.core.Direction.values()) {
            Vec3 point = center.add(face.getStepX() * .35D, face.getStepY() * .35D, face.getStepZ() * .35D);
            if (visibility(level, eye, target, point, steps, true) == Visibility.VISIBLE) return true;
        }
        return false;
    }

    /**
     * 从眼睛到目标方块中心的保守空气通道。只读取区块自身保存的状态，不调用可能访问
     * 相邻位置的碰撞/形状方法。目标格与起始格不要求为空气，中间格必须全部为空气。
     */
    private static Visibility visibility(ServerLevel level, Vec3 eye, BlockPos target, Vec3 point) {
        return visibility(level, eye, target, point, MAX_LOS_STEPS, false);
    }

    private static Visibility visibility(ServerLevel level, Vec3 eye, BlockPos target, Vec3 point,
                                         int maxSteps, boolean contextualSight) {
        int x = floor(eye.x);
        int y = floor(eye.y);
        int z = floor(eye.z);
        int targetX = target.getX();
        int targetY = target.getY();
        int targetZ = target.getZ();
        if (x == targetX && y == targetY && z == targetZ) {
            return Visibility.VISIBLE;
        }

        double dx = point.x - eye.x;
        double dy = point.y - eye.y;
        double dz = point.z - eye.z;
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

        for (int step = 0; step < maxSteps; step++) {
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
            BlockState state = chunk.getBlockState(new BlockPos(x, y, z));
            if (contextualSight ? state.canOcclude() : !state.isAir()) {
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
