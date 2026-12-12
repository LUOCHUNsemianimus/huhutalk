package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import java.util.ArrayList;
import java.util.List;

/** Persisted observations only; this state does not establish that a route is currently safe. */
record AgentCaveRoute(Phase phase, int remainingSearchTicks, BlockPos anchor, List<BlockPos> route,
                      int remainingAreaTicks, String returnReason, List<Landing> landings, BlockPos searchOrigin) {
    record Landing(BlockPos from, BlockPos expected, BlockPos actual) {
        Landing {
            from = from.immutable();
            expected = expected.immutable();
            actual = actual.immutable();
        }
    }

    static final int DEFAULT_SEARCH_TICKS = 2400;
    static final int SHORT_SEARCH_TICKS = 1200;
    static final int SHORT_SEARCH_RANGE = 112;
    static final int DEFAULT_AREA_SEARCH_TICKS = 1200;
    static final int MAX_ROUTE_LENGTH = 1024;
    enum Phase { SEARCHING, EXPLORING, AREA_SEARCH, REPLANNING, RETURNING, RETURNING_INCOMPLETE, RETURN_UNVERIFIED }

    boolean returning() {
        return phase == Phase.RETURNING || phase == Phase.RETURNING_INCOMPLETE;
    }

    AgentCaveRoute afterReload() {
        if (phase == Phase.REPLANNING && route.size() == 1) return withPhase(Phase.SEARCHING);
        return phase == Phase.EXPLORING || phase == Phase.AREA_SEARCH || phase == Phase.REPLANNING
                ? beginReturn("cave_interrupted", false) : this;
    }

    AgentCaveRoute(Phase phase, int remainingSearchTicks, BlockPos anchor, List<BlockPos> route) {
        this(phase, remainingSearchTicks, anchor, route, 0, "");
    }

    AgentCaveRoute(Phase phase, int remainingSearchTicks, BlockPos anchor, List<BlockPos> route,
                   int remainingAreaTicks, String returnReason) {
        this(phase, remainingSearchTicks, anchor, route, remainingAreaTicks, returnReason, List.of());
    }

    AgentCaveRoute(Phase phase, int remainingSearchTicks, BlockPos anchor, List<BlockPos> route,
                   int remainingAreaTicks, String returnReason, List<Landing> landings) {
        this(phase, remainingSearchTicks, anchor, route, remainingAreaTicks, returnReason, landings, anchor);
    }

    AgentCaveRoute {
        if (phase == null || remainingSearchTicks < 0 || remainingSearchTicks > DEFAULT_SEARCH_TICKS
                || remainingAreaTicks < 0 || remainingAreaTicks > DEFAULT_AREA_SEARCH_TICKS || returnReason == null
                || anchor == null || route == null || route.isEmpty() || route.size() > MAX_ROUTE_LENGTH) {
            throw new IllegalArgumentException("invalid cave route");
        }
        if (landings == null || landings.size() > MAX_ROUTE_LENGTH) {
            throw new IllegalArgumentException("invalid cave landing history");
        }
        landings = List.copyOf(landings);
        anchor = anchor.immutable();
        searchOrigin = (searchOrigin == null ? anchor : searchOrigin).immutable();
        List<BlockPos> copy = new ArrayList<>(route.size());
        for (BlockPos pos : route) {
            if (pos == null || (!copy.isEmpty() && !observedEdge(copy.get(copy.size() - 1), pos, landings))) {
                throw new IllegalArgumentException("invalid cave route segment");
            }
            copy.add(pos.immutable());
        }
        if (!anchor.equals(copy.get(0))) throw new IllegalArgumentException("invalid anchor");
        route = List.copyOf(copy);
    }

    private static boolean observedEdge(BlockPos from, BlockPos to, List<Landing> landings) {
        return adjacent(from, to) || landings.stream().anyMatch(landing ->
                from.equals(landing.from()) && to.equals(landing.actual()));
    }

    boolean revisitsLanding(BlockPos current, BlockPos previous) {
        return returning() && landings.stream().anyMatch(landing ->
                landing.actual().equals(current) && landing.from().equals(previous));
    }

    Landing latestLanding() {
        return landings.isEmpty() ? null : landings.get(landings.size() - 1);
    }

    AgentCaveRoute recordLanding(BlockPos expected, BlockPos actual) {
        if (returning() || actual == null || expected == null || landings.size() >= MAX_ROUTE_LENGTH) return this;
        BlockPos from = route.get(route.size() - 1);
        List<Landing> nextLandings = new ArrayList<>(landings);
        nextLandings.add(new Landing(from, expected, actual));
        if (phase == Phase.SEARCHING) {
            return new AgentCaveRoute(phase, remainingSearchTicks, actual, List.of(actual),
                    remainingAreaTicks, returnReason, nextLandings, searchOrigin);
        }
        List<BlockPos> nextRoute = new ArrayList<>(route);
        if (!from.equals(actual)) {
            if (route.size() >= MAX_ROUTE_LENGTH) return this;
            nextRoute.add(actual);
        }
        return new AgentCaveRoute(phase, remainingSearchTicks, anchor, nextRoute,
                remainingAreaTicks, returnReason, nextLandings, searchOrigin);
    }

    static AgentCaveRoute fresh(BlockPos anchor) {
        return new AgentCaveRoute(Phase.SEARCHING, DEFAULT_SEARCH_TICKS, anchor, List.of(anchor));
    }

    static AgentCaveRoute shortSearch(BlockPos start) {
        return new AgentCaveRoute(Phase.SEARCHING, SHORT_SEARCH_TICKS, start, List.of(start));
    }

    AgentCaveRoute withPhase(Phase next) {
        return new AgentCaveRoute(next, remainingSearchTicks, anchor, route, remainingAreaTicks, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute spendSearchTicks(int ticks) {
        if (ticks < 0 || ticks > remainingSearchTicks) throw new IllegalArgumentException("invalid ticks");
        return new AgentCaveRoute(phase, remainingSearchTicks - ticks, anchor, route, remainingAreaTicks, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute atSearchStand(BlockPos stand) {
        if (phase != Phase.SEARCHING || stand == null) throw new IllegalArgumentException("invalid search stand");
        return new AgentCaveRoute(phase, remainingSearchTicks, stand, List.of(stand), remainingAreaTicks, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute advance(BlockPos requested, BlockPos actual, boolean supported) {
        if (!supported || requested == null || !requested.equals(actual) || returning()
                || route.size() >= MAX_ROUTE_LENGTH || !adjacent(route.get(route.size() - 1), actual)) return this;
        List<BlockPos> next = new ArrayList<>(route);
        next.add(actual);
        return new AgentCaveRoute(phase, remainingSearchTicks, anchor, next, remainingAreaTicks, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute retreat(BlockPos requested, BlockPos actual, boolean supported) {
        if (!(returning() || phase == Phase.AREA_SEARCH) || !supported || requested == null || !requested.equals(actual)
                || route.size() < 2 || !requested.equals(route.get(route.size() - 2))) return this;
        return new AgentCaveRoute(phase, remainingSearchTicks, anchor, route.subList(0, route.size() - 1), remainingAreaTicks, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute beginArea(int ticks) {
        return new AgentCaveRoute(Phase.AREA_SEARCH, remainingSearchTicks, anchor, route, ticks, "", landings, searchOrigin);
    }

    AgentCaveRoute spendAreaTick() {
        return new AgentCaveRoute(phase, remainingSearchTicks, anchor, route, remainingAreaTicks - 1, returnReason, landings, searchOrigin);
    }

    AgentCaveRoute beginReturn(String reason, boolean complete) {
        return new AgentCaveRoute(complete ? Phase.RETURNING : Phase.RETURNING_INCOMPLETE,
                remainingSearchTicks, anchor, route, remainingAreaTicks, reason, landings, searchOrigin);
    }

    AgentCaveRoute returnUnverified() {
        return new AgentCaveRoute(Phase.RETURN_UNVERIFIED, remainingSearchTicks, anchor, route,
                remainingAreaTicks, "cave_return_unreachable", landings, searchOrigin);
    }

    AgentCaveRoute recoveryReturnBlocked() {
        if (!returning() || !"cave_recovery_return".equals(returnReason)) return this;
        return new AgentCaveRoute(Phase.RETURN_UNVERIFIED, remainingSearchTicks, anchor, route,
                remainingAreaTicks, "cave_recovery_return_blocked", landings, searchOrigin);
    }

    private static boolean adjacent(BlockPos a, BlockPos b) {
        long dx = Math.abs((long) a.getX() - b.getX());
        long dy = Math.abs((long) a.getY() - b.getY());
        long dz = Math.abs((long) a.getZ() - b.getZ());
        return dx + dz == 1 && dy <= 1;
    }
}
