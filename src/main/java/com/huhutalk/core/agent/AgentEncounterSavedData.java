package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** World storage for search progress and batches, independent of worker assignments. */
final class AgentEncounterSavedData extends SavedData {
    static final int SEARCH_TICKS = 3600;
    static final int COOLDOWN_TICKS = 2400;
    private static final long EXPIRY_TICKS = AgentGoal.MAX_TEAM_TTL_TICKS + COOLDOWN_TICKS;
    private static final int MAX_SEARCHES = 1024;
    private static final int RECLAIM_INTERVAL = 1200;
    private final Map<String, Search> searches = new HashMap<>();
    private long nextReclaim;

    static AgentEncounterSavedData get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(
                new Factory<>(AgentEncounterSavedData::new, AgentEncounterSavedData::load),
                "huhutalk_friendly_encounters");
    }

    static final class Search {
        int ticks;
        long lastSearchTick = -1;
        long updated;
        long readyAt;
        BlockPos batchSite;
        List<UUID> batch = List.of();
    }

    Search search(String scope, long now) {
        if (now >= nextReclaim) {
            nextReclaim = now + RECLAIM_INTERVAL;
            if (searches.values().removeIf(search -> now - search.updated >= EXPIRY_TICKS)) setDirty();
        }
        return searches.get(scope);
    }

    void advance(String scope, long now) {
        Search search = search(scope, now);
        if (search == null) {
            if (searches.size() >= MAX_SEARCHES) return;
            search = new Search();
            searches.put(scope, search);
        }
        if (now <= search.lastSearchTick || now < search.readyAt) return;
        search.lastSearchTick = now;
        search.updated = now;
        if (search.ticks < SEARCH_TICKS) search.ticks++;
        setDirty();
    }

    boolean nearbyBatch(ServerLevel level, String species, BlockPos site, long now) {
        return searches.entrySet().stream().anyMatch(entry -> {
            var search = entry.getValue();
            return entry.getKey().endsWith("/" + species) && search.batchSite != null
                    && search.batchSite.distSqr(site) < 32 * 32
                    && (now < search.readyAt || outstanding(level, search));
        });
    }

    boolean outstanding(ServerLevel level, Search search) {
        return search.batchSite != null && (!level.areEntitiesLoaded(ChunkPos.asLong(search.batchSite))
                || search.batch.stream().anyMatch(id -> {
                    var entity = level.getEntity(id);
                    return entity != null && entity.isAlive();
                }));
    }

    void startBatch(Search search, BlockPos site, long now) {
        search.ticks = 0;
        search.updated = now;
        search.readyAt = now + COOLDOWN_TICKS;
        search.batchSite = site;
        search.batch = List.of();
        setDirty();
    }

    void finishBatch(Search search, List<UUID> batch, long now) {
        search.batch = List.copyOf(batch);
        if (batch.isEmpty()) {
            search.batchSite = null;
            search.readyAt = now + 100;
            search.ticks = SEARCH_TICKS;
        }
        setDirty();
    }

    static AgentEncounterSavedData load(CompoundTag root, HolderLookup.Provider registries) {
        var data = new AgentEncounterSavedData();
        var rows = root.getList("searches", Tag.TAG_COMPOUND);
        for (int i = 0; i < Math.min(rows.size(), MAX_SEARCHES); i++) {
            var row = rows.getCompound(i);
            String scope = row.getString("scope");
            if (!scope.startsWith("team/") || scope.length() > 512) continue;
            var search = new Search();
            search.ticks = Math.clamp(row.getInt("ticks"), 0, SEARCH_TICKS);
            search.lastSearchTick = row.getLong("last_search");
            search.updated = row.getLong("updated");
            search.readyAt = row.getLong("ready");
            if (row.contains("site", Tag.TAG_LONG)) {
                search.batchSite = BlockPos.of(row.getLong("site"));
                var members = row.getList("members", Tag.TAG_COMPOUND);
                var ids = new ArrayList<UUID>();
                for (int j = 0; j < Math.min(members.size(), AgentFriendlyEncounter.MAX_GROUP); j++) {
                    var member = members.getCompound(j);
                    if (member.hasUUID("id")) ids.add(member.getUUID("id"));
                }
                search.batch = List.copyOf(ids);
            }
            data.searches.put(scope, search);
        }
        return data;
    }

    @Override public CompoundTag save(CompoundTag root, HolderLookup.Provider registries) {
        var rows = new ListTag();
        searches.forEach((scope, search) -> {
            var row = new CompoundTag();
            row.putString("scope", scope);
            row.putInt("ticks", search.ticks);
            row.putLong("last_search", search.lastSearchTick);
            row.putLong("updated", search.updated);
            row.putLong("ready", search.readyAt);
            if (search.batchSite != null) {
                row.putLong("site", search.batchSite.asLong());
                var members = new ListTag();
                for (var id : search.batch) {
                    var member = new CompoundTag();
                    member.putUUID("id", id);
                    members.add(member);
                }
                row.put("members", members);
            }
            rows.add(row);
        });
        root.put("searches", rows);
        return root;
    }
}
