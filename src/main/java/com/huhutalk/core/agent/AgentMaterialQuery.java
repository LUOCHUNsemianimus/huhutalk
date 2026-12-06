package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Reads physical block states a section at a time. Each goal owns at most one query ticket. */
final class AgentMaterialQuery {
    static final int MAX_CHUNK_RADIUS = 8;
    private static final long LOAD_TIMEOUT = 200;
    private static final TicketType<String> TICKET = TicketType.create("huhutalk_material_query", String::compareTo);

    private final String goalId;
    private final ServerLevel level;
    private final List<ChunkPos> pages;
    private final ChunkPos center;
    private final int radius;
    private final Predicate<BlockState> matches;
    private final Predicate<BlockPos> inArea;
    private final List<Integer> nearbySections;
    private final boolean loadedOnly;
    private final ArrayDeque<BlockPos> candidates = new ArrayDeque<>();
    private ChunkPos ticket;
    private long requestTime;
    private int page;
    private int section;
    private int scanned;
    private int skipped;

    AgentMaterialQuery(String goalId, ServerLevel level, BlockPos origin, Block block) {
        this(goalId, level, origin, state -> state.is(block), false);
    }

    AgentMaterialQuery(String goalId, ServerLevel level, BlockPos origin, Predicate<BlockState> matches) {
        this(goalId, level, origin, matches, true);
    }

    private AgentMaterialQuery(String goalId, ServerLevel level, BlockPos origin,
                               Predicate<BlockState> matches, boolean nearbyFirst) {
        this(goalId, level, origin, matches, nearbyFirst, pos -> true, new ChunkPos(origin), MAX_CHUNK_RADIUS, false);
    }

    AgentMaterialQuery(String goalId, ServerLevel level, BlockPos origin, Predicate<BlockState> matches,
                       Predicate<BlockPos> inArea, ChunkPos center, int radius) {
        this(goalId, level, origin, matches, true, inArea, center, radius, false);
    }

    AgentMaterialQuery(String goalId, ServerLevel level, BlockPos origin, Predicate<BlockState> matches,
                       boolean nearbyFirst, Predicate<BlockPos> inArea, ChunkPos center, int radius, boolean loadedOnly) {
        this.goalId = goalId;
        this.level = level;
        this.pages = pages(center, radius);
        this.center = center;
        this.radius = radius;
        this.matches = matches;
        this.inArea = inArea;
        this.loadedOnly = loadedOnly;
        this.nearbySections = nearbyFirst
                ? sectionsNear(level.getSectionsCount(), level.getSectionIndex(origin.getY())) : List.of();
    }

    static List<Integer> sectionsNear(int count, int origin) {
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(i);
        result.sort(Comparator.comparingInt(index -> Math.abs(index - origin)));
        return List.copyOf(result);
    }

    static List<ChunkPos> pages(ChunkPos origin, int radius) {
        List<ChunkPos> pages = new ArrayList<>();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                pages.add(new ChunkPos(origin.x + x, origin.z + z));
            }
        }
        // Visit all closer chunk rings before moving outward, including negative coordinates.
        pages.sort(Comparator.comparingInt(pos -> {
            int dx = pos.x - origin.x;
            int dz = pos.z - origin.z;
            return dx * dx + dz * dz;
        }));
        return List.copyOf(pages);
    }

    BlockPos next(BlockPos feet, long now) {
        if (!candidates.isEmpty() || exhausted()) return candidates.pollFirst();
        ChunkPos pos = pages.get(page);
        if (!level.getWorldBorder().isWithinBounds(pos)) {
            finishPage(false);
            return null;
        }
        var chunks = level.getChunkSource();
        var chunk = chunks.getChunkNow(pos.x, pos.z);
        if (chunk == null) {
            if (loadedOnly) {
                finishPage(false);
            } else if (ticket == null) {
                ticket = pos;
                requestTime = now;
                chunks.addRegionTicket(TICKET, ticket, 0, goalId);
            } else if (now - requestTime >= LOAD_TIMEOUT) {
                finishPage(false);
            }
            return null;
        }
        var sections = chunk.getSections();
        while (section < sections.length) {
            int index = nearbySections.isEmpty() ? section : nearbySections.get(section);
            section++;
            var data = sections[index];
            if (data.hasOnlyAir() || !data.maybeHas(matches)) continue;
            int baseY = level.getSectionYFromSectionIndex(index) << 4;
            List<BlockPos> found = new ArrayList<>();
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) {
                if (!matches.test(data.getBlockState(x, y, z))) continue;
                var candidate = new BlockPos(pos.getMinBlockX() + x, baseY + y, pos.getMinBlockZ() + z);
                if (inArea.test(candidate)) found.add(candidate);
            }
            if (found.isEmpty()) continue;
            found.sort(Comparator.comparingDouble(feet::distSqr));
            candidates.addAll(found);
            break;
        }
        if (section == sections.length) finishPage(true);
        // A selected coordinate is only a snapshot. Movement keeps its own local lease.
        release();
        return candidates.pollFirst();
    }

    BlockPos next(BlockPos feet, long now, ToIntFunction<BlockPos> approachCost) {
        BlockPos first = next(feet, now);
        if (first == null) return null;
        BlockPos selected = first;
        int cost = approachCost.applyAsInt(selected);
        for (var candidate : candidates.stream().limit(3).toList()) {
            int alternative = approachCost.applyAsInt(candidate);
            if (alternative >= cost) continue;
            selected = candidate;
            cost = alternative;
        }
        if (candidates.remove(selected)) {
            // Keep the original candidate available if this approach later fails.
            candidates.addFirst(first);
        }
        return selected;
    }

    private void finishPage(boolean loaded) {
        release();
        page++;
        section = 0;
        if (loaded) scanned++;
        else skipped++;
    }

    void release() {
        if (ticket == null) return;
        level.getChunkSource().removeRegionTicket(TICKET, ticket, 0, goalId);
        ticket = null;
    }

    boolean exhausted() { return page == pages.size() && candidates.isEmpty(); }
    ChunkPos center() { return center; }
    int radius() { return radius; }
    int scanned() { return scanned; }
    int skipped() { return skipped; }
    int tickets() { return ticket == null ? 0 : 1; }
}
