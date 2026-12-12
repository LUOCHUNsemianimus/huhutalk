package com.huhutalk.core.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Directional clues from observable terrain in chunks that are already loaded. */
final class AgentSearchObservation {
    private static final int[][] BEARINGS = {{0, -1}, {1, -1}, {1, 0}, {1, 1},
            {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}};
    private static final String[] NAMES = {"north", "northeast", "east", "southeast",
            "south", "southwest", "west", "northwest"};
    private static final int RESOURCE_RESULTS = 3;
    private static final int SECTION_LIMIT = 96;
    private static final int RAY_LIMIT = 256;

    record Ranges(int precise, int biome) { }
    record Resource(BlockPos position, String id) { }
    record Precise(List<Resource> resources, boolean limited) { }

    static Ranges ranges(ServerLevel level, ServerPlayer owner) {
        var players = level.getServer().getPlayerList();
        return ranges(players.getSimulationDistance(), players.getViewDistance(),
                owner == null ? players.getViewDistance() : ((com.huhutalk.common.AgentViewDistanceSource) owner).huhutalk$requestedAgentView());
    }

    static Ranges ranges(int simulation, int serverView, int requestedView) {
        return new Ranges(simulation * 16, Math.min(serverView, requestedView) * 16);
    }

    static AgentScoutObservation.ResourceTarget target(AgentScoutObservation.ResourceTarget preferred,
                                                         AgentGoalProgress.Report progress) {
        if (preferred != AgentScoutObservation.ResourceTarget.NONE || progress == null || !progress.verified()) {
            return preferred;
        }
        for (var need : progress.items()) {
            if (need.remaining() <= 0) continue;
            ResourceLocation id = ResourceLocation.tryParse(need.itemId());
            if (id == null) continue;
            var item = BuiltInRegistries.ITEM.get(id);
            if (item.builtInRegistryHolder().is(ItemTags.LOGS)) return AgentScoutObservation.ResourceTarget.LOG;
            if (item == Items.STONE || item == Items.COBBLESTONE) return AgentScoutObservation.ResourceTarget.STONE;
            if (item == Items.RAW_IRON) return AgentScoutObservation.ResourceTarget.IRON;
        }
        return preferred;
    }

    private AgentSearchObservation() { }

    static List<BlockPos> sampleColumns(BlockPos origin, int... distances) {
        List<BlockPos> columns = new ArrayList<>();
        for (int distance : distances) {
            for (int[] bearing : BEARINGS) {
                int offset = bearing[0] != 0 && bearing[1] != 0
                        ? (int) Math.round(distance / Math.sqrt(2)) : distance;
                columns.add(origin.offset(bearing[0] * offset, 0, bearing[1] * offset));
            }
        }
        return columns;
    }

    static String environment(ServerLevel level, BlockPos origin, Vec3 eye, Ranges ranges,
                              AgentScoutObservation.ResourceTarget target, Precise precise) {
        JsonObject result = new JsonObject();
        result.addProperty("precise_range_blocks", ranges.precise());
        result.addProperty("biome_range_blocks", ranges.biome());
        result.addProperty("precise_scan_limited", precise.limited());
        JsonArray resources = new JsonArray();
        result.add("visible_resource_hints", resources);
        for (Resource resource : precise.resources()) {
            JsonObject hint = new JsonObject();
            hint.addProperty("kind", target.jsonName());
            hint.addProperty("id", resource.id());
            hint.addProperty("x", resource.position().getX());
            hint.addProperty("y", resource.position().getY());
            hint.addProperty("z", resource.position().getZ());
            resources.add(hint);
        }
        JsonArray directions = new JsonArray();
        result.add("visible_biome_directions", directions);
        LevelChunk current = loaded(level, origin);
        if (current == null) return result.toString();
        String currentBiome = biome(current, origin);
        result.addProperty("biome", currentBiome);
        Set<String> seen = new HashSet<>();
        seen.add(currentBiome);
        int limit = ranges.biome();
        List<Integer> rings = new ArrayList<>();
        for (int ring = 12; ring < limit; ring += 12) rings.add(ring);
        if (limit > 0) rings.add(limit);
        for (BlockPos column : sampleColumns(origin, rings.stream().mapToInt(Integer::intValue).toArray())) {
            if (!AgentSearchProgress.withinHorizontalRange(origin, column, limit)) continue;
            LevelChunk chunk = loaded(level, column);
            if (chunk == null) continue;
            BlockPos surface = column.atY(chunk.getHeight(Heightmap.Types.WORLD_SURFACE,
                    column.getX() & 15, column.getZ() & 15));
            if (!level.isInWorldBounds(surface) || chunk.getBlockState(surface).isAir()
                    || !AgentOreObservation.isVisibleDistantResource(level, eye, surface)) continue;
            String observed = biome(chunk, surface);
            if (observed.isEmpty() || !seen.add(observed)) continue;
            JsonObject hint = new JsonObject();
            hint.addProperty("biome", observed);
            hint.addProperty("direction", bearing(origin, surface));
            directions.add(hint);
            if (directions.size() == 3) break;
        }
        return result.toString();
    }

