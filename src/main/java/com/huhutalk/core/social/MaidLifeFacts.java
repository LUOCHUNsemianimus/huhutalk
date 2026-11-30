package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Presence;
import com.huhutalk.core.social.MaidLifeProfile.Source;
import com.huhutalk.core.social.MaidLifeProfile.WorkMode;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Owner-scoped facts gathered on the server thread. External sharing requires a separate policy check. */
public final class MaidLifeFacts {
    private static final int MAX_OUTPUT_TYPES = 64;
    private static final int MAX_PHOTOS = 16;

    private MaidLifeFacts() {}

    public enum Reason { SUSTAINED_WORK, VERIFIED_OUTPUT, ARCHIVED_PHOTO, RELATIONSHIP, STORAGE, ARRIVAL }

    public record ItemCount(String itemId, long count) {
        public ItemCount {
            if (Objects.requireNonNull(itemId).isBlank() || count <= 0) {
                throw new IllegalArgumentException("Invalid maid life item count");
            }
        }
    }

    /** A snapshot of the maid's available inventory at one observation tick. */
    public record Inventory(long observedAt, int occupiedSlots, int totalSlots, List<ItemCount> items) {
        public Inventory {
            items = List.copyOf(items);
        }

        public Source source() { return Source.MAID_TASK; }
        public Audience audience() { return Audience.OWNER_ONLY; }
    }

