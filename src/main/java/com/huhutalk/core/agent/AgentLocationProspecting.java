package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Provides coarse leads. Surface observation verifies actual blocks before committing an outing. */
final class AgentLocationProspecting {
    private static final int STEP = 192;
    private static final int RINGS = 6;
    private static final int LOCATE_INTERVAL = 40;
    private static final List<ChunkPos> SAMPLES = ChunkPos.rangeClosed(new ChunkPos(0, 0), RINGS)
            .sorted(Comparator.comparingInt(pos -> pos.x * pos.x + pos.z * pos.z)).toList();

    private final ArrayDeque<ChunkPos> pending = new ArrayDeque<>();
    private final Set<ChunkPos> checked = new HashSet<>();
    private int sample;
    private long nextLocate;

    ChunkPos next(ServerLevel level, BlockPos origin, AgentLocationSource source, long now) {
        if (!pending.isEmpty()) return pending.removeFirst();
        if (sample >= SAMPLES.size() || now < nextLocate) return null;
        nextLocate = now + LOCATE_INTERVAL;

        var offset = SAMPLES.get(sample++);
        var center = origin.offset(offset.x * STEP, 0, offset.z * STEP);
        if (!level.getWorldBorder().isWithinBounds(center)) return null;
        if (source.kind() == AgentLocationSource.Kind.CROP) {
            var village = level.findNearestMapStructure(StructureTags.VILLAGE, center, 16, false);
            if (village != null) enqueue(new ChunkPos(village), 3);
        } else {
            var biome = level.findClosestBiome3d(candidate -> biomeMatches(source, candidate), center, 96, 32, 64);
            if (biome != null) enqueue(new ChunkPos(biome.getFirst()), 1);
        }
        // Sample ordinary terrain too. Biome and structure indexes are hints, including for datapacks.
        if (pending.isEmpty() && (offset.x != 0 || offset.z != 0)) enqueue(new ChunkPos(center), 0);
        return pending.pollFirst();
    }

    private void enqueue(ChunkPos center, int radius) {
        ChunkPos.rangeClosed(center, radius).sorted(Comparator.comparingInt(pos -> AgentNativeGeometry.chunkDistanceSquared(center, pos)))
                .filter(checked::add).forEach(pending::addLast);
    }

    private static boolean biomeMatches(AgentLocationSource source, Holder<Biome> biome) {
        return switch (source.kind()) {
            case CROP -> false;
            case BERRIES -> biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE);
            case TERRAIN -> source.block() == net.minecraft.world.level.block.Blocks.RED_SAND
                    ? biome.is(BiomeTags.IS_BADLANDS)
                    : biome.is(BiomeTags.IS_RIVER) || biome.is(BiomeTags.IS_BEACH)
                    || biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)
                    || biome.is(Biomes.LUSH_CAVES) || biome.is(Biomes.DESERT);
            case WOOD -> woodBiome(source, biome);
        };
    }

    private static boolean woodBiome(AgentLocationSource source, Holder<Biome> biome) {
        var wood = source.block().defaultBlockState();
        if (wood.is(BlockTags.SPRUCE_LOGS)) return biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE);
        if (wood.is(BlockTags.BIRCH_LOGS)) return biome.is(Biomes.BIRCH_FOREST)
                || biome.is(Biomes.OLD_GROWTH_BIRCH_FOREST) || biome.is(Biomes.FOREST);
        if (wood.is(BlockTags.ACACIA_LOGS)) return biome.is(BiomeTags.IS_SAVANNA);
        if (wood.is(BlockTags.JUNGLE_LOGS)) return biome.is(BiomeTags.IS_JUNGLE);
        if (wood.is(BlockTags.DARK_OAK_LOGS)) return biome.is(Biomes.DARK_FOREST);
        if (wood.is(BlockTags.CHERRY_LOGS)) return biome.is(Biomes.CHERRY_GROVE);
        if (wood.is(BlockTags.MANGROVE_LOGS)) return biome.is(Biomes.MANGROVE_SWAMP);
        if (wood.is(BlockTags.CRIMSON_STEMS)) return biome.is(Biomes.CRIMSON_FOREST);
        if (wood.is(BlockTags.WARPED_STEMS)) return biome.is(Biomes.WARPED_FOREST);
        return biome.is(BiomeTags.IS_FOREST) || biome.is(Biomes.PLAINS) || biome.is(Biomes.SWAMP);
    }
}
