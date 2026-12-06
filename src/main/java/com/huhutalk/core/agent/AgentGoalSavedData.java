package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 每个存档一份的目标契约与有限验收状态（主世界 SavedData）。
 *
 * <p>只持久化目标、冻结契约、开始库存、已接受交付证据和终态原因；不保存进行中的
 * 导航对象、熔炉、LLM 请求或动作队列。首铁返程和队伍探索保存实际走过的站位。读取不会刷新创建刻。</p>
 *
 * <p>键是女仆实体 UUID；所有者、stableId、维度、当前 goal ID 由服务层按现有规则
 * 复验。跨存档不会共享实例，错误所有者也读不到该目标。</p>
 */
public final class AgentGoalSavedData extends SavedData {

    private static final String DATA_NAME = "huhutalk_agent_goals";
    private static final String ROOT_GOALS = "goals";
    private static final String PERCEPTION_MODE = "perception_mode";
    private static final int MAX_TEAM_SURVEY_STANDS = 64;
    private static final int MAX_TEAM_RETURN_STANDS = 256;
    private static final int MAX_TEAM_ANIMALS = 96;
    private static final int MAX_TEAM_TRUNKS = 16;
    private static final int MAX_ORDER_ROUTE_SCOPES = 128;
    private static final int MAX_ORDER_ROUTE_FAILURES = 64;
    private static final int MAX_EXPEDITION_TRUNK_SCOPES = 16;

    private record TeamReturnKey(String order, UUID maid, ResourceKey<Level> dimension) {
        static TeamReturnKey of(AgentGoal goal) {
            return new TeamReturnKey(goal.teamOrderPrefix(), goal.maidUuid(), goal.dimension());
        }
    }

    private final Map<UUID, AgentGoal> goals = new LinkedHashMap<>();
    private final Map<UUID, AgentIronReturnState> ironReturns = new LinkedHashMap<>();
    private final Map<UUID, List<BlockPos>> teamSurveys = new LinkedHashMap<>();
    private final Map<TeamReturnKey, List<BlockPos>> teamReturns = new LinkedHashMap<>();
    record MineFace(BlockPos ore, List<BlockPos> trail) {}

    private final Map<String, MineFace> teamMineFaces = new LinkedHashMap<>();
    private final Map<String, Map<BlockPos, AgentNaturalTrunk>> teamTrunks = new LinkedHashMap<>();
    private final Map<String, AgentFarmPreparation.Site> farmPreparations = new LinkedHashMap<>();
    private final Map<String, AgentFarmPlot> teamFields = new LinkedHashMap<>();
    private final Map<String, Map<UUID, AgentAnimalSearch.Sighting>> teamAnimals = new LinkedHashMap<>();
    private final Map<String, UUID> teamMilkAnimals = new LinkedHashMap<>();
    private final Map<String, AgentSurfaceJourney.Progress> teamJourneys = new LinkedHashMap<>();
    private final Map<String, AgentLocationSearch.Search> locationSearches = new LinkedHashMap<>();
    private final Map<String, AgentLocationSearch.Trip> locationTrips = new LinkedHashMap<>();
    private final Map<UUID, Map<String, AgentProductionFailure>> productionFailures = new LinkedHashMap<>();
    private final Map<String, List<AgentOrderRouteFailure>> orderRoutes = new LinkedHashMap<>();
    private final Map<String, Map<UUID, Integer>> huntedFertilizer = new LinkedHashMap<>();
    private final Map<String, FishingPity> fishingPity = new LinkedHashMap<>();

    static final int FISHING_PITY_TICKS = 36_000;

    private record FishingPity(int ticks, long lastTick, boolean redeemed, Set<String> refusals,
                               UUID custodian, UUID pendingDrop) {}

    boolean permitsFishingStock(String order, UUID worker) {
        var state = fishingPity.get(order);
        return state == null || state.custodian() == null || state.custodian().equals(worker);
    }

    boolean hasLegacyFishingRedemption(String order) {
        var state = fishingPity.get(order);
        return state != null && state.redeemed() && state.custodian() == null;
    }

    UUID pendingFishingDrop(String order) {
        var state = fishingPity.get(order);
        return state == null ? null : state.pendingDrop();
    }

    void holdFishingStock(String order, UUID worker) {
        var state = fishingPity.get(order);
        if (state == null) state = new FishingPity(0, -1, false, Set.of(), null, null);
        if (state.custodian() != null) return;
        fishingPity.put(order, new FishingPity(state.ticks(), state.lastTick(), state.redeemed(),
                state.refusals(), worker, state.pendingDrop()));
        setDirty();
    }

    void holdFishingDrop(String order, UUID worker, UUID drop) {
        if (!fishingPityReady(order) || !permitsFishingStock(order, worker)) return;
        var state = fishingPity.get(order);
        fishingPity.put(order, new FishingPity(state.ticks(), state.lastTick(), false,
                state.refusals(), worker, drop));
        setDirty();
    }

    boolean collectFishingDrop(String order, UUID drop, boolean exact) {
        var state = fishingPity.get(order);
        if (state == null || !drop.equals(state.pendingDrop())) return false;
        fishingPity.put(order, new FishingPity(state.ticks(), state.lastTick(), exact,
                state.refusals(), state.custodian(), null));
        setDirty();
        return true;
    }

    void recordFishingTick(String order, long tick) {
        var prior = fishingPity.get(order);
        if (prior != null && (prior.ticks() == FISHING_PITY_TICKS || tick <= prior.lastTick())) return;
        fishingPity.put(order, new FishingPity(prior == null ? 1 : prior.ticks() + 1, tick, false, Set.of(),
                prior == null ? null : prior.custodian(), null));
        setDirty();
    }

    int fishingTicks(String order) {
        var state = fishingPity.get(order);
        return state == null ? 0 : state.ticks();
    }

    boolean fishingPityReady(String order) {
        var state = fishingPity.get(order);
        return state != null && state.ticks() == FISHING_PITY_TICKS && !state.redeemed() && state.pendingDrop() == null;
    }

    void redeemFishingPity(String order) {
        if (!fishingPityReady(order)) return;
        var state = fishingPity.get(order);
        fishingPity.put(order, new FishingPity(state.ticks(), state.lastTick(), true,
                state.refusals(), state.custodian(), null));
        setDirty();
    }

    boolean markFishingPityNotice(String order) {
        return markFishingPityRefusal(order, "no_proven_fishing_book");
    }

    boolean markFishingPityRefusal(String order, String reason) {
        if (!fishingPityReady(order)) return false;
        var state = fishingPity.get(order);
        if (state.refusals().contains(reason)) return false;
        var refusals = new java.util.HashSet<>(state.refusals());
        refusals.add(reason);
        fishingPity.put(order, new FishingPity(state.ticks(), state.lastTick(), false,
                Set.copyOf(refusals), state.custodian(), null));
        setDirty();
        return true;
    }