    public record Photo(Source source, Audience audience, String parentReference, String sha256, long observedAt) {
        public Photo {
            Objects.requireNonNull(source);
            Objects.requireNonNull(audience);
            Objects.requireNonNull(parentReference);
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid maid life photo hash");
            }
        }
    }

    public record Output(Kind kind, ItemCount item, long firstAt, long lastAt) {
        public Source source() { return kind.source(); }
        public Audience audience() { return Audience.OWNER_ONLY; }
    }

    public record Batch(UUID id, long sequence, long observedAt, Set<Reason> reasons, WorkMode work,
                        List<Output> outputs, boolean outputsTruncated, Presence lastMeeting,
                        Long lastOwnerMessageAt, Long lastMaidReplyAt, Inventory inventory, List<Photo> photos,
                        List<StorageChange> storageChanges, Relationship relationship) {
        public Batch {
            reasons = Set.copyOf(reasons);
            outputs = List.copyOf(outputs);
            photos = List.copyOf(photos);
            storageChanges = storageChanges == null ? List.of() : List.copyOf(storageChanges);
        }

        public Audience audience() { return Audience.OWNER_ONLY; }
    }

    public record StorageChange(String itemId, long before, long after) {}

    /** Game ticks since a verified encounter or phone turn, expressed as an elapsed-time bucket. */
    public record Relationship(Integer meeting, Integer ownerMessage, Integer maidReply) {
        private static Integer bucket(long now, Long at) {
            if (at == null || at > now) return null;
            long age = now - at;
            if (age >= 72_000) return 72_000;
            if (age >= 24_000) return 24_000;
            if (age >= 6_000) return 6_000;
            return 0;
        }

        boolean changedFrom(Relationship old) {
            return changed(old == null ? null : old.meeting, meeting)
                    || changed(old == null ? null : old.ownerMessage, ownerMessage)
                    || changed(old == null ? null : old.maidReply, maidReply);
        }

        private static boolean changed(Integer old, Integer current) {
            return current != null && (old == null ? current > 0 : !old.equals(current));
        }
    }

    public record Claim(Batch batch, SocialPolicyStore.Request request) {}

    /** Serialized alongside the original life profile, including any facts gathered after the pending batch. */
    static final class Accumulator {
        private final Map<String, Output> outputs = new LinkedHashMap<>();
        private final List<Photo> photos = new ArrayList<>();
        private Long lastOwnerMessageAt;
        private Long lastMaidReplyAt;
        private String lastQualifiedTask;
        private WorkMode significantWork;
        private boolean outputsTruncated;
        private Batch pending;
        private long consumedSequence;
        private UUID consumedBatch;
        private Inventory inventoryBaseline;
        private Relationship relationshipBaseline;
        private boolean observedArrival;

        void recordChat(Kind kind, long at) {
            if (kind == Kind.OWNER_MESSAGE && (lastOwnerMessageAt == null || at > lastOwnerMessageAt)) {
                lastOwnerMessageAt = at;
            }
            if (kind == Kind.MAID_REPLY && (lastMaidReplyAt == null || at > lastMaidReplyAt)) {
                lastMaidReplyAt = at;
            }
        }

        void recordArrival() {
            observedArrival = true;
        }

        void recordOutput(Kind kind, ItemCount item, long at) {
            String key = kind.name() + "/" + item.itemId();
            Output old = outputs.get(key);
            if (old == null && outputs.size() >= MAX_OUTPUT_TYPES) {
                outputsTruncated = true;
                return;
            }
            outputs.put(key, old == null ? new Output(kind, item, at, at)
                    : new Output(kind, new ItemCount(item.itemId(), old.item().count() + item.count()),
                            Math.min(old.firstAt(), at), Math.max(old.lastAt(), at)));
        }

        void recordPhoto(Photo photo) {
            if (photos.size() == MAX_PHOTOS) photos.removeFirst();
            photos.add(photo);
        }

        void observe(long now, WorkMode work, Presence meeting, Inventory inventory,
                     SocialPolicyStore.Preferences preferences) {
            if (work != null && work.lastAt() - work.firstAt() >= preferences.workThreshold()) {
                if (!work.taskId().equals(lastQualifiedTask)) {
                    lastQualifiedTask = work.taskId();
                    significantWork = work;
                } else if (significantWork != null && significantWork.firstAt() == work.firstAt()) {
                    significantWork = work;
                }
            }
            if (pending != null) return;

            Set<Reason> reasons = EnumSet.noneOf(Reason.class);
            var relationship = new Relationship(Relationship.bucket(now, meeting == null ? null : meeting.lastSeenAt()),
                    Relationship.bucket(now, lastOwnerMessageAt), Relationship.bucket(now, lastMaidReplyAt));
            if (relationship.changedFrom(relationshipBaseline)) reasons.add(Reason.RELATIONSHIP);
            relationshipBaseline = relationship;
            if (inventoryBaseline == null) inventoryBaseline = inventory;
            List<StorageChange> changes = storageChanges(inventoryBaseline, inventory, preferences.outputThreshold());
            if (!changes.isEmpty()) {
                reasons.add(Reason.STORAGE);
                inventoryBaseline = inventory;
            }
            if (observedArrival) reasons.add(Reason.ARRIVAL);
            if (significantWork != null) reasons.add(Reason.SUSTAINED_WORK);
            if (outputs.values().stream().anyMatch(output -> output.kind() != Kind.GATHER_OUTPUT)
                    || outputs.values().stream().mapToLong(output -> output.item().count()).sum()
                    >= preferences.outputThreshold()) {
                reasons.add(Reason.VERIFIED_OUTPUT);
            }
            if (!photos.isEmpty()) reasons.add(Reason.ARCHIVED_PHOTO);
            if (reasons.isEmpty()) return;

            pending = new Batch(UUID.randomUUID(), consumedSequence + 1, now, reasons,
                    significantWork == null ? work : significantWork,
                    List.copyOf(outputs.values()), outputsTruncated, meeting, lastOwnerMessageAt, lastMaidReplyAt,
                    inventory, photos, changes, relationship);
            significantWork = null;
            observedArrival = false;
            outputs.clear();
            outputsTruncated = false;
            photos.clear();
        }

        private static List<StorageChange> storageChanges(Inventory before, Inventory after, int threshold) {
            if (before == null || after == null || before.items().equals(after.items())) return List.of();
            Map<String, Long> previous = new java.util.TreeMap<>();
            Map<String, Long> current = new java.util.TreeMap<>();
            before.items().forEach(item -> previous.put(item.itemId(), item.count()));
            after.items().forEach(item -> current.put(item.itemId(), item.count()));
            Set<String> items = new java.util.TreeSet<>(previous.keySet());
            items.addAll(current.keySet());
            return items.stream().map(item -> new StorageChange(item, previous.getOrDefault(item, 0L),
                            current.getOrDefault(item, 0L)))
                    .filter(change -> Math.abs(change.after() - change.before()) >= threshold)
                    .limit(MAX_OUTPUT_TYPES).toList();
        }

        Batch pending() {
            return pending;
        }

        void consume() {
            consumedSequence = pending.sequence();
            consumedBatch = pending.id();
            pending = null;
        }

        boolean consumed(Batch batch) {
            return consumedSequence == batch.sequence() && batch.id().equals(consumedBatch);
        }
    }
}
