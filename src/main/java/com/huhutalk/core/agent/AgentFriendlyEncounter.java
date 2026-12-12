package com.huhutalk.core.agent;

import com.huhutalk.HuhuTalk;
import com.huhutalk.core.social.GroupTeamDelegation;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.ForgeEventFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

final class AgentFriendlyEncounter {
    static final int MAX_GROUP = 4;
    private static final int[] SITE_LEVELS = {0, -1, 1, -2, 2, -4, 4, -6, 6};
    private static final int[][] GROUP_OFFSETS = {
            {4, 0}, {-4, 0}, {0, 4}, {0, -4}, {3, 3}, {-3, 3}, {3, -3}, {-3, -3}
    };
    private Site destination;
    private final Map<EntityType<?>, Long> nextSiteChecks = new HashMap<>();
    private final Map<EntityType<?>, Long> nextSiteReports = new HashMap<>();
    private Site habitat;
    private long habitatRetryAt;
    private EntityType<?> waitingForNight;

    private record Site(EntityType<?> type, BlockPos stand) {}

    static String scope(AgentGoal goal, EntityType<?> type) {
        return AgentGoalSavedData.fieldKey(goal, "encounter/" + EntityType.getKey(type));
    }

    static void searched(AgentGoalService.BackgroundContext ctx, EntityType<?> type) {
        if (eligible(ctx, type)) AgentEncounterSavedData.get(ctx.level()).advance(scope(ctx.goal(), type), ctx.now());
    }

