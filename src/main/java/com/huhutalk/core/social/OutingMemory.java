package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.SocialPolicyStore.Scope;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Bounded model projection. The caller supplies a fresh grant for any optional event. */
public final class OutingMemory {
    private static final long EVENT_WINDOW_TICKS = 24_000L;
    private static final EnumSet<Kind> OPTIONAL = EnumSet.of(Kind.CRAFT_OUTPUT, Kind.SMELT_OUTPUT, Kind.SPACE_POST);

    private OutingMemory() {}

    public record Context(long observedHomeTicks, long ticksSinceOwnerMeeting, boolean ownerNearby,
                          boolean scheduledWork, double contactInitiative, double lifeSharing, double playerCare,
                          double adventureInclination, double homeInclination, List<Kind> recentActivities) {}

    static Optional<Context> forAudience(Scope source, UUID recipient, String maidId, long now,
                                                MaidLifeProfile profile, HomeOuting outing, SocialPersona persona,
                                                Predicate<Event> grant) {
        if (!source.owner().equals(recipient) || !source.maidId().equals(maidId)
                || profile == null || profile.current() == null || outing == null || !outing.available()
                || persona == null || profile.current().at() != now) return Optional.empty();
        var sample = profile.current().sample();
        if (!outing.homeKey().equals(sample.observedHome())) return Optional.empty();
        var meeting = profile.lastMeeting();
        long sinceMeeting = meeting == null || meeting.lastSeenAt() > now ? -1 : now - meeting.lastSeenAt();
        var recentEvents = new java.util.ArrayList<>(profile.recentEvents());
        java.util.Collections.reverse(recentEvents);
        List<Kind> events = recentEvents.stream()
                .filter(event -> event.at() <= now && event.at() >= now - EVENT_WINDOW_TICKS)
                .filter(event -> OPTIONAL.contains(event.kind()))
                .filter(event -> event.audience() == (event.kind() == Kind.SPACE_POST
                        ? Audience.SPACE_POLICY : Audience.OWNER_ONLY))
                .filter(event -> grant != null && grant.test(event))
                .map(Event::kind).distinct().limit(3).toList();
        return Optional.of(new Context(outing.observedTicks(), sinceMeeting, sample.ownerNearby(),
                sample.workScheduled(), persona.contactInitiative(), persona.lifeSharing(), persona.playerCare(),
                persona.adventureInclination(), persona.homeInclination(), events));
    }
}
