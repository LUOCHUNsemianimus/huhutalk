package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.integration.gazette.PublicGazetteIssues.Issue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import static com.huhutalk.common.space.SpaceModels.MAX_TEXT_LENGTH;

/** A world-local schedule, accessed only by that world's server thread. */
final class MaidNewsSchedule {
    private static final Gson GSON = new Gson();
    private static final int SCHEMA = 1;
    private static final long MIN_INTERVAL = Duration.ofMinutes(30).toMillis();
    private static final long MAX_INTERVAL = Duration.ofMinutes(90).toMillis();
    private static final long RECHECK_INTERVAL = Duration.ofMinutes(5).toMillis();
    private static final Pattern PRINTED_FACT = Pattern.compile("(.+[。！？])\\h*（事实#([1-9][0-9]*)）");

    private final Path file;
    private Snapshot snapshot;

    MaidNewsSchedule(Path worldRoot) throws IOException {
        file = worldRoot.resolve("huhutalk_space/maid-news.json");
        snapshot = load();
    }

    boolean hasPending(String maidId) {
        Schedule schedule = snapshot.maids().get(maidId);
        return schedule != null && schedule.pending() != null;
    }

    void tick(String maidId, long now, Issues source, Publisher publisher) throws IOException {
        Schedule schedule = snapshot.maids().get(maidId);
        if (schedule == null) {
            save(maidId, new Schedule(nextTime(now), 0, null), null);
            return;
        }
        if (now < Math.max(schedule.nextAt(), schedule.cooldownUntil())) return;

        Pending pending = schedule.pending();
        if (pending == null) {
            pending = nextPost(source.read());
            if (pending == null) {
                save(maidId, new Schedule(now + RECHECK_INTERVAL, schedule.cooldownUntil(), null), null);
                return;
            }
            // Keep the same request and body across a crash between the two stores' writes.
            save(maidId, new Schedule(schedule.nextAt(), schedule.cooldownUntil(), pending), null);
        }
        publisher.publish(pending.requestId(), pending.body());
        save(maidId, new Schedule(nextTime(now), now + MIN_INTERVAL, null), pending.titleKey());
    }

    private Pending nextPost(List<Issue> issues) {
        for (Issue issue : issues) {
            // Schema 1 already stores normalized titles for pre-upgrade posts.
            String legacyKey = Normalizer.normalize(issue.title().strip(), Normalizer.Form.NFC);
            if (isReserved(legacyKey)) continue;
            for (String page : issue.excerpt().split("\\R\\h*\\R")) {
                if (page.stripLeading().startsWith("【坊间拟写】")) continue;
                for (String line : page.lines().toList()) {
                    var fact = PRINTED_FACT.matcher(line.strip());
                    if (!fact.matches()) continue;
                    // The Gazette's fact IDs belong to the world and are shared by all publishers.
                    String key = "gazette:fact:" + fact.group(2);
                    if (!isReserved(key)) {
                        return new Pending(key, UUID.randomUUID(), "翻报纸时读到一件事，想记下来。" + fact.group(1));
                    }
                }
            }
        }
        return null;
    }

    private boolean isReserved(String key) {
        return snapshot.usedTitles().contains(key) || snapshot.maids().values().stream().map(Schedule::pending)
                .filter(Objects::nonNull).anyMatch(pending -> pending.titleKey().equals(key));
    }

    private static long nextTime(long now) {
        return now + ThreadLocalRandom.current().nextLong(MIN_INTERVAL, MAX_INTERVAL + 1);
    }

    private Snapshot load() throws IOException {
        try {
            Snapshot loaded = GSON.fromJson(Files.readString(file), Snapshot.class);
            if (loaded == null) throw new IOException("Empty maid news schedule: " + file);
            return loaded;
        } catch (NoSuchFileException absent) {
            return new Snapshot(SCHEMA, Map.of(), Set.of());
        } catch (JsonParseException | IllegalArgumentException invalid) {
            throw new IOException("Unreadable maid news schedule: " + file, invalid);
        }
    }

    private void save(String maidId, Schedule schedule, String completedTitle) throws IOException {
        Map<String, Schedule> maids = new HashMap<>(snapshot.maids());
        maids.put(maidId, schedule);
        Set<String> used = new HashSet<>(snapshot.usedTitles());
        if (completedTitle != null) used.add(completedTitle);
        Snapshot updated = new Snapshot(SCHEMA, maids, used);
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".maid-news-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(updated));
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            snapshot = updated;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @FunctionalInterface
    interface Issues {
        List<Issue> read() throws IOException;
    }

    @FunctionalInterface
    interface Publisher {
        void publish(UUID requestId, String body) throws IOException;
    }

    private record Snapshot(int schema, Map<String, Schedule> maids, Set<String> usedTitles) {
        private Snapshot {
            if (schema != SCHEMA) throw new IllegalArgumentException("Unknown maid news schedule schema");
            maids = Map.copyOf(maids);
            usedTitles = Set.copyOf(usedTitles);
            Set<String> titles = new HashSet<>(usedTitles);
            maids.forEach((id, schedule) -> {
                SpaceSubject.maid(id);
                if (schedule.pending() != null && !titles.add(schedule.pending().titleKey())) {
                    throw new IllegalArgumentException("Duplicate maid news title");
                }
            });
        }
    }

    private record Schedule(long nextAt, long cooldownUntil, Pending pending) {
        private Schedule {
            if (nextAt <= 0 || cooldownUntil < 0) throw new IllegalArgumentException("Invalid maid news time");
        }
    }

    private record Pending(String titleKey, UUID requestId, String body) {
        private Pending {
            Objects.requireNonNull(requestId);
            if (titleKey.isBlank() || body.isBlank() || body.length() > MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("Invalid pending maid news post");
            }
        }
    }
}
