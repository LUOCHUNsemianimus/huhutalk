// Adapted for Forge from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef).
// https://github.com/LUOCHUNsemianimus/huhutalk — Apache-2.0, see LICENSES/Apache-2.0.txt.
package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.social.HomeOuting;
import com.huhutalk.core.social.HomeOuting.Outlet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** World-local source state. A durable draft is replayed through the normal publisher after a restart. */
final class MaidSourceActivity {
    static final int POLL_TICKS = 200;
    static final long DAY = 24_000;
    static final long UNANSWERED_TICKS = DAY;
    static final long HOME_THRESHOLD = 3 * DAY;
    static final int TRIP_DISTANCE = 64;
    private static final long CHECKPOINT_TICKS = 6_000;
    private static final Gson GSON = new Gson();
    private static final int SCHEMA = 1;
    private static final int MAX_OUTINGS = 8;

    private final Path file;
    private final Map<String, Entry> entries;
    private final Map<String, Entry> legacyEntries;
    private final Map<String, Observation> observations = new HashMap<>();
    private boolean dirty;

    MaidSourceActivity(Path worldRoot) throws IOException {
        file = worldRoot.resolve("huhutalk_space/maid-activity.json");
        Snapshot snapshot = load();
        legacyEntries = new HashMap<>(snapshot.entries());
        entries = new HashMap<>(snapshot.scopedEntries());
    }

    void ownerMessage(Scope scope, long now, String text, Publisher publisher) throws IOException {
        Topic topic = Topic.from(text);
        if (topic == null) return;
        Entry entry = drain(scope, publisher);
        if (now < entry.nextTopic() || entry.topics().contains(topic)) return;
        Set<Topic> topics = new HashSet<>(entry.topics());
        topics.add(topic);
        queue(scope, new Entry(scope.owner(), entry.home(), entry.outing(), entry.previousOutings(),
                now + DAY, topics, entry.nextTrip(), entry.lastGoal(),
                draft(scope, MaidSource.PRIVATE_CHAT, topic.name(), topic.body)), publisher);
    }

    void journeyArrival(Scope scope, long now, String goalId, long horizontalDistanceSquared,
                        Publisher publisher) throws IOException {
        journeyArrival(scope, now, goalId, horizontalDistanceSquared, ignored -> true, publisher);
    }

    void journeyArrival(Scope scope, long now, String goalId, long horizontalDistanceSquared,
                        Predicate<String> awayFrom, Publisher publisher) throws IOException {
        if (horizontalDistanceSquared < TRIP_DISTANCE * TRIP_DISTANCE) return;
        endStay(scope, entry(scope), now, awayFrom);
        Entry entry = drain(scope, publisher);
        forgetObservation(scope.maidId());
        if (now < entry.nextTrip() || goalId.equals(entry.lastGoal())) return;
        Entry arrived = new Entry(scope.owner(), entry.home(), entry.outing(), entry.previousOutings(),
                entry.nextTopic(), entry.topics(), now + DAY, goalId, null);
        boolean followsPrivateOuting = recentOutings(scope).stream().anyMatch(outing -> outing.outlet() == Outlet.PRIVATE
                && outing.sharedAt() != null && outing.completedAt() != null && outing.completedAt() <= now
                && now - outing.completedAt() < DAY && awayFrom.test(outing.homeKey()));
        if (followsPrivateOuting) {
            put(scope, arrived);
        } else {
            queue(scope, arrived.withPending(draft(scope, MaidSource.AGENT, goalId,
                    "已经到达了远处的一个目的地，手头的事又推进了一步。")), publisher);
        }
    }

    void observeHome(Scope scope, long now, String homeKey, Publisher publisher) throws IOException {
        observeHome(scope, now, homeKey, key -> !key.equals(homeKey), false, publisher);
        checkpoint(now);
    }

    void observeHome(Scope scope, long now, String homeKey, Predicate<String> awayFrom,
                     boolean privateOutlet, Publisher publisher) throws IOException {
        endStay(scope, entry(scope), now, awayFrom);
        Entry entry = drain(scope, publisher);
        Home home = entry.home();
        if (homeKey == null) {
            forgetObservation(scope.maidId());
            return;
        }
        if (home == null || !home.key().equals(homeKey)) {
            home = new Home(homeKey, UUID.randomUUID(), 0, false);
            put(scope, entry.withHome(home));
        }
        Observation previous = observations.get(scope.maidId());
        long ticks = home.ticks();
        if (previous != null && previous.scope().equals(scope) && previous.episode().equals(home.episode())) {
            long delta = now - previous.at();
            ticks = previous.ticks();
            if (delta > 0 && delta <= POLL_TICKS && ticks <= Long.MAX_VALUE - delta) ticks += delta;
        }
        observations.put(scope.maidId(), new Observation(scope, home.episode(), now, ticks));
        HomeOuting outing = entry.outing();
        if (ticks >= HOME_THRESHOLD && (outing == null || !outing.id().equals(home.episode()))) {
            HomeOuting selected = new HomeOuting(home.episode(), homeKey, ticks,
                    privateOutlet ? Outlet.PRIVATE : Outlet.LEGACY_PENDING, null, null, null, null);
            Entry selectedEntry = entry.startOuting(selected)
                    .withHome(new Home(homeKey, home.episode(), ticks, !privateOutlet));
            if (privateOutlet) {
                put(scope, selectedEntry);
            } else {
                queue(scope, selectedEntry.withPending(draft(scope, MaidSource.LIFE_STATUS,
                        home.episode().toString(), "已经好一阵子都待在家附近了，有点想出去走走。")), publisher);
            }
        }
    }

