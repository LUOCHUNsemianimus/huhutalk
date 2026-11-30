package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Owner-scoped agreement journal, used on the server thread. */
public final class MaidAgreementStore {
    private static final Gson GSON = new Gson();
    private static final int MAX_AGREEMENTS = 1024;
    private static final int MAX_WORK_UNITS = 512;
    private static final int MAX_UNITS = 1_000_000;
    private final Path file;
    private Map<UUID, Agreement> agreements;

    public enum Metric { BOUND_ITEM_COUNT, VERIFIED_WORK_OUTPUT }
    public enum Milestone { NEAR, COMPLETE }

    public record Binding(String dimension, long position, UUID instance) {}

    public record Source(String world, String turn, String message) {}

    public record Agreement(UUID id, UUID owner, UUID maid, String maidId, Source designatedBy, Source confirmedBy,
                            Metric metric, Binding binding, String item, String goal, int threshold, String commitment,
                            Long count, long observedAt, boolean near, boolean completed, List<String> workEvents) {
        public boolean confirmed() {
            return confirmedBy != null;
        }

        public Milestone milestone(long current) {
            if (current >= threshold) return completed ? Milestone.COMPLETE : null;
            return near && !completed && threshold - current <= 3 ? Milestone.NEAR : null;
        }

        Agreement observe(long value, long tick, List<String> events) {
            if (value == (count == null ? -1 : count) && events.equals(workEvents)) return this;
            boolean advancing = count != null && count < value;
            long remaining = threshold - value;
            return new Agreement(id, owner, maid, maidId, designatedBy, confirmedBy, metric, binding, item, goal,
                    threshold, commitment, value, tick,
                    near || (advancing && remaining > 0 && remaining <= 3),
                    completed || (advancing && remaining <= 0 && count < threshold), events);
        }
    }

    private record Snapshot(int schema, Map<UUID, Agreement> agreements) {}

    public MaidAgreementStore(Path worldRoot) throws IOException {
        file = worldRoot.resolve("huhutalk_social/maid-agreements.json");
        agreements = new LinkedHashMap<>();
        if (!Files.exists(file)) return;
        try {
            Snapshot saved = GSON.fromJson(Files.readString(file), Snapshot.class);
            if (saved == null || saved.schema() != 1 || saved.agreements() == null
                    || saved.agreements().size() > MAX_AGREEMENTS) throw new IOException("Invalid agreement archive");
            agreements.putAll(saved.agreements());
        } catch (JsonParseException invalid) {
            throw new IOException("Unreadable agreement archive", invalid);
        }
    }

    public Agreement current(UUID owner, UUID maid, String maidId) {
        Agreement saved = agreements.get(maid);
        return saved != null && owner.equals(saved.owner()) && maidId.equals(saved.maidId()) ? saved : null;
    }

    public Agreement designate(UUID owner, UUID maid, String maidId, Source source, Binding binding,
                               String item, String goal) throws IOException {
        Agreement previous = current(owner, maid, maidId);
        if (previous != null && previous.confirmed() && !previous.completed()) return null;
        if (sameTarget(previous, Metric.BOUND_ITEM_COUNT, binding, item, goal)) return previous;
        var draft = new Agreement(UUID.randomUUID(), owner, maid, maidId, source, null,
                Metric.BOUND_ITEM_COUNT, Objects.requireNonNull(binding), item, goal, 0, null, null, 0,
                false, false, List.of());
        return saveNew(draft);
    }

    public Agreement confirm(UUID owner, UUID maid, String maidId, Source source, Metric metric, Binding binding,
                             String item, String goal, int threshold, String commitment, long count, long tick)
            throws IOException {
        if (threshold < 1 || threshold > MAX_UNITS
                || (metric == Metric.VERIFIED_WORK_OUTPUT && threshold > MAX_WORK_UNITS)) return null;
        Agreement previous = current(owner, maid, maidId);
        boolean matches = sameTarget(previous, metric, binding, item, goal);
        if (previous != null && previous.confirmed()) {
            if (previous.confirmedBy().equals(source)
                    || (matches && previous.threshold() == threshold && previous.commitment().equals(commitment))) {
                return previous;
            }
            if (!previous.completed()) return null;
        }
        boolean useDraft = matches && !previous.confirmed();
        var entry = new Agreement(useDraft ? previous.id() : UUID.randomUUID(), owner, maid, maidId,
                useDraft ? previous.designatedBy() : source, source, metric, binding, item, goal, threshold,
                commitment, count, tick, false, false, List.of());
        return saveNew(entry);
    }

    private static boolean sameTarget(Agreement previous, Metric metric, Binding binding, String item, String goal) {
        return previous != null && previous.metric() == metric && Objects.equals(previous.binding(), binding)
                && previous.item().equals(item) && previous.goal().equals(goal);
    }

    private Agreement saveNew(Agreement entry) throws IOException {
        if (!agreements.containsKey(entry.maid()) && agreements.size() >= MAX_AGREEMENTS) return null;
        replace(entry);
        return entry;
    }

    public Agreement sample(Agreement entry, long value, long tick) throws IOException {
        if (entry.metric() != Metric.BOUND_ITEM_COUNT || !entry.confirmed()) return entry;
        var updated = entry.observe(value, tick, entry.workEvents());
        if (updated != entry && agreements.get(entry.maid()) == entry) replace(updated);
        return updated;
    }

    public void recordWork(UUID owner, UUID maid, String maidId, String reference,
                           List<MaidLifeFacts.ItemCount> outputs, long tick) throws IOException {
        Agreement entry = current(owner, maid, maidId);
        if (entry == null || !entry.confirmed() || entry.metric() != Metric.VERIFIED_WORK_OUTPUT
                || entry.count() >= entry.threshold() || entry.workEvents().contains(reference)) return;
        long count = outputs.stream().filter(output -> entry.item().equals(output.itemId()))
                .mapToLong(MaidLifeFacts.ItemCount::count).sum();
        if (count <= 0) return;
        var events = new ArrayList<>(entry.workEvents());
        events.add(reference);
        replace(entry.observe(entry.count() + count, tick, List.copyOf(events)));
    }

    private void replace(Agreement entry) throws IOException {
        var next = new LinkedHashMap<>(agreements);
        next.put(entry.maid(), entry);
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".agreements-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(new Snapshot(1, next)));
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            agreements = next;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
