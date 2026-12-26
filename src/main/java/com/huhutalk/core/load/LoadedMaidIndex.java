package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.entity.EntityAccess;

import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 服务端可见女仆索引。所有可变状态仅在服务器线程访问。 */
public final class LoadedMaidIndex {
    private static final Map<MinecraftServer, LoadedMaidIndex> SERVERS = new IdentityHashMap<>();
    private final VisibleOrder<ServerLevel, EntityMaid> visible = new VisibleOrder<>();
    private final Map<EntityMaid, Change> changes = new LinkedHashMap<>();

    private static LoadedMaidIndex get(MinecraftServer server) {
        return SERVERS.computeIfAbsent(server, ignored -> new LoadedMaidIndex());
    }

    static void clear(MinecraftServer server) {
        SERVERS.remove(server);
    }

    public static void trackingChanged(EntityAccess entity, boolean tracking) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || !level.getServer().isSameThread()) return;
        if (tracking && !isVisible(level, maid)) return;
        var index = get(level.getServer());
        index.visible.update(level, maid, tracking);
        index.changes.put(maid, new Change(level, tracking ? null : new ChunkPos(maid.blockPosition()), null));
    }

    static void recordMove(EntityAccess entity, ChunkPos origin, ChunkPos destination) {
        if (entity instanceof EntityMaid maid && maid.level() instanceof ServerLevel level
                && level.getServer().isSameThread()) {
            get(level.getServer()).changes.compute(maid, (ignored, previous) ->
                    new Change(level, previous != null && previous.level() == level
                            ? previous.hiddenAt() : null,
                            previous != null && previous.level() == level
                            && (destination.equals(previous.hiddenAt()) || origin.equals(previous.destination()))
                            ? destination : null));
        }
    }

    static Map<EntityMaid, Change> drainChanges(MinecraftServer server) {
        var index = SERVERS.get(server);
        if (index == null || index.changes.isEmpty()) return Map.of();
        var result = new LinkedHashMap<>(index.changes);
        index.changes.clear();
        return result;
    }

    record Change(ServerLevel level, ChunkPos hiddenAt, ChunkPos destination) {
        boolean confirmsHandoff(ChunkPos ticketChunk, ChunkPos currentChunk) {
            return hiddenAt != null && currentChunk.equals(destination) && !currentChunk.equals(ticketChunk);
        }
    }

    /** 复用联系人原有扫描周期，按实际可见表校正顺序。 */
    public static List<EntityMaid> rescan(MinecraftServer server) {
        if (!server.isSameThread()) return collectVisible(server);
        var index = get(server);
        var result = collectVisible(server);
        index.visible.levels.clear();
        for (var maid : result) {
            if (maid.level() instanceof ServerLevel level) index.visible.update(level, maid, true);
        }
        return result;
    }

    private static List<EntityMaid> collectVisible(MinecraftServer server) {
        var result = new ArrayList<EntityMaid>();
        for (var level : server.getAllLevels()) {
            for (var entity : level.getAllEntities()) {
                if (entity instanceof EntityMaid maid && isVisible(level, maid)) result.add(maid);
            }
        }
        return result;
    }

    static boolean isVisible(ServerLevel level, EntityMaid maid) {
        return !maid.isRemoved() && maid.level() == level && level.getEntity(maid.getId()) == maid;
    }

    public static List<EntityMaid> inLevelOrder(MinecraftServer server) {
        if (!server.isSameThread()) return collectVisible(server);
        var index = SERVERS.get(server);
        var result = new ArrayList<EntityMaid>();
        if (index != null) {
            for (var level : server.getAllLevels()) {
                for (var maid : index.visible.in(level)) {
                    if (isVisible(level, maid)) result.add(maid);
                }
            }
        }
        return result;
    }

    public static EntityMaid find(MinecraftServer server, String key) {
        // 稳定 ID 可原地更新，按可见表顺序读取当前值，保留重号首个匹配。
        var index = SERVERS.get(server);
        if (index == null) return null;
        for (var level : server.getAllLevels()) {
            for (var maid : index.visible.in(level)) {
                if (maid instanceof StableIdProvider provider && key.equals(provider.getStableId())
                        && isVisible(level, maid)) return maid;
            }
        }
        return null;
    }

    static final class VisibleOrder<L, E> {
        private final Map<L, LinkedHashSet<E>> levels = new IdentityHashMap<>();

        void update(L level, E entity, boolean tracking) {
            if (tracking) {
                levels.computeIfAbsent(level, ignored -> new LinkedHashSet<>()).add(entity);
            } else {
                var entities = levels.get(level);
                if (entities != null) {
                    entities.remove(entity);
                    if (entities.isEmpty()) levels.remove(level);
                }
            }
        }

        Iterable<E> in(L level) {
            var entities = levels.get(level);
            return entities == null ? List.of() : entities;
        }
    }
}
