package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Comment;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Post;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Media;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceSubject;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** In-memory space data for one demo session. Owned by the client thread. */
public final class DemoSpaceSource {
    private final Map<UUID, Actor> actors = new LinkedHashMap<>();
    private final Map<UUID, Post> posts = new LinkedHashMap<>();
    private final Map<UUID, SpaceModels.Post> rows = new LinkedHashMap<>();
    private final Map<UUID, Comment> comments = new LinkedHashMap<>();
    private final Map<UUID, SpaceModels.Comment> commentRows = new LinkedHashMap<>();
    private final Map<UUID, List<SpaceModels.Comment>> discussion = new LinkedHashMap<>();
    private final Map<UUID, LinkedHashSet<UUID>> likes = new LinkedHashMap<>();
    private final Map<UUID, Map<String, byte[]>> images = new LinkedHashMap<>();
    private final Map<UUID, SpaceModels.Image> commentMedia = new LinkedHashMap<>();
    private long revision;
    private boolean closed;

    public boolean putActor(Actor actor) {
        checkOpen();
        Objects.requireNonNull(actor, "actor");
        UUID id = Objects.requireNonNull(actor.id(), "actor.id");
        if (actor.kind() == null || actor.displayName() == null || actor.displayName().isBlank()) {
            throw new IllegalArgumentException("Invalid actor " + id);
        }
        Actor existing = actors.get(id);
        if (existing != null) {
            if (existing.kind() != actor.kind() || !existing.displayName().equals(actor.displayName())) {
                throw new IllegalArgumentException("Conflicting actor " + id);
            }
            if (Arrays.equals(existing.skinPng(), actor.skinPng())) return false;
        }
        actors.put(id, actor);
        revision++;
        return true;
    }

    public void putPost(Post post) {
        checkOpen();
        Objects.requireNonNull(post, "post");
        UUID id = Objects.requireNonNull(post.id(), "post.id");
        var author = subject(post.authorId());
        if (duplicate(posts, id, post)) return;
        var assets = new LinkedHashMap<String, byte[]>();
        var descriptors = new ArrayList<SpaceModels.Image>();
        for (Media media : post.media()) descriptors.add(prepareMedia(media, assets));
        var row = SpaceModels.Post.withImages(id, rows.size() + 1L, author, post.createdAtMillis(),
                author.kind() == SpaceSubject.Kind.PLAYER ? SpaceModels.PlayerVisibility.PUBLIC : null,
                post.text(), descriptors, null);
        posts.put(id, post);
        rows.put(id, row);
        discussion.put(id, new ArrayList<>());
        likes.put(id, new LinkedHashSet<>());
        images.put(id, assets);
        revision++;
    }

    public void putComment(Comment comment) {
        checkOpen();
        Objects.requireNonNull(comment, "comment");
        UUID id = Objects.requireNonNull(comment.id(), "comment.id");
        var author = subject(comment.authorId());
        var thread = discussion.get(comment.postId());
        if (thread == null) throw new IllegalArgumentException("Unknown post " + comment.postId() + " for comment " + id);
        SpaceModels.ReplyTarget reply = null;
        UUID targetId = comment.replyToCommentId();
        if (targetId != null) {
            var target = comments.get(targetId);
            if (target == null || !target.postId().equals(comment.postId()) || targetId.equals(id)) {
                throw new IllegalArgumentException("Invalid reply target " + targetId + " for comment " + id
                        + " on post " + comment.postId());
            }
            reply = new SpaceModels.ReplyTarget(targetId, commentRows.get(targetId).author());
        }
        if (duplicate(comments, id, comment)) return;
        var assets = new LinkedHashMap<String, byte[]>();
        var media = comment.media() == null ? null : prepareMedia(comment.media(), assets);
        String text = comment.text();
        if (text != null && text.isBlank() && media != null) text = media.sticker() ? "[表情]" : "[图片]";
        var row = new SpaceModels.Comment(id, thread.size() + 1L, author, comment.createdAtMillis(),
                body(id, comment.createdAtMillis(), text), reply);
        comments.put(id, comment);
        commentRows.put(id, row);
        thread.add(row);
        if (media != null) commentMedia.put(id, media);
        images.get(comment.postId()).putAll(assets);
        revision++;
    }

