package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.huhutalk.core.social.MaidLifeFacts.Accumulator;
import com.huhutalk.core.social.MaidLifeFacts.Batch;
import com.huhutalk.core.social.MaidLifeFacts.Claim;
import com.huhutalk.core.social.MaidLifeFacts.Inventory;
import com.huhutalk.core.social.MaidLifeFacts.ItemCount;
import com.huhutalk.core.social.MaidLifeFacts.Photo;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Observation;
import com.huhutalk.core.social.MaidLifeProfile.Presence;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.MaidLifeProfile.WorkMode;
import com.huhutalk.core.social.MaidLifeProfile.Career;
import com.huhutalk.core.social.MaidLifeProfile.WorkTenure;
import com.huhutalk.core.social.SocialPolicyStore.Preferences;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/** Server-thread world storage. Only live samples can extend an observed interval. */
public final class MaidLifeStore {
    private static final Gson GSON = new Gson();
    private static final int SCHEMA = 1;
    private static final int MAX_RECENT_MODES = 16;
    private static final int MAX_CAREER_TENURES = 64;
    private static final int MAX_RECENT_EVENTS = 32;
    private static final int CHECKPOINT_TICKS = 6_000;
    private static final int PREPARE_WINDOW_TICKS = 20;
    private static final byte[] HEADER = ("{\"schema\":" + SCHEMA + ",\"profiles\":")
            .getBytes(StandardCharsets.UTF_8);
    private final SocialSnapshotFile.Entries<String, Stored> encoded = new SocialSnapshotFile.Entries<>(GSON);

    private final Path file;
    private final Map<String, Stored> profiles;
    private final Map<String, Live> live = new HashMap<>();
    private final Map<Scope, Map<UUID, Long>> storageFailures = new HashMap<>();
    private final Map<Scope, SpaceMaterial> spaceMaterials = new HashMap<>();
    private final Map<Scope, UUID> projectedBatches = new HashMap<>();
    private static final long MATERIAL_TTL = 24 * 60 * 60 * 1000L;
    private boolean dirty;

    public MaidLifeStore(Path worldRoot) throws IOException {
        file = worldRoot.resolve("huhutalk_social/maid-life.json");
        profiles = load();
    }

    public void observe(UUID owner, String maidId, long now, Sample sample, int interval) {
        observe(owner, maidId, now, sample, interval, false, null);
    }

    public void observe(UUID owner, String maidId, long now, Sample sample, int interval,
                        boolean workTask, Inventory inventory) {
        observe(owner, maidId, now, sample, interval, workTask, inventory, Math.floorDiv(now, 24_000L),
                sample.observedHome(), Preferences.DEFAULT, true);
    }