    void observeLegacyDeparture(Scope scope, long now, Predicate<String> awayFrom) throws IOException {
        endStay(scope, entry(scope), now, awayFrom);
    }

    Optional<HomeOuting> latestOuting(Scope scope) {
        Entry entry = entry(scope);
        HomeOuting outing = legacyOuting(entry);
        var observation = observations.get(scope.maidId());
        if (outing != null && outing.completedAt() == null) {
            if (observation != null && observation.scope().equals(scope) && observation.episode().equals(outing.id())) {
                outing = outing.withObservedTicks(observation.ticks());
            } else if (entry.home() != null && entry.home().episode().equals(outing.id())) {
                outing = outing.withObservedTicks(entry.home().ticks());
            }
        }
        return Optional.ofNullable(outing);
    }

    Optional<HomeOuting> candidate(Scope scope, long now, String homeKey) {
        var observation = observations.get(scope.maidId());
        if (observation == null || !observation.scope().equals(scope) || now < observation.at()
                || now - observation.at() >= POLL_TICKS) {
            return Optional.empty();
        }
        return latestOuting(scope).filter(outing -> outing.available() && outing.homeKey().equals(homeKey)
                && observation.episode().equals(outing.id()));
    }

    List<HomeOuting> recentOutings(Scope scope) {
        List<HomeOuting> outings = new ArrayList<>();
        latestOuting(scope).ifPresent(outings::add);
        outings.addAll(entry(scope).previousOutings());
        return List.copyOf(outings);
    }

    boolean markOuting(Scope scope, UUID id, HomeOuting.Update update, long now, String observedHome)
            throws IOException {
        Entry entry = entry(scope);
        HomeOuting outing = legacyOuting(entry);
        int index = -1;
        if (outing == null || !outing.id().equals(id)) {
            if (update == HomeOuting.Update.SHARED) return false;
            for (int position = 0; position < entry.previousOutings().size(); position++) {
                HomeOuting previous = entry.previousOutings().get(position);
                if (previous.id().equals(id)) {
                    index = position;
                    outing = previous;
                    break;
                }
            }
            if (index < 0) return false;
        }
        if (outing.outlet() != Outlet.PRIVATE) return false;
        if (update == HomeOuting.Update.SHARED && outing.sharedAt() == null
                && candidate(scope, now, observedHome).isEmpty()) return false;
        HomeOuting updated = outing.update(update, now);
        if (update == HomeOuting.Update.SHARED && updated != outing) {
            updated = updated.withObservedTicks(latestOuting(scope).orElseThrow().observedTicks());
        }
        if (updated == outing) {
            return switch (update) {
                case SHARED -> outing.sharedAt() != null;
                case UNANSWERED -> outing.unansweredAt() != null;
                case RESPONDED -> outing.respondedAt() != null;
            };
        }
        if (index < 0) {
            put(scope, entry.withOuting(updated));
        } else {
            List<HomeOuting> previous = new ArrayList<>(entry.previousOutings());
            previous.set(index, updated);
            put(scope, entry.withPreviousOutings(previous));
        }
        return true;
    }

    Optional<HomeOuting> awaitingReply(Scope scope) {
        return recentOutings(scope).stream().filter(outing -> outing.outlet() == Outlet.PRIVATE
                && outing.sharedAt() != null && outing.respondedAt() == null && outing.completedAt() == null)
                .findFirst();
    }

    Optional<HomeOuting> recordOwnerReply(Scope scope, UUID episode, long now) throws IOException {
        var awaiting = replyTarget(scope, now).filter(outing -> outing.id().equals(episode));
        if (awaiting.isPresent() && markOuting(scope, awaiting.get().id(), HomeOuting.Update.RESPONDED, now, null)) {
            return awaiting;
        }
        return Optional.empty();
    }

