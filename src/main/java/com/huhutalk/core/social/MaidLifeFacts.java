package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Presence;
import com.huhutalk.core.social.MaidLifeProfile.Situation;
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
                        List<StorageChange> storageChanges, Relationship relationship, Situation situation) {
        public Batch {
            reasons = Set.copyOf(reasons);
            outputs = List.copyOf(outputs);
            photos = List.copyOf(photos);
            storageChanges = storageChanges == null ? List.of() : List.copyOf(storageChanges);
        }

        public Audience audience() { return Audience.OWNER_ONLY; }

        boolean hasObservedWork() {
            return situation != null && work != null && reasons.contains(Reason.SUSTAINED_WORK);
        }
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
            return current != null && current > 0 && (old == null || old == 0);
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
        private Batch deferredPrivate;
        private long consumedSequence;
        private UUID consumedBatch;
        private Inventory inventoryBaseline;
        private Relationship relationshipBaseline;
        private boolean observedArrival;
        private boolean evidenceBasedWork;

        boolean hasWorkEvidenceSchema() {
            return evidenceBasedWork;
        }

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
            accumulateOutput(new Output(kind, item, at, at));
        }

        private void accumulateOutput(Output output) {
            String key = output.kind().name() + "/" + output.item().itemId();
            if (!outputs.containsKey(key) && outputs.size() >= MAX_OUTPUT_TYPES) {
                outputsTruncated = true;
                return;
            }
            outputs.merge(key, output, (old, next) -> new Output(next.kind(),
                    new ItemCount(next.item().itemId(), old.item().count() + next.item().count()),
                    Math.min(old.firstAt(), next.firstAt()), Math.max(old.lastAt(), next.lastAt())));
        }

        void recordPhoto(Photo photo) {
            if (photos.size() == MAX_PHOTOS) photos.removeFirst();
            photos.add(photo);
        }

        void observe(long now, Situation situation, WorkMode work, Presence meeting, Inventory inventory,
                     SocialPolicyStore.Preferences preferences) {
            migrateWorkEvidence();
            if (work != null && work.lastAt() - work.firstAt() >= preferences.workThreshold()) {
                if (!work.taskId().equals(lastQualifiedTask)) {
                    lastQualifiedTask = work.taskId();
                    significantWork = work;
                } else if (significantWork != null && significantWork.firstAt() == work.firstAt()) {
                    significantWork = work;
                }
            }
            if (pending != null) return;

            collectBatch(now, situation, work, meeting, inventory, preferences);
        }

        private void migrateWorkEvidence() {
            if (!evidenceBasedWork) {
                significantWork = null;
                lastQualifiedTask = null;
                evidenceBasedWork = true;
                if (pending != null && pending.situation() == null && pending.reasons().contains(Reason.SUSTAINED_WORK)) {
                    var oldReasons = EnumSet.copyOf(pending.reasons());
                    oldReasons.remove(Reason.SUSTAINED_WORK);
                    if (oldReasons.isEmpty()) {
                        outputsTruncated |= pending.outputsTruncated();
                        pending.outputs().forEach(this::accumulateOutput);
                        consume();
                    } else {
                        pending = new Batch(pending.id(), pending.sequence(), pending.observedAt(), oldReasons, null,
                                pending.outputs(), pending.outputsTruncated(), pending.lastMeeting(),
                                pending.lastOwnerMessageAt(), pending.lastMaidReplyAt(), pending.inventory(),
                                pending.photos(), pending.storageChanges(), pending.relationship(), null);
                    }
                }
            }
        }

        private void collectBatch(long now, Situation situation, WorkMode work, Presence meeting, Inventory inventory,
                                  SocialPolicyStore.Preferences preferences) {
            Set<Reason> reasons = EnumSet.noneOf(Reason.class);
            var relationship = new Relationship(Relationship.bucket(now, meeting == null ? null : meeting.lastSeenAt()),
                    Relationship.bucket(now, lastOwnerMessageAt), Relationship.bucket(now, lastMaidReplyAt));
            if (!situation.company().withOwner() && relationship.changedFrom(relationshipBaseline)) {
                reasons.add(Reason.RELATIONSHIP);
            }
            relationshipBaseline = relationship;
            if (inventoryBaseline == null) inventoryBaseline = inventory;
            List<StorageChange> changes = storageChanges(inventoryBaseline, inventory, preferences.outputThreshold());
            if (!changes.isEmpty()) {
                reasons.add(Reason.STORAGE);
                inventoryBaseline = inventory;
            }
            if (observedArrival) reasons.add(Reason.ARRIVAL);
            if (significantWork != null) reasons.add(Reason.SUSTAINED_WORK);
            if (qualifiedOutput(preferences)) {
                reasons.add(Reason.VERIFIED_OUTPUT);
            }
            if (!photos.isEmpty()) reasons.add(Reason.ARCHIVED_PHOTO);
            if (reasons.isEmpty()) return;

            pending = new Batch(UUID.randomUUID(), consumedSequence + 1, now, reasons,
                    significantWork == null ? work : significantWork,
                    List.copyOf(outputs.values()), outputsTruncated, meeting, lastOwnerMessageAt, lastMaidReplyAt,
                    inventory, photos, changes, relationship, situation);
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

        private boolean qualifiedOutput(SocialPolicyStore.Preferences preferences) {
            return outputs.values().stream().anyMatch(output -> output.kind() != Kind.GATHER_OUTPUT)
                    || outputs.values().stream().mapToLong(output -> output.item().count()).sum()
                    >= preferences.outputThreshold();
        }

        boolean yieldPrivate(long observedAt, Situation situation, SocialPolicyStore.Preferences preferences) {
            if (pending == null || deferredPrivate != null || situation == null || pending.reasons().isEmpty()
                    || !Set.of(Reason.RELATIONSHIP, Reason.STORAGE).containsAll(pending.reasons())
                    || !pending.photos().isEmpty() || !pending.outputs().isEmpty()) return false;
            Set<Reason> reasons = EnumSet.noneOf(Reason.class);
            if (observedArrival) reasons.add(Reason.ARRIVAL);
            if (significantWork != null) reasons.add(Reason.SUSTAINED_WORK);
            if (qualifiedOutput(preferences)) reasons.add(Reason.VERIFIED_OUTPUT);
            if (reasons.isEmpty()) return false;
            deferredPrivate = pending;
            pending = new Batch(UUID.randomUUID(), pending.sequence(), observedAt, reasons, significantWork,
                    List.copyOf(outputs.values()), outputsTruncated, null, null, null, null, List.of(),
                    List.of(), null, situation);
            significantWork = null;
            observedArrival = false;
            outputs.clear();
            outputsTruncated = false;
            return true;
        }

        void consume() {
            consumedSequence = pending.sequence();
            consumedBatch = pending.id();
            pending = null;
            if (deferredPrivate != null) {
                Batch old = deferredPrivate;
                pending = new Batch(old.id(), consumedSequence + 1, old.observedAt(), old.reasons(), old.work(),
                        old.outputs(), old.outputsTruncated(), old.lastMeeting(), old.lastOwnerMessageAt(),
                        old.lastMaidReplyAt(), old.inventory(), old.photos(), old.storageChanges(),
                        old.relationship(), old.situation());
                deferredPrivate = null;
            }
        }

        boolean consumed(Batch batch) {
            return consumedSequence == batch.sequence() && batch.id().equals(consumedBatch);
        }
    }
}
