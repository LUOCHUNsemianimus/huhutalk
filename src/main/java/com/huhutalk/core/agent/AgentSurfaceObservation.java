package com.huhutalk.core.agent;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** Team-local leads from loaded terrain. Every interaction still validates the live target. */
final class AgentSurfaceObservation {
    private static final int RANGE = 4;
    private static final int REFRESH_TICKS = 400;
    private static final int MAX_CHUNKS = 192;
    private static final int MAX_VISITS = 192;
    private static final int PROBE_RANGE = 20;
    private static final int PROBE_WAIT = 100;
    private static final int PROBE_TICKET_RADIUS = 2;
    private static final TicketType<ChunkPos> PROBE_TICKET =
            TicketType.create("huhutalk_surface_probe", Comparator.comparingLong(ChunkPos::toLong), PROBE_WAIT + 48);
    private static final Map<ServerLevel, Map<AgentGoalSavedData.LocationOrder, AgentSurfaceObservation>> LEVELS = new WeakHashMap<>();
    private static final Map<ServerLevel, Probe> PROBES = new WeakHashMap<>();
    private static final Map<ServerLevel, Long> LAST_SCAN = new WeakHashMap<>();

    record Lead(BlockPos pos, int rank, UUID entity) {
        Lead(BlockPos pos, int rank) { this(pos, rank, null); }

        boolean sameTarget(Lead other) {
            return entity == null && other.entity == null ? pos.equals(other.pos) : Objects.equals(entity, other.entity);
        }
    }
    private record Probe(AgentSurfaceObservation team, ChunkPos chunk, long started, long scanned) {}
    private record LocationRequest(AgentLocationSource source, long until) {}
    private record Lease(UUID worker, long until) {}

    private record Surface(List<BlockPos> stands, Map<String, List<BlockPos>> products,
                           Map<String, List<BlockPos>> growing, List<BlockPos> beds,
                           Map<String, BlockPos> structures, long observed) {}

    private final Map<String, LocationRequest> locationRequests = new LinkedHashMap<>();
    private final Map<String, AgentLocationProspecting> locationLeads = new HashMap<>();
    private final Map<ChunkPos, Surface> chunks = new LinkedHashMap<>();
    private final Set<BlockPos> visits = new LinkedHashSet<>();
    private final Map<ResourceKey<LootTable>, Set<String>> lootItems = new HashMap<>();
    private final Map<BlockPos, Lease> leases = new HashMap<>();
    private final AgentAnimalSearch animals = new AgentAnimalSearch();
    private final Map<String, String> animalAudits = new LinkedHashMap<>();
    private List<ChunkPos> probeOrder = List.of();
    private int probeIndex;
    private long probeUntil = -1;
    private Object lootRegistries;
    private long lastUsed;

    private AgentSurfaceObservation() {}

    AgentAnimalSearch animals() { return animals; }

    static void recordAnimalFailure(ServerLevel level, AgentGoal goal,
                                    com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid maid,
                                    UUID entity, long now) {
        var teams = LEVELS.get(level);
        if (teams == null) return;
        var team = teams.get(AgentGoalSavedData.LocationOrder.of(goal));
        if (team != null) team.animals.recordFailure(level, maid, entity, now);
    }

