package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayDeque;
import java.util.function.BiPredicate;

/**
 * 只读、有界的可见落脚候选观察。用于起点附近没有可见原料时，给模型少量可以亲自走去的
 * 观察方向，避免它只能原地 wait。
 *
 * <p>候选只来自 {@code ServerChunkCache.getChunkNow} 返回的已加载区块，不触发区块加载。
 * 每个候选都要求脚部与头部无碰撞、脚下有实心且无流体的支撑、没有明显危险的底部，并且从
 * 女仆眼睛到脚部站位之间存在与 {@link AgentOreObservation} 相同的保守空气通道。结果只表示
 * “当前已加载、可见、站得下的少量位置”，不表示可达、可寻路或已被保留；实际移动仍由普通
 * {@code navigate} 按原有距离、路径、预算和回执复核。</p>
 *
 * <p>当首铁前置已经需要石料或铁矿时，还会在同样的八个方位、三档距离的列上做少量有界视线
 * 抽样：只承认与女仆眼睛之间空气通道成立、且紧邻一个已复核安全站位的裸露资源方块。
 * 埋藏或被遮挡的资源不会被读取结果暴露，也不会出现在输出中。没有命中时仍返回尽量方位
 * 不同的探索候选，优先中远距离，避免只在最近到达点附近来回。</p>
 */
final class AgentScoutObservation {

    /** 候选与本卡导航上限之间留出余量，避免给出超出普通导航距离的位置。 */
    static final int MIN_DISTANCE = 4;
    static final int MAX_DISTANCE = 10;
    /** 单次最多返回的探索候选数。 */
    static final int MAX_CANDIDATES = 6;
    /** 单次最多返回的朝资源站位候选数。 */
    static final int MAX_APPROACHES = 3;
    /** 每个方位距离列最多做的资源视线抽样数，保证抽样均匀且总量有界。 */
    private static final int MAX_RESOURCE_SIGHT_PER_COLUMN = 2;
    private static final int LOG_SCOUT_RADIUS = 12;
    private static final int LOG_SCOUT_HEIGHT = 5;
    private static final int LOG_SIGHT_LIMIT = 48;
    /** 每个方位只取近、中、远三档，保持“4–10 格邻近方位抽样”。 */
    private static final int[] SAMPLE_DISTANCES = {MIN_DISTANCE, 7, MAX_DISTANCE};
    /** 在同一列内优先尝试与女仆脚部同一高度，再向上下小幅搜索。 */
    private static final int[] VERTICAL_OFFSETS = {0, 1, -1, 2, -2, 3, -3, 4, -4};
    /** 八个基本方位，斜向按 1/√2 折算为整数偏移。 */
    private static final int[][] BEARING_VECTORS = {
            {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}
    };
    /** 资源邻近的安全站位偏移：资源正上方以及四个水平相邻格。 */
    private static final int[][] APPROACH_STAND_OFFSETS = {
            {0, 1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private static final int[][] LOG_STAND_OFFSETS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1},
            {1, -1, 0}, {-1, -1, 0}, {0, -1, 1}, {0, -1, -1},
            {1, -2, 0}, {-1, -2, 0}, {0, -2, 1}, {0, -2, -1},
            {2, 0, 0}, {-2, 0, 0}, {0, 0, 2}, {0, 0, -2},
            {2, -1, 0}, {-2, -1, 0}, {0, -1, 2}, {0, -1, -2}
    };

    private AgentScoutObservation() {
    }

    static boolean endsAt(Path path, BlockPos target) {
        return path != null && path.canReach() && path.getEndNode() != null
                && path.getEndNode().asBlockPos().equals(target);
    }

    static boolean makesProgress(BlockPos origin, BlockPos target, BlockPos pos) {
        return origin.distSqr(pos) >= 4.0D && pos.distSqr(target) + 4.0D < origin.distSqr(target);
    }

    /** 当前阶段真正需要靠近的资源；{@code none} 表示还没有能挖它的镐。 */
    enum ResourceTarget {
        NONE("none"),
        LOG("log"),
        STONE("stone"),
        IRON("iron");

        private final String jsonName;

        ResourceTarget(String jsonName) {
            this.jsonName = jsonName;
        }

        String jsonName() {
            return jsonName;
        }
    }

    /** 列内找到的一个安全落脚点；方位与距离仅用于选择多样性。 */
    record Foothold(BlockPos position, int bearing, int distance) {
    }

