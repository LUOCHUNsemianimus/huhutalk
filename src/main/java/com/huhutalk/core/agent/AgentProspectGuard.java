package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 首铁探挖的只读准入守卫。
 *
 * <p>本类只回答“当前服务端快照是否允许对这一格做一次有界探挖”，不破坏方块、不拾取、
 * 不改变世界，也不读取玩家背包或隐藏矿物。真正的破坏、掉落和工具损耗仍由下一卡复用
 * 既有 TLM/资源动作，并在动作前再次执行 {@code canDestroyBlock} 等最后校验。</p>
 *
 * <p>自然来源不靠方块 ID 猜测。{@link ChunkEvent.Load#isNewChunk()} 只把本服务器会话中
 * 首次真实生成的新生区块登记为“已知新生”；区块卸载即丢弃该见证，重新加载的旧区块或
 * 旧存档因此一律是未知来源。任何玩家放置事件都会把所在区块标记为被修改，连续放置的
 * 石墙与自然石外观相同也不能通过。登记表用弱引用键隔离不同 {@link ServerLevel}（含
 * 不同维度），不持有全服永久强引用。区块读取全部走 {@code getChunkNow}，绝不触发生成
 * 或加载。</p>
 */
public final class AgentProspectGuard {

    /** 与既有资源动作相同的触及上限（格），不在本卡放宽。 */
    static final double MAX_REACH = AgentResourceAction.MAX_REACH;
    /** 设施/危险扫描的固定小半径（格）。 */
    static final int HAZARD_RADIUS = 2;
    /** 单次最多检查的危险方块位置数。 */
    static final int MAX_HAZARD_POSITIONS = 160;
    /** 向下检查深落差时最多读取的格数。 */
    static final int MAX_DROP_CHECK = 3;
    /** 无支撑空气达到该深度就拒绝，避免挖出过深竖井。 */
    static final int MAX_SAFE_DROP = 2;
    /** 实体危险检查的固定半径（格）。 */
    static final double ENTITY_RADIUS = 1.5D;

    private static final ChunkLedger LEDGER = new ChunkLedger();

    private AgentProspectGuard() {
    }

    /** 面向下一卡消费的结论；拒绝时只给稳定短原因，不返回隐蔽方块名称或坐标。 */
    public record Decision(boolean allowed, String reason) {

        static Decision allow() {
            return new Decision(true, "allowed");
        }

        static Decision deny(String reason) {
            return new Decision(false, reason);
        }
    }

    /** 目标格的自然土石白名单；玩家建筑石料不在其中。 */
    enum TargetKind {
        DIRT("minecraft:dirt"),
        GRASS_BLOCK("minecraft:grass_block"),
        STONE("minecraft:stone"),
        DEEPSLATE("minecraft:deepslate");

        private final String id;

        TargetKind(String id) {
            this.id = id;
        }

        static TargetKind fromId(String id) {
            if (id == null) {
                return null;
            }
            for (TargetKind kind : values()) {
                if (kind.id.equals(id)) {
                    return kind;
                }
            }
            return null;
        }
    }

    /**
     * 目标区块的来源三态。未知与玩家修改都不能当作自然新生，旧存档和重载同样落在未知。
     */
    enum Source {
        KNOWN_NEW,
        PLAYER_MODIFIED,
        UNKNOWN
    }

    /** 女仆/区块/高度等第一批事实。 */
    record Place(boolean maidMatchesLevel, boolean buildHeightOk, boolean targetLoaded,
                 boolean surroundingsKnown) {
    }

    /** 视线与触及事实；只描述当前快照，不代表后续动作仍会成功。 */
    record Access(boolean inReach, boolean visible) {
    }

    /** 局部危险与设施事实；每个为 true 都足以拒绝。 */
    record Hazards(boolean supportsMaid, boolean ceilingOverMaid, boolean liquidNearby,
                   boolean fallingBlockAbove, boolean deepDropBelow, boolean entityNearby,
                   boolean facilityNearby) {

        static final Hazards NONE = new Hazards(false, false, false, false, false, false, false);
    }

    record Facts(Place place, Source source, TargetKind target, Access access, Hazards hazards) {
    }

    /**
     * 只读准入：基于当前服务端已加载快照给出是否允许及稳定原因。
     *
     * <p>调用方仍必须把该结论当作“现在看起来安全”，而不是预订单次破坏结果。任何未知
     * 情况都拒绝，且本方法不加载区块、不写世界。</p>
     */
    public static Decision check(ServerLevel level, EntityMaid maid, BlockPos target) {
        if (level == null || maid == null || target == null) {
            return Decision.deny("invalid_request");
        }
        return evaluate(probe(level, maid, target));
    }

    static Decision surfaceCheck(AgentGoal.Origin origin, ResourceKey<Level> dimension, BlockPos target) {
        if (origin == null || origin.dimension() == null || origin.position() == null
                || dimension == null || target == null) return Decision.deny("order_origin_unknown");
        if (!origin.dimension().equals(dimension)) return Decision.deny("order_dimension_mismatch");
        long dx = (long) target.getX() - origin.position().getX();
        long dz = (long) target.getZ() - origin.position().getZ();
        if (Math.abs(dx) <= 32 && Math.abs(dz) <= 32 && dx * dx + dz * dz <= 32L * 32L)
            return Decision.deny("order_surface_protected");
        return Decision.allow();
    }

    static Decision check(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        Decision surface = surfaceCheck(goal == null ? null : goal.origin(),
                level == null ? null : level.dimension(), target);
        return surface.allowed() ? check(level, maid, target) : surface;
    }

    static Decision checkClearance(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                   BlockPos obstacle, BlockPos destination) {
        Decision surface = surfaceCheck(goal == null ? null : goal.origin(),
                level == null ? null : level.dimension(), obstacle);
        if (!surface.allowed()) return surface;
        if (maid == null || obstacle == null || destination == null) return Decision.deny("invalid_request");
        BlockPos from = maid.blockPosition();
        boolean loaded = true;
        for (BlockPos pos : List.of(from.below(), from, from.above(),
                destination.below(), destination, destination.above())) {
            if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || loadedState(level, pos) == null) { loaded = false; break; }
        }
        boolean safe = maid.level() == level && goal.dimension().equals(level.dimension())
                && maid.onGround() && loaded && AgentScoutObservation.isUsableStand(level, from)
                && AgentScoutObservation.isUsableStand(level, destination);
        return evaluateClearance(probe(level, maid, obstacle), from, obstacle, destination,
                AgentNavigationRecovery.registeredEdge(goal, from, destination), safe);
    }

    static Decision evaluateClearance(Facts facts, BlockPos from, BlockPos obstacle, BlockPos destination,
                                      boolean registered, boolean standsSafe) {
        if (facts != null && facts.hazards() != null && from != null && obstacle != null && destination != null
                && registered && standsSafe && obstacle.equals(destination.above(2))
                && (long) from.getY() == (long) destination.getY() + 1
                && Math.abs((long) from.getX() - destination.getX())
                   + Math.abs((long) from.getZ() - destination.getZ()) == 1) {
            Hazards h = facts.hazards();
            facts = new Facts(facts.place(), facts.source(), facts.target(), facts.access(),
                    new Hazards(h.supportsMaid(), h.ceilingOverMaid(), h.liquidNearby(),
                            h.fallingBlockAbove(), false, h.entityNearby(), h.facilityNearby()));
        }
        return evaluate(facts);
    }

    static Decision evaluate(Facts facts) {
        if (facts == null || facts.place() == null || facts.access() == null) {
            return Decision.deny("facts_unavailable");
        }
        Place place = facts.place();
        if (!place.maidMatchesLevel()) {
            return Decision.deny("maid_wrong_level");
        }
        if (!place.buildHeightOk()) {
            return Decision.deny("target_outside_build_height");
        }
        if (!place.targetLoaded()) {
            return Decision.deny("target_chunk_unloaded");
        }
        if (facts.source() == null || facts.source() == Source.UNKNOWN) {
            return Decision.deny("source_unknown");
        }
        if (facts.source() == Source.PLAYER_MODIFIED) {
            return Decision.deny("player_placed_or_modified");
        }
        if (facts.target() == null) {
            return Decision.deny("target_not_natural_whitelist");
        }
        if (!facts.access().inReach()) {
            return Decision.deny("target_out_of_reach");
        }
        if (!facts.access().visible()) {
            return Decision.deny("target_not_visible");
        }
        if (!place.surroundingsKnown()) {
            return Decision.deny("surroundings_unknown");
        }
        Hazards hazards = facts.hazards();
        if (hazards == null) {
            return Decision.deny("hazards_unavailable");
        }
        if (hazards.supportsMaid()) {
            return Decision.deny("target_supports_maid");
        }
        if (hazards.ceilingOverMaid()) {
            return Decision.deny("target_is_ceiling_over_maid");
        }
        if (hazards.liquidNearby()) {
            return Decision.deny("liquid_adjacent");
        }
        if (hazards.fallingBlockAbove()) {
            return Decision.deny("falling_block_above");
        }
        if (hazards.deepDropBelow()) {
            return Decision.deny("deep_drop_below");
        }
        if (hazards.entityNearby()) {
            return Decision.deny("entity_nearby");
        }
        if (hazards.facilityNearby()) {
            return Decision.deny("facility_nearby");
        }
        return Decision.allow();
    }

    private static Facts probe(ServerLevel level, EntityMaid maid, BlockPos target) {
        if (maid.level() != level) {
            return new Facts(new Place(false, false, false, false), Source.UNKNOWN, null,
                    new Access(false, false), Hazards.NONE);
        }

        boolean buildHeightOk = !level.isOutsideBuildHeight(target.getY());
        LevelChunk chunk = buildHeightOk
                ? level.getChunkSource().getChunkNow(target.getX() >> 4, target.getZ() >> 4)
                : null;
        if (chunk == null) {
            return new Facts(new Place(true, buildHeightOk, false, false), Source.UNKNOWN, null,
                    new Access(false, false), Hazards.NONE);
        }

        long chunkKey = new net.minecraft.world.level.ChunkPos(
                target.getX() >> 4, target.getZ() >> 4).toLong();
        // 玩家在相邻区块贴边放置的方块也可能紧邻目标，因此玩家修改按小范围区块查询。
        Source source = LEDGER.source(level, chunkKey);
        if (source == Source.KNOWN_NEW && LEDGER.playerModifiedNear(level, chunkKey, 1)) {
            source = Source.PLAYER_MODIFIED;
        }

        BlockState state = chunk.getBlockState(target);
        TargetKind targetKind = classify(state);
        boolean inReach = maid.getEyePosition().distanceToSqr(target.getCenter())
                <= MAX_REACH * MAX_REACH;
        boolean visible = inReach
                && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target);

        Hazards hazards = Hazards.NONE;
        boolean surroundingsKnown = false;
        if (visible) {
            HazardProbe probe = probeHazards(level, maid, target);
            hazards = probe.hazards();
            surroundingsKnown = probe.surroundingsKnown();
        }
        return new Facts(new Place(true, true, true, surroundingsKnown), source, targetKind,
                new Access(inReach, visible), hazards);
    }

    private static TargetKind classify(BlockState state) {
        if (state == null || state.hasBlockEntity()) {
            return null;
        }
        // 白名单只决定“这是哪种天然土石”；自然/玩家来源由新生区块见证和放置事件另行判定。
        return TargetKind.fromId(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }

    private record HazardProbe(boolean surroundingsKnown, Hazards hazards) {
    }

    /** Unrestricted production can work in existing chunks, subject to the live protection checks. */
    static boolean productionSiteClear(ServerLevel level, EntityMaid maid, BlockPos target, BlockPos ownTable) {
        return productionSiteClear(level, maid, target, ownTable, null);
    }

    static boolean egressSiteClear(ServerLevel level, EntityMaid maid, BlockPos target, BlockPos ownFurnace) {
        return productionSiteClear(level, maid, target, null, ownFurnace);
    }

    static boolean productionSiteClear(ServerLevel level, EntityMaid maid, BlockPos target,
                                               BlockPos ownTable, BlockPos ownFurnace) {
        return siteClear(level, maid, target, ownTable, ownFurnace, false);
    }

    static boolean productionWorksiteClear(ServerLevel level, EntityMaid maid, BlockPos target,
                                           BlockPos ownTable, BlockPos ownFurnace) {
        return siteClear(level, maid, target, ownTable, ownFurnace, true);
    }

    private static boolean siteClear(ServerLevel level, EntityMaid maid, BlockPos target,
                                     BlockPos ownTable, BlockPos ownFurnace, boolean checkWorkRay) {
        if (LEDGER.playerModifiedNear(level, new net.minecraft.world.level.ChunkPos(target).toLong(), 0)) {
            return false;
        }
        HazardProbe probe = probeHazards(level, maid, target, ownTable, ownFurnace, checkWorkRay);
        Hazards hazards = probe.hazards();
        return probe.surroundingsKnown() && !hazards.supportsMaid() && !hazards.ceilingOverMaid()
                && !hazards.liquidNearby() && !hazards.fallingBlockAbove() && !hazards.deepDropBelow()
                && !hazards.entityNearby() && !hazards.facilityNearby();
    }

    private static HazardProbe probeHazards(ServerLevel level, EntityMaid maid, BlockPos target) {
        return probeHazards(level, maid, target, null, null);
    }

    private static HazardProbe probeHazards(ServerLevel level, EntityMaid maid, BlockPos target,
                                            BlockPos ownTable, BlockPos ownFurnace) {
        return probeHazards(level, maid, target, ownTable, ownFurnace, false);
    }

    private static HazardProbe probeHazards(ServerLevel level, EntityMaid maid, BlockPos target,
                                            BlockPos ownTable, BlockPos ownFurnace, boolean checkWorkRay) {
        boolean known = true;
        boolean liquid = false;
        boolean falling = false;
        boolean deep = false;
        boolean facility = false;

        BlockPos feet = maid.blockPosition();
        boolean supportsMaid = target.equals(feet.below());
        boolean ceiling = target.equals(feet.above(2));

        for (Direction direction : Direction.values()) {
            BlockPos neighbor = target.relative(direction);
            if (level.isOutsideBuildHeight(neighbor.getY())) {
                continue;
            }
            BlockState state = loadedState(level, neighbor);
            if (state == null) {
                known = false;
                continue;
            }
            if (!state.getFluidState().isEmpty()) {
                liquid = true;
            }
        }
        BlockPos twoAbove = target.above(2);
        if (!level.isOutsideBuildHeight(twoAbove.getY())) {
            BlockState state = loadedState(level, twoAbove);
            if (state == null) {
                known = false;
            } else if (!state.getFluidState().isEmpty()) {
                liquid = true;
            }
        }

        BlockPos above = target.above();
        if (!level.isOutsideBuildHeight(above.getY())) {
            BlockState state = loadedState(level, above);
            if (state == null) {
                known = false;
            } else if (state.getBlock() instanceof FallingBlock) {
                falling = true;
            }
        }

        int depth = 0;
        for (int offset = 1; offset <= MAX_DROP_CHECK; offset++) {
            BlockPos below = target.below(offset);
            if (level.isOutsideBuildHeight(below.getY())) {
                deep = true;
                break;
            }
            BlockState state = loadedState(level, below);
            if (state == null) {
                known = false;
                break;
            }
            if (!state.getFluidState().isEmpty()) {
                liquid = true;
                depth++;
                continue;
            }
            if (state.isSolid()) {
                break;
            }
            depth++;
        }
        if (depth >= MAX_SAFE_DROP) {
            deep = true;
        }

        int inspected = 0;
        for (int dx = -HAZARD_RADIUS; dx <= HAZARD_RADIUS; dx++) {
            for (int dy = -HAZARD_RADIUS; dy <= HAZARD_RADIUS; dy++) {
                for (int dz = -HAZARD_RADIUS; dz <= HAZARD_RADIUS; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    if (++inspected > MAX_HAZARD_POSITIONS) {
                        known = false;
                        break;
                    }
                    BlockPos pos = target.offset(dx, dy, dz);
                    if (level.isOutsideBuildHeight(pos.getY())) {
                        continue;
                    }
                    BlockState state = loadedState(level, pos);
                    if (state == null) {
                        known = false;
                        continue;
                    }
                    if (isFacility(state) && !(pos.equals(ownTable) && state.is(Blocks.CRAFTING_TABLE))
                            && !(pos.equals(ownFurnace) && state.is(Blocks.FURNACE))) {
                        facility = true;
                    }
                }
                if (inspected > MAX_HAZARD_POSITIONS) {
                    break;
                }
            }
            if (inspected > MAX_HAZARD_POSITIONS) {
                break;
            }
        }

        boolean entity = checkWorkRay ? productionSupportOccupant(level, maid, target) != null
                : productionEntityBlocks(level, maid, target);

        return new HazardProbe(known, new Hazards(supportsMaid, ceiling, liquid, falling, deep,
                entity, facility));
    }

    private static boolean productionEntityBlocks(ServerLevel level, EntityMaid maid, BlockPos target) {
        return !worksiteEntities(level, maid, new AABB(target).inflate(ENTITY_RADIUS)).isEmpty();
    }

    static Entity productionSupportOccupant(ServerLevel level, EntityMaid maid, BlockPos target) {
        var volume = new AABB(target).expandTowards(0, 0.125D, 0);
        return worksiteEntities(level, maid, volume).stream().filter(entity -> !entity.isSpectator())
                .findFirst().orElse(null);
    }

    private static List<Entity> worksiteEntities(ServerLevel level, EntityMaid maid, AABB volume) {
        return level.getEntities((Entity) null, volume,
                entity -> entity != maid && isHazardEntity(entity));
    }

    /** 只读当前已加载区块；任何未加载位置返回 null，绝不调用会加载区块的 getBlockState。 */
    private static BlockState loadedState(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? null : chunk.getBlockState(pos);
    }

    /**
     * 明显设施：任何方块实体，以及无方块实体但外观明确的工作站、光源、轨道和红石装置。
     * 只返回布尔结论，不把具体名称或坐标交给调用方。
     */
    private static boolean isFacility(BlockState state) {
        if (state.hasBlockEntity()) {
            return true;
        }
        return state.is(Blocks.CRAFTING_TABLE)
                || state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH)
                || state.is(Blocks.SOUL_TORCH) || state.is(Blocks.SOUL_WALL_TORCH)
                || state.is(Blocks.REDSTONE_TORCH) || state.is(Blocks.REDSTONE_WALL_TORCH)
                || state.is(Blocks.LANTERN) || state.is(Blocks.SOUL_LANTERN)
                || state.is(Blocks.RAIL) || state.is(Blocks.POWERED_RAIL)
                || state.is(Blocks.DETECTOR_RAIL) || state.is(Blocks.ACTIVATOR_RAIL)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.LADDER) || state.is(Blocks.SCAFFOLDING)
                || state.is(Blocks.LEVER) || state.is(Blocks.BELL)
                || state.is(Blocks.REPEATER) || state.is(Blocks.COMPARATOR)
                || state.is(Blocks.OBSERVER) || state.is(Blocks.PISTON)
                || state.is(Blocks.STICKY_PISTON) || state.is(Blocks.TRIPWIRE_HOOK)
                || state.is(Blocks.TARGET) || state.is(Blocks.NOTE_BLOCK);
    }

    private static boolean isHazardEntity(Entity entity) {
        return entity != null && entity.isAlive()
                && !(entity instanceof ItemEntity)
                && !(entity instanceof ExperienceOrb);
    }

    /**
     * 只按服务端区块加载回调维护的会话内新生区块见证。
     *
     * <p>键是 {@link ServerLevel} 对象身份，使用 {@link WeakHashMap} 避免永久强引用；区块
     * 卸载时同时丢弃新生和玩家修改记录。测试使用普通对象作为独立“服务器/维度”身份，
     * 验证同一区块坐标在不同世界之间互不继承。</p>
     */
    static final class ChunkLedger {

        private static final class LevelRecord {
            private final Set<Long> newChunks = new HashSet<>();
            private final Set<Long> playerPlacedChunks = new HashSet<>();
        }

        private final Map<Object, LevelRecord> levels = new WeakHashMap<>();

        synchronized void markNew(Object level, long chunkKey) {
            if (level == null) {
                return;
            }
            LevelRecord record = levels.computeIfAbsent(level, ignored -> new LevelRecord());
            record.playerPlacedChunks.remove(chunkKey);
            record.newChunks.add(chunkKey);
        }

        synchronized void markPlayerPlaced(Object level, long chunkKey) {
            if (level == null) {
                return;
            }
            LevelRecord record = levels.computeIfAbsent(level, ignored -> new LevelRecord());
            record.newChunks.remove(chunkKey);
            record.playerPlacedChunks.add(chunkKey);
        }

        synchronized void forget(Object level, long chunkKey) {
            LevelRecord record = levels.get(level);
            if (record == null) {
                return;
            }
            record.newChunks.remove(chunkKey);
            record.playerPlacedChunks.remove(chunkKey);
            if (record.newChunks.isEmpty() && record.playerPlacedChunks.isEmpty()) {
                levels.remove(level);
            }
        }

        synchronized void clear(Object level) {
            if (level != null) {
                levels.remove(level);
            }
        }

        synchronized Source source(Object level, long chunkKey) {
            LevelRecord record = levels.get(level);
            if (record == null) {
                return Source.UNKNOWN;
            }
            if (record.playerPlacedChunks.contains(chunkKey)) {
                return Source.PLAYER_MODIFIED;
            }
            return record.newChunks.contains(chunkKey) ? Source.KNOWN_NEW : Source.UNKNOWN;
        }

        synchronized boolean playerModifiedNear(Object level, long chunkKey, int chunkRadius) {
            LevelRecord record = levels.get(level);
            if (record == null || record.playerPlacedChunks.isEmpty()) {
                return false;
            }
            int centerX = net.minecraft.world.level.ChunkPos.getX(chunkKey);
            int centerZ = net.minecraft.world.level.ChunkPos.getZ(chunkKey);
            int radius = Math.max(0, chunkRadius);
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    long key = new net.minecraft.world.level.ChunkPos(
                            centerX + dx, centerZ + dz).toLong();
                    if (record.playerPlacedChunks.contains(key)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (event.isNewChunk()) {
            LEDGER.markNew(level, event.getChunk().getPos().toLong());
        }
    }

    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            LEDGER.forget(level, event.getChunk().getPos().toLong());
        }
    }

    public static void onEntityPlace(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (event instanceof BlockEvent.EntityMultiPlaceEvent multi) {
            // 一次放置可能跨区块替换多格（例如床/门）；必须把每一份快照的坐标都
            // 标成玩家改动，不能只看 event.getPos() 的最后一份。
            List<BlockPos> positions = new ArrayList<>();
            for (var snapshot : multi.getReplacedBlockSnapshots()) {
                if (snapshot != null && snapshot.getPos() != null) {
                    positions.add(snapshot.getPos());
                }
            }
            markPlayerPlacements(LEDGER, level, positions);
            return;
        }
        markPlayerPlacements(LEDGER, level, List.of(event.getPos()));
    }

    /**
     * 把一组真实放置位置登记为玩家改动；每格按自己的区块坐标独立记录。测试可直接复用
     * 该入口验证跨区块多格放置，而不必伪造服务端事件对象。
     */
    static void markPlayerPlacements(ChunkLedger ledger, Object level, Iterable<BlockPos> positions) {
        if (ledger == null || level == null || positions == null) {
            return;
        }
        for (BlockPos pos : positions) {
            if (pos == null) {
                continue;
            }
            ledger.markPlayerPlaced(level, new net.minecraft.world.level.ChunkPos(
                    pos.getX() >> 4, pos.getZ() >> 4).toLong());
        }
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        for (ServerLevel level : event.getServer().getAllLevels()) {
            LEDGER.clear(level);
        }
    }
}