    Optional<HomeOuting> replyTarget(Scope scope, long now) {
        return recentOutings(scope).stream().filter(outing -> outing.outlet() == Outlet.PRIVATE
                && outing.sharedAt() != null && outing.sharedAt() <= now).findFirst()
                .filter(outing -> outing.respondedAt() == null
                        && (outing.completedAt() == null || now - outing.completedAt() < DAY));
    }

    private void endStay(Scope scope, Entry entry, long now, Predicate<String> awayFrom) throws IOException {
        Home home = entry.home();
        HomeOuting outing = legacyOuting(entry);
        Entry updated = entry;
        if (outing != null && outing.completedAt() == null && awayFrom.test(outing.homeKey())) {
            updated = updated.withOuting(latestOuting(scope).orElseThrow().completed(now));
        }
        List<HomeOuting> previous = entry.previousOutings().stream()
                .map(value -> value.completedAt() == null && awayFrom.test(value.homeKey())
                        ? value.completed(now) : value)
                .toList();
        if (!previous.equals(entry.previousOutings())) updated = updated.withPreviousOutings(previous);
        if (home != null && awayFrom.test(home.key())) {
            updated = updated.withHome(null);
            observations.remove(scope.maidId());
        }
        if (updated == entry) return;
        put(scope, updated);
        for (HomeOuting completed : recentOutings(scope)) {
            if (completed.outlet() != Outlet.PRIVATE || completed.completedAt() == null
                    || completed.completedAt() != now) continue;
            com.huhutalk.HuhuTalk.LOGGER.info("Autonomous outing result=completed maid={} owner={} episode={} observedTicks={}",
                    scope.maidId(), scope.owner(), completed.id(), completed.observedTicks());
        }
    }

    void forgetObservation(String maidId) {
        Observation lost = observations.remove(maidId);
        if (lost != null) stageObservedTicks(lost);
    }

    void checkpoint(long now) throws IOException {
        if (now % CHECKPOINT_TICKS == 0) close();
    }

    void close() throws IOException {
        observations.values().forEach(this::stageObservedTicks);
        if (!dirty) return;
        save(legacyEntries, entries);
        dirty = false;
    }

    private void stageObservedTicks(Observation observation) {
        Scope scope = observation.scope();
        Entry entry = entry(scope);
        Home home = entry.home();
        if (home == null || !home.episode().equals(observation.episode()) || home.ticks() >= observation.ticks()) return;
        entries.put(scope.key(), entry.withHome(new Home(home.key(), home.episode(), observation.ticks(), home.posted())));
        removeMigrated(scope, legacyEntries);
        dirty = true;
    }

    private Entry drain(Scope scope, Publisher publisher) throws IOException {
        Entry entry = entry(scope);
        HomeOuting outing = legacyOuting(entry);
        Draft pending = entry.pending();
        if (pending == null && outing == entry.outing()) return entry;
        if (pending != null) publisher.publish(pending.source(), pending.requestId(), pending.body());
        if (outing != null && outing.outlet() == Outlet.LEGACY_PENDING) {
            outing = outing.withOutlet(Outlet.LEGACY_POSTED, null);
        }
        Entry completed = entry.withOuting(outing).withPending(null);
        put(scope, completed);
        return completed;
    }

    private Entry entry(Scope scope) {
        Entry scoped = entries.get(scope.key());
        if (scoped != null) return scoped;
        Entry legacy = legacyEntries.get(scope.maidId());
        if (legacy != null && scope.owner().equals(legacy.owner())) return legacy;
        return new Entry(scope.owner(), null, null, List.of(), 0, Set.of(), 0, null, null);
    }

    private static HomeOuting legacyOuting(Entry entry) {
        Home home = entry.home();
        if (entry.outing() != null || home == null || !home.posted()) return entry.outing();
        Outlet outlet = entry.pending() != null && entry.pending().source() == MaidSource.LIFE_STATUS
                ? Outlet.LEGACY_PENDING : Outlet.LEGACY_POSTED;
        return new HomeOuting(home.episode(), home.key(), home.ticks(), outlet, null, null, null, null);
    }

    private void queue(Scope scope, Entry entry, Publisher publisher) throws IOException {
        put(scope, entry);
        drain(scope, publisher);
    }