    void auditAnimal(AgentGoalService.BackgroundContext ctx, Animal animal, String item, String skipped) {
        String key = ctx.maid().getUUID() + "/" + item + "/" + animal.getUUID();
        String decision = skipped == null ? "candidate" : skipped;
        if (decision.equals(animalAudits.put(key, decision))) return;
        if (animalAudits.size() > 256) animalAudits.remove(animalAudits.keySet().iterator().next());
        com.huhutalk.core.social.GroupTeamDelegation.recordReceipt(ctx.level().getServer(), ctx.goal().id(),
                ctx.maid().getUUID(), "intent/animal_candidate", "uuid=" + animal.getUUID()
                        + " type=" + BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType())
                        + " dimension=" + ctx.level().dimension().location() + " item=" + item
                        + " position=" + animal.blockPosition().toShortString() + " distance=" + ctx.maid().distanceTo(animal)
                        + " decision=" + decision);
    }

    static AgentSurfaceObservation forTeam(AgentGoalService.BackgroundContext ctx) {
        var teams = LEVELS.computeIfAbsent(ctx.level(), ignored -> new HashMap<>());
        teams.values().removeIf(team -> ctx.now() - team.lastUsed > 20L * 60 * 45 || ctx.now() < team.lastUsed);
        var order = AgentGoalSavedData.LocationOrder.of(ctx.goal());
        var team = teams.computeIfAbsent(order, ignored -> new AgentSurfaceObservation());
        team.lastUsed = ctx.now();
        return team;
    }

    void rememberVisit(BlockPos pos) {
        visits.add(pos.immutable());
        if (visits.size() > MAX_VISITS) visits.remove(visits.iterator().next());
    }

    double distanceFromVisits(BlockPos pos) {
        return visits.stream().mapToDouble(visited -> AgentScoutObservation.horizontalDistanceSquared(visited, pos))
                .min().orElse(Double.MAX_VALUE);
    }

    void requestProbe(long now) {
        probeUntil = now + 160;
    }

    void requestLocationProbe(AgentGoalService.BackgroundContext ctx, AgentLocationSource source) {
        locationRequests.put(source.item(), new LocationRequest(source, ctx.now() + 80));
    }

    void refresh(AgentGoalService.BackgroundContext ctx) {
        if (!unlimited(ctx)) return;
        var level = ctx.level();
        if (LAST_SCAN.getOrDefault(level, -1L) == ctx.now()) return;
        Object current = level.getServer().reloadableRegistries();
        if (current != lootRegistries) {
            lootRegistries = current;
            lootItems.clear();
            chunks.clear();
        }
        var center = ctx.maid().chunkPosition();
        var source = level.getChunkSource();
        var probe = PROBES.get(level);
        if (probe != null) {
            var loaded = source.getChunkNow(probe.chunk().x, probe.chunk().z);
            boolean ready = loaded != null && ctx.now() - probe.started() >= 20
                    && level.isPositionEntityTicking(new BlockPos(probe.chunk().getMiddleBlockX(),
                    level.getSeaLevel(), probe.chunk().getMiddleBlockZ()));
            if (ready && probe.scanned() < 0) {
                probe.team().remember(level, loaded, ctx.now());
                PROBES.put(level, new Probe(probe.team(), probe.chunk(), probe.started(), ctx.now()));
                return;
            }
            if (ctx.now() < probe.started() || probe.scanned() >= 0 && ctx.now() - probe.scanned() >= 48
                    || probe.scanned() < 0 && ctx.now() - probe.started() >= PROBE_WAIT) {
                source.removeRegionTicket(PROBE_TICKET, probe.chunk(), PROBE_TICKET_RADIUS, probe.chunk());
                PROBES.remove(level);
                probe = null;
            }
        }
        if (probe == null && ctx.now() % 8 == 0) {
            locationRequests.values().removeIf(request -> ctx.now() > request.until());
            var requests = List.copyOf(locationRequests.values());
            for (var request : requests) {
                var target = request.source();
                var locator = locationLeads.computeIfAbsent(target.item(), ignored -> new AgentLocationProspecting());
                var pos = locator.next(level, ctx.goal().origin().position(), target, ctx.now());
                if (pos == null) continue;
                // Rotate between active orders for different resources.
                locationRequests.remove(target.item());
                locationRequests.put(target.item(), request);
                var middle = new BlockPos(pos.getMiddleBlockX(), ctx.maid().getBlockY(), pos.getMiddleBlockZ());
                if (!level.getWorldBorder().isWithinBounds(middle) || !ctx.maid().isWithinRestriction(middle)) break;
                source.addRegionTicket(PROBE_TICKET, pos, PROBE_TICKET_RADIUS, pos);
                PROBES.put(level, new Probe(this, pos, ctx.now(), -1));
                LAST_SCAN.put(level, ctx.now());
                return;
            }
        }
        for (ChunkPos pos : ChunkPos.rangeClosed(center, RANGE).sorted(Comparator.comparingInt(center::distanceSquared)).toList()) {
            var old = chunks.get(pos);
            if (old != null && ctx.now() - old.observed() < REFRESH_TICKS) continue;
            var chunk = source.getChunkNow(pos.x, pos.z);
            if (chunk == null) continue;
            remember(level, chunk, ctx.now());
            return;
        }
        if (probe != null || ctx.now() > probeUntil || ctx.now() % 4 != 0) return;
        if (probeOrder.isEmpty()) {
            var origin = new ChunkPos(ctx.goal().origin().position());
            probeOrder = ChunkPos.rangeClosed(origin, PROBE_RANGE)
                    .sorted(Comparator.comparingInt(origin::distanceSquared)).toList();
        }
        for (int skipped = 0; skipped < 24 && probeIndex < probeOrder.size(); skipped++) {
            var pos = probeOrder.get(probeIndex++);
            if (chunks.containsKey(pos)) continue;
            var middle = new BlockPos(pos.getMiddleBlockX(), ctx.maid().getBlockY(), pos.getMiddleBlockZ());
            if (!level.getWorldBorder().isWithinBounds(middle) || !ctx.maid().isWithinRestriction(middle)) continue;
            var chunk = source.getChunkNow(pos.x, pos.z);
            if (chunk != null) {
                remember(level, chunk, ctx.now());
            } else {
                source.addRegionTicket(PROBE_TICKET, pos, PROBE_TICKET_RADIUS, pos);
                PROBES.put(level, new Probe(this, pos, ctx.now(), -1));
            }
            return;
        }
    }

    private static boolean unlimited(AgentGoalService.BackgroundContext ctx) {
        return ctx.goal().perceptionMode() == AgentGoal.PerceptionMode.UNLIMITED && ctx.owner().mayBuild();
    }

    private void remember(ServerLevel level, LevelChunk chunk, long now) {
        LAST_SCAN.put(level, now);
        var pos = chunk.getPos();
        chunks.remove(pos);
        chunks.put(pos, scan(level, chunk, now));
        if (chunks.size() > MAX_CHUNKS) chunks.remove(chunks.keySet().iterator().next());
    }

    boolean available(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        var lease = leases.get(pos);
        return lease == null || lease.until() <= ctx.now() || lease.worker().equals(ctx.maid().getUUID());
    }

    void reserve(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        leases.values().removeIf(lease -> lease.until() <= ctx.now());
        leases.put(pos.immutable(), new Lease(ctx.maid().getUUID(), ctx.now() + 200));
    }

    boolean hasDistantFacility(AgentGoalService.BackgroundContext ctx, String item) {
        if (!unlimited(ctx) || !item.equals("minecraft:furnace") && !item.equals("minecraft:crafting_table")) return false;
        return chunks.values().stream().filter(surface -> ctx.now() - surface.observed() < 2400)
                .flatMap(surface -> surface.products().getOrDefault(item, List.of()).stream())
                .anyMatch(pos -> pos.distSqr(ctx.maid().blockPosition()) > 64 && available(ctx, pos)
                        && ctx.maid().isWithinRestriction(pos) && (!AgentNavigation.isChunkLoaded(ctx.level(), pos)
                        || ctx.level().getBlockState(pos).is(item.equals("minecraft:furnace") ? Blocks.FURNACE : Blocks.CRAFTING_TABLE)));
    }

    List<BlockPos> confirmedLocations(AgentGoalService.BackgroundContext ctx, AgentLocationSource source) {
        var level = ctx.level();
        var feet = ctx.maid().blockPosition();
        return chunks.values().stream()
                .flatMap(surface -> surface.products().getOrDefault(source.observedItem(), List.of()).stream())
                .filter(block -> ctx.maid().isWithinRestriction(block) && level.mayInteract(ctx.owner(), block)
                        && AgentNavigation.isChunkLoaded(level, block) && source.matches(level.getBlockState(block)))
                .sorted(Comparator.comparingDouble(feet::distSqr)).toList();
    }

    List<Lead> leads(AgentGoalService.BackgroundContext ctx, Set<String> items, String crop, boolean needsBed) {
        if (!unlimited(ctx)) return List.of();
        var level = ctx.level();
        var maid = ctx.maid();
        var feet = maid.blockPosition();
        var result = new ArrayList<>(animals.leads(ctx, items));
        for (var entry : chunks.entrySet()) {
            var pos = entry.getKey();
            var loaded = level.getChunkSource().getChunkNow(pos.x, pos.z);
            var surface = entry.getValue();
            for (String item : items) {
                surface.products().getOrDefault(item, List.of()).stream()
                        .filter(block -> loaded == null || products(level, loaded.getBlockState(block)).contains(item))
                        .min(Comparator.comparingDouble(feet::distSqr))
                        .ifPresent(block -> result.add(new Lead(block,
                                item.equals("minecraft:wheat_seeds") ? 3 : loaded == null ? 1 : 0)));
            }
            if (crop != null) {
                surface.growing().getOrDefault(crop, List.of()).stream()
                        .filter(block -> loaded == null || crop.equals(AgentCropAction.product(loaded.getBlockState(block))))
                        .min(Comparator.comparingDouble(feet::distSqr))
                        .ifPresent(block -> result.add(new Lead(block, 1)));
            }
            if (needsBed && loaded != null) {
                surface.beds().stream().filter(soil -> AgentCropAction.plantingSite(level, soil))
                        .sorted(Comparator.comparingDouble(feet::distSqr)).limit(3)
                        .forEach(soil -> result.add(new Lead(soil, 0)));
            }
            if (crop != null) surface.structures().forEach((id, stand) -> {
                if (id.startsWith("minecraft:village_")) result.add(new Lead(stand, 2));
            });
        }
        return result.stream().distinct().filter(lead -> maid.isWithinRestriction(lead.pos()) && available(ctx, lead.pos()))
                .sorted(Comparator.comparingInt(Lead::rank).thenComparingDouble(lead -> feet.distSqr(lead.pos())))
                .limit(48).toList();
    }

    List<BlockPos> nearbyStands(ServerLevel level, BlockPos feet) {
        return chunks.entrySet().stream()
                .filter(entry -> new ChunkPos(feet).distanceSquared(entry.getKey()) <= RANGE * RANGE * 2)
                .flatMap(entry -> entry.getValue().stands().stream())
                .filter(pos -> feet.distSqr(pos) <= AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE
                        && AgentScoutObservation.isUsableStand(level, pos)).toList();
    }

    private Surface scan(ServerLevel level, LevelChunk chunk, long now) {
        var stands = new ArrayList<BlockPos>();
        var products = new HashMap<String, List<BlockPos>>();
        var growing = new HashMap<String, List<BlockPos>>();
        var beds = new ArrayList<BlockPos>();
        var structures = new HashMap<String, BlockPos>();
        var origin = chunk.getPos();
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
            int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            var soil = new BlockPos(origin.getMinBlockX() + x, y, origin.getMinBlockZ() + z);
            var above = soil.above();
            boolean stand = x % 4 == 2 && z % 4 == 2 && AgentScoutObservation.isUsableStand(level, above);
            if (stand) stands.add(above);
            for (BlockPos pos : List.of(soil.below(), soil, above)) {
                var state = level.getBlockState(pos);
                String crop = AgentCropAction.product(state);
                if (crop != null && !AgentCropAction.mature(state)) add(growing, crop, pos);
                for (String item : products(level, state)) add(products, item, pos);
                if (beds.size() < 32 && AgentCropAction.cultivable(state) && AgentCropAction.plantingSite(level, pos)) {
                    beds.add(pos);
                }
            }
            if (level.getBlockState(soil).is(net.minecraft.tags.BlockTags.LOGS)) {
                for (int depth = 2; depth <= 16; depth++) {
                    var trunk = soil.below(depth);
                    if (!level.getBlockState(trunk).is(net.minecraft.tags.BlockTags.LOGS)) break;
                    for (String item : products(level, level.getBlockState(trunk))) add(products, item, trunk);
                }
            }
            // Ocean-floor height exposes underwater clay and sand hidden by the water surface.
            int floorY = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
            if (floorY < y - 1) {
                var floor = soil.atY(floorY);
                for (var pos : List.of(floor.below(), floor, floor.above())) {
                    var state = chunk.getBlockState(pos);
                    if (state.is(Blocks.CLAY)) add(products, "minecraft:clay_ball", pos);
                    if (state.is(Blocks.SAND)) add(products, "minecraft:sand", pos);
                    if (state.is(Blocks.RED_SAND)) add(products, "minecraft:red_sand", pos);
                }
            }
        }
        if (!stands.isEmpty()) {
            var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
            chunk.getAllStarts().forEach((structure, start) -> {
                if (!start.isValid()) return;
                var id = registry.getKey(structure);
                var center = start.getBoundingBox().getCenter();
                if (id != null) stands.stream().min(Comparator.comparingDouble(center::distSqr))
                        .ifPresent(stand -> structures.put(id.toString(), stand));
            });
        }
        return new Surface(stands, products, growing, beds, structures, now);
    }

    private Set<String> products(ServerLevel level, net.minecraft.world.level.block.state.BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) return Set.of();
        if (!AgentCropAction.mature(state)) return Set.of();
        var block = state.getBlock();
        var drops = lootItems.computeIfAbsent(block.getLootTable(), key -> lootProducts(level, key));
        var result = new HashSet<>(drops);
        String crop = AgentCropAction.harvestProduct(state);
        if (crop != null) result.add(crop);
        if (state.is(Blocks.SWEET_BERRY_BUSH)
                && state.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE) == 3) result.add("minecraft:sweet_berries");
        if (block.asItem() != Items.AIR) result.add(BuiltInRegistries.ITEM.getKey(block.asItem()).toString());
        return result;
    }

    static Set<String> lootProducts(ServerLevel level, ResourceKey<LootTable> key) {
        var loot = level.getServer().reloadableRegistries().getLootTable(key);
        var items = new HashSet<String>();
        if (loot != LootTable.EMPTY) {
            LootTable.DIRECT_CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE, level.registryAccess()), loot)
                    .result().ifPresent(json -> collectLootItems(json, items));
        }
        return Set.copyOf(items);
    }

    private static void add(Map<String, List<BlockPos>> index, String item, BlockPos pos) {
        var locations = index.computeIfAbsent(item, ignored -> new ArrayList<>());
        if (locations.size() < 32) locations.add(pos);
    }

    private static void collectLootItems(JsonElement json, Set<String> items) {
        if (json.isJsonArray()) {
            json.getAsJsonArray().forEach(child -> collectLootItems(child, items));
        } else if (json.isJsonObject()) {
            var object = json.getAsJsonObject();
            var type = object.get("type");
            var name = object.get("name");
            if (type != null && type.isJsonPrimitive() && "minecraft:item".equals(type.getAsString())
                    && name != null && name.isJsonPrimitive() && name.getAsJsonPrimitive().isString()) {
                items.add(name.getAsString());
            }
            object.asMap().values().forEach(child -> collectLootItems(child, items));
        }
    }
}