    /** 一个从真实可见资源出发、可站立的接近候选；不承诺可达或可挖。 */
    record Approach(String kind, String id, BlockPos resource, BlockPos stand) {
    }

    /**
     * 一次有界抽样；{@code unloadedColumns} 仅用于标记观察不完整，不把未加载区块当作候选。
     */
    record Scan(int columnsSampled, int unloadedColumns, ResourceTarget target,
                List<Approach> approaches, List<BlockPos> candidates,
                List<Foothold> footholds, List<BlockPos> caveStands) {
        Scan {
            approaches = approaches == null ? List.of() : List.copyOf(approaches);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            footholds = footholds == null ? List.of() : List.copyOf(footholds);
            caveStands = caveStands == null ? List.of() : List.copyOf(caveStands);
        }

        Scan(int columnsSampled, int unloadedColumns, ResourceTarget target,
             List<Approach> approaches, List<BlockPos> candidates, List<Foothold> footholds) {
            this(columnsSampled, unloadedColumns, target, approaches, candidates, footholds, List.of());
        }

        Scan(int columnsSampled, int unloadedColumns, ResourceTarget target,
             List<Approach> approaches, List<BlockPos> candidates) {
            this(columnsSampled, unloadedColumns, target, approaches, candidates, List.of());
        }
    }

    /**
     * 按当前前置选择资源阶段：木料链还缺料时先找可见原木，然后才是木镐能挖的石头，
     * 最后是石镐能挖的铁矿；已有粗铁后不再把任何矿物当作当前资源目标。未知不作肯定，
     * 只有真实工具与真实缺口事实才进入阶段。
     */
    static ResourceTarget target(boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                                 boolean hasRawIron) {
        return target(hasStoneCapablePickaxe, hasIronPickaxe, hasRawIron, false);
    }

    static ResourceTarget target(boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                                 boolean hasRawIron, boolean needsWood) {
        if (needsWood) {
            return ResourceTarget.LOG;
        }
        if (!hasStoneCapablePickaxe) {
            return ResourceTarget.NONE;
        }
        if (!hasIronPickaxe) {
            return ResourceTarget.STONE;
        }
        return hasRawIron ? ResourceTarget.NONE : ResourceTarget.IRON;
    }

    static Scan scan(ServerLevel level, BlockPos origin, Vec3 eye, List<BlockPos> recentArrivals,
                     ResourceTarget requestedTarget) {
        return scan(level, origin, eye, recentArrivals, List.of(), requestedTarget);
    }

    static Scan scan(ServerLevel level, BlockPos origin, Vec3 eye, List<BlockPos> recentArrivals,
                     List<BlockPos> exploredPlaces, ResourceTarget requestedTarget) {
        return scan(level, origin, eye, recentArrivals, exploredPlaces, requestedTarget, null);
    }