    private static SpaceModels.Image prepareMedia(Media media, Map<String, byte[]> assets) {
        byte[] png = validatedPng(media);
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png));
            assets.put(hash, png);
            return new SpaceModels.Image(hash, png.length, media.sticker());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static byte[] validatedPng(Media media) {
        byte[] png = media.png();
        if (png.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) throw new IllegalArgumentException("Image too large");
        ArchiveAssetStore.validatePngBytes(png);
        try {
            if (ImageIO.read(new ByteArrayInputStream(png)) == null) throw new IllegalArgumentException("Invalid PNG");
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid PNG", e);
        }
        return png;
    }

    public String commentText(UUID commentId) {
        checkOpen();
        Comment comment = comments.get(commentId);
        if (comment == null) throw new IllegalArgumentException("Unknown comment " + commentId);
        return comment.text();
    }

    public SpaceModels.Image commentMedia(UUID commentId) {
        checkOpen();
        if (!comments.containsKey(commentId)) throw new IllegalArgumentException("Unknown comment " + commentId);
        return commentMedia.get(commentId);
    }

    public byte[] image(UUID postId, String hash) {
        checkOpen();
        Map<String, byte[]> assets = images.get(postId);
        if (assets == null) throw new IllegalArgumentException("Unknown post " + postId);
        byte[] png = assets.get(hash);
        return png == null ? null : png.clone();
    }

    private static <T> boolean duplicate(Map<UUID, T> entries, UUID id, T value) {
        T existing = entries.get(id);
        if (existing == null) return false;
        if (existing.equals(value)) return true;
        throw new IllegalArgumentException("Conflicting event " + id);
    }

    private static String body(UUID id, long millis, String text) {
        if (millis <= 0 || text == null || text.isBlank() || text.length() > SpaceModels.MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("Invalid timestamp or body for event " + id);
        }
        return text;
    }

    public SpaceSubject subject(UUID id) {
        var actor = actor(id);
        return actor.kind() == ActorKind.PLAYER ? SpaceSubject.player(id) : SpaceSubject.maid(id.toString());
    }

    public Actor actor(UUID id) {
        checkOpen();
        Actor actor = actors.get(id);
        if (actor == null) throw new IllegalArgumentException("Unknown actor " + id);
        return actor;
    }

    public long revision() {
        checkOpen();
        return revision;
    }

    public List<SpaceModels.PostView> posts(SpaceSubject author) {
        checkOpen();
        var posts = new java.util.ArrayList<>(rows.values().stream()
                .filter(row -> author == null || row.author().equals(author))
                .map(this::view).toList());
        java.util.Collections.reverse(posts);
        return List.copyOf(posts);
    }

    public SpaceModels.PostView detail(UUID id) {
        checkOpen();
        var row = rows.get(id);
        if (row == null) throw new IllegalArgumentException("Unknown post " + id);
        return view(row);
    }

    public void like(UUID postId, UUID actorId) {
        checkOpen();
        var set = likes.get(postId);
        if (set == null) throw new IllegalArgumentException("Unknown post " + postId);
        actor(actorId);
        if (set.add(actorId)) revision++;
    }

    public List<SpaceModels.Liker> likers(UUID postId) {
        checkOpen();
        var set = likes.get(postId);
        if (set == null) throw new IllegalArgumentException("Unknown post " + postId);
        return set.stream().map(id -> new SpaceModels.Liker(subject(id), actor(id).displayName())).toList();
    }

    private SpaceModels.PostView view(SpaceModels.Post row) {
        var thread = discussion.get(row.id());
        int count = thread.size();
        var allLikers = likers(row.id());
        return new SpaceModels.PostView(row, allLikers.size(), false, count,
                allLikers.subList(0, Math.min(allLikers.size(), SpaceModels.MAX_LIKER_PREVIEW)),
                thread.subList(Math.max(0, count - SpaceModels.MAX_COMMENT_PREVIEW), count));
    }

    public List<SpaceModels.Comment> comments(UUID postId) {
        checkOpen();
        var thread = discussion.get(postId);
        if (thread == null) throw new IllegalArgumentException("Unknown post " + postId);
        return List.copyOf(thread);
    }

    public void close() {
        closed = true;
        actors.clear();
        posts.clear();
        rows.clear();
        comments.clear();
        commentRows.clear();
        discussion.clear();
        likes.clear();
        images.clear();
        commentMedia.clear();
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Demo space is closed");
    }

    public static boolean validSkinHeader(byte[] png) {
        if (png == null || png.length < 33 || png.length > 65_536) return false;
        var header = ByteBuffer.wrap(png);
        return header.getLong() == 0x89504e470d0a1a0aL && header.getInt() == 13
                && header.getInt() == 0x49484452 && header.getInt() == 64 && header.getInt() == 64;
    }
}