    public AgentGoalSavedData() {
    }

    @NotNull
    public static AgentGoalSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(AgentGoalSavedData::new, AgentGoalSavedData::load),
                DATA_NAME
        );
    }

    private final Map<UUID, String> pausedGoals = new LinkedHashMap<>();
    private final Map<UUID, Long> privatePauseStarts = new LinkedHashMap<>();
    private final Map<UUID, Map<String, AgentPrivateSupply.Request>> privateSupplies = new LinkedHashMap<>();

    Map<String, AgentPrivateSupply.Request> privateSupplies(AgentGoal goal) {
        return privateSupplies.getOrDefault(goal.maidUuid(), Map.of());
    }

    void putPrivateSupply(AgentGoal goal, String item, AgentPrivateSupply.Request request) {
        if (request == null) {
            var requests = privateSupplies.get(goal.maidUuid());
            if (requests != null) requests.remove(item);
        } else {
            privateSupplies.computeIfAbsent(goal.maidUuid(), ignored -> new LinkedHashMap<>()).put(item, request);
        }
        setDirty();
    }

    boolean isPaused(UUID maid, String goal) {
        return goal != null && goal.equals(pausedGoals.get(maid));
    }

    void setPaused(AgentGoal goal, boolean paused) {
        if (paused) pausedGoals.put(goal.maidUuid(), goal.id());
        else pausedGoals.remove(goal.maidUuid(), goal.id());
        setDirty();
    }

    void pausePrivate(AgentGoal goal, long now) {
        setPaused(goal, true);
        privatePauseStarts.putIfAbsent(goal.maidUuid(), now);
    }

    AgentGoal resumePrivate(AgentGoal goal, long now) {
        long started = privatePauseStarts.getOrDefault(goal.maidUuid(), now);
        privatePauseStarts.remove(goal.maidUuid());
        setPaused(goal, false);
        long pausedTicks = Math.max(0, now - started);
        var requests = privateSupplies.get(goal.maidUuid());
        if (requests != null) requests.replaceAll((item, request) -> request.afterPause(pausedTicks));
        AgentGoal resumed = goal.afterPause(pausedTicks);
        put(resumed);
        return resumed;
    }

    /** 已恢复目标；没有时返回 null。 */
    AgentGoal get(UUID maidId) {
        return maidId == null ? null : goals.get(maidId);
    }

    List<AgentGoal> all() {
        return List.copyOf(goals.values());
    }

    /** 写入/替换一个女仆目标；同一 UUID 只保留当前一个目标。 */
    void put(AgentGoal goal) {
        if (goal == null || goal.maidUuid() == null) {
            return;
        }
        AgentGoal previous = goals.put(goal.maidUuid(), goal);
        if (previous != null && !previous.id().equals(goal.id())) clearPrivateLocation(previous);
        if (goal.status().terminal() || !isPaused(goal.maidUuid(), goal.id())) {
            pausedGoals.remove(goal.maidUuid());
            privatePauseStarts.remove(goal.maidUuid());
        }
        if (goal.status().terminal()) clearPrivateLocation(goal);
        if (goal.status().terminal() || previous != null && !previous.id().equals(goal.id())) {
            privateSupplies.remove(goal.maidUuid());
        }
        if ((previous != null && (!previous.id().equals(goal.id())
                || !previous.dimension().equals(goal.dimension()))) || goal.status().terminal()) {
            productionFailures.remove(goal.maidUuid());
            teamSurveys.remove(goal.maidUuid());
        }
        setDirty();
    }

    /** 目标被取消或实体彻底丢失时移除持久记录。 */
    void remove(UUID maidId) {
        AgentGoal removed = maidId == null ? null : goals.remove(maidId);
        if (removed != null) {
            clearPrivateLocation(removed);
            pausedGoals.remove(maidId);
            privatePauseStarts.remove(maidId);
            privateSupplies.remove(maidId);
            ironReturns.remove(maidId);
            teamSurveys.remove(maidId);
            productionFailures.remove(maidId);
            setDirty();
        }
    }

    AgentIronReturnState ironReturn(UUID maidId) { return ironReturns.get(maidId); }

    void putIronReturn(UUID maidId, AgentIronReturnState value) {
        ironReturns.put(maidId, value);
        setDirty();
    }

    void removeIronReturn(UUID maidId) {
        if (ironReturns.remove(maidId) != null) setDirty();
    }

    List<BlockPos> teamSurvey(AgentGoal goal) {
        AgentGoal saved = goals.get(goal.maidUuid());
        if (!activeAssignment(saved, goal)) return List.of();
        return teamSurveys.getOrDefault(goal.maidUuid(), List.of());
    }

    void putTeamSurvey(AgentGoal goal, List<BlockPos> stands) {
        AgentGoal saved = goals.get(goal.maidUuid());
        if (!activeAssignment(saved, goal)) return;
        teamSurveys.put(goal.maidUuid(), stands.stream().limit(MAX_TEAM_SURVEY_STANDS).toList());
        setDirty();
    }

    private static boolean activeAssignment(AgentGoal saved, AgentGoal goal) {
        return saved != null && !saved.status().terminal() && saved.id().equals(goal.id())
                && saved.dimension().equals(goal.dimension());
    }

    List<BlockPos> teamReturnTrail(AgentGoal goal) {
        if (!goal.isTeamOrder() || !activeAssignment(goals.get(goal.maidUuid()), goal)) return List.of();
        return List.copyOf(teamReturns.getOrDefault(TeamReturnKey.of(goal), List.of()));
    }

    void recordTeamReturnStand(AgentGoal goal, BlockPos feet) {
        if (!goal.isTeamOrder() || !activeAssignment(goals.get(goal.maidUuid()), goal)) return;
        var trail = teamReturns.computeIfAbsent(TeamReturnKey.of(goal), ignored -> new ArrayList<>());
        if (!trail.isEmpty() && trail.getLast().distSqr(feet) < 9) return;
        if (trail.size() == MAX_TEAM_RETURN_STANDS) trail.removeFirst();
        trail.add(feet.immutable());
        setDirty();
    }

    MineFace teamMineFace(AgentGoal goal, String ore) {
        if (!goal.isTeamOrder() || !activeAssignment(goals.get(goal.maidUuid()), goal)) return null;
        return teamMineFaces.get(fieldKey(goal, "mine/" + ore));
    }

    void rememberTeamMineFace(AgentGoal goal, String kind, BlockPos ore, List<BlockPos> trail) {
        if (!goal.isTeamOrder() || !activeAssignment(goals.get(goal.maidUuid()), goal) || trail.isEmpty()) return;
        var face = new MineFace(ore.immutable(), List.copyOf(trail));
        if (!face.equals(teamMineFaces.put(fieldKey(goal, "mine/" + kind), face))) setDirty();
    }

    List<AgentNaturalTrunk> confirmedTrunks(AgentGoal goal, UUID expedition) {
        String key = trunkScope(goal, expedition);
        return key == null ? List.of() : List.copyOf(teamTrunks.getOrDefault(key, Map.of()).values());
    }

    void rememberTrunk(AgentGoal goal, UUID expedition, AgentNaturalTrunk trunk) {
        String key = trunkScope(goal, expedition);
        if (key == null) return;
        if (trunk.next() == null) {
            var trunks = teamTrunks.get(key);
            if (trunks != null && trunks.remove(trunk.root()) != null) {
                if (trunks.isEmpty()) teamTrunks.remove(key);
                setDirty();
            }
            return;
        }
        var trunks = teamTrunks.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        if (!trunk.equals(trunks.put(trunk.root(), trunk))) {
            if (trunks.size() > MAX_TEAM_TRUNKS) trunks.remove(trunks.keySet().iterator().next());
            pruneExpeditionTrunks();
            setDirty();
        }
    }

    private String trunkScope(AgentGoal goal, UUID expedition) {
        if (expedition != null && expedition.toString().equals(goal.id())) {
            return "expedition/" + expedition + "/" + goal.dimension().location();
        }
        return goal.isTeamOrder() && activeAssignment(goals.get(goal.maidUuid()), goal)
                ? fieldKey(goal, "trunks") : null;
    }

    private void pruneExpeditionTrunks() {
        var scopes = teamTrunks.keySet().stream().filter(key -> key.startsWith("expedition/")).toList();
        scopes.stream().limit(Math.max(0, scopes.size() - MAX_EXPEDITION_TRUNK_SCOPES)).forEach(teamTrunks::remove);
    }

    public void clearTeamReturnTrails(String orderPrefix) {
        if (fishingPity.remove(orderPrefix) != null) setDirty();
        if (teamReturns.keySet().removeIf(key -> key.order().equals(orderPrefix))) setDirty();
        if (teamAnimals.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (teamMilkAnimals.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (teamMineFaces.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (teamTrunks.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (farmPreparations.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (teamJourneys.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (locationSearches.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (locationTrips.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (orderRoutes.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
        if (huntedFertilizer.keySet().removeIf(key -> key.startsWith(orderPrefix))) setDirty();
    }

    AgentOrderRouteFailure failedOrderRoute(net.minecraft.server.level.ServerLevel level, AgentGoal goal,
                                           UUID animal, BlockPos target, BlockPos from, BlockPos stand, long now) {
        var routes = orderRoutes.get(fieldKey(goal, "routes"));
        if (routes == null) return null;
        if (routes.removeIf(route -> route.expires() <= now)) setDirty();
        var iterator = routes.iterator();
        while (iterator.hasNext()) {
            var route = iterator.next();
            if (!route.matches(animal, target, from, stand)) continue;
            if (!route.changed(level)) return route;
            iterator.remove();
            setDirty();
            com.huhutalk.core.social.GroupTeamDelegation.recordReceipt(level.getServer(), goal.id(), goal.maidUuid(),
                    "intent/route_reopened", route.detail());
        }
        return null;
    }

    void rememberOrderRoute(AgentGoal goal, AgentOrderRouteFailure failure) {
        if (!activeAssignment(goals.get(goal.maidUuid()), goal)) return;
        var routes = orderRoutes.computeIfAbsent(fieldKey(goal, "routes"), key -> new ArrayList<>());
        routes.removeIf(route -> route.expires() <= failure.expires() - AgentOrderRouteFailure.RETRY_TICKS);
        if (routes.stream().anyMatch(route -> route.matches(failure.animal(), failure.target(),
                failure.from(), failure.stand()))) return;
        routes.add(failure);
        if (routes.size() > MAX_ORDER_ROUTE_FAILURES) routes.removeFirst();
        if (orderRoutes.size() > MAX_ORDER_ROUTE_SCOPES) orderRoutes.remove(orderRoutes.keySet().iterator().next());
        setDirty();
    }

    int fertilizerStage(AgentGoal goal) {
        return huntedFertilizer.getOrDefault(fieldKey(goal, "fertilizer"), Map.of())
                .getOrDefault(goal.maidUuid(), 0);
    }

    void setFertilizerStage(AgentGoal goal, int stage) {
        if (!activeAssignment(goals.get(goal.maidUuid()), goal) || !AgentGoalService.requiresHuntedFertilizer(goal)) return;
        var workers = huntedFertilizer.computeIfAbsent(fieldKey(goal, "fertilizer"), key -> new LinkedHashMap<>());
        if (stage != workers.getOrDefault(goal.maidUuid(), 0)) {
            workers.put(goal.maidUuid(), stage);
            setDirty();
        }
    }

    AgentSurfaceJourney.Progress teamJourney(AgentGoal goal, String purpose) {
        return teamJourneys.get(fieldKey(goal, "journey/" + purpose));
    }

    public BlockPos teamAnimalDestination(String orderPrefix, ResourceKey<Level> dimension, String item) {
        var journey = teamJourneys.get(orderPrefix + dimension.location() + "/journey/animal/" + item);
        return journey == null ? null : journey.destination();
    }

    void putTeamJourney(AgentGoal goal, String purpose, AgentSurfaceJourney.Progress journey) {
        if (!activeAssignment(goals.get(goal.maidUuid()), goal)) return;
        String key = fieldKey(goal, "journey/" + purpose);
        if (journey == null) {
            if (teamJourneys.remove(key) != null) setDirty();
        } else if (!journey.equals(teamJourneys.put(key, journey))) {
            setDirty();
        }
    }

    static String fieldKey(AgentGoal goal, String product) {
        return goal.id().substring(0, goal.id().lastIndexOf('/')) + "/" + goal.dimension().location() + "/" + product;
    }

    record LocationOrder(ResourceLocation dimension, boolean team, String id) {
        static LocationOrder of(AgentGoal goal) {
            return new LocationOrder(goal.dimension().location(), goal.isTeamOrder(),
                    goal.isTeamOrder() ? goal.teamOrderPrefix() : goal.id());
        }

        String prefix() {
            return (team ? id : "private/" + id + "/") + dimension + "/location/";
        }
    }

    private record LocationKey(LocationOrder order, String item) {
        String storage() { return order.prefix() + "item/" + item; }
    }

    AgentLocationSearch.Search locationSearch(AgentGoal goal, String item) {
        var key = new LocationKey(LocationOrder.of(goal), item).storage();
        if (goal.isTeamOrder() && !locationSearches.containsKey(key)) {
            var previous = locationSearches.remove(fieldKey(goal, item));
            if (previous != null) {
                locationSearches.put(key, previous);
                setDirty();
            }
        }
        return locationSearches.computeIfAbsent(key, ignored -> new AgentLocationSearch.Search());
    }

    private static String locationWorkerKey(AgentGoal goal) {
        return LocationOrder.of(goal).prefix() + "worker/" + goal.maidUuid();
    }

    AgentLocationSearch.Trip locationTrip(AgentGoal goal) {
        String key = locationWorkerKey(goal);
        if (goal.isTeamOrder() && !locationTrips.containsKey(key)) {
            var previous = locationTrips.remove(fieldKey(goal, goal.maidUuid().toString()));
            if (previous != null) {
                locationTrips.put(key, previous);
                setDirty();
            }
        }
        return locationTrips.get(key);
    }

    boolean locationReserved(AgentGoal goal, BlockPos target) {
        if (!goal.isTeamOrder()) return false;
        var scope = LocationOrder.of(goal);
        return goals.values().stream().anyMatch(other -> !other.maidUuid().equals(goal.maidUuid())
                && other.isTeamOrder() && !other.status().terminal() && scope.equals(LocationOrder.of(other))
                && reservesLocation(locationTrip(other), target));
    }

    private static boolean reservesLocation(AgentLocationSearch.Trip trip, BlockPos target) {
        return trip != null && !trip.walkingBack() && target.equals(trip.block());
    }

    void putLocationTrip(AgentGoal goal, AgentLocationSearch.Trip trip) {
        String key = locationWorkerKey(goal);
        if (goal.isTeamOrder()) locationTrips.remove(fieldKey(goal, goal.maidUuid().toString()));
        if (trip == null) locationTrips.remove(key);
        else locationTrips.put(key, trip);
        setDirty();
    }

    private void clearPrivateLocation(AgentGoal goal) {
        if (!goal.isTeamOrder()) {
            String prefix = LocationOrder.of(goal).prefix();
            locationSearches.keySet().removeIf(key -> key.startsWith(prefix));
            locationTrips.remove(locationWorkerKey(goal));
        }
    }

    List<AgentAnimalSearch.Sighting> teamAnimals(AgentGoal goal) {
        return List.copyOf(teamAnimals.getOrDefault(fieldKey(goal, "animals"), Map.of()).values());
    }

    void rememberTeamAnimal(AgentGoal goal, AgentAnimalSearch.Sighting sighting) {
        if (!activeAssignment(goals.get(goal.maidUuid()), goal)) return;
        var index = teamAnimals.computeIfAbsent(fieldKey(goal, "animals"), ignored -> new LinkedHashMap<>());
        var previous = index.get(sighting.uuid());
        if (previous != null && previous.pos().equals(sighting.pos())
                && sighting.confirmed() - previous.confirmed() < 200
                && previous.products().equals(sighting.products())) return;
        index.remove(sighting.uuid());
        index.put(sighting.uuid(), sighting);
        if (index.size() > MAX_TEAM_ANIMALS) index.remove(index.keySet().iterator().next());
        setDirty();
    }

    void forgetTeamAnimal(AgentGoal goal, UUID id) {
        var index = teamAnimals.get(fieldKey(goal, "animals"));
        if (index != null && index.remove(id) != null) setDirty();
    }

    UUID teamMilkAnimal(AgentGoal goal) {
        return teamMilkAnimals.get(fieldKey(goal, "animals"));
    }

    void recordTeamMilkAnimal(AgentGoal goal, UUID id) {
        if (!goal.isTeamOrder()) return;
        if (teamMilkAnimals.putIfAbsent(fieldKey(goal, "animals"), id) == null) setDirty();
    }

    AgentFarmPreparation.Site farmPreparation(AgentGoal goal, String product) {
        return farmPreparations.get(fieldKey(goal, product));
    }

    void putFarmPreparation(AgentGoal goal, String product, AgentFarmPreparation.Site site) {
        if (!activeAssignment(goals.get(goal.maidUuid()), goal)) return;
        String key = fieldKey(goal, product);
        if (site == null) {
            if (farmPreparations.remove(key) != null) setDirty();
        } else if (!site.equals(farmPreparations.put(key, site))) {
            setDirty();
        }
    }

    AgentFarmPlot teamField(AgentGoal goal, String product) {
        return teamFields.get(fieldKey(goal, product));
    }

    void removeTeamField(AgentGoal goal, String product) {
        if (activeAssignment(goals.get(goal.maidUuid()), goal)
                && teamFields.remove(fieldKey(goal, product)) != null) setDirty();
    }

    public void continueTeamFields(String previous, String next, java.util.Set<String> products, long now) {
        for (var key : List.copyOf(teamFields.keySet())) {
            if (!key.startsWith(previous) || !products.contains(key.substring(key.lastIndexOf('/') + 1))) continue;
            var plot = teamFields.remove(key);
            teamFields.put(next + key.substring(previous.length()),
                    new AgentFarmPlot(plot.access(), plot.caretaker(), plot.cells(), now));
            setDirty();
        }
    }

    java.util.Set<BlockPos> reservedFieldSoil(AgentGoal goal, long now) {
        var reserved = new java.util.HashSet<BlockPos>();
        String dimension = "/" + goal.dimension().location() + "/";
        var active = new java.util.HashSet<String>();
        for (var worker : goals.values()) {
            if (worker.isTeamOrder() && !worker.status().terminal() && worker.dimension().equals(goal.dimension())) {
                active.add(fieldKey(worker, ""));
            }
        }
        for (var entry : teamFields.entrySet()) {
            var plot = entry.getValue();
            String key = entry.getKey();
            if (!key.contains(dimension) || now - plot.started() > AgentGoal.MAX_TEAM_TTL_TICKS
                    || !active.contains(key.substring(0, key.lastIndexOf('/') + 1))) continue;
            reserved.add(plot.access().below());
            for (var cell : plot.cells()) reserved.add(cell.soil());
        }
        String ownOrder = fieldKey(goal, "");
        for (var entry : farmPreparations.entrySet()) {
            String key = entry.getKey();
            String order = key.substring(0, key.lastIndexOf('/') + 1);
            if (ownOrder.equals(order) || !active.contains(order)) continue;
            var site = entry.getValue();
            reserved.add(site.stand().below());
            reserved.addAll(site.soils());
            if (site.well() != null) reserved.add(site.well());
        }
        return reserved;
    }

    boolean mayHarvestField(AgentGoal goal, String product, BlockPos soil, long now) {
        var plot = teamField(goal, product);
        if (plot != null && plot.cells().stream().anyMatch(cell -> cell.soil().equals(soil))) {
            return plot.caretaker().equals(goal.maidUuid());
        }
        return !reservedFieldSoil(goal, now).contains(soil);
    }

    void putTeamField(AgentGoal goal, String product, AgentFarmPlot field, long now) {
        boolean expired = teamFields.values().removeIf(plot -> now - plot.started() > AgentGoal.MAX_TEAM_TTL_TICKS);
        if (!field.equals(teamFields.put(fieldKey(goal, product), field)) || expired) setDirty();
    }

    AgentProductionFailure productionFailure(AgentGoal goal, String item) {
        var saved = goals.get(goal.maidUuid());
        if (saved == null || !saved.id().equals(goal.id()) || !saved.dimension().equals(goal.dimension())) return null;
        return productionFailures.getOrDefault(goal.maidUuid(), Map.of()).get(item);
    }

    void putProductionFailure(AgentGoal goal, String item, AgentProductionFailure failure) {
        var saved = goals.get(goal.maidUuid());
        if (saved == null || !saved.id().equals(goal.id()) || saved.status().terminal()) return;
        if (failure == null) {
            var failures = productionFailures.get(goal.maidUuid());
            if (failures != null && failures.remove(item) != null) setDirty();
        } else {
            productionFailures.computeIfAbsent(goal.maidUuid(), ignored -> new LinkedHashMap<>()).put(item, failure);
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var fisheries = new CompoundTag();
        fishingPity.forEach((order, state) -> {
            var entry = new CompoundTag();
            entry.putInt("ticks", state.ticks());
            entry.putLong("last_tick", state.lastTick());
            entry.putBoolean("redeemed", state.redeemed());
            if (state.custodian() != null) entry.putUUID("custodian", state.custodian());
            if (state.pendingDrop() != null) entry.putUUID("pending_drop", state.pendingDrop());
            var refusals = new CompoundTag();
            state.refusals().forEach(reason -> refusals.putBoolean(reason, true));
            entry.put("refusals", refusals);
            fisheries.put(order, entry);
        });
        if (!fisheries.isEmpty()) tag.put("team_fishing_pity", fisheries);
        ListTag list = new ListTag();
        for (AgentGoal goal : goals.values()) {
            CompoundTag entry = saveGoal(goal);
            if (isPaused(goal.maidUuid(), goal.id())) entry.putBoolean("paused", true);
            var pauseStart = privatePauseStarts.get(goal.maidUuid());
            if (pauseStart != null) entry.putLong("private_pause_start", pauseStart);
            var supplies = new CompoundTag();
            privateSupplies(goal).forEach((item, supply) -> supplies.put(item, supply.save()));
            if (!supplies.isEmpty()) entry.put("private_supplies", supplies);
            var iron = ironReturns.get(goal.maidUuid());
            if (iron != null && iron.matches(goal)) entry.put("iron_return", iron.save());
            var stands = teamSurveys.get(goal.maidUuid());
            if (stands != null) entry.putLongArray("team_survey", stands.stream().mapToLong(BlockPos::asLong).toArray());
            var failures = productionFailures.get(goal.maidUuid());
            if (failures != null && !failures.isEmpty()) {
                var recorded = new CompoundTag();
                failures.forEach((item, failure) -> recorded.put(item, failure.save()));
                entry.put("team_production_failures", recorded);
            }
            list.add(entry);
        }
        tag.put(ROOT_GOALS, list);
        var routes = new CompoundTag();
        orderRoutes.forEach((scope, failures) -> {
            var rows = new ListTag();
            failures.forEach(failure -> rows.add(failure.save()));
            routes.put(scope, rows);
        });
        tag.put("team_route_failures", routes);
        var fertilizers = new CompoundTag();
        huntedFertilizer.forEach((scope, workers) -> {
            var rows = new CompoundTag();
            workers.forEach((maid, stage) -> rows.putInt(maid.toString(), stage));
            fertilizers.put(scope, rows);
        });
        tag.put("team_hunted_fertilizer", fertilizers);
        var returns = new ListTag();
        teamReturns.forEach((key, trail) -> {
            var entry = new CompoundTag();
            entry.putString("order", key.order());
            entry.putUUID("maid", key.maid());
            entry.putString("dimension", key.dimension().location().toString());
            entry.putLongArray("stands", trail.stream().mapToLong(BlockPos::asLong).toArray());
            returns.add(entry);
        });
        tag.put("team_return_trails", returns);
        var mines = new CompoundTag();
        teamMineFaces.forEach((key, face) -> {
            var row = new CompoundTag();
            row.putLong("ore", face.ore().asLong());
            row.putLongArray("trail", face.trail().stream().mapToLong(BlockPos::asLong).toArray());
            mines.put(key, row);
        });
        tag.put("team_mine_faces", mines);
        var woods = new CompoundTag();
        teamTrunks.forEach((key, trunks) -> {
            var rows = new ListTag();
            trunks.values().forEach(trunk -> rows.add(trunk.save()));
            woods.put(key, rows);
        });
        tag.put("team_trunks", woods);
        var fields = new CompoundTag();
        teamFields.forEach((key, field) -> fields.put(key, field.save()));
        tag.put("team_fields", fields);
        var preparations = new CompoundTag();
        farmPreparations.forEach((key, site) -> preparations.put(key, site.save()));
        tag.put("farm_preparations", preparations);
        var animals = new CompoundTag();
        teamAnimals.forEach((key, sightings) -> {
            var rows = new ListTag();
            for (var sighting : sightings.values()) {
                var row = new CompoundTag();
                row.putUUID("id", sighting.uuid());
                row.putString("type", sighting.type());
                row.putLong("pos", sighting.pos().asLong());
                row.putLong("confirmed", sighting.confirmed());
                var products = new ListTag();
                sighting.products().forEach(item -> products.add(net.minecraft.nbt.StringTag.valueOf(item)));
                row.put("products", products);
                rows.add(row);
            }
            animals.put(key, rows);
        });
        tag.put("team_animals", animals);
        var dairy = new CompoundTag();
        teamMilkAnimals.forEach(dairy::putUUID);
        tag.put("team_milk_animals", dairy);
        var journeys = new CompoundTag();
        teamJourneys.forEach((key, journey) -> journeys.put(key, journey.save()));
        tag.put("team_surface_journeys", journeys);
        var searches = new CompoundTag();
        locationSearches.forEach((key, search) -> searches.put(key, search.save()));
        tag.put("team_location_searches", searches);
        var trips = new CompoundTag();
        locationTrips.forEach((key, trip) -> trips.put(key, trip.save()));
        tag.put("team_location_trips", trips);
        return tag;
    }

    public static AgentGoalSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        AgentGoalSavedData data = new AgentGoalSavedData();
        var fisheries = tag.getCompound("team_fishing_pity");
        for (String order : fisheries.getAllKeys()) {
            if (!order.startsWith("team/") || !order.endsWith("/") || order.length() > 64) continue;
            var entry = fisheries.getCompound(order);
            int ticks = entry.getInt("ticks");
            if (ticks >= 0 && ticks <= FISHING_PITY_TICKS && entry.contains("last_tick", Tag.TAG_LONG)) {
                var refusals = new java.util.HashSet<>(entry.getCompound("refusals").getAllKeys());
                if (entry.getBoolean("notified")) refusals.add("no_proven_fishing_book");
                data.fishingPity.put(order, new FishingPity(ticks, entry.getLong("last_tick"),
                        entry.getBoolean("redeemed"), Set.copyOf(refusals),
                        entry.hasUUID("custodian") ? entry.getUUID("custodian") : null,
                        entry.hasUUID("pending_drop") ? entry.getUUID("pending_drop") : null));
            }
        }
        var routes = tag.getCompound("team_route_failures");
        for (var scope : routes.getAllKeys().stream().limit(MAX_ORDER_ROUTE_SCOPES).toList()) {
            var rows = routes.getList(scope, Tag.TAG_COMPOUND);
            var failures = new ArrayList<AgentOrderRouteFailure>();
            for (int i = 0; i < Math.min(rows.size(), MAX_ORDER_ROUTE_FAILURES); i++) {
                var failure = AgentOrderRouteFailure.load(rows.getCompound(i));
                if (failure != null) failures.add(failure);
            }
            if (!failures.isEmpty()) data.orderRoutes.put(scope, failures);
        }
        var fertilizers = tag.getCompound("team_hunted_fertilizer");
        for (var scope : fertilizers.getAllKeys()) {
            var rows = fertilizers.getCompound(scope);
            var workers = new LinkedHashMap<UUID, Integer>();
            for (var maid : rows.getAllKeys()) {
                var id = parseUuid(maid);
                int stage = rows.getInt(maid);
                if (id != null && stage >= 1 && stage <= 3) workers.put(id, stage);
            }
            if (!workers.isEmpty()) data.huntedFertilizer.put(scope, workers);
        }
        var fields = tag.getCompound("team_fields");
        for (var key : fields.getAllKeys()) {
            var field = AgentFarmPlot.load(fields.getCompound(key));
            if (field != null) data.teamFields.put(key, field);
        }
        var preparations = tag.getCompound("farm_preparations");
        for (var key : preparations.getAllKeys()) {
            var site = AgentFarmPreparation.Site.load(preparations.getCompound(key));
            if (site != null) data.farmPreparations.put(key, site);
        }
        var returns = tag.getList("team_return_trails", Tag.TAG_COMPOUND);
        for (int index = 0; index < returns.size(); index++) {
            var entry = returns.getCompound(index);
            String order = entry.getString("order");
            var dimension = ResourceLocation.tryParse(entry.getString("dimension"));
            if (!order.startsWith("team/") || !order.endsWith("/") || dimension == null || !entry.hasUUID("maid")) continue;
            var trail = java.util.Arrays.stream(entry.getLongArray("stands"))
                    .limit(MAX_TEAM_RETURN_STANDS).mapToObj(BlockPos::of).toList();
            if (!trail.isEmpty()) data.teamReturns.put(new TeamReturnKey(order, entry.getUUID("maid"),
                    ResourceKey.create(Registries.DIMENSION, dimension)), new ArrayList<>(trail));
        }
        var mines = tag.getCompound("team_mine_faces");
        for (String key : mines.getAllKeys()) {
            var row = mines.getCompound(key);
            var trail = java.util.Arrays.stream(row.getLongArray("trail"))
                    .limit(AgentIronReturnState.MAX_STANDS).mapToObj(BlockPos::of).toList();
            if (!trail.isEmpty()) data.teamMineFaces.put(key, new MineFace(BlockPos.of(row.getLong("ore")), trail));
        }
        var woods = tag.getCompound("team_trunks");
        for (String key : woods.getAllKeys()) {
            var rows = woods.getList(key, Tag.TAG_COMPOUND);
            var trunks = new LinkedHashMap<BlockPos, AgentNaturalTrunk>();
            for (int i = 0; i < Math.min(rows.size(), MAX_TEAM_TRUNKS); i++) {
                var trunk = AgentNaturalTrunk.load(rows.getCompound(i));
                if (trunk != null) trunks.put(trunk.root(), trunk);
            }
            if (!trunks.isEmpty()) data.teamTrunks.put(key, trunks);
        }
        ListTag list = tag.getList(ROOT_GOALS, Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            AgentGoal goal = loadGoal(entry);
            if (goal != null) {
                data.goals.put(goal.maidUuid(), goal);
                if (!goal.status().terminal()) {
                    if (entry.getBoolean("paused")) {
                        data.pausedGoals.put(goal.maidUuid(), goal.id());
                        if (!goal.isTeamOrder() && entry.contains("private_pause_start", Tag.TAG_LONG)) {
                            data.privatePauseStarts.put(goal.maidUuid(), entry.getLong("private_pause_start"));
                        }
                    }
                    if (!goal.isTeamOrder()) {
                        var supplies = entry.getCompound("private_supplies");
                        for (var item : supplies.getAllKeys().stream().sorted().limit(AgentPrivateSupply.MAX_ITEMS).toList()) {
                            var supply = AgentPrivateSupply.Request.load(supplies.getCompound(item));
                            if (supply != null) data.putPrivateSupply(goal, item, supply);
                        }
                    }
                    var stands = java.util.Arrays.stream(entry.getLongArray("team_survey"))
                            .limit(MAX_TEAM_SURVEY_STANDS).mapToObj(BlockPos::of).toList();
                    if (!stands.isEmpty()) data.teamSurveys.put(goal.maidUuid(), stands);
                    var failures = entry.getCompound("team_production_failures");
                    for (var item : failures.getAllKeys()) {
                        var failure = AgentProductionFailure.load(failures.getCompound(item));
                        if (failure != null) data.productionFailures.computeIfAbsent(goal.maidUuid(),
                                ignored -> new LinkedHashMap<>()).put(item, failure);
                    }
                }
                var iron = AgentIronReturnState.load(entry.getCompound("iron_return"));
                if (goal.status() == AgentGoal.Status.COMPLETED && iron != null && iron.matches(goal)) {
                    data.ironReturns.put(goal.maidUuid(), iron);
                }
            }
        }
        var animals = tag.getCompound("team_animals");
        var dairy = tag.getCompound("team_milk_animals");
        var journeys = tag.getCompound("team_surface_journeys");
        for (String key : journeys.getAllKeys()) {
            var journey = AgentSurfaceJourney.Progress.load(journeys.getCompound(key));
            if (journey != null) data.teamJourneys.put(key, journey);
        }
        var searches = tag.getCompound("team_location_searches");
        for (String key : searches.getAllKeys()) {
            data.locationSearches.put(key, AgentLocationSearch.Search.load(searches.getCompound(key)));
        }
        var trips = tag.getCompound("team_location_trips");
        for (String key : trips.getAllKeys()) {
            var trip = AgentLocationSearch.Trip.load(trips.getCompound(key));
            if (trip != null) data.locationTrips.put(key, trip);
        }
        for (var goal : data.goals.values()) {
            if (!goal.isTeamOrder() || goal.status().terminal()) continue;
            String key = fieldKey(goal, "animals");
            if (dairy.hasUUID(key)) data.teamMilkAnimals.put(key, dairy.getUUID(key));
            if (data.teamAnimals.containsKey(key)) continue;
            var rows = animals.getList(key, Tag.TAG_COMPOUND);
            var sightings = new LinkedHashMap<UUID, AgentAnimalSearch.Sighting>();
            for (int i = 0; i < Math.min(MAX_TEAM_ANIMALS, rows.size()); i++) {
                var row = rows.getCompound(i);
                if (!row.hasUUID("id")) continue;
                var products = new java.util.HashSet<String>();
                var items = row.getList("products", Tag.TAG_STRING);
                for (int j = 0; j < items.size(); j++) products.add(items.getString(j));
                var id = row.getUUID("id");
                sightings.put(id, new AgentAnimalSearch.Sighting(id, row.getString("type"),
                        BlockPos.of(row.getLong("pos")), row.getLong("confirmed"), java.util.Set.copyOf(products)));
            }
            if (!sightings.isEmpty()) data.teamAnimals.put(key, sightings);
        }
        return data;
    }

    private static CompoundTag saveGoal(AgentGoal goal) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", goal.id());
        tag.putString("owner", goal.ownerUuid() == null ? "" : goal.ownerUuid().toString());
        tag.putString("stable_id", goal.stableId() == null ? "" : goal.stableId());
        tag.putString("maid", goal.maidUuid() == null ? "" : goal.maidUuid().toString());
        tag.putString("dimension", goal.dimension() == null
                ? "" : goal.dimension().location().toString());
        tag.putString("request", goal.requestText() == null ? "" : goal.requestText());
        tag.putString(PERCEPTION_MODE, goal.perceptionMode().id());
        tag.putLong("created", goal.createdGameTime());
        tag.putString("status", goal.status().jsonName());
        tag.putString("status_reason", goal.statusReason());
        tag.putLong("ended", goal.endedGameTime());
        AgentFirstIngotBudget.save(tag, goal.planningBudget());
        AgentProspectStair.save(tag, goal.prospectStair());
        saveCaveRoute(tag, goal.caveRoute());
        if (goal.origin() != null && goal.origin().dimension() != null
                && goal.origin().position() != null) {
            CompoundTag origin = new CompoundTag();
            origin.putString("dimension", goal.origin().dimension().location().toString());
            origin.putInt("x", goal.origin().position().getX());
            origin.putInt("y", goal.origin().position().getY());
            origin.putInt("z", goal.origin().position().getZ());
            tag.put("order_origin", origin);
        }

        CompoundTag contract = new CompoundTag();
        contract.putString("status", goal.contract().status());
        contract.putString("reason", goal.contract().reason());
        ListTag requirements = new ListTag();
        for (AgentGoalProgress.Requirement requirement : goal.contract().requirements()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", requirement.itemId());
            entry.putInt("count", requirement.count());
            AgentBookOrder.saveLevels(entry, requirement.storedEnchantments());
            requirements.add(entry);
        }
        contract.put("requirements", requirements);
        tag.put("contract", contract);

        CompoundTag baseline = new CompoundTag();
        baseline.putBoolean("valid", goal.baseline().valid());
        baseline.putString("reason", goal.baseline().reason());
        ListTag counts = new ListTag();
        for (Map.Entry<String, Integer> entry : goal.baseline().counts().entrySet()) {
            CompoundTag count = new CompoundTag();
            count.putString("item", entry.getKey());
            count.putInt("count", entry.getValue());
            counts.add(count);
        }
        baseline.put("counts", counts);
        tag.put("baseline", baseline);

        ListTag deliveries = new ListTag();
        for (AgentGoalProgress.Delivery delivery : goal.deliveries()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("evidence", delivery.evidenceId());
            entry.putString("goal", delivery.goalId());
            entry.putString("owner", delivery.ownerUuid() == null
                    ? "" : delivery.ownerUuid().toString());
            entry.putString("maid", delivery.maidUuid() == null
                    ? "" : delivery.maidUuid().toString());
            entry.putString("item", delivery.itemId());
            entry.putInt("count", delivery.count());
            entry.putBoolean("removed", delivery.removedFromInventory());
            deliveries.add(entry);
        }
        tag.put("deliveries", deliveries);

        ListTag completion = new ListTag();
        for (AgentGoalProgress.ItemProgress item : goal.completionEvidence()) {
            CompoundTag entry = new CompoundTag();
            entry.putString("item", item.itemId());
            entry.putInt("required", item.required());
            entry.putInt("start_count", item.startCount());
            entry.putInt("current_count", item.currentCount());
            entry.putInt("delivered", item.delivered());
            entry.putInt("confirmed", item.confirmed());
            entry.putInt("remaining", item.remaining());
            entry.putBoolean("satisfied", item.satisfied());
            completion.add(entry);
        }
        tag.put("completion", completion);
        return tag;
    }

    private static AgentGoal loadGoal(CompoundTag tag) {
        UUID maidId = parseUuid(tag.getString("maid"));
        UUID ownerId = parseUuid(tag.getString("owner"));
        String id = tag.getString("id");
        ResourceLocation dimensionId = ResourceLocation.tryParse(tag.getString("dimension"));
        if (maidId == null || ownerId == null || id.isBlank() || dimensionId == null) {
            return null;
        }
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, dimensionId);

        AgentGoalProgress.Contract contract = loadContract(tag.getCompound("contract"));
        AgentGoalProgress.Baseline baseline = loadBaseline(tag.getCompound("baseline"));
        List<AgentGoalProgress.Delivery> deliveries = loadDeliveries(tag.getList(
                "deliveries", Tag.TAG_COMPOUND));
        List<AgentGoalProgress.ItemProgress> completion = loadCompletionEvidence(tag.getList(
                "completion", Tag.TAG_COMPOUND));
        AgentGoal.Status status = AgentGoal.Status.byJsonName(tag.getString("status"));
        return new AgentGoal(id, ownerId, tag.getString("stable_id"), maidId, dimension,
                tag.getString("request"), tag.getLong("created"), contract, baseline,
                deliveries, completion, status, tag.getString("status_reason"),
                tag.getLong("ended"), AgentFirstIngotBudget.load(tag),
                AgentProspectStair.load(tag, id), loadOrigin(tag), loadCaveRoute(tag),
                AgentGoal.PerceptionMode.fromSavedId(tag.getString(PERCEPTION_MODE)));
    }

    private static void saveCaveRoute(CompoundTag goal, AgentCaveRoute state) {
        if (state == null) return;
        CompoundTag tag = new CompoundTag();
        tag.putString("phase", state.phase().name());
        tag.putInt("remaining", state.remainingSearchTicks());
        tag.putInt("area_remaining", state.remainingAreaTicks());
        tag.putString("return_reason", state.returnReason());
        tag.putLong("search_origin", state.searchOrigin().asLong());
        ListTag route = new ListTag();
        for (BlockPos pos : state.route()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("x", pos.getX());
            entry.putInt("y", pos.getY());
            entry.putInt("z", pos.getZ());
            route.add(entry);
        }
        tag.put("route", route);
        ListTag landings = new ListTag();
        for (AgentCaveRoute.Landing landing : state.landings()) {
            CompoundTag entry = new CompoundTag();
            entry.putLong("from", landing.from().asLong());
            entry.putLong("expected", landing.expected().asLong());
            entry.putLong("actual", landing.actual().asLong());
            landings.add(entry);
        }
        tag.put("landings", landings);
        goal.put("cave_route", tag);
    }

    private static AgentCaveRoute loadCaveRoute(CompoundTag goal) {
        if (!goal.contains("cave_route", Tag.TAG_COMPOUND)) return null;
        CompoundTag tag = goal.getCompound("cave_route");
        if (!tag.contains("phase", Tag.TAG_STRING) || !tag.contains("remaining", Tag.TAG_INT)
                || !tag.contains("route", Tag.TAG_LIST)) return null;
        ListTag list = tag.getList("route", Tag.TAG_COMPOUND);
        if (list.isEmpty() || list.size() > AgentCaveRoute.MAX_ROUTE_LENGTH) return null;
        List<BlockPos> route = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            if (!entry.contains("x", Tag.TAG_INT) || !entry.contains("y", Tag.TAG_INT)
                    || !entry.contains("z", Tag.TAG_INT)) return null;
            route.add(new BlockPos(entry.getInt("x"), entry.getInt("y"), entry.getInt("z")));
        }
        ListTag landingTags = tag.getList("landings", Tag.TAG_COMPOUND);
        if (landingTags.size() > AgentCaveRoute.MAX_ROUTE_LENGTH) return null;
        List<AgentCaveRoute.Landing> landings = new ArrayList<>();
        for (int i = 0; i < landingTags.size(); i++) {
            CompoundTag entry = landingTags.getCompound(i);
            if (!entry.contains("from", Tag.TAG_LONG) || !entry.contains("expected", Tag.TAG_LONG)
                    || !entry.contains("actual", Tag.TAG_LONG)) return null;
            landings.add(new AgentCaveRoute.Landing(BlockPos.of(entry.getLong("from")),
                    BlockPos.of(entry.getLong("expected")), BlockPos.of(entry.getLong("actual"))));
        }
        try {
            return new AgentCaveRoute(AgentCaveRoute.Phase.valueOf(tag.getString("phase")),
                    tag.getInt("remaining"), route.get(0), route,
                    tag.getInt("area_remaining"), tag.getString("return_reason"), landings,
                    tag.contains("search_origin", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("search_origin")) : route.getFirst());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static AgentGoal.Origin loadOrigin(CompoundTag tag) {
        if (!tag.contains("order_origin", Tag.TAG_COMPOUND)) return null;
        CompoundTag origin = tag.getCompound("order_origin");
        ResourceLocation dimension = ResourceLocation.tryParse(origin.getString("dimension"));
        if (dimension == null || !origin.contains("x", Tag.TAG_INT)
                || !origin.contains("y", Tag.TAG_INT) || !origin.contains("z", Tag.TAG_INT)) return null;
        return new AgentGoal.Origin(ResourceKey.create(Registries.DIMENSION, dimension),
                new BlockPos(origin.getInt("x"), origin.getInt("y"), origin.getInt("z")));
    }

    private static AgentGoalProgress.Contract loadContract(CompoundTag tag) {
        if (tag == null || tag.isEmpty()) {
            return AgentGoalProgress.Contract.unverified("missing_contract");
        }
        List<AgentGoalProgress.Requirement> requirements = new ArrayList<>();
        ListTag list = tag.getList("requirements", Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            try {
                requirements.add(new AgentGoalProgress.Requirement(
                        entry.getString("item"), entry.getInt("count"), AgentBookOrder.loadLevels(entry)));
            } catch (IllegalArgumentException ignored) {
                // 单条损坏的要求不能让整份存档无法加载；契约降级为未核验。
                return AgentGoalProgress.Contract.unverified("invalid_contract");
            }
        }
        String status = tag.getString("status");
        if (!AgentGoalProgress.CONTRACT_VERIFIED.equals(status) || requirements.isEmpty()) {
            String reason = tag.getString("reason");
            return AgentGoalProgress.Contract.unverified(
                    reason.isBlank() ? "invalid_contract" : reason);
        }
        return AgentGoalProgress.Contract.verified(requirements);
    }

    private static AgentGoalProgress.Baseline loadBaseline(CompoundTag tag) {
        if (tag == null || tag.isEmpty() || !tag.getBoolean("valid")) {
            String reason = tag == null ? "" : tag.getString("reason");
            return AgentGoalProgress.Baseline.unavailable(
                    reason.isBlank() ? "missing_baseline" : reason);
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        ListTag list = tag.getList("counts", Tag.TAG_COMPOUND);
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            String item = entry.getString("item");
            int count = entry.getInt("count");
            if (!item.isBlank() && count > 0) {
                counts.put(item, count);
            }
        }
        return AgentGoalProgress.Baseline.of(counts);
    }

    private static List<AgentGoalProgress.Delivery> loadDeliveries(ListTag list) {
        List<AgentGoalProgress.Delivery> deliveries = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            UUID owner = parseUuid(entry.getString("owner"));
            UUID maid = parseUuid(entry.getString("maid"));
            String evidence = entry.getString("evidence");
            String goal = entry.getString("goal");
            String item = entry.getString("item");
            int count = entry.getInt("count");
            if (owner == null || maid == null || evidence.isBlank() || goal.isBlank()
                    || item.isBlank() || count <= 0) {
                continue;
            }
            deliveries.add(new AgentGoalProgress.Delivery(evidence, goal, owner, maid, item,
                    count, entry.getBoolean("removed")));
        }
        return deliveries;
    }

    /**
     * 完成证据只接受结构完整的条目；任何损坏/重复都整表丢弃，由观察侧保守显示
     * 未核验，而不是猜测完成。
     */
    private static List<AgentGoalProgress.ItemProgress> loadCompletionEvidence(ListTag list) {
        List<AgentGoalProgress.ItemProgress> evidence = new ArrayList<>();
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (int index = 0; index < list.size(); index++) {
            CompoundTag entry = list.getCompound(index);
            String item = entry.getString("item");
            int required = entry.getInt("required");
            int startCount = entry.getInt("start_count");
            int currentCount = entry.getInt("current_count");
            int delivered = entry.getInt("delivered");
            int confirmed = entry.getInt("confirmed");
            int remaining = entry.getInt("remaining");
            boolean satisfied = entry.getBoolean("satisfied");
            if (item.isBlank() || required <= 0 || startCount < 0 || currentCount < 0
                    || delivered < 0 || confirmed < 0 || remaining < 0 || seen.put(item, true) != null) {
                return List.of();
            }
            evidence.add(new AgentGoalProgress.ItemProgress(item, required, startCount,
                    currentCount, delivered, confirmed, remaining, satisfied));
        }
        return evidence;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
