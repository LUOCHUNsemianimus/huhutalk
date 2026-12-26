package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.ProfileAlbum.Details;
import com.huhutalk.common.space.ProfileAlbum.Photo;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.core.space.StoredProfile.Entry;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveEventKind;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.archive.ArchiveStore;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.social.LifePostHint;
import com.huhutalk.core.voice.VoiceAssetStore;
import com.huhutalk.core.voice.VoiceAudioInfo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static com.huhutalk.common.space.SpaceModels.*;
import static com.huhutalk.common.space.SpaceSubject.Kind.MAID;
import static com.huhutalk.common.space.SpaceSubject.Kind.PLAYER;

/**
 * Construct and use on the server thread with that server's LevelResource.ROOT.
 * Callers must bind the operator to the authenticated connection or a verified server-side maid.
 * The owner lookup must resolve current ownership from trusted world data. It returns null when
 * ownership is unknown (or maid integration is absent). Private chat posts retain their source owner.
 */
public final class SpaceStore {
    private static <T> List<T> newestFirst(List<T> items) {
        var ordered = new ArrayList<>(items);
        java.util.Collections.reverse(ordered);
        return ordered;
    }

    private static final Gson GSON = new Gson();
    private static final int SCHEMA = 1;
    private static final int MAX_AUTO_COMMENT_ATTEMPTS = 2;
    private static final String VOICE_SCOPE = "space";
    private static final MaidPolicy DEFAULT_MAID_POLICY = new MaidPolicy(MaidVisibility.OWNER_ONLY, 0L);

    private final Thread serverThread = Thread.currentThread();
    private final Path directory;
    private final Path metadata;
    private final ArchiveAssetStore assets;
    private final VoiceAssetStore voiceAssets;
    private final Path chatArchive;
    private final Function<String, UUID> currentMaidOwner;
    private final PlayerInteraction interactions;

    public SpaceStore(Path worldRoot, Function<String, UUID> currentMaidOwner) {
        this(worldRoot, currentMaidOwner,
                new PlayerTextMessageStore(worldRoot)::hasConversation);
    }

    SpaceStore(Path worldRoot, Function<String, UUID> currentMaidOwner, PlayerInteraction interactions) {
        directory = Objects.requireNonNull(worldRoot, "worldRoot").toAbsolutePath().normalize()
                .resolve("huhutalk_space");
        metadata = directory.resolve("space.json");
        assets = new ArchiveAssetStore(directory);
        voiceAssets = new VoiceAssetStore(directory.resolve("voice"));
        chatArchive = worldRoot.resolve(ArchiveStore.WORLD_DIRECTORY);
        this.currentMaidOwner = Objects.requireNonNull(currentMaidOwner, "currentMaidOwner");
        this.interactions = Objects.requireNonNull(interactions, "interactions");
    }

    public Post publishPlayer(UUID operator, UUID requestId, String text, byte[] png) throws IOException {
        return publishPlayer(operator, requestId, PlayerVisibility.PUBLIC, text, png);
    }

    public Post publishPlayer(UUID operator, UUID requestId, PlayerVisibility visibility,
                              String text, byte[] png) throws IOException {
        return publishPlayer(operator, requestId, visibility, text, MediaKind.IMAGE, png);
    }

    Post publishPlayer(UUID operator, UUID requestId, PlayerVisibility visibility,
                       String text, MediaKind kind, byte[] media) throws IOException {
        return publish(SpaceSubject.player(operator), requestId, Objects.requireNonNull(visibility, "visibility"),
                text, kind, singleMedia(media), false, null);
    }

    Post publishPhonePost(UUID operator, UUID requestId, PlayerVisibility visibility,
                          String text, MediaKind kind, byte[] media) throws IOException {
        return publish(SpaceSubject.player(operator), requestId, Objects.requireNonNull(visibility, "visibility"),
                text, kind, singleMedia(media), true, null);
    }

    Post publishPlayerGallery(UUID operator, UUID requestId, PlayerVisibility visibility,
                              String text, List<byte[]> images, boolean fromPhone) throws IOException {
        return publish(SpaceSubject.player(operator), requestId, Objects.requireNonNull(visibility, "visibility"),
                text, MediaKind.IMAGE, images, fromPhone, null);
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders) throws IOException {
        return publishRemindedPost(owner, draft, visibility, text, kind, media, reminders, System::currentTimeMillis);
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock)
            throws IOException {
        return publishRemindedPost(owner, draft, visibility, text, kind, media, reminders, clock, SpaceParticipationSettings.DEFAULT_TIMING);
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                             SpaceParticipationSettings.Timing timing) throws IOException {
        return publishRemindedPost(owner, draft, visibility, text, kind, media, reminders, clock, timing,
                ignored -> {});
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                             SpaceParticipationSettings.Timing timing, Consumer<Post> onCreated) throws IOException {
        return publishRemindedPost(owner, draft, visibility, text, kind, media, reminders, clock, timing,
                onCreated, List::of, SpaceParticipationSettings.DEFAULT_RANDOM_LIKE, () -> {});
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                             SpaceParticipationSettings.Timing timing, Consumer<Post> onCreated,
                             AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike likes,
                             Runnable likesScheduled) throws IOException {
        return publishRemindedPost(owner, draft, visibility, text, kind, media, reminders, clock, timing,
                onCreated, likeTargets, likes, likesScheduled, false);
    }