    public void observe(UUID owner, String maidId, long now, Sample sample, int interval, boolean workTask,
                        Inventory inventory, long gameDay, String place, Preferences preferences, boolean observedWorking) {
        String key = key(owner, maidId);
        Stored saved = profiles.computeIfAbsent(key, ignored -> Stored.empty());
        Live previous = live.get(maidId);
        Observation last = previous != null && previous.owner().equals(owner) ? previous.observation() : null;
        long delta = last == null ? 0 : now - last.at();
        boolean consecutive = last != null && delta == interval;
        boolean revising = last != null && delta == 0;
        boolean sameTask = last != null && Objects.equals(last.sample().taskId(), sample.taskId());
        long taskTicks = (consecutive || revising) && sameTask && sample.taskId() != null
                ? last.observedTaskTicks() + delta : 0;
        Observation current = new Observation(now, sample, taskTicks);
        boolean working = workTask && observedWorking && sample.workScheduled() && sample.taskId() != null;
        WorkMode work = null;
        if (working) {
            boolean extendWork = (consecutive || revising) && sameTask && previous.work() != null;
            work = new WorkMode(sample.taskId(), sample.workScheduled(), extendWork ? previous.work().firstAt() : now, now);
        }
        live.put(maidId, new Live(owner, current, work));

        Presence meeting = saved.lastMeeting();
        if (sample.ownerNearby()) {
            long seenTicks = (consecutive || revising) && last.sample().ownerNearby() && meeting != null
                    ? meeting.observedTogetherTicks() + delta : 0;
            meeting = new Presence(now, seenTicks);
        }
        List<WorkMode> modes = saved.recentWorkModes();
        if (sample.taskId() != null) {
            boolean extend = (consecutive || revising) && sameTask && !modes.isEmpty()
                    && last.sample().workScheduled() == sample.workScheduled();
            var mode = new WorkMode(sample.taskId(), sample.workScheduled(),
                    extend ? modes.get(modes.size() - 1).firstAt() : now, now);
            modes = append(modes, mode, MAX_RECENT_MODES, extend);
        }
        long observed = consecutive && working && previous.work() != null && sameTask ? delta : 0;
        Career career = observeCareer(saved.career(), workTask ? sample.taskId() : null, working, gameDay, observed, place);
        encoded.invalidate(key);
        saved.facts().observe(now, sample.situation(), work, meeting, inventory, preferences);
        profiles.put(key, new Stored(current, meeting, modes, saved.recentEvents(), saved.facts(), career, saved.storage()));
        dirty = true;
        // Prepare the final staggered samples ahead of the synchronous checkpoint.
        // Any later fact, storage or receipt mutation invalidates this entry.
        if (Math.floorMod(now, CHECKPOINT_TICKS) > CHECKPOINT_TICKS - PREPARE_WINDOW_TICKS) {
            encoded.encode(key, profiles.get(key));
        }
    }

    public void record(UUID owner, String maidId, Event event) {
        record(owner, maidId, event, List.of(), List.of());
    }

    public void record(UUID owner, String maidId, Event event, List<ItemCount> outputs, List<Photo> photos) {
        String key = key(owner, maidId);
        if (event.reference() == null || event.reference().isBlank() || event.reference().length() > 128) {
            throw new IllegalArgumentException("Invalid maid life event reference");
        }
        Stored saved = profiles.computeIfAbsent(key, ignored -> Stored.empty());
        if (saved.recentEvents().stream().anyMatch(existing -> existing.kind() == event.kind()
                && existing.reference().equals(event.reference()))) return;
        encoded.invalidate(key);
        saved.facts().recordChat(event.kind(), event.at());
        if (event.kind() == Kind.AGENT_ARRIVAL) saved.facts().recordArrival();
        for (ItemCount item : outputs) saved.facts().recordOutput(event.kind(), item, event.at());
        for (Photo photo : photos) saved.facts().recordPhoto(photo);
        profiles.put(key, new Stored(saved.lastObserved(), saved.lastMeeting(), saved.recentWorkModes(),
                append(saved.recentEvents(), event, MAX_RECENT_EVENTS, false), saved.facts(), saved.career(), saved.storage()));
        dirty = true;
    }

    public void observeStorage(Scope scope, MaidStorageTasks.Target target,
                               Map<String, MaidStorageTasks.Transfer> transfers, long tick) throws IOException {
        Stored saved = profiles.computeIfAbsent(scope.key(), ignored -> Stored.empty());
        storageFailures.keySet().removeIf(previous -> previous.maidId().equals(scope.maidId())
                && !previous.owner().equals(scope.owner()));
        var seen = storageFailures.computeIfAbsent(scope, ignored -> new HashMap<>());
        boolean changed = false;
        for (var entry : transfers.entrySet()) {
            String item = entry.getKey();
            var transfer = entry.getValue();
            var previous = saved.storage().lookup(target, item);
            var todo = saved.storage().observe(target, item, transfer, tick);
            if (todo == null) continue;
            if (transfer.remaining() > 0) seen.put(todo.id(), tick);
            else seen.remove(todo.id());
            if (previous == null || transfer.remaining() == 0) {
                encoded.invalidate(scope.key());
                dirty = true;
                changed = true;
            }
        }
        if (changed) flush();
    }