    static boolean eligible(AgentGoalService.BackgroundContext ctx, EntityType<?> type) {
        var level = ctx.level();
        return AgentGoalService.isTeamGoal(ctx.goal()) && level.dimension() == Level.OVERWORLD
                && level.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING)
                && ctx.owner().level() == level && ctx.owner().mayBuild()
                && EntityType.getKey(type).getNamespace().equals("minecraft")
                && SpawnPlacements.getPlacementType(type) == SpawnPlacements.Type.ON_GROUND
                && (type.getCategory() == MobCategory.CREATURE
                    || type.getCategory() == MobCategory.MONSTER && level.getDifficulty() != Difficulty.PEACEFUL);
    }

    /**
     * Called by the order planner after its natural-target handling. A caller with an explicit
     * species can use the same search record and batch rules as a caller resolving a loot demand.
     */
    boolean assist(AgentGoalService.BackgroundContext ctx, EntityType<?> type, Predicate<BlockPos> navigate) {
        if (!eligible(ctx, type)) return false;
        var data = AgentEncounterSavedData.get(ctx.level());
        var search = data.search(scope(ctx.goal(), type), ctx.now());
        boolean returningToSite = destination != null && destination.type() == type;
        if (search == null || search.ticks < AgentEncounterSavedData.SEARCH_TICKS || ctx.now() < search.readyAt
                || data.outstanding(ctx.level(), search)) return false;
        if (!enabled(ctx.level()) || !AgentToolUse.bound(ctx.level(), ctx.maid(), ctx.goal())) {
            destination = null;
            habitat = null;
            waitingForNight = null;
            return false;
        }
        var feet = ctx.maid().blockPosition();
        if (!returningToSite && ctx.now() < nextSiteChecks.getOrDefault(type, 0L)) {
            return waitingForNight(ctx, type) || habitat != null && habitat.type() == type
                    && continueToHabitat(ctx, feet, navigate);
        }
        nextSiteChecks.put(type, ctx.now() + 40);
        if (waitingForNight == type) waitingForNight = null;
        var stands = new LinkedHashSet<BlockPos>();
        if (returningToSite) stands.add(destination.stand());
        stands.add(feet);
        for (var column : AgentSearchObservation.sampleColumns(feet, 6, 10, 14)) {
            var chunk = ctx.level().getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
            if (chunk == null) continue;
            for (int offset : SITE_LEVELS) stands.add(column.offset(0, offset, 0));
            int surface = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column.getX() & 15, column.getZ() & 15) + 1;
            stands.add(column.atY(surface));
            if (type.getCategory() == MobCategory.MONSTER) {
                for (int depth = 2; depth <= 32; depth++) {
                    var cave = column.atY(surface - depth);
                    if (cave.getY() > ctx.level().getMinBuildHeight() && permittedStand(ctx, cave)
                            && !ctx.level().canSeeSky(cave)) stands.add(cave);
                }
            }
        }
        destination = null;
        var proxy = AgentToolUse.proxy(ctx.level(), ctx.maid());
        String species = EntityType.getKey(type).toString();
        String trace = "species=" + species + " scope=" + scope(ctx.goal(), type)
                + " searched_ticks=" + search.ticks;
        int deniedStands = 0;
        int insufficientCells = 0;
        int unreachableStands = 0;
        for (var stand : stands) {
            if (!permittedStand(ctx, stand) || !AgentToolUse.proxyPermitted(ctx.level(), proxy, ctx.goal(), stand)
                    || data.nearbyBatch(ctx.level(), species, stand, ctx.now())) {
                deniedStands++;
                continue;
            }
            var cells = groupCells(ctx, type, stand);
            cells.removeIf(pos -> !AgentToolUse.proxyPermitted(ctx.level(), proxy, ctx.goal(), pos));
            int size = groupSize(ctx.level(), type, cells);
            if (size == 0) {
                insufficientCells++;
                continue;
            }
            if (ctx.maid().onGround() && !AgentNativeGeometry.inLiquid(ctx.maid())
                    && stand.distToCenterSqr(ctx.maid().getX(), ctx.maid().getY() + 0.5, ctx.maid().getZ()) <= 2.25) {
                if (spawn(ctx, type, stand, cells.subList(0, size), data, search)) return true;
                audit(ctx, "friendly_encounter_rejected", trace + " stand=" + stand.toShortString()
                        + " reason=no_entities_accepted");
                return false;
            }
            if (navigate.test(stand)) {
                destination = new Site(type, stand);
                audit(ctx, "friendly_encounter_site", trace + " stand=" + stand.toShortString()
                        + " planned_count=" + size);
                return true;
            }
            unreachableStands++;
        }
        if (ctx.now() >= nextSiteReports.getOrDefault(type, 0L)) {
            nextSiteReports.put(type, ctx.now() + 200);
            audit(ctx, "friendly_encounter_rejected", trace + " stand=" + feet.toShortString()
                    + " denied_or_existing_batch=" + deniedStands + " insufficient_spawn_cells=" + insufficientCells
                    + " navigation_rejected=" + unreachableStands);
        }
        var level = ctx.level();
        if (type.getCategory() == MobCategory.MONSTER && !level.isNight()
                && level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)
                && biomeEntry(level, type, feet) != null && level.canSeeSky(feet)) {
            waitingForNight = type;
            return true;
        }
        return seekHabitat(ctx, type, feet, navigate);
    }

    boolean waitingForNight(AgentGoalService.BackgroundContext ctx, EntityType<?> type) {
        return waitingForNight == type && !ctx.level().isNight();
    }

    private boolean seekHabitat(AgentGoalService.BackgroundContext ctx, EntityType<?> type, BlockPos feet,
                                Predicate<BlockPos> navigate) {
        var level = ctx.level();
        if (habitat != null && habitat.type() == type && continueToHabitat(ctx, feet, navigate)) return true;
        habitat = null;
        if (ctx.now() < habitatRetryAt) return false;
        habitatRetryAt = ctx.now() + 240;
        var found = level.findClosestBiome3d(biome -> biomeEntry(biome, type) != null,
                feet, 192, 24, 32);
        if (found == null || AgentScoutObservation.horizontalDistanceSquared(feet, found.getFirst()) <= 64) return false;
        var target = found.getFirst();
        if (!ctx.maid().isWithinRestriction(target) || !level.getWorldBorder().isWithinBounds(target)
                || !navigate.test(target)) return false;
        habitat = new Site(type, target);
        audit(ctx, "friendly_encounter_habitat", "species=" + EntityType.getKey(type)
                + " destination=" + target.toShortString());
        return true;
    }

    private boolean continueToHabitat(AgentGoalService.BackgroundContext ctx, BlockPos feet,
                                      Predicate<BlockPos> navigate) {
        return ctx.now() < habitatRetryAt && AgentScoutObservation.horizontalDistanceSquared(feet, habitat.stand()) > 64
                && navigate.test(habitat.stand());
    }

    static boolean enabled(ServerLevel level) {
        try {
            return SpaceService.socialPolicy(level.getServer()).world().friendlyResources();
        } catch (IOException error) {
            HuhuTalk.LOGGER.error("Unable to read the world setting for friendly encounters", error);
            return false;
        }
    }

    private static List<BlockPos> groupCells(AgentGoalService.BackgroundContext ctx, EntityType<?> type, BlockPos stand) {
        var cells = new ArrayList<BlockPos>();
        for (int[] offset : GROUP_OFFSETS) {
            var column = stand.offset(offset[0], 0, offset[1]);
            for (int dy : new int[]{0, -1, 1}) {
                var pos = column.offset(0, dy, 0);
                if (canSpawnAt(ctx, type, pos)) {
                    cells.add(pos);
                    break;
                }
            }
        }
        return cells;
    }

    private static int groupSize(ServerLevel level, EntityType<?> type, List<BlockPos> cells) {
        if (cells.isEmpty()) return 0;
        var entry = biomeEntry(level, type, cells.get(0));
        if (entry == null) return 0;
        int limit = type.getCategory() == MobCategory.MONSTER ? 2 : MAX_GROUP;
        int size = Math.min(cells.size(), Math.min(limit, entry.maxCount));
        return size >= Math.min(limit, entry.minCount) ? size : 0;
    }

    static MobSpawnSettings.SpawnerData biomeEntry(ServerLevel level, EntityType<?> type, BlockPos pos) {
        return biomeEntry(level.getBiome(pos), type);
    }

    private static MobSpawnSettings.SpawnerData biomeEntry(Holder<Biome> biome, EntityType<?> type) {
        if (biome.unwrapKey().filter(key -> key.location().getNamespace().equals("minecraft")).isEmpty()) return null;
        var vanilla = biome.value().modifiableBiomeInfo().getOriginalBiomeInfo().mobSpawnSettings();
        return vanilla.getMobs(type.getCategory()).unwrap().stream()
                .filter(entry -> entry.type == type).findFirst().orElse(null);
    }

    private static boolean permittedStand(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        return ctx.maid().isWithinRestriction(pos) && AgentScoutObservation.isUsableStand(ctx.level(), pos)
                && ctx.level().mayInteract(ctx.owner(), pos);
    }

    private static boolean canSpawnAt(AgentGoalService.BackgroundContext ctx, EntityType<?> type, BlockPos pos) {
        ServerLevel level = ctx.level();
        if (!permittedStand(ctx, pos) || biomeEntry(level, type, pos) == null
                || type.getCategory() == MobCategory.MONSTER && level.canSeeSky(pos) && !level.isNight()) return false;
        var center = Vec3.atBottomCenterOf(pos);
        return !level.hasNearbyAlivePlayer(center.x, center.y, center.z, 3)
                && level.noCollision(type.getAABB(center.x, center.y, center.z))
                && NaturalSpawner.isSpawnPositionOk(SpawnPlacements.getPlacementType(type), level, pos, type)
                && SpawnPlacements.checkSpawnRules(type, level, MobSpawnType.NATURAL, pos, level.random);
    }

    private static boolean spawn(AgentGoalService.BackgroundContext ctx, EntityType<?> type, BlockPos stand,
                                 List<BlockPos> cells, AgentEncounterSavedData data, AgentEncounterSavedData.Search search) {
        var level = ctx.level();
        var candidates = new ArrayList<Mob>();
        for (var pos : cells) {
            if (type.create(level) instanceof Mob mob) {
                var center = Vec3.atBottomCenterOf(pos);
                mob.moveTo(center.x, center.y, center.z, level.random.nextFloat() * 360, 0);
                if (ForgeEventFactory.checkSpawnPosition(mob, level, MobSpawnType.NATURAL)) candidates.add(mob);
            }
        }
        if (candidates.size() < cells.size()) return false;
        int searchedTicks = search.ticks;
        data.startBatch(search, stand, ctx.now());
        var added = new ArrayList<UUID>();
        try {
            for (var mob : candidates) {
                // Preserve normal equipment and variants while keeping the batch adults of the requested type.
                SpawnGroupData group = null;
                if (mob instanceof AgeableMob) group = new AgeableMob.AgeableMobGroupData(false);
                else if (mob instanceof Zombie) group = new Zombie.ZombieGroupData(false, false);
                else if (mob instanceof Spider) group = new Spider.SpiderEffectsGroupData();
                var pos = mob.blockPosition();
                ForgeEventFactory.onFinalizeSpawn(mob, level, level.getCurrentDifficultyAt(pos), MobSpawnType.COMMAND, group, null);
                if (!enabled(level) || !eligible(ctx, type)) break;
                if (!mob.isSpawnCancelled() && level.noCollision(mob, mob.getBoundingBox())
                        && level.addFreshEntity(mob)) added.add(mob.getUUID());
            }
        } finally {
            data.finishBatch(search, added, ctx.now());
            audit(ctx, "friendly_encounter_batch", "species=" + EntityType.getKey(type) + " scope=" + scope(ctx.goal(), type)
                    + " stand=" + stand.toShortString() + " searched_ticks=" + searchedTicks
                    + " count=" + added.size() + " entities=" + added);
        }
        return !added.isEmpty();
    }

    private static void audit(AgentGoalService.BackgroundContext ctx, String event, String detail) {
        GroupTeamDelegation.recordReceipt(ctx.level().getServer(), ctx.goal().id(), ctx.maid().getUUID(),
                "intent/" + event, detail);
        HuhuTalk.LOGGER.info("Friendly encounter {} order={} maid={} {}", event, ctx.goal().id(),
                ctx.maid().getUUID(), detail);
    }
}