    Post publishRemindedPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                             MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                             SpaceParticipationSettings.Timing timing, Consumer<Post> onCreated,
                             AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike likes,
                             Runnable likesScheduled, boolean smart) throws IOException {
        return publish(SpaceSubject.player(owner), draft, visibility, text, kind, media, true, null,
                onCreated, null, null, false, reminders, clock, List::of, timing, likeTargets, likes, likesScheduled, smart);
    }

    @FunctionalInterface
    interface AutomaticTargets {
        List<String> select() throws IOException;
    }

    Post publishParticipatingPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                                  MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                                  AutomaticTargets targets) throws IOException {
        return publishParticipatingPost(owner, draft, visibility, text, kind, media, reminders, clock, targets,
                SpaceParticipationSettings.DEFAULT_TIMING);
    }

    Post publishParticipatingPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                                  MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                                  AutomaticTargets targets, SpaceParticipationSettings.Timing timing) throws IOException {
        return publish(SpaceSubject.player(owner), draft, visibility, text, kind, media, false, null,
                ignored -> {}, null, null, false, reminders, clock, targets, timing);
    }

    Post publishParticipatingPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                                  MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                                  AutomaticTargets targets, SpaceParticipationSettings.Timing timing,
                                  AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike)
            throws IOException {
        return publishParticipatingPost(owner, draft, visibility, text, kind, media, reminders, clock,
                targets, timing, likeTargets, randomLike, false, () -> {});
    }

    Post publishParticipatingPost(UUID owner, UUID draft, PlayerVisibility visibility, String text,
                                  MediaKind kind, List<byte[]> media, List<String> reminders, LongSupplier clock,
                                  AutomaticTargets targets, SpaceParticipationSettings.Timing timing,
                                  AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike,
                                  boolean fromPhone, Runnable likesScheduled) throws IOException {
        return publish(SpaceSubject.player(owner), draft, visibility, text, kind, media, fromPhone, null,
                ignored -> {}, null, null, false, reminders, clock, targets, timing, likeTargets, randomLike, likesScheduled);
    }

    record ScheduledLike(UUID owner, UUID postId, String maidId, long dueAtMillis) {}

    List<ScheduledLike> dueRandomLikes(long now) throws IOException {
        var due = new ArrayList<ScheduledLike>();
        for (var stored : load().posts()) {
            if (stored.randomLikeDueTimes().isEmpty()) continue;
            var post = stored.post();
            UUID owner = UUID.fromString(post.author().id());
            stored.randomLikeDueTimes().forEach((maid, time) -> {
                if (now >= time) due.add(new ScheduledLike(owner, post.id(), maid, time));
            });
        }
        return due;
    }

    /** The caller supplies current authorization, including the current random-like switch. */
    boolean completeRandomLike(ScheduledLike plan, long now, boolean authorized) throws IOException {
        return completeRandomLikes(List.of(new LikeSettlement(plan, authorized)), now);
    }

    record LikeSettlement(ScheduledLike plan, boolean authorized) {}

    boolean completeRandomLikes(List<LikeSettlement> settlements, long now) throws IOException {
        if (settlements.isEmpty()) return false;
        var snapshot = load();
        boolean liked = false;
        boolean changed = false;
        for (var settlement : settlements) {
            var plan = settlement.plan();
            var owner = SpaceSubject.player(plan.owner());
            var maid = SpaceSubject.maid(plan.maidId());
            var target = visiblePost(snapshot, owner, plan.postId());
            if (target.isEmpty()) continue;
            var stored = target.get();
            Long due = stored.randomLikeDueTimes().get(maid.id());
            if (!owner.equals(stored.post().author()) || due == null || due != plan.dueAtMillis() || now < due) {
                continue;
            }
            liked |= settlement.authorized() && plan.owner().equals(currentMaidOwner.apply(maid.id()))
                    && new Access(snapshot, maid).canRead(stored) && stored.likes().add(maid);
            stored.randomLikeDueTimes().remove(maid.id());
            changed = true;
        }
        if (changed) save(snapshot);
        return liked;
    }

    private static boolean hasReminderPlan(StoredPost post, String maid) {
        return post.reminders().contains(maid) || post.reminderDueTimes().containsKey(maid);
    }

    boolean hasSmartCommentPlan(UUID owner, UUID postId) throws IOException {
        var author = SpaceSubject.player(owner);
        return visiblePost(load(author), author, postId).filter(post -> author.equals(post.post().author())
                        || post.source() == MaidSource.PRIVATE_CHAT && owner.equals(post.topicOwner()))
                .map(StoredPost::smartCommentPlan)
                .orElse(false);
    }

    boolean isAutomaticReminder(UUID owner, UUID postId, String maid) throws IOException {
        var author = SpaceSubject.player(owner);
        return visiblePost(load(author), author, postId).filter(post -> author.equals(post.post().author()))
                .map(post -> post.reminderDueTimes().containsKey(maid) && !post.reminders().contains(maid))
                .orElse(false);
    }

    record ScheduledReminder(UUID owner, UUID postId, String maidId, long dueAtMillis) {
        boolean isDue(long now) {
            return now >= dueAtMillis;
        }
    }

    List<ScheduledReminder> scheduledReminders() throws IOException {
        var pending = new ArrayList<ScheduledReminder>();
        for (var stored : load().posts()) {
            var post = stored.post();
            if (stored.reminderDueTimes().isEmpty() && stored.reminders().isEmpty()) continue;
            UUID owner = UUID.fromString(post.author().id());
            stored.reminderDueTimes().forEach((maid, due) -> {
                if (reminderOutcome(stored, maid) == ReminderOutcome.PENDING) {
                    pending.add(new ScheduledReminder(owner, post.id(), maid, due));
                }
            });
            for (String maid : stored.reminders()) {
                if (!stored.reminderDueTimes().containsKey(maid) && !stored.reminderOutcomes().containsKey(maid)
                        && !hasComment(stored, new RequestKey(SpaceSubject.maid(maid), maidCommentRequestId(post.id())))) {
                    pending.add(new ScheduledReminder(owner, post.id(), maid, post.createdAtMillis()));
                }
            }
        }
        return pending;
    }

    private static ReminderOutcome reminderOutcome(StoredPost post, String maid) {
        var key = new RequestKey(SpaceSubject.maid(maid), maidCommentRequestId(post.post().id()));
        if (hasComment(post, key)) return ReminderOutcome.REPLIED;
        var pending = hasReminderPlan(post, maid) ? ReminderOutcome.PENDING : ReminderOutcome.FAILED;
        return post.reminderOutcomes().getOrDefault(maid, pending);
    }

    private static long reminderDelayMillis(int index, SpaceParticipationSettings.Timing timing) {
        return 1_000L * (timing.firstSeconds() + (long) timing.intervalSeconds() * index);
    }

    Map<String, ReminderOutcome> reminderOutcomes(UUID owner, UUID postId) throws IOException {
        var author = SpaceSubject.player(owner);
        var stored = visiblePost(load(author), author, postId).filter(post -> author.equals(post.post().author()));
        if (stored.isEmpty()) return Map.of();
        var post = stored.get();
        var outcomes = new LinkedHashMap<String, ReminderOutcome>();
        for (String id : post.reminders()) {
            outcomes.put(id, reminderOutcome(post, id));
        }
        return outcomes;
    }

    record ParticipationOutcomePage(Map<String, ReminderOutcome> outcomes, int nextCursor) {}

    Optional<ParticipationOutcomePage> participationOutcomes(UUID owner, UUID postId, int cursor, int limit)
            throws IOException {
        if (cursor < 0 || limit <= 0) return Optional.empty();
        var author = SpaceSubject.player(owner);
        var stored = visiblePost(load(author), author, postId).filter(post -> author.equals(post.post().author()));
        if (stored.isEmpty()) return Optional.empty();
        var post = stored.get();
        var unique = new java.util.TreeSet<>(post.reminders());
        unique.addAll(post.reminderDueTimes().keySet());
        if (post.smartCommentPlan()) unique.addAll(post.reminderOutcomes().keySet());
        var ids = new ArrayList<>(unique);
        if (cursor > ids.size() || (cursor != 0 && cursor == ids.size())) return Optional.empty();
        int end = cursor + Math.min(limit, ids.size() - cursor);
        var outcomes = new LinkedHashMap<String, ReminderOutcome>();
        for (String maid : ids.subList(cursor, end)) outcomes.put(maid, reminderOutcome(post, maid));
        return Optional.of(new ParticipationOutcomePage(outcomes, end < ids.size() ? end : 0));
    }

    void recordReminderOutcome(UUID owner, UUID postId, String maidId, ReminderOutcome outcome) throws IOException {
        if (outcome == ReminderOutcome.SELECTABLE || outcome == ReminderOutcome.PENDING
                || outcome == ReminderOutcome.REPLIED) throw new IllegalArgumentException("Expected a terminal receipt");
        var author = SpaceSubject.player(owner);
        var snapshot = load(author);
        var target = visiblePost(snapshot, author, postId).filter(stored -> author.equals(stored.post().author())
                && hasReminderPlan(stored, maidId));
        if (target.isPresent() && target.get().reminderOutcomes().putIfAbsent(maidId, outcome) == null) save(snapshot);
    }

    private Optional<StoredPost> reminderPost(Snapshot snapshot, UUID owner, UUID postId, SpaceSubject maid)
            throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var author = SpaceSubject.player(owner);
        return visiblePost(snapshot, maid, postId).filter(post -> author.equals(post.post().author())
                && hasReminderPlan(post, maid.id())
                && !post.reminderOutcomes().containsKey(maid.id()));
    }

    Optional<MaidCommentTarget> reminderTarget(UUID owner, UUID postId, SpaceSubject maid) throws IOException {
        return reminderPost(load(maid), owner, postId, maid).map(stored -> {
            Post post = stored.post();
            String input = post.text();
            if (input.isBlank() && stored.reminders().contains(maid.id()) && !post.images().isEmpty()) {
                input = "The owner shared " + post.images().size()
                        + " image(s) without a caption. Only the image count is known. Do not describe the images.";
            }
            return new MaidCommentTarget(input, hasComment(stored, new RequestKey(maid, maidCommentRequestId(postId))));
        });
    }

    MaidCommentResult finishReminder(UUID owner, UUID postId, SpaceSubject maid, String text) throws IOException {
        var snapshot = load(maid);
        var target = reminderPost(snapshot, owner, postId, maid);
        if (target.isEmpty()) return MaidCommentResult.UNAVAILABLE;
        return addMaidComment(snapshot, target.get(), maid, text, ignored -> {});
    }

    private static List<byte[]> singleMedia(byte[] media) {
        return media == null ? List.of() : List.of(media);
    }

    /** The author is the verified maid operator. */
    public Post publishMaid(SpaceSubject operator, UUID requestId, String text, byte[] png) throws IOException {
        return publishMaid(operator, requestId, MaidSource.LEGACY, text, png);
    }

    public Post publishMaid(SpaceSubject operator, UUID requestId, MaidSource source, String text, byte[] png)
            throws IOException {
        return publishMaid(operator, requestId, source, text, png, ignored -> {});
    }

    Post publishMaid(SpaceSubject operator, UUID requestId, MaidSource source, String text, byte[] png,
                     Consumer<Post> onCreated) throws IOException {
        requireMaid(operator);
        if (source == MaidSource.AUTONOMOUS_GROUP_NOTE) {
            throw new IllegalArgumentException("Autonomous group notes require the dedicated publication path");
        }
        return publish(operator, requestId, null, text, MediaKind.IMAGE, singleMedia(png), false,
                Objects.requireNonNull(source, "source"), onCreated);
    }

    boolean canPublishMaidPhoto(SpaceSubject viewer, SpaceSubject maid, boolean alsoInAlbum) throws IOException {
        requireMaid(maid);
        return canManageProfile(viewer, maid) && (!alsoInAlbum
                || UUID.fromString(viewer.id()).equals(currentProfile(load(viewer), maid).publishingOwner()));
    }

    Optional<Post> publishMaidPhoto(SpaceSubject viewer, SpaceSubject maid, UUID request, String text,
                                    byte[] png, boolean alsoInAlbum) throws IOException {
        if (!canPublishMaidPhoto(viewer, maid, alsoInAlbum)) return Optional.empty();
        return Optional.of(publish(maid, request, null, checkedText(text), MediaKind.IMAGE,
                List.of(Objects.requireNonNull(png)), false, MaidSource.LEGACY, ignored -> {},
                UUID.fromString(viewer.id()), null, alsoInAlbum));
    }

    Optional<Post> publishMaidFromConversation(SpaceSubject maid, UUID owner, UUID request, String text,
                                                PostPhoto source, boolean alsoInAlbum) throws IOException {
        return publishMaidFromConversation(maid, owner, request, text, source, alsoInAlbum, false, ignored -> {});
    }

    Optional<Post> publishMaidFromConversation(SpaceSubject maid, UUID owner, UUID request, String text,
                                               PostPhoto source, boolean alsoInAlbum, boolean smart,
                                               Consumer<Post> onCreated) throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        Snapshot snapshot = load(maid);
        if (alsoInAlbum && (source == null || !owner.equals(currentProfile(snapshot, maid).publishingOwner()))) {
            return Optional.empty();
        }
        byte[] png = null;
        PostPhoto origin = null;
        if (source != null) {
            var image = ownedPostPhoto(snapshot, SpaceSubject.player(owner), maid, source);
            if (image.isEmpty()) return Optional.empty();
            png = readImage(image.get());
            var parent = visiblePost(snapshot, SpaceSubject.player(owner), source.postId()).orElseThrow();
            origin = parent.photoOrigin() == null ? source : parent.photoOrigin();
        }
        if (text.isBlank() && png == null) return Optional.empty();
        return Optional.of(publish(maid, request, null, text, MediaKind.IMAGE, singleMedia(png), false,
                MaidSource.PRIVATE_CHAT, onCreated, owner, origin, alsoInAlbum, List.of(),
                System::currentTimeMillis, List::of, SpaceParticipationSettings.DEFAULT_TIMING, List::of,
                SpaceParticipationSettings.DEFAULT_RANDOM_LIKE, () -> {}, smart));
    }

    Post publishLifeDecision(SpaceSubject maid, UUID owner, UUID batch, String text, byte[] png) throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) throw new IllegalStateException("Maid owner changed");
        return publish(maid, batch, null, text, MediaKind.IMAGE, singleMedia(png), false,
                MaidSource.LIFE_STATUS, ignored -> {}, owner);
    }

    record LifeHistory(List<UUID> ids, List<LifePostHint.Recent> recent) {}

    boolean lifeHistoryCurrent(SpaceSubject maid, UUID owner, Optional<MaidVisibility> visibility,
                               LifeHistory expected, long now) throws IOException {
        requireMaid(maid);
        Snapshot snapshot = load(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))
                || !canManageMaid(SpaceSubject.player(owner), maid)
                || !visibility.equals(Optional.ofNullable(snapshot.maidPolicies().get(maid.id()))
                        .map(MaidPolicy::visibility))) return false;
        var refs = usableLifeRefs(snapshot, maid, owner, now);
        if (refs.size() != expected.ids().size() || refs.size() != expected.recent().size()) return false;
        for (int i = 0; i < refs.size(); i++) {
            if (!refs.get(i).id().equals(expected.ids().get(i))
                    || !refs.get(i).hint().equals(expected.recent().get(i).hint())) return false;
        }
        return true;
    }

    Post publishLifeDecision(SpaceSubject maid, UUID owner, UUID batch, String text, byte[] png,
                             LifePostHint hint, long now) throws IOException {
        requireMaid(maid);
        Objects.requireNonNull(hint, "hint");
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) throw new IllegalStateException("Maid owner changed");
        return publish(maid, batch, null, text, MediaKind.IMAGE, singleMedia(png), false,
                MaidSource.LIFE_STATUS, ignored -> {}, owner, null, false, List.of(),
                System::currentTimeMillis, List::of, SpaceParticipationSettings.DEFAULT_TIMING,
                List::of, SpaceParticipationSettings.DEFAULT_RANDOM_LIKE, () -> {}, false, hint, now);
    }

    LifeHistory lifeHistory(SpaceSubject maid, UUID owner, long now) throws IOException {
        Snapshot snapshot = load(maid);
        var refs = usableLifeRefs(snapshot, maid, owner, now);
        var ids = new ArrayList<UUID>();
        var recent = new ArrayList<LifePostHint.Recent>();
        for (LifeRef ref : refs) {
            long age = now - ref.time();
            ids.add(ref.id());
            recent.add(new LifePostHint.Recent(ref.hint(), age < 1_800_000L ? "just_now"
                    : age < 7_200_000L ? "earlier" : "today"));
        }
        return new LifeHistory(List.copyOf(ids), List.copyOf(recent));
    }

    boolean repeatedLifeText(SpaceSubject maid, UUID owner, String text, long now) throws IOException {
        String trimmed = Objects.requireNonNull(text, "text").trim();
        if (trimmed.isEmpty()) return false;
        Snapshot snapshot = load(maid);
        for (LifeRef ref : usableLifeRefs(snapshot, maid, owner, now)) {
            if (snapshot.posts().get((int) ref.sequence() - 1).post().text().trim().equals(trimmed)) return true;
        }
        return false;
    }

    private List<LifeRef> usableLifeRefs(Snapshot snapshot, SpaceSubject maid, UUID owner, long now) throws IOException {
        requireMaid(maid);
        Objects.requireNonNull(owner, "owner");
        var existing = snapshot.lifeHistory().getOrDefault(maid.id(), List.of());
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) return List.of();
        var valid = lifeRefsForPublish(snapshot, maid, owner, now);
        if (!valid.equals(existing)) {
            if (valid.isEmpty()) snapshot.lifeHistory().remove(maid.id());
            else snapshot.lifeHistory().put(maid.id(), valid);
            save(snapshot);
        }
        return valid;
    }

    Optional<Post> publishAutonomousGroupNote(SpaceSubject maid, UUID owner, UUID eventId,
                                              AutonomousGroupNote template, Consumer<Post> onCreated)
            throws IOException {
        if (maid.kind() != MAID || !owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var key = new RequestKey(maid, eventId);
        var snapshot = load(maid);
        for (StoredPost stored : snapshot.posts()) {
            if (!key.equals(stored.key())) continue;
            if (stored.source() != MaidSource.AUTONOMOUS_GROUP_NOTE
                    || !new Access(snapshot, SpaceSubject.player(owner)).canRead(stored)) return Optional.empty();
            return Optional.of(stored.post());
        }
        return Optional.of(publish(maid, eventId, null, template.body(), MediaKind.IMAGE, List.of(), false,
                MaidSource.AUTONOMOUS_GROUP_NOTE, onCreated, owner));
    }

    Post publishGroupText(SpaceSubject maid, UUID owner, UUID request, String text) throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) throw new IllegalStateException("Maid owner changed");
        return publish(maid, request, null, text, MediaKind.IMAGE, List.of(), false,
                MaidSource.GROUP_CHAT, ignored -> {}, owner);
    }

    /** Its parent must cover the same audience as a new LIFE_STATUS post. */
    Optional<byte[]> reusableLifeImage(SpaceSubject maid, UUID owner, UUID parent, String hash) throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        Snapshot snapshot = load(maid);
        var explicit = snapshot.maidPolicies().get(maid.id());
        for (StoredPost stored : snapshot.posts()) {
            Post post = stored.post();
            if (!parent.equals(post.id()) || !maid.equals(post.author())) continue;
            if ((stored.maidSource() != MaidSource.LIFE_STATUS && stored.maidSource() != MaidSource.AGENT)
                    || (stored.topicOwner() != null && !owner.equals(stored.topicOwner()))
                    || (explicit != null && explicit.visibility() == MaidVisibility.PUBLIC
                            && post.sequence() <= explicit.publicAfter())) return Optional.empty();
            return post.images().stream().filter(image -> !image.sticker() && hash.equals(image.sha256()))
                    .findFirst().map(this::readImage);
        }
        return Optional.empty();
    }

    Optional<ProfileAlbum.View> profile(SpaceSubject viewer, SpaceSubject subject) throws IOException {
        return profile(load(viewer), viewer, subject);
    }

    private Optional<ProfileAlbum.View> profile(Snapshot snapshot, SpaceSubject viewer, SpaceSubject subject)
            throws IOException {
        var access = new Access(snapshot, viewer);
        boolean manageable = canManageProfile(viewer, subject);
        if (!manageable && !profileVisible(snapshot, viewer, subject)) return Optional.empty();
        StoredProfile profile = currentProfile(snapshot, subject);
        List<Photo> photos = new ArrayList<>();
        for (Entry entry : profile.entries()) {
            if (albumVisible(access, profile, entry, manageable)) photos.add(entry.photo());
        }
        Set<UUID> visible = new HashSet<>();
        photos.forEach(photo -> visible.add(photo.id()));
        Details details = profile.details();
        var view = new Details(details.name(), details.signature(),
                details.cover() != null && visible.contains(details.cover()) ? details.cover() : null,
                details.featured().stream().filter(visible::contains).toList());
        return Optional.of(new ProfileAlbum.View(subject, view, photos, manageable,
                manageable && profile.publishingOwner() != null));
    }

    Optional<ProfileAlbum.View> editProfile(SpaceSubject viewer, SpaceSubject subject, Details details)
            throws IOException {
        if (!canManageProfile(viewer, subject)) return Optional.empty();
        Snapshot snapshot = load(viewer);
        StoredProfile profile = currentProfile(snapshot, subject);
        var photos = profile(snapshot, viewer, subject).orElseThrow().photos();
        Set<UUID> available = new HashSet<>();
        photos.forEach(photo -> available.add(photo.id()));
        if ((details.cover() != null && !available.contains(details.cover()))
                || !available.containsAll(details.featured())) {
            throw new IllegalArgumentException("Cover and featured photos must be visible album entries");
        }
        saveProfile(snapshot, profile.withDetails(details));
        return profile(snapshot, viewer, subject);
    }

    Optional<ProfileAlbum.View> setAlbumPublishing(SpaceSubject viewer, SpaceSubject maid, boolean enabled)
            throws IOException {
        requireMaid(maid);
        if (!canManageProfile(viewer, maid)) return Optional.empty();
        Snapshot snapshot = load(viewer);
        saveProfile(snapshot, currentProfile(snapshot, maid).withPublishing(enabled));
        return profile(snapshot, viewer, maid);
    }

    boolean canManageProfile(SpaceSubject viewer, SpaceSubject subject) {
        return viewer.kind() == PLAYER && (subject.kind() == PLAYER ? viewer.equals(subject)
                : canManageMaid(viewer, subject));
    }

    private boolean profileVisible(Snapshot snapshot, SpaceSubject viewer, SpaceSubject subject) {
        if (subject.kind() == PLAYER) {
            return !snapshot.contactPrivacy(UUID.fromString(subject.id()), UUID.fromString(viewer.id())).denyAccess();
        }
        UUID owner = currentMaidOwner.apply(subject.id());
        return owner != null && !snapshot.contactPrivacy(owner, UUID.fromString(viewer.id())).denyAccess()
                && snapshot.policy(subject).visibility() == MaidVisibility.PUBLIC;
    }

    private boolean albumVisible(Access access, StoredProfile profile, Entry entry, boolean manageable)
            throws IOException {
        if (entry.chatMessageId() != null) {
            return manageable && privatePhoto(profile, entry.chatMessageId())
                    .filter(parent -> parent.attachmentRefs().contains(entry.photo().image().sha256())).isPresent();
        }
        if (entry.source() == null) return manageable || profile.subject().kind() == PLAYER;
        return visiblePost(access, entry.source().postId()).isPresent();
    }

    Optional<byte[]> publicMaidAlbumPhoto(SpaceSubject maid, UUID owner, Set<UUID> groupReaders)
            throws IOException {
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var snapshot = load(maid);
        var policy = snapshot.policy(maid);
        var profile = currentProfile(snapshot, maid);
        if (policy.visibility() != MaidVisibility.PUBLIC || !owner.equals(profile.publishingOwner())) {
            return Optional.empty();
        }
        var readers = groupReaders.stream().map(id -> new Access(snapshot, SpaceSubject.player(id))).toList();
        var posts = new HashMap<UUID, StoredPost>();
        for (var post : snapshot.posts()) posts.put(post.post().id(), post);
        for (var entry : newestFirst(profile.entries())) {
            if (entry.source() == null || entry.chatMessageId() != null) continue;
            var source = posts.get(entry.source().postId());
            if (source == null || !source.post().author().equals(maid) || source.photoOrigin() != null
                    || (source.topicOwner() != null && !owner.equals(source.topicOwner()))
                    || source.post().sequence() <= policy.publicAfter()
                    || (source.maidSource() != MaidSource.WORLD_NEWS && source.maidSource() != MaidSource.LEGACY)) {
                continue;
            }
            boolean readable = true;
            for (var reader : readers) {
                if (!profileVisible(snapshot, reader.viewer, maid) || !reader.canRead(source)) {
                    readable = false;
                    break;
                }
            }
            if (readable) return Optional.of(readImage(entry.photo().image()));
        }
        return Optional.empty();
    }

    Optional<byte[]> readAlbumPhoto(SpaceSubject viewer, SpaceSubject subject, UUID id, String hash)
            throws IOException {
        Snapshot snapshot = load(viewer);
        boolean manage = canManageProfile(viewer, subject);
        if (!manage && !profileVisible(snapshot, viewer, subject)) return Optional.empty();
        var access = new Access(snapshot, viewer);
        var profile = currentProfile(snapshot, subject);
        for (Entry entry : profile.entries()) {
            if (entry.photo().id().equals(id) && entry.photo().image().sha256().equals(hash)
                    && albumVisible(access, profile, entry, manage)) {
                var image = entry.photo().image();
                return Optional.of(entry.chatMessageId() == null ? readImage(image)
                        : readImage(new ArchiveAssetStore(chatArchive), image));
            }
        }
        return Optional.empty();
    }

    Optional<ProfileAlbum.View> uploadAlbumPhoto(SpaceSubject viewer, SpaceSubject subject, UUID request, byte[] png)
            throws IOException {
        if (!canManageProfile(viewer, subject)) return Optional.empty();
        ArchiveAssetStore.validatePngBytes(png);
        Snapshot snapshot = load(viewer);
        StoredProfile profile = currentProfile(snapshot, subject);
        Image image = new Image(ArchiveAssetStore.sha256Hex(png), png.length);
        StoredProfile updated = addAlbumEntry(profile, request, image, null, null);
        if (!updated.equals(profile)) {
            assets.store(png);
            saveProfile(snapshot, updated);
        }
        return profile(snapshot, viewer, subject);
    }

    Optional<ProfileAlbum.View> linkAlbumPhoto(SpaceSubject viewer, SpaceSubject subject, UUID request,
                                              PostPhoto source) throws IOException {
        if (!canManageProfile(viewer, subject)) return Optional.empty();
        Snapshot snapshot = load(viewer);
        var original = ownedPostPhoto(snapshot, viewer, subject, source);
        if (original.isEmpty()) return Optional.empty();
        readImage(original.get());
        var profile = currentProfile(snapshot, subject);
        saveProfile(snapshot, addAlbumEntry(profile, request, original.get(), source, null));
        return profile(snapshot, viewer, subject);
    }

    Optional<ProfileAlbum.View> removeAlbumPhoto(SpaceSubject viewer, SpaceSubject subject, UUID id)
            throws IOException {
        if (!canManageProfile(viewer, subject)) return Optional.empty();
        Snapshot snapshot = load(viewer);
        saveProfile(snapshot, currentProfile(snapshot, subject).withoutEntry(id));
        return profile(snapshot, viewer, subject);
    }

    private Optional<Image> ownedPostPhoto(Snapshot snapshot, SpaceSubject viewer, SpaceSubject subject,
                                          PostPhoto source) throws IOException {
        return visiblePost(snapshot, viewer, source.postId()).map(StoredPost::post)
                .filter(post -> post.author().equals(subject)).stream().flatMap(post -> post.images().stream())
                .filter(image -> !image.sticker() && image.sha256().equals(source.hash())).findFirst();
    }

    boolean maidFilePhoto(SpaceSubject maid, UUID owner, UUID request, PostPhoto source) throws IOException {
        Snapshot snapshot = load(maid);
        var profile = currentProfile(snapshot, maid);
        if (!owner.equals(profile.publishingOwner())) return false;
        var original = ownedPostPhoto(snapshot, SpaceSubject.player(owner), maid, source);
        if (original.isEmpty()) return false;
        readImage(original.get());
        var updated = addAlbumEntry(profile, request, original.get(), source, null);
        saveProfile(snapshot, updated);
        return updated.entries().contains(updated.receipts().get(request));
    }

    boolean maidFileChatPhoto(SpaceSubject maid, UUID request, ArchiveTurnContext turn) throws IOException {
        Snapshot snapshot = load(maid);
        var profile = currentProfile(snapshot, maid);
        if (!turn.ownerUuid().equals(profile.publishingOwner()) || !maid.id().equals(turn.maidStableId())
                || turn.source() != ArchiveSource.ONLINE_PHONE_IMAGE) return false;
        var parent = privatePhoto(profile, turn.playerMessageId()).filter(record -> turn.turnId().equals(record.turnId())
                && turn.originWorldId().equals(record.originWorldId()));
        if (parent.isEmpty()) return false;
        String hash = parent.get().attachmentRefs().get(0);
        byte[] png = new ArchiveAssetStore(chatArchive).read(hash);
        ArchiveAssetStore.validatePngBytes(png);
        var updated = addAlbumEntry(profile, request, new Image(hash, png.length), null, turn.playerMessageId());
        saveProfile(snapshot, updated);
        return updated.entries().contains(updated.receipts().get(request));
    }

    private Optional<ArchiveRecord> privatePhoto(StoredProfile profile, String messageId) {
        return new ArchiveStore(chatArchive).findByMessageId(profile.owner(), profile.subject().id(), messageId)
                .filter(record -> record.role() == ArchiveRole.PLAYER
                        && record.source() == ArchiveSource.ONLINE_PHONE_IMAGE
                        && record.event() != null && record.event().kind() == ArchiveEventKind.IMAGE_SENT
                        && !record.attachmentRefs().isEmpty());
    }

    Optional<PostPhoto> latestMaidPhoto(SpaceSubject maid, UUID owner) throws IOException {
        Snapshot snapshot = load(maid);
        if (!canManageProfile(SpaceSubject.player(owner), maid)) return Optional.empty();
        Access access = new Access(snapshot, SpaceSubject.player(owner));
        for (StoredPost stored : newestFirst(snapshot.posts())) {
            if (!stored.post().author().equals(maid) || !access.canRead(stored)) continue;
            for (Image image : stored.post().images()) {
                if (!image.sticker()) return Optional.of(new PostPhoto(stored.post().id(), image.sha256()));
            }
        }
        return Optional.empty();
    }

    private static StoredProfile addAlbumEntry(StoredProfile profile, UUID request, Image image,
                                               PostPhoto source, String chatMessageId) {
        Entry previous = profile.receipts().get(Objects.requireNonNull(request));
        if (previous != null) {
            if (!previous.photo().image().equals(image) || !Objects.equals(previous.source(), source)
                    || !Objects.equals(previous.chatMessageId(), chatMessageId)) {
                throw requestConflict();
            }
            return profile;
        }
        for (Entry entry : profile.entries()) {
            if (entry.photo().image().equals(image) && Objects.equals(entry.source(), source)
                    && Objects.equals(entry.chatMessageId(), chatMessageId)) {
                return profile.withEntry(request, entry);
            }
        }
        if (profile.entries().size() >= ProfileAlbum.MAX_PHOTOS) throw new IllegalStateException("Album is full");
        return profile.withEntry(request, new Entry(new Photo(request, image), source, chatMessageId));
    }

    private StoredProfile currentProfile(Snapshot snapshot, SpaceSubject subject) {
        UUID owner = subject.kind() == MAID ? currentMaidOwner.apply(subject.id()) : null;
        StoredProfile stored = snapshot.profiles().get(profileKey(subject));
        if (stored == null || !Objects.equals(owner, stored.owner())) return StoredProfile.empty(subject, owner);
        return stored;
    }

    private static String profileKey(SpaceSubject subject) {
        return subject.kind().name() + ":" + subject.id();
    }

    private void saveProfile(Snapshot snapshot, StoredProfile profile) throws IOException {
        if (putProfile(snapshot, profile)) save(snapshot);
    }

    private static boolean putProfile(Snapshot snapshot, StoredProfile profile) {
        return !profile.equals(snapshot.profiles().put(profileKey(profile.subject()), profile));
    }

    PrivacySettings privacySettings(UUID player) throws IOException {
        return load(SpaceSubject.player(player)).settings(player);
    }

    SettingsChange updatePrivacySettings(UUID player, UnaryOperator<PrivacySettings> update)
            throws IOException {
        Snapshot snapshot = load(SpaceSubject.player(player));
        PrivacySettings previous = snapshot.settings(player);
        PrivacySettings next = Objects.requireNonNull(update.apply(previous), "settings");
        if (!next.equals(previous)) {
            if (next.equals(PrivacySettings.DEFAULT)) snapshot.settings().remove(player);
            else snapshot.settings().put(player, next);
            save(snapshot);
        }
        return new SettingsChange(previous, next);
    }

    record SettingsChange(PrivacySettings previous, PrivacySettings saved) {}

    ContactPrivacy contactPrivacy(UUID owner, UUID contact) throws IOException {
        return load(SpaceSubject.player(owner)).contactPrivacy(owner, contact);
    }

    public static boolean allowsPrivateGroupAudience(net.minecraft.server.MinecraftServer server,
                                                     UUID owner, UUID listener, boolean friendsOnly) throws IOException {
        if (owner.equals(listener)) return true;
        var root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
        return new SpaceStore(root, maid -> null).allowsPrivateGroupAudience(owner, listener, friendsOnly);
    }

    boolean allowsPrivateGroupAudience(UUID owner, UUID listener, boolean friendsOnly) throws IOException {
        return listener != null && !contactPrivacy(owner, listener).denyAccess()
                && (!friendsOnly || interactions.exists(owner, listener));
    }

    ContactPrivacy setContactPrivacy(UUID owner, UUID contact, ContactPrivacy rules) throws IOException {
        if (owner.equals(contact)) throw new IllegalArgumentException("A player cannot restrict their own space");
        Snapshot snapshot = load(SpaceSubject.player(owner));
        ContactPrivacy previous = snapshot.contactPrivacy(owner, contact);
        if (previous.equals(rules)) return previous;
        var contacts = snapshot.contactRules().computeIfAbsent(owner, ignored -> new HashMap<>());
        if (rules.equals(ContactPrivacy.DEFAULT)) contacts.remove(contact);
        else contacts.put(contact, rules);
        if (contacts.isEmpty()) snapshot.contactRules().remove(owner);
        save(snapshot);
        return previous;
    }

    public Optional<MaidVisibility> maidVisibility(SpaceSubject operator, SpaceSubject maid) throws IOException {
        requireMaid(maid);
        Snapshot snapshot = load(operator);
        return canManageMaid(operator, maid) ? Optional.of(snapshot.policy(maid).visibility()) : Optional.empty();
    }

    Optional<MaidVisibility> explicitMaidVisibility(SpaceSubject operator, SpaceSubject maid) throws IOException {
        requireMaid(maid);
        Snapshot snapshot = load(operator);
        return canManageMaid(operator, maid) ? Optional.ofNullable(snapshot.maidPolicies().get(maid.id()))
                .map(MaidPolicy::visibility) : Optional.empty();
    }

    Map<SpaceSubject, Optional<MaidVisibility>> explicitMaidVisibilities(SpaceSubject operator,
                                                                          List<SpaceSubject> maids) throws IOException {
        Snapshot snapshot = load(operator);
        var result = new LinkedHashMap<SpaceSubject, Optional<MaidVisibility>>();
        for (var maid : maids) {
            requireMaid(maid);
            if (canManageMaid(operator, maid)) result.put(maid,
                    Optional.ofNullable(snapshot.maidPolicies().get(maid.id())).map(MaidPolicy::visibility));
        }
        return Map.copyOf(result);
    }

    /** Returns false when the operator cannot manage the space. Successful changes are persisted in call order. */
    public boolean setMaidVisibility(SpaceSubject operator, SpaceSubject maid, MaidVisibilityChange change)
            throws IOException {
        requireMaid(maid);
        Objects.requireNonNull(change, "change");
        Snapshot snapshot = load(operator);
        if (!canManageMaid(operator, maid)) return false;
        MaidPolicy previous = snapshot.policy(maid);
        MaidPolicy updated = switch (change) {
            case OWNER_ONLY -> DEFAULT_MAID_POLICY;
            case PUBLIC_NEW_POSTS -> previous.visibility() == MaidVisibility.PUBLIC ? previous
                    : new MaidPolicy(MaidVisibility.PUBLIC, (long) snapshot.posts().size());
            case PUBLIC_INCLUDE_HISTORY -> new MaidPolicy(MaidVisibility.PUBLIC, 0L);
        };
        if (!updated.equals(snapshot.maidPolicies().get(maid.id()))) {
            snapshot.maidPolicies().put(maid.id(), updated);
            snapshot.lifeHistory().remove(maid.id());
            save(snapshot);
        }
        return true;
    }

    /** Newest first. Pass zero for the first page and then the previous page's nextCursor. */
    public Page<PostView> feed(SpaceSubject viewer, long beforeSequence, int limit) throws IOException {
        return posts(viewer, null, beforeSequence, limit);
    }

    /** Newest first, filtered to one author before applying the page size. */
    public Page<PostView> authorSpace(SpaceSubject viewer, SpaceSubject author, long beforeSequence, int limit)
            throws IOException {
        return posts(viewer, Objects.requireNonNull(author, "author"), beforeSequence, limit);
    }

    public Optional<PostView> detail(SpaceSubject viewer, UUID postId) throws IOException {
        return visiblePost(load(viewer), viewer, postId).map(stored -> stored.view(viewer));
    }

    public Optional<Page<Liker>> likers(SpaceSubject viewer, UUID postId, int cursor) throws IOException {
        if (cursor < 0 || cursor % LIKER_PAGE_SIZE != 0) return Optional.empty();
        return visiblePost(load(viewer), viewer, postId).flatMap(stored -> {
            int size = stored.likes().size();
            if (cursor != 0 && cursor >= size) return Optional.empty();
            var entries = stored.orderedLikes().skip(cursor).limit(LIKER_PAGE_SIZE)
                    .map(subject -> new Liker(subject, "")).toList();
            long end = (long) cursor + entries.size();
            return Optional.of(new Page<>(entries, end < size ? end : 0));
        });
    }

    /** A forward does not grant access. Both principals must already be able to read the same post. */
    public Optional<Post> forwardablePost(SpaceSubject sender, SpaceSubject recipient, UUID postId) throws IOException {
        Snapshot snapshot = load(sender);
        var post = visiblePost(snapshot, sender, postId);
        if (post.isEmpty() || !new Access(snapshot, recipient).canRead(post.get())) return Optional.empty();
        return post.map(StoredPost::post);
    }

    /** The post must be visible now and reference the requested hash. */
    public Optional<byte[]> readImage(SpaceSubject viewer, UUID postId, String expectedHash) throws IOException {
        Objects.requireNonNull(expectedHash, "expectedHash");
        return visiblePost(load(viewer), viewer, postId)
                .flatMap(stored -> stored.post().images().stream()
                        .filter(image -> image.sha256().equals(expectedHash)).findFirst())
                .map(this::readImage);
    }

    Optional<byte[]> readVoice(SpaceSubject viewer, UUID postId, String expectedHash) throws IOException {
        Objects.requireNonNull(expectedHash, "expectedHash");
        return visiblePost(load(viewer), viewer, postId).map(StoredPost::post)
                .filter(post -> post.voice() != null && expectedHash.equals(post.voice().sha256()))
                .map(this::readVoice);
    }

    private byte[] readVoice(Post post) {
        var asset = voiceAssets.read(UUID.fromString(post.author().id()), VOICE_SCOPE, post.id().toString());
        byte[] bytes = asset.audio();
        if (!post.voice().sha256().equals(asset.message().contentHash())
                || bytes.length != post.voice().byteSize()
                || VoiceAudioInfo.parseWav(bytes).durationMillis() != post.voice().durationMillis()) {
            throw new ArchiveException(ArchiveException.Code.CORRUPT, "Space voice reference mismatch");
        }
        return bytes;
    }

    public Optional<PostView> setLiked(SpaceSubject operator, UUID postId, boolean liked) throws IOException {
        Snapshot snapshot = load(operator);
        Optional<StoredPost> result = visiblePost(snapshot, operator, postId);
        if (result.isEmpty()) return Optional.empty();
        StoredPost stored = result.get();
        boolean changed = liked ? stored.likes().add(operator) : stored.likes().remove(operator);
        if (changed) save(snapshot);
        return Optional.of(stored.view(operator));
    }

    public Optional<Comment> addComment(SpaceSubject operator, UUID postId, UUID requestId, String text)
            throws IOException {
        return addComment(operator, postId, requestId, text, null);
    }

    public Optional<Comment> addComment(SpaceSubject operator, UUID postId, UUID requestId, String text,
                                        UUID targetId) throws IOException {
        return writeComment(operator, postId, requestId, text, targetId).map(CommentWrite::comment);
    }

    Optional<CommentWrite> writeComment(SpaceSubject operator, UUID postId, UUID requestId, String text,
                                        UUID targetId) throws IOException {
        Snapshot snapshot = load(operator);
        Optional<StoredPost> result = visiblePost(snapshot, operator, postId);
        if (result.isEmpty()) return Optional.empty();
        StoredPost stored = result.get();
        ReplyTarget target = null;
        if (targetId != null) {
            var parent = stored.comments().stream().map(StoredComment::comment)
                    .filter(comment -> targetId.equals(comment.id())).findFirst();
            if (parent.isEmpty()) return Optional.empty();
            target = new ReplyTarget(targetId, parent.get().author());
        }
        return Optional.of(addComment(snapshot, stored, operator, requestId, text, target));
    }

    private CommentWrite addComment(Snapshot snapshot, StoredPost stored, SpaceSubject operator, UUID requestId,
                               String text, ReplyTarget target) throws IOException {
        RequestKey key = new RequestKey(operator, requestId);
        String body = checkedText(text);
        for (StoredPost candidate : snapshot.posts()) {
            if (key.equals(candidate.key())) throw requestConflict();
            for (StoredComment old : candidate.comments()) {
                if (key.equals(old.key())) {
                    if (candidate != stored || !old.comment().text().equals(body)
                            || !Objects.equals(old.comment().replyTo(), target)) throw requestConflict();
                    return new CommentWrite(old.comment(), false);
                }
            }
        }
        Comment comment = new Comment(UUID.randomUUID(), stored.comments().size() + 1L, operator,
                System.currentTimeMillis(), body, target);
        stored.comments().add(new StoredComment(requestId, comment));
        if (operator.kind() == MAID && stored.post().author().kind() == PLAYER) {
            UUID owner = currentMaidOwner.apply(operator.id());
            if (owner != null && SpaceSubject.player(owner).equals(stored.post().author())) {
                stored.likes().add(operator);
            }
        }
        save(snapshot);
        return new CommentWrite(comment, true);
    }

    record CommentWrite(Comment comment, boolean created) {}

    List<Post> sharedMaidPosts(UUID ownerId, SpaceSubject maid, String excerpt, boolean ownerOnly, int limit)
            throws IOException {
        checkPage(0, limit);
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return List.of();
        var snapshot = load(maid);
        var owner = SpaceSubject.player(ownerId);
        var playerAccess = new Access(snapshot, owner);
        var maidAccess = new Access(snapshot, maid);
        List<Post> matches = new ArrayList<>();
        for (var stored : newestFirst(snapshot.posts())) {
            var post = stored.post();
            if ((!ownerOnly || owner.equals(post.author())) && post.text().contains(excerpt)
                    && playerAccess.canRead(stored) && maidAccess.canRead(stored)) {
                matches.add(post);
                if (matches.size() == limit) break;
            }
        }
        return List.copyOf(matches);
    }

    Optional<MaidCommentTarget> requestedMaidCommentTarget(UUID ownerId, SpaceSubject maid, UUID postId)
            throws IOException {
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var stored = sharedPost(load(maid), ownerId, maid, postId);
        if (stored == null || stored.post().text().isBlank()) return Optional.empty();
        return Optional.of(new MaidCommentTarget(stored.post().text(),
                hasComment(stored, new RequestKey(maid, maidCommentRequestId(postId)))));
    }

    MaidCommentResult addRequestedMaidComment(UUID ownerId, SpaceSubject maid, UUID postId, String text,
                                               Consumer<Comment> created) throws IOException {
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return MaidCommentResult.UNAVAILABLE;
        var snapshot = load(maid);
        var stored = sharedPost(snapshot, ownerId, maid, postId);
        if (stored == null || stored.post().text().isBlank()) return MaidCommentResult.UNAVAILABLE;
        return addMaidComment(snapshot, stored, maid, text, created);
    }

    Optional<MaidCommentTarget> maidCommentTarget(SpaceSubject maid, UUID postId) throws IOException {
        requireMaid(maid);
        UUID requestId = maidCommentRequestId(postId);
        RequestKey key = new RequestKey(maid, requestId);
        return maidCommentPost(load(maid), maid, postId)
                .map(stored -> new MaidCommentTarget(stored.post().text(), hasComment(stored, key)));
    }

    MaidCommentResult addMaidComment(SpaceSubject maid, UUID postId, String text) throws IOException {
        return addMaidComment(maid, postId, text, ignored -> {});
    }

    MaidCommentResult addMaidComment(SpaceSubject maid, UUID postId, String text, Consumer<Comment> created)
            throws IOException {
        requireMaid(maid);
        Snapshot snapshot = load(maid);
        var target = maidCommentPost(snapshot, maid, postId);
        if (target.isEmpty()) return MaidCommentResult.UNAVAILABLE;
        return addMaidComment(snapshot, target.get(), maid, text, created);
    }

    private MaidCommentResult addMaidComment(Snapshot snapshot, StoredPost stored, SpaceSubject maid, String text,
                                             Consumer<Comment> created) throws IOException {
        UUID requestId = maidCommentRequestId(stored.post().id());
        if (hasComment(stored, new RequestKey(maid, requestId))) return MaidCommentResult.ALREADY_PUBLISHED;
        created.accept(addComment(snapshot, stored, maid, requestId, text, null).comment());
        return MaidCommentResult.PUBLISHED;
    }

    static boolean isAutomaticCommentPost(Post post) {
        return post.author().kind() == PLAYER && post.playerVisibility() == PlayerVisibility.PUBLIC
                && !post.text().isBlank();
    }

    /** The server supplies loaded, eligible candidates in stable order. A retry keeps the original maid. */
    Optional<AutomaticCommentClaim> claimAutomaticComment(UUID ownerId, UUID postId, List<SpaceSubject> candidates)
            throws IOException {
        return claimAutomaticComment(ownerId, postId, candidates, claim -> true);
    }

    Optional<AutomaticCommentClaim> claimAutomaticComment(UUID ownerId, UUID postId, List<SpaceSubject> candidates,
                                                           java.util.function.Predicate<AutomaticCommentClaim> ready)
            throws IOException {
        SpaceSubject owner = SpaceSubject.player(ownerId);
        Snapshot snapshot = load(owner);
        var target = visiblePost(snapshot, owner, postId).filter(stored -> isAutomaticCommentPost(stored.post())
                && stored.post().author().equals(owner) && stored.automaticComment() != null);
        if (target.isEmpty()) return Optional.empty();
        StoredPost stored = target.get();
        AutomaticComment state = stored.automaticComment();
        if (state.attempts() >= MAX_AUTO_COMMENT_ATTEMPTS) {
            HuhuTalk.LOGGER.debug("Automatic space comment {}: attempt_limit", postId);
            return Optional.empty();
        }
        if (state.finished()) return Optional.empty();
        if (hasUnremindedMaidComment(stored)) {
            stored.withAutomaticComment(snapshot, new AutomaticComment(state.maidId(), state.attempts(), true, false));
            save(snapshot);
            return Optional.empty();
        }
        var eligible = new ArrayList<AutomaticCommentClaim>();
        for (SpaceSubject maid : candidates) {
            if (stored.reminders().contains(maid.id())) continue;
            if (state.maidId() != null && state.skipped() == state.maidId().equals(maid.id())) continue;
            if (maid.kind() != MAID || !ownerId.equals(currentMaidOwner.apply(maid.id()))) continue;
            if (new Access(snapshot, maid).canRead(stored)) {
                eligible.add(new AutomaticCommentClaim(postId, maid, state.attempts() + 1, stored.post().text()));
            }
        }
        if (eligible.isEmpty()) {
            HuhuTalk.LOGGER.debug("Automatic space comment {}: candidates_exhausted", postId);
            if (state.skipped()) {
                stored.withAutomaticComment(snapshot, new AutomaticComment(state.maidId(), state.attempts(), true, true));
                save(snapshot);
            }
            return Optional.empty();
        }
        var candidate = eligible.stream().filter(ready).findFirst();
        if (candidate.isEmpty()) {
            HuhuTalk.LOGGER.debug("Automatic space comment {}: admission_denied", postId);
            return Optional.empty();
        }
        var claim = candidate.get();
        stored.withAutomaticComment(snapshot, new AutomaticComment(claim.maid().id(), claim.attempt(), false, false));
        save(snapshot);
        return candidate;
    }

    boolean finishAutomaticComment(UUID ownerId, UUID postId, AutomaticCommentClaim claim, Optional<String> comment)
            throws IOException {
        return settleAutomaticComment(ownerId, postId, claim, comment) == AutomaticCommentResult.PUBLISHED;
    }

    AutomaticCommentResult settleAutomaticComment(UUID ownerId, UUID postId, AutomaticCommentClaim claim,
                                                   Optional<String> comment) throws IOException {
        SpaceSubject maid = claim.maid();
        if (!postId.equals(claim.postId()) || !ownerId.equals(currentMaidOwner.apply(maid.id()))) {
            return AutomaticCommentResult.UNAVAILABLE;
        }
        Snapshot snapshot = load(maid);
        var target = maidCommentPost(snapshot, maid, postId).filter(stored -> isAutomaticCommentPost(stored.post())
                && stored.post().author().equals(SpaceSubject.player(ownerId))
                && new AutomaticComment(maid.id(), claim.attempt(), false, false).equals(stored.automaticComment()));
        if (target.isEmpty()) return AutomaticCommentResult.UNAVAILABLE;
        boolean alreadyPublished = hasUnremindedMaidComment(target.get());
        boolean skipped = comment.isEmpty() && !alreadyPublished;
        StoredPost updated = target.get().withAutomaticComment(snapshot,
                new AutomaticComment(maid.id(), claim.attempt(),
                        !skipped || claim.attempt() >= MAX_AUTO_COMMENT_ATTEMPTS, skipped));
        // Commit the receipt and the idempotent comment in the same snapshot.
        if (!alreadyPublished && comment.isPresent() && addMaidComment(snapshot, updated, maid, comment.get(), ignored -> {}) == MaidCommentResult.PUBLISHED) {
            return AutomaticCommentResult.PUBLISHED;
        }
        save(snapshot);
        return skipped ? AutomaticCommentResult.SILENT : AutomaticCommentResult.ALREADY_PUBLISHED;
    }

    enum AutomaticCommentResult { PUBLISHED, SILENT, ALREADY_PUBLISHED, UNAVAILABLE }

    record AutomaticCommentClaim(UUID postId, SpaceSubject maid, int attempt, String text) {}

    record SmartThread(Post post, List<Comment> comments, boolean alreadyCommented) {}

    Optional<SmartThread> smartThread(UUID owner, SpaceSubject maid, UUID postId, UUID trigger) throws IOException {
        return smartThread(owner, maid, postId, trigger, Set.of());
    }

    Optional<SmartThread> smartThread(UUID owner, SpaceSubject maid, UUID postId, UUID trigger,
                                      Set<UUID> retainedRows) throws IOException {
        if (maid.kind() != MAID || !owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        return smartThread(load(maid), owner, maid, postId, trigger, retainedRows, true, trigger == null);
    }

    Optional<UUID> smartOwner(UUID postId, SpaceSubject viewer) throws IOException {
        return visiblePost(load(viewer), viewer, postId).map(stored -> {
            SpaceSubject author = stored.post().author();
            return author.kind() == PLAYER ? UUID.fromString(author.id()) : currentMaidOwner.apply(author.id());
        });
    }

    Optional<SmartThread> smartThread(UUID owner, SpaceSubject maid, UUID postId, UUID trigger,
                                      boolean newTopLevel) throws IOException {
        return smartThread(load(maid), owner, maid, postId, trigger, Set.of(), false, newTopLevel);
    }

    Map<SpaceSubject, SmartThread> smartThreads(UUID owner, List<SpaceSubject> maids, UUID postId, UUID trigger,
                                                boolean newTopLevel) throws IOException {
        var snapshot = load(SpaceSubject.player(owner));
        var result = new LinkedHashMap<SpaceSubject, SmartThread>();
        for (var maid : maids) {
            smartThread(snapshot, owner, maid, postId, trigger, Set.of(), false, newTopLevel)
                    .ifPresent(thread -> result.put(maid, thread));
        }
        return Map.copyOf(result);
    }

    private Optional<SmartThread> smartThread(Snapshot snapshot, UUID owner, SpaceSubject maid, UUID postId,
                                              UUID trigger, Set<UUID> retainedRows, boolean legacyPlan,
                                              boolean newTopLevel) throws IOException {
        if (maid.kind() != MAID || !owner.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var stored = visiblePost(snapshot, maid, postId).orElse(null);
        if (stored == null || !new Access(snapshot, SpaceSubject.player(owner)).canRead(stored)
                || !interactionAllowed(snapshot, owner, stored.post().author())) return Optional.empty();
        Post post = stored.post();
        if (newTopLevel && hasReminderPlan(stored, maid.id())) return Optional.empty();
        if (legacyPlan && trigger == null && (maid.equals(post.author())
                || (post.author().kind() == PLAYER
                    ? !stored.smartCommentPlan() || !post.author().equals(SpaceSubject.player(owner))
                        || post.playerVisibility() != PlayerVisibility.PUBLIC
                    : stored.maidSource() == MaidSource.AUTONOMOUS_GROUP_NOTE))) {
            return Optional.empty();
        }
        if (post.text().isBlank() && post.images().isEmpty()) return Optional.empty();
        if (trigger != null && !smartReferenceAllowed(snapshot, stored, owner, findComment(stored, trigger))) {
            return Optional.empty();
        }
        List<Comment> recent = new ArrayList<>();
        int start = Math.max(0, stored.comments().size() - 12);
        for (int index = 0; index < stored.comments().size(); index++) {
            Comment comment = stored.comments().get(index).comment();
            if ((index >= start || comment.id().equals(trigger) || retainedRows.contains(comment.id()))
                    && smartReferenceAllowed(snapshot, stored, owner, comment)) {
                recent.add(comment);
            }
        }
        return Optional.of(new SmartThread(post, List.copyOf(recent), maid.equals(post.author())
                || hasComment(stored, new RequestKey(maid, maidCommentRequestId(postId)))));
    }

    private boolean smartReferenceAllowed(Snapshot snapshot, StoredPost stored, UUID owner, Comment comment)
            throws IOException {
        return comment != null && new Access(snapshot, comment.author()).canRead(stored)
                && interactionAllowed(snapshot, owner, comment.author());
    }

    boolean claimSmartOpportunity(UUID owner, SpaceSubject maid, UUID postId, UUID trigger) throws IOException {
        if (smartThread(owner, maid, postId, trigger).isEmpty()) return false;
        var snapshot = load(maid);
        var stored = visiblePost(snapshot, maid, postId).orElseThrow();
        UUID key = trigger == null ? postId : trigger;
        if (!stored.smartOpportunities().add(key)) return false;
        save(snapshot);
        return true;
    }

    void recordSmartOutcome(UUID owner, SpaceSubject maid, UUID postId, ReminderOutcome outcome) throws IOException {
        var author = SpaceSubject.player(owner);
        var snapshot = load(author);
        var target = visiblePost(snapshot, author, postId)
                .filter(stored -> author.equals(stored.post().author()) && stored.smartCommentPlan()
                        && stored.smartOpportunities().contains(postId) && !hasReminderPlan(stored, maid.id()));
        if (target.isPresent() && target.get().reminderOutcomes().putIfAbsent(maid.id(), outcome) == null) save(snapshot);
    }

    Optional<Comment> writeSmartComment(UUID owner, SpaceSubject maid, UUID postId, UUID trigger,
                                        SpaceInteractionDecision decision) throws IOException {
        return writeSmartComment(owner, maid, postId, trigger, decision, trigger == null ? postId : trigger);
    }

    Optional<Comment> writeSmartComment(UUID owner, SpaceSubject maid, UUID postId, UUID trigger,
                                        SpaceInteractionDecision decision, UUID opportunityKey) throws IOException {
        var thread = smartThread(owner, maid, postId, trigger);
        if (decision.text() == null || thread.isEmpty()) return Optional.empty();
        var snapshot = load(maid);
        var stored = visiblePost(snapshot, maid, postId).orElseThrow();
        if (!stored.smartOpportunities().contains(opportunityKey)) return Optional.empty();
        if (decision.replyTo() != null) {
            var parent = findComment(stored, decision.replyTo());
            if (!smartReferenceAllowed(snapshot, stored, owner, parent)) return Optional.empty();
            var target = replyTarget(stored, parent, maid);
            if (target.isEmpty() || target.get().alreadyReplied()) return Optional.empty();
            return Optional.of(writeMaidReply(snapshot, stored, parent, maid, decision.text()));
        }
        if (thread.get().alreadyCommented()) return Optional.empty();
        var written = new ArrayList<Comment>(1);
        addMaidComment(snapshot, stored, maid, decision.text(), written::add);
        return written.stream().findFirst();
    }

    Optional<SpaceSubject> automaticReplyRecipient(UUID postId, Comment incoming) throws IOException {
        return visiblePost(load(incoming.author()), incoming.author(), postId)
                .filter(stored -> incoming.equals(findComment(stored, incoming.id())))
                .map(stored -> addressedMaid(stored.post(), incoming));
    }

    private static SpaceSubject addressedMaid(Post post, Comment incoming) {
        SpaceSubject recipient = incoming.replyTo() == null ? post.author() : incoming.replyTo().author();
        return recipient.kind() == MAID && !recipient.equals(incoming.author()) ? recipient : null;
    }

    Optional<MaidReplyTarget> automaticReplyTarget(UUID ownerId, UUID postId, UUID replyId, SpaceSubject maid)
            throws IOException {
        var snapshot = load(maid);
        return automaticReplyTarget(snapshot, ownerId, postId, replyId, maid);
    }

    private Optional<MaidReplyTarget> automaticReplyTarget(Snapshot snapshot, UUID ownerId, UUID postId, UUID replyId,
                                                         SpaceSubject maid) throws IOException {
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return Optional.empty();
        var stored = visiblePost(snapshot, maid, postId).orElse(null);
        if (stored == null) return Optional.empty();
        var incoming = findComment(stored, replyId);
        return incoming != null && maid.equals(addressedMaid(stored.post(), incoming))
                && new Access(snapshot, incoming.author()).canRead(stored)
                && interactionAllowed(snapshot, ownerId, incoming.author(), stored.post().author())
                ? replyTarget(stored, incoming, maid).filter(target -> !target.alreadyReplied())
                : Optional.empty();
    }

    private boolean interactionAllowed(Snapshot snapshot, UUID owner, SpaceSubject... subjects) throws IOException {
        for (SpaceSubject subject : subjects) {
            UUID peer = new Access(snapshot, subject).principal(subject);
            if (peer == null || snapshot.contactPrivacy(owner, peer).denyAccess()
                    || snapshot.contactPrivacy(peer, owner).denyAccess()) return false;
        }
        return true;
    }

    boolean finishAutomaticReply(UUID ownerId, UUID postId, UUID replyId, SpaceSubject maid, String text)
            throws IOException {
        var snapshot = load(maid);
        var target = automaticReplyTarget(snapshot, ownerId, postId, replyId, maid);
        if (target.isEmpty()) return false;
        var stored = visiblePost(snapshot, maid, postId).orElseThrow();
        writeMaidReply(snapshot, stored, target.get().incoming(), maid, text);
        return true;
    }

    /** At most two candidates are needed to distinguish a unique target from ambiguity. */
    List<MaidReplyTarget> findSharedReplies(UUID ownerId, SpaceSubject maid, UUID postId, String quote)
            throws IOException {
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return List.of();
        var snapshot = load(maid);
        var playerAccess = new Access(snapshot, SpaceSubject.player(ownerId));
        var maidAccess = new Access(snapshot, maid);
        List<MaidReplyTarget> matches = new ArrayList<>(2);
        for (StoredPost stored : snapshot.posts()) {
            if ((postId != null && !stored.post().id().equals(postId))
                    || !maidAccess.canRead(stored) || !playerAccess.canRead(stored)) continue;
            for (StoredComment saved : stored.comments()) {
                Comment comment = saved.comment();
                if (!comment.id().toString().equalsIgnoreCase(quote)
                        && (!comment.text().contains(quote)
                        || (quote.isEmpty() && !maid.equals(addressedMaid(stored.post(), comment))))) continue;
                replyTarget(stored, comment, maid).ifPresent(matches::add);
                if (matches.size() == 2) return List.copyOf(matches);
            }
        }
        return List.copyOf(matches);
    }

    MaidCommentResult addRequestedMaidReply(UUID ownerId, SpaceSubject maid, UUID postId, UUID commentId,
                                          String text, Consumer<Comment> created) throws IOException {
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return MaidCommentResult.UNAVAILABLE;
        var snapshot = load(maid);
        var stored = sharedPost(snapshot, ownerId, maid, postId);
        if (stored == null) return MaidCommentResult.UNAVAILABLE;
        var incoming = findComment(stored, commentId);
        var target = incoming == null ? Optional.<MaidReplyTarget>empty() : replyTarget(stored, incoming, maid);
        if (target.isEmpty()) return MaidCommentResult.UNAVAILABLE;
        if (target.get().alreadyReplied()) return MaidCommentResult.ALREADY_PUBLISHED;
        created.accept(writeMaidReply(snapshot, stored, incoming, maid, text));
        return MaidCommentResult.PUBLISHED;
    }

    private StoredPost sharedPost(Snapshot snapshot, UUID ownerId, SpaceSubject maid, UUID postId) throws IOException {
        var stored = visiblePost(snapshot, maid, postId).orElse(null);
        return stored != null && new Access(snapshot, SpaceSubject.player(ownerId)).canRead(stored) ? stored : null;
    }

    private static Optional<MaidReplyTarget> replyTarget(StoredPost stored, Comment incoming, SpaceSubject maid) {
        if (maid.equals(incoming.author())) return Optional.empty();
        var parent = incoming.replyTo() == null ? null : findComment(stored, incoming.replyTo().id());
        if (incoming.replyTo() != null && (parent == null || !parent.author().equals(incoming.replyTo().author()))) {
            return Optional.empty();
        }
        var target = new ReplyTarget(incoming.id(), incoming.author());
        boolean alreadyReplied = stored.comments().stream().map(StoredComment::comment)
                .anyMatch(comment -> maid.equals(comment.author()) && target.equals(comment.replyTo()));
        return Optional.of(new MaidReplyTarget(stored.post(), incoming, parent, alreadyReplied));
    }

    private static Comment findComment(StoredPost stored, UUID id) {
        return stored.comments().stream().map(StoredComment::comment)
                .filter(comment -> id.equals(comment.id())).findFirst().orElse(null);
    }

    private Comment writeMaidReply(Snapshot snapshot, StoredPost stored, Comment incoming, SpaceSubject maid,
                                   String text) throws IOException {
        return addComment(snapshot, stored, maid, incoming.id(), text,
                new ReplyTarget(incoming.id(), incoming.author())).comment();
    }

    public record MaidReplyTarget(Post post, Comment incoming, Comment parent, boolean alreadyReplied) {}

    private Optional<StoredPost> maidCommentPost(Snapshot snapshot, SpaceSubject maid, UUID postId) throws IOException {
        return visiblePost(snapshot, maid, postId).filter(stored -> !stored.post().text().isBlank());
    }

    private static boolean hasUnremindedMaidComment(StoredPost stored) {
        UUID requestId = maidCommentRequestId(stored.post().id());
        return stored.comments().stream().anyMatch(comment -> comment.comment().author().kind() == MAID
                && !stored.reminders().contains(comment.comment().author().id())
                && requestId.equals(comment.requestId()));
    }

    private static boolean hasComment(StoredPost stored, RequestKey key) {
        return stored.comments().stream().anyMatch(comment -> key.equals(comment.key()));
    }

    // The request namespace is already scoped by SpaceSubject in the saved store.
    private static UUID maidCommentRequestId(UUID postId) {
        return UUID.nameUUIDFromBytes(("huhutalk:maid_space_comment:" + postId).getBytes(StandardCharsets.UTF_8));
    }

    public record MaidCommentTarget(String text, boolean alreadyCommented) {}

    public enum MaidCommentResult { PUBLISHED, ALREADY_PUBLISHED, UNAVAILABLE }

    /** Oldest first. An empty Optional represents an inaccessible or unknown post. */
    public Optional<Page<Comment>> comments(SpaceSubject viewer, UUID postId, long afterSequence, int limit)
            throws IOException {
        checkPage(afterSequence, limit);
        return visiblePost(load(viewer), viewer, postId).map(stored -> {
            List<StoredComment> comments = stored.comments();
            int start = Math.toIntExact(Math.min(afterSequence, comments.size()));
            int end = start + Math.min(limit, comments.size() - start);
            List<Comment> entries = comments.subList(start, end).stream().map(StoredComment::comment).toList();
            return new Page<>(entries, end < comments.size() ? end : 0);
        });
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source)
            throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, ignored -> {});
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated) throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated, null);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner) throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, null, false);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum) throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, photoOrigin, alsoInAlbum, List.of(), System::currentTimeMillis, List::of,
                SpaceParticipationSettings.DEFAULT_TIMING);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum, List<String> reminders, LongSupplier reminderClock,
                         AutomaticTargets automaticTargets, SpaceParticipationSettings.Timing timing) throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, photoOrigin, alsoInAlbum, reminders, reminderClock, automaticTargets, timing,
                List::of, SpaceParticipationSettings.DEFAULT_RANDOM_LIKE);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum, List<String> reminders, LongSupplier reminderClock,
                         AutomaticTargets automaticTargets, SpaceParticipationSettings.Timing timing,
                         AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike)
            throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, photoOrigin, alsoInAlbum, reminders, reminderClock, automaticTargets, timing,
                likeTargets, randomLike, () -> {});
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum, List<String> reminders, LongSupplier reminderClock,
                         AutomaticTargets automaticTargets, SpaceParticipationSettings.Timing timing,
                         AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike, Runnable likesScheduled)
            throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, photoOrigin, alsoInAlbum, reminders, reminderClock, automaticTargets, timing,
                likeTargets, randomLike, likesScheduled, false);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum, List<String> reminders, LongSupplier reminderClock,
                         AutomaticTargets automaticTargets, SpaceParticipationSettings.Timing timing,
                         AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike,
                         Runnable likesScheduled, boolean smart) throws IOException {
        return publish(author, requestId, visibility, text, kind, media, fromPhone, source, onCreated,
                lifeOwner, photoOrigin, alsoInAlbum, reminders, reminderClock, automaticTargets, timing,
                likeTargets, randomLike, likesScheduled, smart, null, 0L);
    }

    private Post publish(SpaceSubject author, UUID requestId, PlayerVisibility visibility, String text,
                         MediaKind kind, List<byte[]> media, boolean fromPhone, MaidSource source,
                         Consumer<Post> onCreated, UUID lifeOwner, PostPhoto photoOrigin,
                         boolean alsoInAlbum, List<String> reminders, LongSupplier reminderClock,
                         AutomaticTargets automaticTargets, SpaceParticipationSettings.Timing timing,
                         AutomaticTargets likeTargets, SpaceParticipationSettings.RandomLike randomLike,
                         Runnable likesScheduled, boolean smart, LifePostHint lifeHint, long lifeTime) throws IOException {
        RequestKey key = new RequestKey(author, requestId);
        UUID topicOwner = source == MaidSource.PRIVATE_CHAT
                ? Objects.requireNonNull(currentMaidOwner.apply(author.id()), "private chat owner") : lifeOwner;
        String checked = checkedText(text);
        String body = lifeOwner == null || source == MaidSource.PRIVATE_CHAT ? checked : text;
        if (media.size() > MAX_POST_IMAGES || (kind != MediaKind.IMAGE && media.size() > 1)) {
            throw new IllegalArgumentException("Invalid space media count");
        }
        var images = new ArrayList<Image>(media.size());
        var contents = new ArrayList<byte[]>(media.size());
        Voice voice = null;
        for (byte[] part : media) {
            int limit = kind == MediaKind.VOICE ? MAX_VOICE_BYTES : ArchiveAssetStore.MAX_ASSET_BYTES;
            if (part.length > limit) {
                throw new IllegalArgumentException("Space media exceeds the archive byte limit");
            }
            byte[] bytes = part.clone();
            String hash = ArchiveAssetStore.sha256Hex(bytes);
            if (kind == MediaKind.VOICE) {
                voice = new Voice(hash, bytes.length, VoiceAudioInfo.parseWav(bytes).durationMillis());
            } else {
                ArchiveAssetStore.validatePngBytes(bytes);
                images.add(new Image(hash, bytes.length, kind == MediaKind.STICKER));
            }
            contents.add(bytes);
        }
        Snapshot snapshot = load(author);
        for (StoredPost stored : snapshot.posts()) {
            if (key.equals(stored.key())) {
                Post old = stored.post();
                // An old news receipt can be replayed without widening the stored post's historical scope.
                boolean sameSource = stored.source() == source || stored.source() == null
                        && (source == MaidSource.LEGACY || source == MaidSource.WORLD_NEWS);
                if (!stored.reminders().equals(reminders) || !sameSource || !Objects.equals(stored.topicOwner(), topicOwner)
                        || !Objects.equals(stored.photoOrigin(), photoOrigin) || stored.alsoInAlbum() != alsoInAlbum
                        || old.playerVisibility() != visibility || !old.text().equals(body)
                        || !old.images().equals(images)
                        || !Objects.equals(old.voice(), voice)
                        || !matchesImages(images, contents)
                        || (voice != null && !Arrays.equals(contents.get(0), readVoice(old)))) {
                    throw requestConflict();
                }
                return old;
            }
            for (StoredComment comment : stored.comments()) {
                if (key.equals(comment.key())) throw requestConflict();
            }
        }
        Post post = Post.withImages(UUID.randomUUID(), snapshot.posts().size() + 1L, author,
                System.currentTimeMillis(), visibility, body, images, voice);
        var planned = new LinkedHashSet<>(reminders);
        if (visibility == PlayerVisibility.PUBLIC) {
            UUID owner = UUID.fromString(author.id());
            if (!snapshot.contactPrivacy(owner, owner).denyAccess()) {
                for (String id : automaticTargets.select()) {
                    var maid = SpaceSubject.maid(id);
                    if (owner.equals(currentMaidOwner.apply(maid.id()))) planned.add(maid.id());
                }
            }
        }
        // Commit the content first so metadata only ever points to a complete asset.
        if (voice == null) {
            for (byte[] bytes : contents) assets.store(bytes);
        } else {
            voiceAssets.save(post.id().toString(), UUID.fromString(author.id()), VOICE_SCOPE,
                    "", post.createdAtMillis(), contents.get(0));
        }
        boolean smartPlan = smart && (visibility == PlayerVisibility.PUBLIC || source == MaidSource.PRIVATE_CHAT) && (!body.isBlank() || !images.isEmpty());
        AutomaticComment automaticComment = fromPhone && !smartPlan && isAutomaticCommentPost(post)
                ? new AutomaticComment(null, 0, false, false) : null;
        var dueTimes = new LinkedHashMap<String, Long>();
        if (!planned.isEmpty()) {
            long now = reminderClock.getAsLong();
            for (String maid : planned) {
                dueTimes.put(maid, now + reminderDelayMillis(dueTimes.size(), timing));
            }
        }
        var likeDueTimes = new LinkedHashMap<String, Long>();
        var stored = new StoredPost(requestId, post, new HashSet<>(), new ArrayList<>(), automaticComment,
                source == null ? null : source.name(), topicOwner, photoOrigin, alsoInAlbum, reminders, null,
                dueTimes, likeDueTimes, null, smartPlan);
        if (visibility == PlayerVisibility.PUBLIC && randomLike.enabled() && randomLike.probability() > 0) {
            UUID owner = UUID.fromString(author.id());
            long due = reminderClock.getAsLong() + 1_000L * randomLike.delaySeconds();
            for (String id : new LinkedHashSet<>(likeTargets.select())) {
                var maid = SpaceSubject.maid(id);
                if (owner.equals(currentMaidOwner.apply(maid.id())) && new Access(snapshot, maid).canRead(stored)
                        && randomLike.includesRoll(ThreadLocalRandom.current().nextInt(100))) {
                    stored.randomLikeDueTimes().put(maid.id(), due);
                }
            }
        }
        snapshot.posts().add(stored);
        if (lifeHint != null) {
            var refs = new ArrayList<>(lifeRefsForPublish(snapshot, author, lifeOwner, lifeTime));
            MaidPolicy explicit = snapshot.maidPolicies().get(author.id());
            refs.add(new LifeRef(post.sequence(), post.id(), lifeTime, lifeHint, lifeOwner,
                    explicit != null && explicit.visibility() == MaidVisibility.OWNER_ONLY));
            refs.sort(Comparator.comparingLong(LifeRef::time).reversed().thenComparing(Comparator.comparingLong(LifeRef::sequence).reversed()));
            snapshot.lifeHistory().put(author.id(), new ArrayList<>(refs.subList(0, Math.min(3, refs.size()))));
        }
        if (alsoInAlbum) {
            Image image = images.get(0);
            var profile = currentProfile(snapshot, author);
            putProfile(snapshot, addAlbumEntry(profile, requestId, image, new PostPhoto(post.id(), image.sha256()), null));
        }
        save(snapshot);
        if (!stored.randomLikeDueTimes().isEmpty()) likesScheduled.run();
        onCreated.accept(post);
        return post;
    }

    private List<LifeRef> lifeRefsForPublish(Snapshot snapshot, SpaceSubject maid, UUID owner, long now) {
        var refs = new ArrayList<LifeRef>();
        MaidPolicy policy = snapshot.maidPolicies().get(maid.id());
        for (LifeRef ref : snapshot.lifeHistory().getOrDefault(maid.id(), List.of())) {
            if (ref.time() > now || now - ref.time() < 0 || now - ref.time() >= 86_400_000L
                    || !owner.equals(ref.owner()) || ref.sequence() < 1 || ref.sequence() > snapshot.posts().size()) continue;
            StoredPost stored = snapshot.posts().get((int) ref.sequence() - 1);
            if (!maid.equals(stored.post().author()) || !ref.id().equals(stored.post().id())
                    || stored.source() != MaidSource.LIFE_STATUS || !owner.equals(stored.topicOwner())) continue;
            if (policy != null && policy.visibility() == MaidVisibility.PUBLIC
                    && (ref.ownerOnly() || ref.sequence() <= policy.publicAfter())) continue;
            refs.add(ref);
        }
        return refs;
    }

    private boolean matchesImages(List<Image> images, List<byte[]> contents) {
        for (int i = 0; i < images.size(); i++) {
            if (!Arrays.equals(contents.get(i), readImage(images.get(i)))) return false;
        }
        return true;
    }

    private Page<PostView> posts(SpaceSubject viewer, SpaceSubject author, long beforeSequence, int limit)
            throws IOException {
        checkPage(beforeSequence, limit);
        Snapshot snapshot = load(viewer);
        List<PostView> entries = new ArrayList<>();
        List<StoredPost> ordered = snapshot.posts();
        int end = beforeSequence == 0 ? ordered.size()
                : Math.toIntExact(Math.min(beforeSequence - 1, ordered.size()));
        Access access = new Access(snapshot, viewer);
        for (int i = end - 1; i >= 0; i--) {
            StoredPost stored = ordered.get(i);
            Post post = stored.post();
            if ((author != null && !author.equals(post.author())) || !access.canRead(stored)
                    || (author == null && !access.recommends(stored))) {
                continue;
            }
            if (entries.size() == limit) {
                return new Page<>(entries, entries.get(entries.size() - 1).post().sequence());
            }
            entries.add(stored.view(viewer));
        }
        return new Page<>(entries, 0);
    }

    private Optional<StoredPost> visiblePost(Snapshot snapshot, SpaceSubject viewer, UUID postId) throws IOException {
        return visiblePost(new Access(snapshot, viewer), postId);
    }

    private Optional<StoredPost> visiblePost(Access access, UUID postId) throws IOException {
        Objects.requireNonNull(postId, "postId");
        for (StoredPost stored : access.snapshot.posts()) {
            if (stored.post().id().equals(postId)) {
                return access.canRead(stored) ? Optional.of(stored) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    private final class Access {
        private final Snapshot snapshot;
        private final SpaceSubject viewer;
        private final Map<SpaceSubject, Optional<UUID>> principals = new HashMap<>();
        private final Map<Friendship, Boolean> friendships = new HashMap<>();

        Access(Snapshot snapshot, SpaceSubject viewer) {
            this.snapshot = snapshot;
            this.viewer = viewer;
        }

        private UUID principal(SpaceSubject subject) {
            return principals.computeIfAbsent(subject, id -> Optional.ofNullable(id.kind() == PLAYER
                    ? UUID.fromString(id.id()) : currentMaidOwner.apply(id.id()))).orElse(null);
        }

        private boolean friends(UUID player, UUID peer) throws IOException {
            if (player == null || peer == null || player.equals(peer)) return false;
            Friendship pair = new Friendship(player, peer);
            Boolean known = friendships.get(pair);
            if (known != null) return known;
            boolean related = interactions.exists(player, peer);
            friendships.put(pair, related);
            return related;
        }

        boolean canRead(StoredPost stored) throws IOException {
            if (stored.photoOrigin() != null
                    && visiblePost(this, stored.photoOrigin().postId()).isEmpty()) return false;
            Post post = stored.post();
            SpaceSubject author = post.author();
            MaidSource source = stored.maidSource();
            UUID owner = author.kind() == MAID ? principal(author) : null;
            if (source == MaidSource.AUTONOMOUS_GROUP_NOTE) {
                return viewer.kind() == PLAYER && owner != null && owner.equals(stored.topicOwner())
                        && owner.equals(principal(viewer));
            }
            if ((source == MaidSource.PRIVATE_CHAT || stored.topicOwner() != null)
                    && (owner == null || !owner.equals(stored.topicOwner()))) {
                return false;
            }
            if (author.equals(viewer)) return true;
            if (author.kind() == PLAYER) {
                UUID reader = principal(viewer);
                return post.playerVisibility() == PlayerVisibility.PUBLIC
                        && !snapshot.contactPrivacy(principal(author), reader).denyAccess();
            }

            if (viewer.kind() == PLAYER && owner != null && owner.equals(principal(viewer))) return true;

            MaidPolicy explicit = snapshot.maidPolicies().get(author.id());
            boolean explicitAllows = explicit != null && explicit.visibility() == MaidVisibility.PUBLIC
                    && post.sequence() > explicit.publicAfter();
            UUID reader = source == MaidSource.LEGACY ? null : principal(viewer);
            if (owner != null && owner.equals(reader)) return true;
            if (explicit != null && !explicitAllows) return false;
            return switch (source) {
                case WORLD_NEWS -> true;
                case LIFE_STATUS, AGENT, GROUP_CHAT -> friends(owner, reader) && !snapshot.contactPrivacy(owner, reader).denyAccess();
                case PRIVATE_CHAT -> owner != null && switch (snapshot.settings(owner).maidTopics()) {
                    case PUBLIC -> true;
                    case FRIENDS -> friends(owner, reader);
                    case OWNER_ONLY -> false;
                };
                case AUTONOMOUS_GROUP_NOTE -> false;
                case LEGACY -> explicitAllows;
            };
        }

        boolean recommends(StoredPost stored) throws IOException {
            SpaceSubject author = stored.post().author();
            if (author.kind() == PLAYER && viewer.equals(author)) return true;
            UUID reader = principal(viewer);
            PrivacySettings settings = snapshot.settings(reader);
            if (author.kind() == PLAYER) {
                if (snapshot.contactPrivacy(reader, principal(author)).hideFromFeed()) return false;
                return switch (settings.playerFeed()) {
                    case SELF_ONLY -> false;
                    case FRIENDS -> friends(reader, principal(author));
                    case UNRESTRICTED -> true;
                };
            }

            UUID publisher = principal(author);
            boolean own = author.equals(viewer) || (reader != null && reader.equals(publisher));
            boolean preferred = switch (settings.maidFeed()) {
                case NONE -> false;
                case OWN_ONLY -> own;
                case OWN_AND_FRIENDS -> own || friends(reader, publisher);
                case UNRESTRICTED -> true;
            };
            if (!preferred || stored.maidSource() != MaidSource.WORLD_NEWS) return preferred;
            return own || friends(publisher, reader) || recommendsStrangerNews(stored.post().id(), viewer);
        }
    }

    private static boolean recommendsStrangerNews(UUID postId, SpaceSubject viewer) {
        String pair = "huhutalk:news:" + postId + ":" + viewer.kind() + ":" + viewer.id();
        UUID bucket = UUID.nameUUIDFromBytes(pair.getBytes(StandardCharsets.UTF_8));
        return Math.floorMod(bucket.getMostSignificantBits(), 5) == 0;
    }

    @FunctionalInterface
    interface PlayerInteraction {
        boolean exists(UUID player, UUID peer) throws IOException;
    }

    private record Friendship(UUID player, UUID peer) {}

    private boolean canManageMaid(SpaceSubject operator, SpaceSubject maid) {
        if (operator.equals(maid)) return true;
        if (operator.kind() != PLAYER) return false;
        UUID owner = currentMaidOwner.apply(maid.id());
        return owner != null && SpaceSubject.player(owner).equals(operator);
    }

    private byte[] readImage(Image image) {
        return readImage(assets, image);
    }

    private static byte[] readImage(ArchiveAssetStore source, Image image) {
        byte[] bytes = source.read(image.sha256());
        if (bytes.length != image.byteSize()) {
            throw new ArchiveException(ArchiveException.Code.CORRUPT, "Space image size mismatch");
        }
        return bytes;
    }

    private Snapshot load(SpaceSubject actor) throws IOException {
        Objects.requireNonNull(actor, "actor");
        return load();
    }

    private Snapshot load() throws IOException {
        if (Thread.currentThread() != serverThread) {
            throw new IllegalStateException("Space store must run on its server thread");
        }
        String json;
        try {
            json = Files.readString(metadata);
        } catch (NoSuchFileException absent) {
            return new Snapshot(SCHEMA, new HashMap<>(), new ArrayList<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>());
        }
        try {
            return Objects.requireNonNull(GSON.fromJson(json, Snapshot.class), "snapshot");
        } catch (RuntimeException invalid) {
            throw new IOException("Unreadable or incompatible space storage: " + metadata, invalid);
        }
    }

    private void save(Snapshot snapshot) throws IOException {
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, ".space-", ".tmp");
        try {
            Files.writeString(temp, GSON.toJson(snapshot));
            Files.move(temp, metadata, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void checkPage(long cursor, int limit) {
        if (cursor < 0 || limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid space page cursor or limit");
        }
    }

    private static void requireMaid(SpaceSubject subject) {
        if (subject.kind() != MAID) throw new IllegalArgumentException("Expected a maid identity");
    }

    private static String checkedText(String text) {
        Objects.requireNonNull(text, "text");
        if (text.length() > MAX_TEXT_LENGTH) throw new IllegalArgumentException("Space text is too long");
        return text.strip();
    }

    private static IllegalStateException requestConflict() {
        return new IllegalStateException("Space request ID was already used with different data");
    }

    private record RequestKey(SpaceSubject sender, UUID requestId) {
        private RequestKey {
            Objects.requireNonNull(requestId, "requestId");
        }
    }

    private record MaidPolicy(MaidVisibility visibility, Long publicAfter) {
        private MaidPolicy {
            Objects.requireNonNull(visibility, "visibility");
            if (publicAfter == null || publicAfter < 0 || (visibility == MaidVisibility.OWNER_ONLY && publicAfter != 0)) {
                throw new IllegalArgumentException("Invalid maid visibility history boundary");
            }
        }
    }

    private record StoredComment(UUID requestId, Comment comment) {
        RequestKey key() {
            return new RequestKey(comment.author(), requestId);
        }
    }

    private record AutomaticComment(String maidId, int attempts, boolean finished, boolean skipped) {
        private AutomaticComment {
            if (attempts < 0 || attempts > MAX_AUTO_COMMENT_ATTEMPTS
                    || (maidId == null && (attempts != 0 || skipped))) {
                throw new IllegalArgumentException("Invalid automatic space comment state");
            }
            if (maidId != null) SpaceSubject.maid(maidId);
        }
    }

    private record StoredPost(UUID requestId, Post post, Set<SpaceSubject> likes, List<StoredComment> comments,
                              AutomaticComment automaticComment, String maidSourceId, UUID topicOwner,
                              PostPhoto photoOrigin, boolean alsoInAlbum, List<String> reminders,
                              Map<String, ReminderOutcome> reminderOutcomes, Map<String, Long> reminderDueTimes,
                              Map<String, Long> randomLikeDueTimes, Set<UUID> smartOpportunities, boolean smartCommentPlan) {
        private StoredPost {
            reminders = reminders == null ? List.of() : List.copyOf(reminders);
            reminderOutcomes = reminderOutcomes == null ? new HashMap<>() : new HashMap<>(reminderOutcomes);
            reminderDueTimes = reminderDueTimes == null ? Map.of() : Map.copyOf(reminderDueTimes);
            randomLikeDueTimes = randomLikeDueTimes == null ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(randomLikeDueTimes);
            smartOpportunities = smartOpportunities == null ? new HashSet<>() : new HashSet<>(smartOpportunities);
            randomLikeDueTimes.keySet().forEach(SpaceSubject::maid);
            if (!randomLikeDueTimes.isEmpty() && (post.author().kind() != PLAYER
                    || post.playerVisibility() != PlayerVisibility.PUBLIC
                    || randomLikeDueTimes.containsValue(null))) {
                throw new IllegalArgumentException("Invalid random like plan");
            }
            if (maidSourceId != null) {
                requireMaid(post.author());
                MaidSource.valueOf(maidSourceId);
            }
        }

        MaidSource source() {
            return maidSourceId == null ? null : MaidSource.valueOf(maidSourceId);
        }

        MaidSource maidSource() {
            return maidSourceId == null ? MaidSource.LEGACY : MaidSource.valueOf(maidSourceId);
        }

        RequestKey key() {
            return new RequestKey(post.author(), requestId);
        }

        java.util.stream.Stream<SpaceSubject> orderedLikes() {
            return likes.stream().sorted(Comparator.comparing(SpaceSubject::kind).thenComparing(SpaceSubject::id));
        }

        PostView view(SpaceSubject viewer) {
            var likers = orderedLikes()
                    .limit(MAX_LIKER_PREVIEW).map(subject -> new Liker(subject, "")).toList();
            var recent = comments.subList(Math.max(0, comments.size() - MAX_COMMENT_PREVIEW),
                    comments.size()).stream().map(StoredComment::comment).toList();
            return new PostView(post, likes.size(), likes.contains(viewer), comments.size(), likers, recent);
        }

        StoredPost withAutomaticComment(Snapshot snapshot, AutomaticComment state) {
            StoredPost updated = new StoredPost(requestId, post, likes, comments, state, maidSourceId, topicOwner,
                    photoOrigin, alsoInAlbum, reminders, reminderOutcomes, reminderDueTimes, randomLikeDueTimes, smartOpportunities, smartCommentPlan);
            snapshot.posts().set(Math.toIntExact(post.sequence() - 1), updated);
            return updated;
        }
    }

    private record LifeRef(long sequence, UUID id, long time, LifePostHint hint, UUID owner, boolean ownerOnly) {
        private LifeRef {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(hint, "hint");
            Objects.requireNonNull(owner, "owner");
        }
    }

    private record Snapshot(int schema, Map<String, MaidPolicy> maidPolicies, List<StoredPost> posts,
                            Map<UUID, PrivacySettings> settings,
                            Map<UUID, Map<UUID, ContactPrivacy>> contactRules, Map<String, StoredProfile> profiles,
                            Map<String, List<LifeRef>> lifeHistory) {
        private Snapshot {
            if (schema != SCHEMA) throw new IllegalArgumentException("Unsupported space schema");
            settings = settings == null ? new HashMap<>() : new HashMap<>(Map.copyOf(settings));
            var migratedRules = new HashMap<UUID, Map<UUID, ContactPrivacy>>();
            if (contactRules != null) {
                contactRules.forEach((owner, contacts) -> migratedRules.put(owner, new HashMap<>(Map.copyOf(contacts))));
            }
            contactRules = migratedRules;
            profiles = profiles == null ? new HashMap<>() : new HashMap<>(Map.copyOf(profiles));
            var histories = new HashMap<String, List<LifeRef>>();
            if (lifeHistory != null) lifeHistory.forEach((maid, refs) -> {
                SpaceSubject.maid(maid);
                if (refs == null || refs.size() > 3) throw new IllegalArgumentException("Invalid life history");
                histories.put(maid, new ArrayList<>(List.copyOf(refs)));
            });
            lifeHistory = histories;
            for (var entry : maidPolicies.entrySet()) {
                SpaceSubject.maid(entry.getKey());
                if (entry.getValue().publicAfter() > posts.size()) {
                    throw new IllegalArgumentException("Maid visibility boundary exceeds the timeline");
                }
            }
            Set<UUID> ids = new HashSet<>();
            Set<RequestKey> requests = new HashSet<>();
            long postSequence = 0;
            Map<UUID, StoredPost> originals = new HashMap<>();
            for (StoredPost stored : posts) {
                Post post = stored.post();
                if (post.sequence() != ++postSequence || !ids.add(post.id()) || !requests.add(stored.key())
                        || stored.likes().contains(null)
                        || (stored.automaticComment() != null && !isAutomaticCommentPost(post))
                        || post.images().stream().anyMatch(image -> image.byteSize() > ArchiveAssetStore.MAX_ASSET_BYTES)) {
                    throw new IllegalArgumentException("Invalid stored space post");
                }
                if (stored.photoOrigin() == null) {
                    originals.put(post.id(), stored);
                } else {
                    var origin = originals.get(stored.photoOrigin().postId());
                    if (origin == null || !origin.post().author().equals(post.author())
                            || origin.post().images().stream().noneMatch(image -> !image.sticker()
                                    && image.sha256().equals(stored.photoOrigin().hash()))) {
                        throw new IllegalArgumentException("Invalid stored photo origin");
                    }
                }
                long commentSequence = 0;
                Map<UUID, SpaceSubject> earlier = new HashMap<>();
                for (StoredComment storedComment : stored.comments()) {
                    Comment comment = storedComment.comment();
                    ReplyTarget target = comment.replyTo();
                    if (comment.sequence() != ++commentSequence || !ids.add(comment.id())
                            || !requests.add(storedComment.key())
                            || (target != null && !target.author().equals(earlier.get(target.id())))) {
                        throw new IllegalArgumentException("Invalid stored space comment");
                    }
                    earlier.put(comment.id(), comment.author());
                }
            }
        }

        MaidPolicy policy(SpaceSubject maid) {
            return maidPolicies.getOrDefault(maid.id(), DEFAULT_MAID_POLICY);
        }

        ContactPrivacy contactPrivacy(UUID owner, UUID contact) {
            if (owner == null || contact == null) return ContactPrivacy.DEFAULT;
            return contactRules.getOrDefault(owner, Map.of()).getOrDefault(contact, ContactPrivacy.DEFAULT);
        }

        PrivacySettings settings(UUID player) {
            return settings.getOrDefault(player, PrivacySettings.DEFAULT);
        }
    }
}