    static Precise preciseResources(ServerLevel level, BlockPos origin, Vec3 eye, int range,
                                    AgentScoutObservation.ResourceTarget target) {
        return preciseResources(level, origin, eye, range, target, pos -> true);
    }

    static Precise preciseResources(ServerLevel level, BlockPos origin, Vec3 eye, int range,
                                    AgentScoutObservation.ResourceTarget target, Predicate<BlockPos> direction) {
        if (range <= 0 || target == AgentScoutObservation.ResourceTarget.NONE) return new Precise(List.of(), false);
        Predicate<BlockState> matches = state -> AgentScoutObservation.matchesTarget(state, target);
        List<LevelChunk> chunks = new ArrayList<>();
        for (int x = (origin.getX() - range) >> 4; x <= (origin.getX() + range) >> 4; x++) {
            for (int z = (origin.getZ() - range) >> 4; z <= (origin.getZ() + range) >> 4; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk != null) chunks.add(chunk);
            }
        }
        chunks.sort(Comparator.comparingDouble(chunk -> chunkDistanceSquared(chunk.getPos(), origin)));
        List<Resource> visible = new ArrayList<>();
        Set<Long> visibleColumns = new HashSet<>();
        int sections = 0;
        int rays = 0;
        for (LevelChunk chunk : chunks) {
            if (chunkDistanceSquared(chunk.getPos(), origin) > (double) range * range) break;
            List<BlockPos> candidates = new ArrayList<>();
            if (target == AgentScoutObservation.ResourceTarget.STONE) {
                addSurfaceStone(chunk, matches, candidates);
            } else {
                var chunkSections = chunk.getSections();
                for (int i = 0; i < chunkSections.length; i++) {
                    var section = chunkSections[i];
                    if (section.hasOnlyAir() || !section.maybeHas(matches)) continue;
                    if (++sections > SECTION_LIMIT) return new Precise(List.copyOf(visible), true);
                    int baseY = level.getSectionYFromSectionIndex(i) << 4;
                    for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) {
                        if (!matches.test(section.getBlockState(x, y, z))) continue;
                        candidates.add(new BlockPos(chunk.getPos().getMinBlockX() + x, baseY + y,
                                chunk.getPos().getMinBlockZ() + z));
                    }
                }
            }
            candidates.sort(Comparator.comparingDouble(pos -> eye.distanceToSqr(Vec3.atCenterOf(pos))));
            for (BlockPos pos : candidates) {
                if (!direction.test(pos) || !AgentSearchProgress.withinHorizontalRange(origin, pos, range)
                        || !level.getWorldBorder().isWithinBounds(pos)
                        || visibleColumns.contains(pos.atY(0).asLong())) continue;
                if (++rays > RAY_LIMIT) return new Precise(List.copyOf(visible), true);
                if (!AgentOreObservation.isVisibleDistantResource(level, eye, pos)) continue;
                String id = BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(pos).getBlock()).toString();
                visible.add(new Resource(pos, id));
                visibleColumns.add(pos.atY(0).asLong());
                if (visible.size() == RESOURCE_RESULTS) return new Precise(List.copyOf(visible), true);
            }
        }
        return new Precise(List.copyOf(visible), false);
    }

    private static double chunkDistanceSquared(ChunkPos chunk, BlockPos origin) {
        int dx = Math.max(0, Math.max(chunk.getMinBlockX() - origin.getX(), origin.getX() - chunk.getMaxBlockX()));
        int dz = Math.max(0, Math.max(chunk.getMinBlockZ() - origin.getZ(), origin.getZ() - chunk.getMaxBlockZ()));
        return (double) dx * dx + (double) dz * dz;
    }

    private static void addSurfaceStone(LevelChunk chunk, Predicate<BlockState> matches, List<BlockPos> candidates) {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
            BlockPos surface = new BlockPos(chunk.getPos().getMinBlockX() + x,
                    chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), chunk.getPos().getMinBlockZ() + z);
            for (int depth = 0; depth <= 2; depth++) {
                BlockPos block = surface.below(depth);
                if (matches.test(chunk.getBlockState(block))) candidates.add(block);
            }
        }
    }

    private static LevelChunk loaded(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos)
                ? level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) : null;
    }

    private static String biome(LevelChunk chunk, BlockPos pos) {
        return chunk.getNoiseBiome(QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()),
                QuartPos.fromBlock(pos.getZ())).unwrapKey().map(key -> key.location().toString()).orElse("");
    }

    private static String bearing(BlockPos origin, BlockPos point) {
        int x = Integer.compare(point.getX(), origin.getX());
        int z = Integer.compare(point.getZ(), origin.getZ());
        for (int i = 0; i < BEARINGS.length; i++) {
            if (BEARINGS[i][0] == x && BEARINGS[i][1] == z) return NAMES[i];
        }
        return "";
    }
}
