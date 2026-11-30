package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.chat.PlayerTextMessageStore;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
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
        return publish(operator, requestId, null, text, MediaKind.IMAGE, singleMedia(png), false,
                Objects.requireNonNull(source, "source"), onCreated);
    }

    Post publishLifeDecision(SpaceSubject maid, UUID owner, UUID batch, String text, byte[] png) throws IOException {
        requireMaid(maid);
        if (!owner.equals(currentMaidOwner.apply(maid.id()))) throw new IllegalStateException("Maid owner changed");
        return publish(maid, batch, null, text, MediaKind.IMAGE, singleMedia(png), false,
                MaidSource.LIFE_STATUS, ignored -> {}, owner);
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
        save(snapshot);
        return new CommentWrite(comment, true);
    }

    record CommentWrite(Comment comment, boolean created) {}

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
        if (state.finished() || state.attempts() >= MAX_AUTO_COMMENT_ATTEMPTS) return Optional.empty();
        var candidate = candidates.stream()
                .filter(maid -> state.maidId() == null || state.maidId().equals(maid.id()))
                .filter(maid -> maid.kind() == MAID && ownerId.equals(currentMaidOwner.apply(maid.id())))
                .findFirst();
        if (candidate.isEmpty()) return Optional.empty();
        SpaceSubject maid = candidate.get();
        if (!new Access(snapshot, maid).canRead(stored)) return Optional.empty();
        boolean alreadyCommented = hasComment(stored, new RequestKey(maid, maidCommentRequestId(postId)));
        int attempt = alreadyCommented ? state.attempts() : state.attempts() + 1;
        var claim = new AutomaticCommentClaim(maid, attempt, stored.post().text());
        if (!alreadyCommented && !ready.test(claim)) return Optional.empty();
        stored.withAutomaticComment(snapshot, new AutomaticComment(maid.id(), attempt, alreadyCommented));
        save(snapshot);
        return alreadyCommented ? Optional.empty() : Optional.of(claim);
    }

    boolean finishAutomaticComment(UUID ownerId, UUID postId, AutomaticCommentClaim claim, Optional<String> comment)
            throws IOException {
        return settleAutomaticComment(ownerId, postId, claim, comment) == AutomaticCommentResult.PUBLISHED;
    }

    AutomaticCommentResult settleAutomaticComment(UUID ownerId, UUID postId, AutomaticCommentClaim claim,
                                                   Optional<String> comment) throws IOException {
        SpaceSubject maid = claim.maid();
        if (!ownerId.equals(currentMaidOwner.apply(maid.id()))) return AutomaticCommentResult.UNAVAILABLE;
        Snapshot snapshot = load(maid);
        var target = maidCommentPost(snapshot, maid, postId).filter(stored -> isAutomaticCommentPost(stored.post())
                && stored.post().author().equals(SpaceSubject.player(ownerId))
                && new AutomaticComment(maid.id(), claim.attempt(), false).equals(stored.automaticComment()));
        if (target.isEmpty()) return AutomaticCommentResult.UNAVAILABLE;
        StoredPost updated = target.get().withAutomaticComment(snapshot,
                new AutomaticComment(maid.id(), claim.attempt(), true));
        // Commit the receipt and the idempotent comment in the same snapshot.
        if (comment.isPresent() && addMaidComment(snapshot, updated, maid, comment.get(), ignored -> {}) == MaidCommentResult.PUBLISHED) {
            return AutomaticCommentResult.PUBLISHED;
        }
        save(snapshot);
        return comment.isEmpty() ? AutomaticCommentResult.SILENT : AutomaticCommentResult.ALREADY_PUBLISHED;
    }

    enum AutomaticCommentResult { PUBLISHED, SILENT, ALREADY_PUBLISHED, UNAVAILABLE }

    record AutomaticCommentClaim(SpaceSubject maid, int attempt, String text) {}

    Optional<SpaceSubject> automaticReplyRecipient(UUID postId, Comment incoming) throws IOException {
        return visiblePost(load(incoming.author()), incoming.author(), postId)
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
                ? replyTarget(stored, incoming, maid).filter(target -> !target.alreadyReplied())
                : Optional.empty();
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
        RequestKey key = new RequestKey(author, requestId);
        UUID topicOwner = source == MaidSource.PRIVATE_CHAT
                ? Objects.requireNonNull(currentMaidOwner.apply(author.id()), "private chat owner") : lifeOwner;
        String checked = checkedText(text);
        String body = lifeOwner == null ? checked : text;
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
                if (!sameSource || !Objects.equals(stored.topicOwner(), topicOwner)
                        || old.playerVisibility() != visibility || !old.text().equals(body)
                        || !old.images().equals(images)
                        || !Objects.equals(old.voice(), voice)
                        || !matchesImages(images, contents)
                        || (voice != null && !Arrays.equals(contents.getFirst(), readVoice(old)))) {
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
        // Commit the content first so metadata only ever points to a complete asset.
        if (voice == null) {
            for (byte[] bytes : contents) assets.store(bytes);
        } else {
            voiceAssets.save(post.id().toString(), UUID.fromString(author.id()), VOICE_SCOPE,
                    "", post.createdAtMillis(), contents.getFirst());
        }
        AutomaticComment automaticComment = fromPhone && isAutomaticCommentPost(post)
                ? new AutomaticComment(null, 0, false) : null;
        snapshot.posts().add(new StoredPost(requestId, post, new HashSet<>(), new ArrayList<>(), automaticComment,
                source == null ? null : source.name(), topicOwner));
        save(snapshot);
        onCreated.accept(post);
        return post;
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
                return new Page<>(entries, entries.getLast().post().sequence());
            }
            entries.add(stored.view(viewer));
        }
        return new Page<>(entries, 0);
    }

    private Optional<StoredPost> visiblePost(Snapshot snapshot, SpaceSubject viewer, UUID postId) throws IOException {
        Objects.requireNonNull(postId, "postId");
        for (StoredPost stored : snapshot.posts()) {
            if (stored.post().id().equals(postId)) {
                return new Access(snapshot, viewer).canRead(stored) ? Optional.of(stored) : Optional.empty();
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
            Post post = stored.post();
            SpaceSubject author = post.author();
            MaidSource source = stored.maidSource();
            UUID owner = author.kind() == MAID ? principal(author) : null;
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
                case LIFE_STATUS, AGENT -> friends(owner, reader) && !snapshot.contactPrivacy(owner, reader).denyAccess();
                case PRIVATE_CHAT -> owner != null && switch (snapshot.settings(owner).maidTopics()) {
                    case PUBLIC -> true;
                    case FRIENDS -> friends(owner, reader);
                    case OWNER_ONLY -> false;
                };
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
        byte[] bytes = assets.read(image.sha256());
        if (bytes.length != image.byteSize()) {
            throw new ArchiveException(ArchiveException.Code.CORRUPT, "Space image size mismatch");
        }
        return bytes;
    }

    private Snapshot load(SpaceSubject actor) throws IOException {
        Objects.requireNonNull(actor, "actor");
        if (Thread.currentThread() != serverThread) {
            throw new IllegalStateException("Space store must run on its server thread");
        }
        String json;
        try {
            json = Files.readString(metadata);
        } catch (NoSuchFileException absent) {
            return new Snapshot(SCHEMA, new HashMap<>(), new ArrayList<>(), new HashMap<>(), new HashMap<>());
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

    private record AutomaticComment(String maidId, int attempts, boolean finished) {
        private AutomaticComment {
            if (attempts < 0 || attempts > MAX_AUTO_COMMENT_ATTEMPTS
                    || (maidId == null && (attempts != 0 || finished))) {
                throw new IllegalArgumentException("Invalid automatic space comment state");
            }
            if (maidId != null) SpaceSubject.maid(maidId);
        }
    }

    private record StoredPost(UUID requestId, Post post, Set<SpaceSubject> likes, List<StoredComment> comments,
                              AutomaticComment automaticComment, String maidSourceId, UUID topicOwner) {
        private StoredPost {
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

        PostView view(SpaceSubject viewer) {
            var likers = likes.stream().sorted(Comparator.comparing(SpaceSubject::kind)
                            .thenComparing(SpaceSubject::id))
                    .limit(MAX_LIKER_PREVIEW).map(subject -> new Liker(subject, "")).toList();
            var recent = comments.subList(Math.max(0, comments.size() - MAX_COMMENT_PREVIEW),
                    comments.size()).stream().map(StoredComment::comment).toList();
            return new PostView(post, likes.size(), likes.contains(viewer), comments.size(), likers, recent);
        }

        StoredPost withAutomaticComment(Snapshot snapshot, AutomaticComment state) {
            StoredPost updated = new StoredPost(requestId, post, likes, comments, state, maidSourceId, topicOwner);
            snapshot.posts().set(Math.toIntExact(post.sequence() - 1), updated);
            return updated;
        }
    }

    private record Snapshot(int schema, Map<String, MaidPolicy> maidPolicies, List<StoredPost> posts,
                            Map<UUID, PrivacySettings> settings,
                            Map<UUID, Map<UUID, ContactPrivacy>> contactRules) {
        private Snapshot {
            if (schema != SCHEMA) throw new IllegalArgumentException("Unsupported space schema");
            settings = settings == null ? new HashMap<>() : new HashMap<>(Map.copyOf(settings));
            var migratedRules = new HashMap<UUID, Map<UUID, ContactPrivacy>>();
            if (contactRules != null) {
                contactRules.forEach((owner, contacts) -> migratedRules.put(owner, new HashMap<>(Map.copyOf(contacts))));
            }
            contactRules = migratedRules;
            for (var entry : maidPolicies.entrySet()) {
                SpaceSubject.maid(entry.getKey());
                if (entry.getValue().publicAfter() > posts.size()) {
                    throw new IllegalArgumentException("Maid visibility boundary exceeds the timeline");
                }
            }
            Set<UUID> ids = new HashSet<>();
            Set<RequestKey> requests = new HashSet<>();
            long postSequence = 0;
            for (StoredPost stored : posts) {
                Post post = stored.post();
                if (post.sequence() != ++postSequence || !ids.add(post.id()) || !requests.add(stored.key())
                        || stored.likes().contains(null)
                        || (stored.automaticComment() != null && !isAutomaticCommentPost(post))
                        || post.images().stream().anyMatch(image -> image.byteSize() > ArchiveAssetStore.MAX_ASSET_BYTES)) {
                    throw new IllegalArgumentException("Invalid stored space post");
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