    public List<MaidStorageTasks.Todo> storageTodos(Scope scope, long tick) {
        Stored saved = profiles.get(scope.key());
        Map<UUID, Long> seen = storageFailures.get(scope);
        if (saved == null || seen == null) return List.of();
        return saved.storage().todos().stream().filter(todo -> !todo.notified())
                .filter(todo -> {
                    Long at = seen.get(todo.id());
                    return at != null && tick >= at && tick - at <= 250;
                }).toList();
    }

    public void acknowledgeStorage(Scope scope, MaidStorageTasks.Todo todo) throws IOException {
        Stored saved = profiles.get(scope.key());
        if (saved != null && saved.storage().acknowledge(todo)) {
            encoded.invalidate(scope.key());
            dirty = true;
        }
        flush();
    }

    /** Returns the current candidate ID. Callers must claim it before dispatching any model request. */
    public Optional<Batch> pending(Scope scope) {
        Stored saved = profiles.get(scope.key());
        return saved == null ? Optional.empty() : Optional.ofNullable(saved.facts().pending());
    }

    public Optional<Batch> yieldPrivateForSpace(Scope scope, long now, SocialPolicyStore policy) {
        Stored saved = profiles.get(scope.key());
        if (saved == null || saved.lastObserved() == null || !policy.effective(scope).spacePost()) return pending(scope);
        Batch batch = saved.facts().pending();
        if (batch == null || policy.lifeFactsReceipt(scope, batch.id()).isPresent()
                || policy.lifeFactsAdmission(scope, batch.id(), now, false) != Admission.COOLDOWN
                || policy.lifeFactsAdmission(scope, batch.id(), now, true) != Admission.RESERVED) return pending(scope);
        if (saved.facts().yieldPrivate(saved.lastObserved().at(), saved.lastObserved().sample().situation(),
                policy.preferences(scope))) {
            encoded.invalidate(scope.key());
            dirty = true;
        }
        return pending(scope);
    }

    /** Ephemeral inspiration only. Photo visibility must be checked again before external use. */
    public record SpaceMaterial(LifePostHint hint, Photo photo, long time) {}

    public boolean alreadyProjectedSpaceMaterial(Scope scope, Batch batch) {
        return batch.id().equals(projectedBatches.get(scope));
    }

    public void projectSpaceMaterial(Scope scope, Batch batch, Photo photo, long now) {
        if (photo != null && (photo.source() != MaidLifeProfile.Source.SPACE
                || photo.audience() != MaidLifeProfile.Audience.SPACE_POLICY || !batch.photos().contains(photo))) {
            throw new IllegalArgumentException("Invalid space photo");
        }
        if (alreadyProjectedSpaceMaterial(scope, batch)) return;
        projectedBatches.put(scope, batch.id());
        var decision = new MaidLifeDecision.Decision(MaidLifeDecision.Outlet.SPACE, null, null,
                photo == null ? null : "space_photo");
        if (!MaidLifeDecision.shareable(batch, photo != null)) {
            spaceMaterials.remove(scope);
            return;
        }
        spaceMaterials.put(scope, new SpaceMaterial(LifePostHint.from(batch, decision), photo, now));
    }

    public Optional<SpaceMaterial> spaceMaterial(Scope scope, long now) {
        SpaceMaterial material = spaceMaterials.get(scope);
        if (material != null && (now < material.time() || now - material.time() >= MATERIAL_TTL)) {
            spaceMaterials.remove(scope);
            material = null;
        }
        return Optional.ofNullable(material);
    }

    public void clearSpaceMaterial(Scope scope) {
        spaceMaterials.remove(scope);
        projectedBatches.remove(scope);
    }