    private static Draft draft(Scope scope, MaidSource source, String event, String body) {
        String key = "huhutalk:maid-activity:" + scope.owner() + ":" + scope.maidId().length() + ":"
                + scope.maidId() + ":" + source.name() + ":" + event;
        return new Draft(source, UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)), body);
    }

    private Snapshot load() throws IOException {
        try {
            Snapshot loaded = GSON.fromJson(Files.readString(file), Snapshot.class);
            if (loaded == null) throw new IOException("Empty maid activity schedule: " + file);
            return loaded;
        } catch (NoSuchFileException absent) {
            return new Snapshot(SCHEMA, Map.of(), Map.of());
        } catch (JsonParseException | IllegalArgumentException invalid) {
            throw new IOException("Unreadable maid activity schedule: " + file, invalid);
        }
    }

    private void put(Scope scope, Entry entry) throws IOException {
        Map<String, Entry> updated = new HashMap<>(entries);
        Map<String, Entry> updatedLegacy = new HashMap<>(legacyEntries);
        removeMigrated(scope, updatedLegacy);
        updated.put(scope.key(), entry);
        save(updatedLegacy, updated);
        entries.put(scope.key(), entry);
        removeMigrated(scope, legacyEntries);
        dirty = false;
    }

    private static void removeMigrated(Scope scope, Map<String, Entry> legacy) {
        Entry entry = legacy.get(scope.maidId());
        if (entry != null && scope.owner().equals(entry.owner())) legacy.remove(scope.maidId());
    }

    private void save(Map<String, Entry> legacy, Map<String, Entry> scoped) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".maid-activity-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(new Snapshot(SCHEMA, legacy, scoped)));
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    record Scope(String maidId, UUID owner) {
        Scope {
            SpaceSubject.maid(maidId);
            Objects.requireNonNull(owner);
        }

        String key() {
            return owner + "/" + maidId;
        }
    }

    @FunctionalInterface
    interface Publisher {
        void publish(MaidSource source, UUID requestId, String body) throws IOException;
    }

    private record Snapshot(int schema, Map<String, Entry> entries, Map<String, Entry> scopedEntries) {
        private Snapshot {
            if (schema != SCHEMA || entries == null) throw new IllegalArgumentException("Invalid maid activity schema");
            scopedEntries = scopedEntries == null ? Map.of() : scopedEntries;
        }
    }

    private record Entry(UUID owner, Home home, HomeOuting outing, List<HomeOuting> previousOutings,
                         long nextTopic, Set<Topic> topics,
                         long nextTrip, String lastGoal, Draft pending) {
        private Entry {
            previousOutings = previousOutings == null ? List.of() : List.copyOf(previousOutings);
        }

        private Entry withHome(Home value) {
            return new Entry(owner, value, outing, previousOutings, nextTopic, topics, nextTrip, lastGoal, pending);
        }

        private Entry withOuting(HomeOuting value) {
            return new Entry(owner, home, value, previousOutings, nextTopic, topics, nextTrip, lastGoal, pending);
        }

        private Entry withPreviousOutings(List<HomeOuting> values) {
            return new Entry(owner, home, outing, values, nextTopic, topics, nextTrip, lastGoal, pending);
        }

        private Entry startOuting(HomeOuting value) {
            if (outing == null) return withOuting(value);
            List<HomeOuting> recent = new ArrayList<>();
            recent.add(outing);
            recent.addAll(previousOutings.subList(0, Math.min(previousOutings.size(), MAX_OUTINGS - 2)));
            return withOuting(value).withPreviousOutings(recent);
        }

        private Entry withPending(Draft value) {
            return new Entry(owner, home, outing, previousOutings, nextTopic, topics, nextTrip, lastGoal, value);
        }
    }

    private record Home(String key, UUID episode, long ticks, boolean posted) {}
    private record Observation(Scope scope, UUID episode, long at, long ticks) {}
    private record Draft(MaidSource source, UUID requestId, String body) {}

    // Only these fixed summaries can leave the private conversation.
    private enum Topic {
        REDSTONE("红石|\\bredstone\\b", "最近在琢磨红石机关，想试试怎样让它更好用。"),
        MINING("钻石矿|下矿洞|挖钻石|\\b(?:diamond ore|mining diamonds)\\b",
                "最近聊到下矿的准备，带够火把总能让人安心一点。"),
        NETHER("下界传送门|下界要塞|地狱门|\\b(?:nether portal|nether fortress)\\b",
                "最近在聊下界探险，出发前得先把装备准备好。"),
        FARMING("小麦农场|自动农场|种小麦|\\b(?:wheat farm|automatic farm)\\b",
                "最近在琢磨游戏里的农场，想看看怎样照料作物更省力。"),
        BUILDING("村民交易所|刷怪塔|\\b(?:villager trading hall|mob farm)\\b",
                "最近聊到建造功能建筑，动工前先把布局想清楚。"),
        EXPLORING("末地城|林地府邸|海底神殿|\\b(?:end city|woodland mansion|ocean monument)\\b",
                "最近聊到 Minecraft 里的遗迹探险，想先准备好补给。");

        private final Pattern terms;
        private final String body;

        Topic(String terms, String body) {
            this.terms = Pattern.compile(terms, Pattern.CASE_INSENSITIVE);
            this.body = body;
        }

        static Topic from(String text) {
            for (Topic topic : values()) {
                if (topic.terms.matcher(text).find()) return topic;
            }
            return null;
        }
    }
}
