package com.huhutalk.core.load;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.MaidStatus;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.init.MaidPhoneTier;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.agent.AgentGoalService;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Maintains residence tickets and raises the ticking range only while work needs it. */
public class TicketManager {
    private static final TicketType<String> MAID_TICKET =
            TicketType.create("huhutalk_maid", String::compareTo);
    private static final int INTERVAL = 5;
    private static final int COVER_RADIUS = 1;

    private final Map<String, ActiveTicket> active = new HashMap<>();
    private final Map<String, EntityMaid> holders = new HashMap<>();
    private final Set<String> withdrawn = new HashSet<>();
    private final MaidTickDemand demand = new MaidTickDemand();

    @SubscribeEvent
    public void onMove(EntityEvent.EnteringSection event) {
        if (event.didChunkChange()) {
            LoadedMaidIndex.recordMove(event.getEntity(), event.getOldPos().chunk(), event.getNewPos().chunk());
        }
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        LoadedMaidIndex.clear(event.getServer());
        active.clear();
        holders.clear();
        withdrawn.clear();
        demand.clear();
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = event.getServer();
        var changes = LoadedMaidIndex.drainChanges(server);
        if (!changes.isEmpty()) {
            var wifi = WifiBlockRegistry.get(server);
            changes.forEach((maid, change) -> applyChange(server, wifi, maid, change));
        }
        if (server.getTickCount() % INTERVAL == 0) reconcile(server);
    }

    private void applyChange(MinecraftServer server, WifiBlockRegistry wifi, EntityMaid maid,
                             LoadedMaidIndex.Change change) {
        ServerLevel level = change.level();
        if (maid.level() != level || server.getLevel(level.dimension()) != level) return;
        if (LoadedMaidIndex.isVisible(level, maid)) {
            String id = MaidStableIdHelper.getOrCreateStableId(maid);
            if (holders.get(id) != maid && maid instanceof StableIdProvider
                    && LoadedMaidIndex.find(server, id) != maid) return;
            withdrawn.remove(id);
            replace(server, id, ticketFor(server, wifi, level, maid, id));
            if (active.containsKey(id)) holders.put(id, maid);
            return;
        }

        if (!(maid instanceof StableIdProvider provider)) return;
        String id = provider.getStableId();
        if (id == null || id.isEmpty() || LoadedMaidIndex.find(server, id) != null) return;
        var old = active.get(id);
        var holder = holders.get(id);
        if (holder != null && holder != maid) return;
        var chunk = chunkOf(maid);
        if (holder == maid && old != null && old.dimension().equals(level.dimension())
                && change.confirmsHandoff(old.chunk(), chunk)
                && maid.isAlive() && !maid.isRemoved()) {
            var tier = PhoneHelper.getPhoneTier(maid);
            var next = ticketFor(server, wifi, level, maid, id, tier, chunk);
            replace(server, id, next);
            if (next != null) return;
            if (tier == MaidPhoneTier.WATCH) {
                // The new location was recorded before rejecting the uncovered Watch.
                withdrawn.remove(id);
                return;
            }
        }
        if (change.hiddenAt() != null) {
            withdrawn.add(id);
            replace(server, id, null);
        }
    }

    private ActiveTicket ticketFor(MinecraftServer server, WifiBlockRegistry wifi, ServerLevel level,
                                   EntityMaid maid, String id) {
        if (!maid.isAlive()) return null;
        return ticketFor(server, wifi, level, maid, id, PhoneHelper.getPhoneTier(maid), chunkOf(maid));
    }

    private ActiveTicket ticketFor(MinecraftServer server, WifiBlockRegistry wifi, ServerLevel level,
                                   EntityMaid maid, String id, MaidPhoneTier tier, ChunkPos chunk) {
        record(server, level, maid, id, tier, chunk);
        if (!eligible(wifi, level, chunk, tier)) return null;
        return new ActiveTicket(level.dimension(), chunk, id,
                ticketDistance(tier, tier == MaidPhoneTier.SMART && AgentGoalService.hasActiveGoal(maid),
                        () -> demand.needsTicks(maid, server.getTickCount())), true);
    }

    static int ticketDistance(MaidPhoneTier tier, boolean agent, BooleanSupplier walking) {
        if (tier == MaidPhoneTier.SMART && agent) return 3;
        return walking.getAsBoolean() ? 2 : 0;
    }

    private static boolean eligible(WifiBlockRegistry wifi, ServerLevel level, ChunkPos chunk, MaidPhoneTier tier) {
        return tier == MaidPhoneTier.SMART || tier == MaidPhoneTier.WATCH
                && wifi.isCovered(level.dimension(), chunk, COVER_RADIUS);
    }