    public static boolean purelyPublic(Batch batch) {
        return !batch.reasons().contains(MaidLifeFacts.Reason.RELATIONSHIP)
                && !batch.reasons().contains(MaidLifeFacts.Reason.STORAGE)
                && batch.storageChanges().isEmpty()
                && batch.photos().stream().allMatch(photo -> photo.source() == MaidLifeProfile.Source.SPACE
                        && photo.audience() == MaidLifeProfile.Audience.SPACE_POLICY);
    }

    boolean consumed(Scope scope, Batch batch) {
        Stored saved = profiles.get(scope.key());
        return saved != null && saved.facts().consumed(batch);
    }

    public void discard(Scope scope, Batch batch) throws IOException {
        if (pending(scope).filter(batch::equals).isEmpty()) return;
        encoded.invalidate(scope.key());
        profiles.get(scope.key()).facts().consume();
        dirty = true;
        flush();
    }

    /** Persist the batch ID before charging it, then advance the cursor before dispatch, even for silence. */
    public Optional<Claim> claim(Scope scope, UUID batchId, long now, SocialPolicyStore policy) throws IOException {
        return claim(scope, batchId, now, policy, false);
    }

    Optional<Claim> claim(Scope scope, UUID batchId, long now, SocialPolicyStore policy, boolean tracked)
            throws IOException {
        return claim(scope, batchId, now, policy, tracked, false, false);
    }

    Optional<Claim> claim(Scope scope, UUID batchId, long now, SocialPolicyStore policy, boolean tracked,
                          boolean space, boolean spacePhoto) throws IOException {
        Batch batch = pending(scope).orElse(null);
        if (batch == null || !batch.id().equals(batchId)) return Optional.empty();
        boolean eligible = space && MaidLifeDecision.shareable(batch, spacePhoto);
        Admission admission = policy.lifeFactsAdmission(scope, batchId, now, eligible);
        if (admission != Admission.RESERVED && admission != Admission.DUPLICATE) return Optional.empty();
        flush();
        var reservation = policy.reserveLifeFacts(scope, batch.id(), now, tracked, eligible);
        if (reservation.admission() != Admission.RESERVED && reservation.admission() != Admission.DUPLICATE) {
            return Optional.empty();
        }
        encoded.invalidate(scope.key());
        profiles.get(scope.key()).facts().consume();
        dirty = true;
        try {
            flush();
        } catch (IOException | RuntimeException failure) {
            if (tracked && reservation.admission() == Admission.RESERVED) {
                try {
                    policy.settleLifeFacts(reservation.request(), SocialPolicyStore.Status.UNKNOWN,
                            "not_dispatched", null, null);
                } catch (IOException | RuntimeException settlement) {
                    failure.addSuppressed(settlement);
                }
            }
            throw failure;
        }
        return reservation.admission() == Admission.RESERVED
                ? Optional.of(new Claim(batch, reservation.request())) : Optional.empty();
    }

    public Optional<MaidLifeProfile> profile(UUID owner, String maidId, long now, int interval) {
        Stored saved = profiles.get(key(owner, maidId));
        if (saved == null) return Optional.empty();
        Live latest = live.get(maidId);
        Observation current = latest != null && latest.owner().equals(owner) ? latest.observation() : null;
        if (current != null && (now < current.at() || now - current.at() >= interval)) current = null;
        return Optional.of(new MaidLifeProfile(current, saved.lastObserved(), saved.lastMeeting(),
                saved.recentWorkModes(), saved.recentEvents(), saved.career()));
    }

    Sample currentSample(Scope scope) {
        Live latest = live.get(scope.maidId());
        return latest != null && latest.owner().equals(scope.owner()) ? latest.observation().sample() : null;
    }