    static Scan scan(ServerLevel level, BlockPos origin, Vec3 eye, List<BlockPos> recentArrivals,
                     List<BlockPos> exploredPlaces, ResourceTarget requestedTarget,
                     AgentProspectStair.State stair) {
        List<Foothold> footholds = new ArrayList<>();
        Set<Long> seenColumns = new HashSet<>();
        int sampled = 0;
        int unloaded = 0;

        for (int distance : SAMPLE_DISTANCES) {
            for (int bearingIndex = 0; bearingIndex < BEARING_VECTORS.length; bearingIndex++) {
                int[] bearing = BEARING_VECTORS[bearingIndex];
                boolean diagonal = bearing[0] != 0 && bearing[1] != 0;
                int step = diagonal ? (int) Math.round(distance / Math.sqrt(2.0D)) : distance;
                BlockPos column = origin.offset(step * bearing[0], 0, step * bearing[1]);
                if (!level.getWorldBorder().isWithinBounds(column) || !seenColumns.add(column.asLong())) {
                    continue;
                }
                LevelChunk chunk = level.getChunkSource()
                        .getChunkNow(column.getX() >> 4, column.getZ() >> 4);
                if (chunk == null) {
                    // 未加载区块不读取、不加载；该方位没有被当作候选。
                    unloaded++;
                    continue;
                }
                sampled++;
                for (int verticalOffset : VERTICAL_OFFSETS) {
                    int y = origin.getY() + verticalOffset;
                    if (level.isOutsideBuildHeight(y - 1) || level.isOutsideBuildHeight(y)
                            || level.isOutsideBuildHeight(y + 1)) {
                        continue;
                    }
                    BlockPos feetPos = new BlockPos(column.getX(), y, column.getZ());
                    if (recentArrivals.contains(feetPos)
                            || isNear(feetPos, exploredPlaces, AgentResourceMemory.DEDUPE_DISTANCE)) {
                        continue;
                    }
                    if (!isUsableStand(level, feetPos)) {
                        continue;
                    }
                    if (!AgentOreObservation.isVisibleTarget(level, eye, feetPos)) {
                        continue;
                    }
                    footholds.add(new Foothold(feetPos.immutable(), bearingIndex, distance));
                    // 每列只取一个站位，避免同一方位刷满候选列表。
                    break;
                }
            }
        }

        ResourceTarget target = requestedTarget == null ? ResourceTarget.NONE : requestedTarget;
        List<Approach> approaches = switch (target) {
            case LOG -> findLogApproaches(level, origin, eye, recentArrivals);
            case STONE, IRON -> findApproaches(level, origin, eye, recentArrivals, target);
            case NONE -> List.of();
        };
        List<BlockPos> approachStands = new ArrayList<>(approaches.size());
        for (Approach approach : approaches) {
            approachStands.add(approach.stand());
        }
        List<BlockPos> candidates = selectExplorationCandidates(footholds, approachStands,
                BEARING_VECTORS.length);
        if (candidates.isEmpty() && approaches.isEmpty()) {
            candidates = localCandidates(origin, recentArrivals, exploredPlaces,
                    (from, to) -> localStep(level, from, to, eye));
        }
        List<BlockPos> visits = exploredPlaces != null && !exploredPlaces.isEmpty() ? exploredPlaces : recentArrivals;
        if (visits != null && !visits.isEmpty()) {
            AgentSearchProgress progress = new AgentSearchProgress(visits.get(0), 16);
            for (BlockPos visited : visits) progress.observe(visited);
            progress.observe(origin);
            candidates = progress.rank(candidates, pos -> true);
        }
        candidates = candidates.subList(0, Math.min(MAX_CANDIDATES, candidates.size()));
        List<BlockPos> caves = target == ResourceTarget.STONE || target == ResourceTarget.IRON
                ? AgentCaveObservation.scan(level, origin, eye, stair) : List.of();
        return new Scan(sampled, unloaded, target, approaches, candidates, footholds, caves);
    }

    /** Reorder only existing observed exploration stands, before the bounded snapshot is made. */
    static Scan preferAwayFromOrigin(Scan scan, BlockPos maid, AgentGoal.Origin home,
                                     net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
                                     AgentResourceMemory.State memory, boolean firstIron) {
        if (scan == null || maid == null || home == null || home.position() == null
                || home.dimension() == null || !home.dimension().equals(dimension) || !firstIron
                || (scan.target() != ResourceTarget.STONE && scan.target() != ResourceTarget.IRON)
                || AgentProspectGuard.surfaceCheck(home, dimension, maid).allowed()) {
            return scan;
        }
        List<BlockPos> stands;
        if (scan.footholds().isEmpty()) {
            stands = new ArrayList<>(scan.candidates());
        } else {
            List<Foothold> usable = new ArrayList<>();
            for (Foothold foothold : scan.footholds()) {
                if (memory == null || !memory.isFailed(foothold.position(), maid)) {
                    usable.add(foothold);
                }
            }
            List<BlockPos> excluded = new ArrayList<>();
            for (Approach approach : scan.approaches()) excluded.add(approach.stand());
            stands = new ArrayList<>(selectExplorationCandidates(usable, excluded, usable.size()));
        }
        stands.removeIf(pos -> memory != null && memory.isFailed(pos, maid));
        stands = preferAwayFromOrder(stands, maid, home, dimension);
        return new Scan(scan.columnsSampled(), scan.unloadedColumns(), scan.target(), scan.approaches(),
                stands.subList(0, Math.min(stands.size(), MAX_CANDIDATES)), scan.footholds(), scan.caveStands());
    }

    static List<BlockPos> preferAwayFromOrder(List<BlockPos> candidates, BlockPos maid, AgentGoal.Origin home,
                                             net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        if (home == null || home.position() == null || !dimension.equals(home.dimension())) return candidates;
        List<BlockPos> stands = new ArrayList<>(candidates);
        long start = horizontalDistanceSquared(maid, home.position());
        stands.sort(Comparator
                .comparing((BlockPos pos) -> !AgentProspectGuard.surfaceCheck(home, dimension, pos).allowed())
                .thenComparing(pos -> horizontalDistanceSquared(pos, home.position()) < start + 4L));
        return stands;
    }