    private void replace(MinecraftServer server, String id, ActiveTicket next) {
        var old = active.get(id);
        if (java.util.Objects.equals(old, next)) return;
        if (next != null) next.addTicket(server);
        if (old != null) old.removeTicket(server);
        if (next == null) {
            active.remove(id);
            holders.remove(id);
        } else {
            active.put(id, next);
        }
    }

    private void reconcile(MinecraftServer server) {
        Map<String, ActiveTicket> desired = new HashMap<>();
        Set<String> seen = new HashSet<>();

        // 1) 遍历已加载女仆：刷新联系人记录 + 计算所需票据
        WifiBlockRegistry wifi = WifiBlockRegistry.get(server);
        for (var maid : LoadedMaidIndex.inLevelOrder(server)) {
            if (!(maid.level() instanceof ServerLevel level)) continue;
            String id = MaidStableIdHelper.getOrCreateStableId(maid);
            if (!seen.add(id)) continue;
            withdrawn.remove(id);
            var ticket = ticketFor(server, wifi, level, maid, id);
            if (ticket != null) {
                desired.put(id, ticket);
                holders.put(id, maid);
            }
        }

        // 2) 再水化：未加载但在簿、且记录有手机的女仆
        MaidContactBook book = MaidContactBook.get(server);
        for (MaidContactEntry entry : book.getAllEntries().values()) {
            if (seen.contains(entry.getStableId()) || withdrawn.contains(entry.getStableId())) {
                continue;
            }
            if (entry.getStatus() == MaidStatus.DEAD || entry.getStatus() == MaidStatus.IN_CHARM) {
                // 死了 / 被收进魂符：都不需要为"保她在线"而强载她最后所在的区块
                continue;
            }
            MaidPhoneTier tier = entry.getLastPhoneTier();
            ChunkPos lastChunk = entry.getLastChunkPos();
            if (tier == null || lastChunk == null) {
                continue;
            }
            ServerLevel level = server.getLevel(entry.getDimensionKey());
            if (level == null) {
                continue;
            }
            if (eligible(wifi, level, lastChunk, tier)) {
                String id = entry.getStableId();
                var old = active.get(id);
                var holder = holders.get(id);
                // Keep a live handoff until tracking resumes, while rechecking residence eligibility.
                if (old != null && holder != null && holder.isAlive() && !holder.isRemoved()
                        && holder.level() == level && old.dimension().equals(level.dimension()) && old.chunk().equals(lastChunk)
                        && lastChunk.equals(chunkOf(holder))) {
                    var ticket = ticketFor(server, wifi, level, holder, id);
                    if (ticket != null) desired.put(id, ticket);
                } else {
                    if (holder != null) {
                        withdrawn.add(id);
                        continue;
                    }
                    desired.put(id, new ActiveTicket(level.dimension(), lastChunk, id, 0, true));
                }
            }
        }

        desired.forEach((id, ticket) -> replace(server, id, ticket));
        for (String id : Set.copyOf(active.keySet())) {
            if (!desired.containsKey(id)) replace(server, id, null);
        }
    }

    /** 把已加载女仆的坐标/手机档位刷新到联系人簿（供离线再水化与覆盖判断） */
    private void record(MinecraftServer server, ServerLevel level, EntityMaid maid, String stableId,
                        MaidPhoneTier tier, ChunkPos chunk) {
        MaidContactBook book = MaidContactBook.get(server);
        MaidContactEntry entry = book.getOrCreateEntry(stableId,
                maid.getName().getString(),
                // 无主女仆（/summon、刷怪蛋）getOwnerUUID() 为 null，null 安全处理
                maid.getOwnerUUID() == null ? "" : maid.getOwnerUUID().toString());
        String dimension = level.dimension().location().toString();
        if (!dimension.equals(entry.getDimension()) || !chunk.equals(entry.getLastChunkPos())
                || tier != entry.getLastPhoneTier()) {
            entry.setDimension(dimension);
            entry.setLastChunkPos(chunk);
            entry.setLastPhoneTier(tier);
            book.setDirty();
        }
    }

    private static ChunkPos chunkOf(EntityMaid maid) {
        return new ChunkPos(maid.blockPosition());
    }

    /** 区块加载票据的完整增删参数 */
    private record ActiveTicket(ResourceKey<Level> dimension, ChunkPos chunk,
                                String id, int distance, boolean forceTicks) {

        private ServerLevel resolve(MinecraftServer server) {
            return server.getLevel(dimension);
        }

        private void addTicket(MinecraftServer server) {
            ServerLevel level = resolve(server);
            if (level != null) {
                level.getChunkSource().addRegionTicket(MAID_TICKET, chunk, distance, id, forceTicks);
            }
        }

        private void removeTicket(MinecraftServer server) {
            ServerLevel level = resolve(server);
            if (level != null) {
                level.getChunkSource().removeRegionTicket(MAID_TICKET, chunk, distance, id, forceTicks);
            }
        }
    }
}
