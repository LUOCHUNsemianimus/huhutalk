package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 只在服务器线程访问。索引不负责生成稳定 ID，也不为查询加载区块。 */
public final class LoadedMaidIndex {
    private static final Map<MinecraftServer, LoadedMaidIndex> SERVERS = new IdentityHashMap<>();
    private final Set<EntityMaid> maids = new LinkedHashSet<>();
    private final Map<String, EntityMaid> byId = new HashMap<>();
    private final Map<EntityMaid, Boolean> changed = new LinkedHashMap<>();
    private boolean initialized;

    static LoadedMaidIndex get(MinecraftServer server) {
        return SERVERS.computeIfAbsent(server, ignored -> new LoadedMaidIndex());
    }

    static void clear(MinecraftServer server) {
        SERVERS.remove(server);
    }

    private static String id(EntityMaid maid) {
        return maid instanceof StableIdProvider provider ? provider.getStableId() : null;
    }

    private static boolean visible(MinecraftServer server, EntityMaid maid) {
        return !maid.isRemoved() && maid.level() instanceof ServerLevel level
                && server.getLevel(level.dimension()) == level && level.getEntity(maid.getId()) == maid;
    }

    void changed(EntityMaid maid, boolean moved) {
        changed.merge(maid, moved, Boolean::logicalOr);
        // 加入事件早于实体注册，查询时仍须核对 level.getEntity。
        maids.add(maid);
    }

    void left(EntityMaid maid) {
        changed.remove(maid);
        maids.remove(maid);
        byId.remove(id(maid), maid);
    }

    List<EntityMaid> drainChanges(MinecraftServer server) {
        if (changed.isEmpty()) return List.of();
        var result = new ArrayList<EntityMaid>(changed.size());
        changed.forEach((maid, moved) -> {
            // 跨入尚未被跟踪的区块时，原版可能先停止跟踪，再报告移动。
            // 只有真实区段移动可以先于可见性接票，取消的加入事件不能创建票据。
            if (visible(server, maid) || (moved && !maid.isRemoved() && maid.level() instanceof ServerLevel level
                    && server.getLevel(level.dimension()) == level)) {
                // 同一加入回调链中的首次查询可能在注册完成前做过全量扫描。
                maids.add(maid);
                result.add(maid);
            }
        });
        changed.clear();
        return result;
    }

    /** 复用原有 100 tick 扫描，校正漏报、重复 ID 和已被取消的加入事件。 */
    public static List<EntityMaid> rescan(MinecraftServer server) {
        var index = get(server);
        index.maids.clear();
        index.byId.clear();
        collectFromLevels(server, index.maids);
        index.initialized = true;
        return index.current(server);
    }

    private static void collectFromLevels(MinecraftServer server, Collection<EntityMaid> result) {
        for (var level : server.getAllLevels()) {
            for (var entity : level.getAllEntities()) {
                if (entity instanceof EntityMaid maid) result.add(maid);
            }
        }
    }

    List<EntityMaid> snapshot(MinecraftServer server) {
        return initialized ? current(server) : rescan(server);
    }

    /** 供服务器级任务检查。不依赖实体本身是否正在 tick。 */
    public static List<EntityMaid> loaded(MinecraftServer server) {
        var index = get(server);
        if (!index.initialized) return rescan(server);
        var result = new ArrayList<EntityMaid>(index.maids.size());
        for (var maid : index.maids) if (visible(server, maid)) result.add(maid);
        return result;
    }

    /** 按原世界遍历顺序返回当前可见的女仆，保留重号时列表覆盖和候选选择的顺序。 */
    public static List<EntityMaid> inLevelOrder(MinecraftServer server) {
        // 兼容旧调用方。索引仅允许服务器线程读写。
        if (!server.isSameThread()) {
            var result = new ArrayList<EntityMaid>();
            collectFromLevels(server, result);
            return result;
        }
        var result = loaded(server);
        // 通常所有女仆都在同一维度，不分配排序表。
        for (int i = 1; i < result.size(); i++) {
            if (result.get(i).level() == result.getFirst().level()) continue;
            var order = new IdentityHashMap<ServerLevel, Integer>();
            for (var level : server.getAllLevels()) order.put(level, order.size());
            result.sort(Comparator.comparingInt(maid -> order.get(maid.level())));
            break;
        }
        return result;
    }

    private List<EntityMaid> current(MinecraftServer server) {
        var result = new ArrayList<EntityMaid>(maids.size());
        maids.removeIf(EntityMaid::isRemoved);
        for (var maid : maids) {
            if (!visible(server, maid)) continue;
            result.add(maid);
            String key = id(maid);
            if (key != null) byId.putIfAbsent(key, maid);
        }
        return result;
    }

    public static EntityMaid find(MinecraftServer server, String key) {
        var index = get(server);
        if (!index.initialized) rescan(server);
        var hit = index.byId.get(key);
        if (hit != null && key.equals(id(hit)) && visible(server, hit)) return hit;
        // 胶片恢复或刚生成 ID 时尚未进入快表。只搜索已登记女仆。
        for (var maid : index.maids) {
            if (key.equals(id(maid)) && visible(server, maid)) {
                index.byId.put(key, maid);
                return maid;
            }
        }
        index.byId.remove(key);
        return null;
    }
}