    public Optional<OutingMemory.Context> ownerOutingContext(SocialPolicyStore.Scope source, UUID recipient,
            String maidId, long now, int interval, HomeOuting outing, SocialPersona persona, Predicate<Event> grant) {
        return profile(source.owner(), source.maidId(), now, interval)
                .flatMap(profile -> OutingMemory.forAudience(source, recipient, maidId, now, profile, outing, persona, grant));
    }

    public void forget(String maidId) {
        live.remove(maidId);
        spaceMaterials.keySet().removeIf(scope -> scope.maidId().equals(maidId));
        projectedBatches.keySet().removeIf(scope -> scope.maidId().equals(maidId));
        storageFailures.keySet().removeIf(scope -> scope.maidId().equals(maidId));
    }

    public void forgetOwner(UUID owner) {
        live.values().removeIf(value -> value.owner().equals(owner));
        spaceMaterials.keySet().removeIf(scope -> scope.owner().equals(owner));
        projectedBatches.keySet().removeIf(scope -> scope.owner().equals(owner));
        storageFailures.keySet().removeIf(scope -> scope.owner().equals(owner));
    }

    public void checkpoint(long now) throws IOException {
        if (now % CHECKPOINT_TICKS == 0) flush();
    }

    public void flush() throws IOException {
        if (!dirty) return;
        SocialSnapshotFile.replace(file, ".maid-life-", out -> {
            out.write(HEADER);
            encoded.write(out, profiles);
            out.write('}');
        });
        dirty = false;
    }

    private Map<String, Stored> load() throws IOException {
        try {
            Snapshot snapshot = GSON.fromJson(Files.readString(file), Snapshot.class);
            if (snapshot == null) throw new IOException("Empty maid life archive: " + file);
            return new HashMap<>(snapshot.profiles());
        } catch (NoSuchFileException absent) {
            return new HashMap<>();
        } catch (JsonParseException | IllegalArgumentException invalid) {
            throw new IOException("Unreadable maid life archive: " + file, invalid);
        }
    }

    private static String key(UUID owner, String maidId) {
        return owner + "/" + maidId;
    }

    private static <T> List<T> append(List<T> values, T value, int limit, boolean replaceLast) {
        int end = values.size() - (replaceLast ? 1 : 0);
        List<T> bounded = new ArrayList<>(values.subList(Math.max(0, end - limit + 1), end));
        bounded.add(value);
        return List.copyOf(bounded);
    }

    private static Career observeCareer(Career career, String task, boolean working, long day, long observed,
                                        String place) {
        var current = career.current();
        var previous = career.previous();
        if (current != null && task != null && !current.taskId().equals(task)) {
            previous = append(previous, current, MAX_CAREER_TENURES, false);
            current = null;
        }
        if (working) {
            current = current == null ? new WorkTenure(task, day, day, 0, place)
                    : current.observe(day, observed, place);
        }
        return new Career(current, previous);
    }

    private record Live(UUID owner, Observation observation, WorkMode work) {}

    private record Snapshot(int schema, Map<String, Stored> profiles) {
        private Snapshot {
            if (schema != SCHEMA || profiles == null) throw new IllegalArgumentException("Invalid maid life schema");
        }
    }

    private record Stored(Observation lastObserved, Presence lastMeeting,
                          List<WorkMode> recentWorkModes, List<Event> recentEvents, Accumulator facts, Career career, MaidStorageTasks.Journal storage) {
        private static Stored empty() {
            return new Stored(null, null, List.of(), List.of(), new Accumulator(), Career.EMPTY, new MaidStorageTasks.Journal());
        }

        private Stored {
            recentWorkModes = List.copyOf(recentWorkModes);
            recentEvents = List.copyOf(recentEvents);
            if (storage == null) storage = new MaidStorageTasks.Journal();
            if (career == null || facts == null || !facts.hasWorkEvidenceSchema()) career = Career.EMPTY;
            if (facts == null) {
                facts = new Accumulator();
                for (Event event : recentEvents) facts.recordChat(event.kind(), event.at());
            }
        }
    }
}