    static List<BlockPos> explorationStands(Scan scan) {
        var stands = new java.util.LinkedHashSet<>(scan.candidates());
        for (Foothold foothold : scan.footholds()) stands.add(foothold.position());
        return List.copyOf(stands);
    }

    static long horizontalDistanceSquared(BlockPos left, BlockPos right) {
        long dx = (long) left.getX() - right.getX();
        long dz = (long) left.getZ() - right.getZ();
        return dx * dx + dz * dz;
    }

    /** Bounded cardinal flood fill: every transition must independently be a safe natural step. */
    static List<BlockPos> localCandidates(BlockPos origin, List<BlockPos> recent,
                                          List<BlockPos> explored,
                                          BiPredicate<BlockPos, BlockPos> canStep) {
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        List<Foothold> found = new ArrayList<>();
        queue.add(origin);
        seen.add(origin);
        int[][] directions = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}};
        while (!queue.isEmpty()) {
            BlockPos from = queue.removeFirst();
            for (int[] direction : directions) {
                for (int dy : new int[]{0, 1, -1}) {
                    BlockPos to = from.offset(direction[0], dy, direction[1]);
                    int dx = to.getX() - origin.getX();
                    int dz = to.getZ() - origin.getZ();
                    if (dx * dx + dz * dz > 9
                            || Math.abs(to.getY() - origin.getY()) > 3
                            || seen.contains(to) || !canStep.test(from, to)) {
                        continue;
                    }
                    seen.add(to);
                    queue.addLast(to);
                    // Even from the nearest edge of the origin block, the ordinary arrival
                    // radius must not already include this target.
                    double nearestX = Math.max(0.0D, Math.abs(dx) - 0.5D);
                    double nearestZ = Math.max(0.0D, Math.abs(dz) - 0.5D);
                    if (nearestX * nearestX + nearestZ * nearestZ <= 2.25D
                            || (recent != null && recent.contains(to))
                            || isNear(to, explored, AgentResourceMemory.DEDUPE_DISTANCE)) {
                        continue;
                    }
                    int bearing = (int) Math.round(Math.atan2(dz, dx) * 4.0D / Math.PI);
                    found.add(new Foothold(to, bearing, dx * dx + dz * dz));
                }
            }
        }
        return selectExplorationCandidates(found, List.of(), MAX_CANDIDATES);
    }

    private static boolean localStep(ServerLevel level, BlockPos from, BlockPos to, Vec3 eye) {
        if (!isLocalStand(level, to) || !AgentOreObservation.isVisibleTarget(level, eye, to)) {
            return false;
        }
        // A one-block ascent needs an extra clear block over the departure point.
        return to.getY() <= from.getY() || isLoadedOpen(level, from.above(2));
    }

    private static boolean isLoadedOpen(ServerLevel level, BlockPos pos) {
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return false;
        }
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) {
            return false;
        }
        return isClearBodyCell(level, pos, chunk.getBlockState(pos));
    }

    private static boolean isLocalStand(ServerLevel level, BlockPos pos) {
        if (!isLoadedOpen(level, pos) || !isLoadedOpen(level, pos.above())
                || !level.isInWorldBounds(pos.below())) {
            return false;
        }
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        BlockState support = chunk.getBlockState(pos.below());
        return support.getFluidState().isEmpty() && !isDangerous(support)
                && (isSafeSupport(support) || support.is(BlockTags.LEAVES))
                && support.isCollisionShapeFullBlock(level, pos.below());
    }

    /**
     * 在同样的有界采样列内寻找当前阶段匹配、且从女仆眼睛确实可见的裸露资源，并为每个
     * 资源找出一个紧邻的安全站位。只有资源视线成立时才输出；埋藏或被遮挡的方块不会
     * 产生任何输出。每列视线抽样有固定上限，找到足够候选即停止。
     */
    private static List<Approach> findLogApproaches(ServerLevel level, BlockPos origin, Vec3 eye,
                                                    List<BlockPos> recentArrivals) {
        List<BlockPos> logs = new ArrayList<>();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dx = -LOG_SCOUT_RADIUS; dx <= LOG_SCOUT_RADIUS; dx++) {
            for (int dz = -LOG_SCOUT_RADIUS; dz <= LOG_SCOUT_RADIUS; dz++) {
                if (dx * dx + dz * dz > LOG_SCOUT_RADIUS * LOG_SCOUT_RADIUS) continue;
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (!level.getWorldBorder().isWithinBounds(pos.set(x, origin.getY(), z))) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                if (chunk == null) continue;
                for (int dy = -LOG_SCOUT_HEIGHT; dy <= LOG_SCOUT_HEIGHT; dy++) {
                    int y = origin.getY() + dy;
                    if (!level.isOutsideBuildHeight(y) && chunk.getBlockState(pos.set(x, y, z)).is(BlockTags.LOGS)) {
                        logs.add(pos.immutable());
                    }
                }
            }
        }
        logs.sort(Comparator.comparingDouble(log -> eye.distanceToSqr(Vec3.atCenterOf(log))));
        List<Approach> approaches = new ArrayList<>();
        Set<Long> seenStands = new HashSet<>();
        for (int i = 0; i < Math.min(logs.size(), LOG_SIGHT_LIMIT); i++) {
            BlockPos log = logs.get(i);
            if (!AgentOreObservation.isVisibleResource(level, eye, log)) continue;
            Approach approach = findApproachStand(level, origin, eye, recentArrivals, ResourceTarget.LOG, log, seenStands);
            if (approach == null) continue;
            approaches.add(approach);
            if (approaches.size() >= MAX_APPROACHES) break;
        }
        return selectApproaches(approaches, eye, MAX_APPROACHES);
    }

    private static List<Approach> findApproaches(ServerLevel level, BlockPos origin, Vec3 eye,
                                                 List<BlockPos> recentArrivals,
                                                 ResourceTarget target) {
        List<Approach> found = new ArrayList<>();
        Set<Long> seenResources = new HashSet<>();
        Set<Long> seenStands = new HashSet<>();
        Set<Long> seenColumns = new HashSet<>();

        scan:
        for (int distance : SAMPLE_DISTANCES) {
            for (int[] bearing : BEARING_VECTORS) {
                boolean diagonal = bearing[0] != 0 && bearing[1] != 0;
                int step = diagonal ? (int) Math.round(distance / Math.sqrt(2.0D)) : distance;
                BlockPos column = origin.offset(step * bearing[0], 0, step * bearing[1]);
                if (!level.getWorldBorder().isWithinBounds(column)
                        || !seenColumns.add(column.asLong())) {
                    continue;
                }
                LevelChunk chunk = level.getChunkSource()
                        .getChunkNow(column.getX() >> 4, column.getZ() >> 4);
                if (chunk == null) {
                    continue;
                }
                int sightSamples = 0;
                for (int verticalOffset : VERTICAL_OFFSETS) {
                    int y = origin.getY() + verticalOffset;
                    if (level.isOutsideBuildHeight(y)) {
                        continue;
                    }
                    BlockPos resource = new BlockPos(column.getX(), y, column.getZ());
                    if (!seenResources.add(resource.asLong())
                            || !matchesTarget(chunk.getBlockState(resource), target)) {
                        continue;
                    }
                    if (sightSamples >= MAX_RESOURCE_SIGHT_PER_COLUMN) {
                        continue;
                    }
                    sightSamples++;
                    if (!AgentOreObservation.isVisibleResource(level, eye, resource)) {
                        continue;
                    }
                    Approach approach = findApproachStand(level, origin, eye, recentArrivals,
                            target, resource, seenStands);
                    if (approach != null) {
                        found.add(approach);
                        if (found.size() >= MAX_APPROACHES) {
                            break scan;
                        }
                    }
                }
            }
        }
        return selectApproaches(found, eye, MAX_APPROACHES);
    }

    /**
     * 资源邻近站位的同轮复核：已加载、在世界边界内、在探索距离上限内、不在最近到达点、
     * 脚/头为空、支撑安全、女仆当前可见，并且从该站位眼睛也能看到资源且资源在触及范围内。
     */
    private static Approach findApproachStand(ServerLevel level, BlockPos origin, Vec3 eye,
                                              List<BlockPos> recentArrivals, ResourceTarget target,
                                              BlockPos resource, Set<Long> seenStands) {
        double reachSqr = AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH;
        boolean log = target == ResourceTarget.LOG;
        int maxDistance = log ? LOG_SCOUT_RADIUS + 2 : MAX_DISTANCE;
        double maxDistanceSqr = (double) maxDistance * maxDistance;
        for (int[] offset : log ? LOG_STAND_OFFSETS : APPROACH_STAND_OFFSETS) {
            BlockPos stand = resource.offset(offset[0], offset[1], offset[2]);
            if (log ? seenStands.contains(stand.asLong()) : !seenStands.add(stand.asLong())) {
                continue;
            }
            if (origin.distSqr(stand) > maxDistanceSqr
                    || !level.isInWorldBounds(stand)
                    || !level.getWorldBorder().isWithinBounds(stand)
                    || recentArrivals.contains(stand)) {
                continue;
            }
            if (!isUsableStand(level, stand)) {
                continue;
            }
            if (!AgentOreObservation.isVisibleTarget(level, eye, stand)) {
                continue;
            }
            Vec3 standEye = new Vec3(stand.getX() + 0.5D, stand.getY() + 1.62D, stand.getZ() + 0.5D);
            if (!AgentOreObservation.isVisibleResource(level, standEye, resource)
                    || standEye.distanceToSqr(Vec3.atCenterOf(resource)) > reachSqr) {
                continue;
            }
            LevelChunk resourceChunk = level.getChunkSource()
                    .getChunkNow(resource.getX() >> 4, resource.getZ() >> 4);
            if (resourceChunk == null) return null;
            String id = BuiltInRegistries.BLOCK.getKey(resourceChunk.getBlockState(resource).getBlock()).toString();
            if (log) seenStands.add(stand.asLong());
            return new Approach(target.jsonName(), id, resource.immutable(), stand.immutable());
        }
        return null;
    }

    static boolean matchesTarget(BlockState state, ResourceTarget target) {
        return switch (target) {
            case LOG -> state.is(BlockTags.LOGS);
            case STONE -> AgentOreObservation.isVanillaStone(state);
            case IRON -> state.is(BlockTags.IRON_ORES);
            case NONE -> false;
        };
    }

    /**
     * 探索候选排序：同一方位只保留最远可用站位，再按中远优先、方向与坐标稳定排序，
     * 取有界数量。这样远候选不会被近处候选提前挤出，也不会围绕同一方向重复。
     */
    static List<BlockPos> selectExplorationCandidates(List<Foothold> footholds,
                                                      List<BlockPos> excluded, int max) {
        if (footholds == null || footholds.isEmpty() || max <= 0) {
            return List.of();
        }
        Map<Integer, Foothold> bestPerBearing = new HashMap<>();
        for (Foothold foothold : footholds) {
            if (foothold == null || foothold.position() == null) {
                continue;
            }
            if (excluded != null && isNear(foothold.position(), excluded,
                    AgentResourceMemory.DEDUPE_DISTANCE)) {
                continue;
            }
            Foothold current = bestPerBearing.get(foothold.bearing());
            if (current == null || foothold.distance() > current.distance()
                    || (foothold.distance() == current.distance()
                    && comparePositions(foothold.position(), current.position()) < 0)) {
                bestPerBearing.put(foothold.bearing(), foothold);
            }
        }
        List<Foothold> ranked = new ArrayList<>(bestPerBearing.values());
        ranked.sort(Comparator
                .comparing((Foothold foothold) -> foothold.distance() < 7)
                .thenComparing(Comparator.comparingInt(Foothold::distance).reversed())
                .thenComparingInt(Foothold::bearing)
                .thenComparing((left, right) -> comparePositions(left.position(), right.position())));
        int limit = Math.min(ranked.size(), max);
        List<BlockPos> result = new ArrayList<>(limit);
        for (int index = 0; index < limit; index++) {
            result.add(ranked.get(index).position());
        }
        return List.copyOf(result);
    }

    /** 朝资源站位优先按真实距离排序并保持有界；接近同一资源的重复站位由调用方去重。 */
    static List<Approach> selectApproaches(List<Approach> approaches, Vec3 eye, int max) {
        if (approaches == null || approaches.isEmpty() || eye == null || max <= 0) {
            return List.of();
        }
        List<Approach> ranked = new ArrayList<>();
        for (Approach approach : approaches) {
            if (approach != null && approach.stand() != null && approach.resource() != null) {
                ranked.add(approach);
            }
        }
        ranked.sort(Comparator
                .comparingDouble((Approach approach) ->
                        eye.distanceToSqr(Vec3.atCenterOf(approach.stand())))
                .thenComparing(Approach::kind)
                .thenComparing((left, right) -> comparePositions(left.stand(), right.stand()))
                .thenComparing((left, right) -> comparePositions(left.resource(), right.resource())));
        int limit = Math.min(ranked.size(), max);
        return List.copyOf(ranked.subList(0, limit));
    }

    /** 两个坐标是否落在同一“已探索”半径内；用于拒绝只差一格的重复目标。 */
    static boolean isNear(BlockPos position, List<BlockPos> others, double distance) {
        if (position == null || others == null || others.isEmpty() || distance <= 0.0D) {
            return false;
        }
        double limit = distance * distance;
        for (BlockPos other : others) {
            if (other != null && other.distSqr(position) <= limit) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从本轮到过的真实落脚点里挑出朝目标推进的中继。它只处理“目标超出单步导航距离”的
     * 情况：中继必须在普通导航范围内、明显更接近目标、且不是已探索/已失败的点。到达后
     * 由下一次观察重新计算，不能把中继当成目标已抵达。
     */
    static List<BlockPos> relayCandidates(Scan scan, BlockPos maid, BlockPos desired,
                                          AgentResourceMemory.State memory, int max) {
        if (scan == null || maid == null || desired == null || max <= 0) {
            return List.of();
        }
        double navSqr = AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE;
        double startDistance = maid.distSqr(desired);
        List<BlockPos> result = new ArrayList<>();
        for (Foothold foothold : scan.footholds()) {
            BlockPos position = foothold.position();
            if (position == null || result.contains(position)
                    || maid.distSqr(position) > navSqr
                    || position.distSqr(desired) + 4.0D >= startDistance) {
                continue;
            }
            if (memory != null && (memory.isNearVisit(position)
                    || memory.isFailed(position, maid))) {
                continue;
            }
            result.add(position);
        }
        result.sort(Comparator
                .comparingDouble((BlockPos position) -> position.distSqr(desired))
                .thenComparing((left, right) -> comparePositions(left, right)));
        return List.copyOf(result.subList(0, Math.min(result.size(), max)));
    }

    /** 目标旁边一个当前已加载、可站立且从女仆眼睛可见的落脚点；太远或不可站返回 null。 */
    static BlockPos nearestUsableStand(ServerLevel level, EntityMaid maid, BlockPos desired,
                                       List<BlockPos> avoided, int maxRadius) {
        if (level == null || maid == null || desired == null) {
            return null;
        }
        BlockPos origin = maid.blockPosition();
        double navSqr = AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE;
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        int radius = Math.max(1, maxRadius);
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos stand = desired.offset(dx, dy, dz);
                    if (origin.distSqr(stand) > navSqr
                            || isNear(stand, avoided, AgentResourceMemory.DEDUPE_DISTANCE)
                            || !isUsableStand(level, stand)
                            || !AgentOreObservation.isVisibleTarget(level,
                            maid.getEyePosition(), stand)) {
                        continue;
                    }
                    double distance = origin.distSqr(stand);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = stand.immutable();
                    }
                }
            }
        }
        return best;
    }

    /** Dry supported footing with collision-free body space, including non-colliding vegetation. */
    static boolean isUsableStand(ServerLevel level, BlockPos stand) {
        return Double.isFinite(standHeight(level, stand));
    }

    static double standHeight(ServerLevel level, BlockPos stand) {
        if (level == null || stand == null || !level.isInWorldBounds(stand.below())
                || !level.isInWorldBounds(stand.above()) || !level.getWorldBorder().isWithinBounds(stand)) return Double.NaN;
        LevelChunk chunk = level.getChunkSource().getChunkNow(stand.getX() >> 4, stand.getZ() >> 4);
        if (chunk == null) return Double.NaN;
        var feet = chunk.getBlockState(stand);
        if (isDangerous(feet) || !feet.getFluidState().isEmpty()
                || !isClearBodyCell(level, stand.above(), chunk.getBlockState(stand.above()))) return Double.NaN;
        var shape = feet.getCollisionShape(level, stand);
        if (shape.isEmpty()) {
            var below = chunk.getBlockState(stand.below());
            return isSafeSupport(below) && supportHeight(level, stand.below(), below) == 1
                    ? stand.getY() : Double.NaN;
        }
        double height = supportHeight(level, stand, feet);
        if (height <= 0 || height >= 1 || feet.getBlock() instanceof FallingBlock) return Double.NaN;
        // Snow layers need a supporting block. A bottom slab is itself the support.
        if (feet.is(Blocks.SNOW) && !AgentProductionRoute.solidSupport(level, stand.below())) return Double.NaN;
        if (height > .2 && !isClearBodyCell(level, stand.above(2), chunk.getBlockState(stand.above(2)))) return Double.NaN;
        return stand.getY() + height;
    }

    private static double supportHeight(ServerLevel level, BlockPos cell, BlockState state) {
        var shape = state.getCollisionShape(level, cell);
        if (shape.isEmpty()) return 0;
        double top = shape.max(Direction.Axis.Y);
        return shape.toAabbs().stream().anyMatch(box -> box.maxY == top
                && box.minX <= .2 && box.maxX >= .8 && box.minZ <= .2 && box.maxZ >= .8) ? top : 0;
    }

    static final class MaidFooting {
        private MaidFooting() {}

        static boolean isGroundedStand(ServerLevel level, EntityMaid maid) {
            if (AgentNativeGeometry.inLiquid(maid) || maid.isPassenger() || maid.isSleeping()) return false;
            if (!maid.onGround()) {
                if (maid.fallDistance != 0 || maid.getDeltaMovement().lengthSqr() > 1.0E-8) return false;
                double height = standHeight(level, maid.blockPosition());
                if (!Double.isFinite(height) || Math.abs(maid.getY() - height) > 1.0E-4) return false;
            }
            var body = maid.getBoundingBox().deflate(1.0E-5);
            var tread = new AABB(body.minX, maid.getY() - .0625, body.minZ,
                    body.maxX, maid.getY() + 1.0E-5, body.maxZ);
            boolean supported = false;
            for (BlockPos cell : BlockPos.betweenClosed(BlockPos.containing(tread.minX, tread.minY, tread.minZ),
                    BlockPos.containing(tread.maxX, body.maxY, tread.maxZ))) {
                var state = AgentProductionRoute.loaded(level, cell);
                // On a bank the edge of the footprint can overhang water. The dry cells
                // must still supply real collision support and the body must be clear.
                if (state != null && cell.getY() + 1 <= maid.getY() + 1.0E-5
                        && state.getFluidState().is(net.minecraft.tags.FluidTags.WATER)
                        && state.getFluidState().isSource() && state.getCollisionShape(level, cell).isEmpty()) {
                    continue;
                }
                if (state == null || isDangerous(state) || !state.getFluidState().isEmpty()
                        || state.getBlock() instanceof FallingBlock) return false;
                if (!state.isAir() && state.getCollisionShape(level, cell).toAabbs().stream()
                        .anyMatch(box -> box.move(cell).intersects(tread))) supported = true;
            }
            return supported && !level.getBlockCollisions(maid, body).iterator().hasNext();
        }
    }

    static boolean isClearFeetCell(ServerLevel level, BlockPos pos, BlockState state) {
        if (isClearBodyCell(level, pos, state)) return true;
        // A shallow snow layer is a walkable rise over ground. Powder snow stays hazardous.
        return state.is(Blocks.SNOW) && state.getCollisionShape(level, pos).max(Direction.Axis.Y) <= 0.5;
    }

    private static boolean isClearBodyCell(ServerLevel level, BlockPos pos, BlockState state) {
        return !isDangerous(state) && state.getFluidState().isEmpty()
                && state.getCollisionShape(level, pos).isEmpty();
    }

    private static int comparePositions(BlockPos left, BlockPos right) {
        int byX = Integer.compare(left.getX(), right.getX());
        if (byX != 0) {
            return byX;
        }
        int byY = Integer.compare(left.getY(), right.getY());
        return byY != 0 ? byY : Integer.compare(left.getZ(), right.getZ());
    }

    /** 支撑必须是实心、无流体且不是明显危险的方块。 */
    private static boolean isSafeSupport(BlockState state) {
        return !state.isAir()
                && state.isSolid()
                && state.getFluidState().isEmpty()
                && !isDangerous(state);
    }

    /** 只拒绝明确危险的底部；不尝试推断完整伤害或寻路代价。 */
    static boolean isDangerous(BlockState state) {
        return state.getFluidState().is(FluidTags.LAVA)
                || isDangerousTerrain(state);
    }

    static boolean isDangerousTerrain(BlockState state) {
        return state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.POWDER_SNOW);
    }
}
