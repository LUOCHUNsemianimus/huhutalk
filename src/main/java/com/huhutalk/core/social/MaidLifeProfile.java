package com.huhutalk.core.social;

import java.util.List;
import java.util.Map;

/** Private observations for the current owner. A stored last observation can be stale. */
public record MaidLifeProfile(Observation current, Observation lastObserved, Presence lastMeeting,
                              List<WorkMode> recentWorkModes, List<Event> recentEvents,
                              Career career) {
    public MaidLifeProfile(Observation current, Observation lastObserved, Presence lastMeeting,
                           List<WorkMode> recentWorkModes, List<Event> recentEvents) {
        this(current, lastObserved, lastMeeting, recentWorkModes, recentEvents, Career.EMPTY);
    }

    public record Career(WorkTenure current, List<WorkTenure> previous) {
        static final Career EMPTY = new Career(null, List.of());

        public Career {
            previous = List.copyOf(previous);
        }
    }

    /** Game days are absent for migrated observations whose day clock is unknown. */
    public record WorkTenure(String taskId, Long firstDay, Long lastDay, long observedTicks, String place) {
        WorkTenure observe(long day, long ticks, String observedPlace) {
            String location = place == null ? observedPlace : place;
            if (observedPlace != null && !observedPlace.equals(location)) location = observedPlace;
            return new WorkTenure(taskId, firstDay, day, observedTicks + ticks, location);
        }
    }

    public enum Company {
        FOLLOWING_OWNER, OWNER_NEARBY, OTHER_COMPANY, ALONE_LOCALLY, UNKNOWN;

        boolean withOwner() {
            return this == FOLLOWING_OWNER || this == OWNER_NEARBY;
        }
    }

    public enum Terrain { FARMLAND_NEARBY, NO_FARMLAND_OBSERVED, UNKNOWN }

    /** Low-frequency observation without coordinates or identities of nearby entities. */
    public record Situation(Company company, Terrain terrain, String biome) {
        public static final Situation UNKNOWN = new Situation(Company.UNKNOWN, Terrain.UNKNOWN, null);

        public Map<String, Object> publicContext() {
            String nearbyCompany = switch (company) {
                case FOLLOWING_OWNER, OWNER_NEARBY, OTHER_COMPANY -> "ACCOMPANIED";
                case ALONE_LOCALLY -> "ALONE_LOCALLY";
                case UNKNOWN -> "UNKNOWN";
            };
            return Map.of("company", nearbyCompany, "terrain", terrain);
        }
    }

    public record Sample(boolean homeMode, String observedHome, boolean followingOwner, String taskId,
                         boolean workScheduled, boolean agentActive, boolean ownerNearby, Situation situation) {
        public Sample(boolean homeMode, String observedHome, boolean followingOwner, String taskId,
                      boolean workScheduled, boolean agentActive, boolean ownerNearby) {
            this(homeMode, observedHome, followingOwner, taskId, workScheduled, agentActive, ownerNearby,
                    Situation.UNKNOWN);
        }

        public Sample {
            if (situation == null) situation = Situation.UNKNOWN;
        }
    }

    public record Observation(long at, Sample sample, long observedTaskTicks) {}

    public record Presence(long lastSeenAt, long observedTogetherTicks) {
        public Source source() { return Source.PROXIMITY; }
        public Audience audience() { return Audience.OWNER_ONLY; }
    }

    /** A bounded interval of sampled mode/schedule, with no implied output. */
    public record WorkMode(String taskId, boolean workScheduled, long firstAt, long lastAt) {
        public Source source() { return Source.MAID_TASK; }
        public Audience audience() { return Audience.OWNER_ONLY; }
    }

    public enum Source { PRIVATE_CHAT, SPACE, CALL, AGENT, MAID_TASK, GROUP_CHAT, PROXIMITY }

    public enum Kind {
        OWNER_MESSAGE(Source.PRIVATE_CHAT), MAID_REPLY(Source.PRIVATE_CHAT),
        SPACE_POST(Source.SPACE), SPACE_FORWARD(Source.SPACE),
        CALL_STARTED(Source.CALL), CALL_ENDED(Source.CALL),
        AGENT_ARRIVAL(Source.AGENT), CRAFT_OUTPUT(Source.AGENT), SMELT_OUTPUT(Source.AGENT),
        ITEM_PICKED_UP(Source.MAID_TASK), GATHER_OUTPUT(Source.AGENT), HARVEST_OUTPUT(Source.MAID_TASK), OWNER_IMAGE(Source.PRIVATE_CHAT);

        private final Source source;

        Kind(Source source) {
            this.source = source;
        }

        public Source source() {
            return source;
        }
    }

    /** SPACE_POLICY references require a fresh visibility check before sharing outside the owner scope. */
    public enum Audience { OWNER_ONLY, SPACE_POLICY }

    public record Event(Kind kind, Audience audience, String reference, long at) {}

    public List<Event> recentWorkOutputs() {
        return recentEvents.stream()
                .filter(event -> event.kind() == Kind.CRAFT_OUTPUT || event.kind() == Kind.SMELT_OUTPUT
                        || event.kind() == Kind.HARVEST_OUTPUT)
                .toList();
    }
}
