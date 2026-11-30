package com.huhutalk.network;

import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceModels.Liker;
import com.huhutalk.common.space.SpaceModels.Page;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.ReplyTarget;
import com.huhutalk.common.space.SpaceModels.Voice;
import com.huhutalk.common.space.SpaceSubject;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

final class SpaceWire {
    private SpaceWire() {}

    static void writeSubject(FriendlyByteBuf buf, SpaceSubject subject) {
        buf.writeEnum(subject.kind());
        buf.writeUtf(subject.id(), 128);
    }

    static SpaceSubject readSubject(FriendlyByteBuf buf) {
        return new SpaceSubject(buf.readEnum(SpaceSubject.Kind.class), buf.readUtf(128));
    }

    static void writeText(FriendlyByteBuf buf, String value) {
        buf.writeUtf(value, SpaceModels.MAX_TEXT_LENGTH);
    }

    static String readText(FriendlyByteBuf buf) {
        return buf.readUtf(SpaceModels.MAX_TEXT_LENGTH);
    }

    static void writePost(FriendlyByteBuf buf, Post post) {
        buf.writeUUID(post.id());
        buf.writeVarLong(post.sequence());
        writeSubject(buf, post.author());
        buf.writeLong(post.createdAtMillis());
        if (post.playerVisibility() != null) buf.writeEnum(post.playerVisibility());
        writeText(buf, post.text());
        buf.writeVarInt(post.images().size());
        for (Image image : post.images()) {
            buf.writeUtf(image.sha256(), 64);
            buf.writeVarInt(image.byteSize());
            buf.writeBoolean(image.sticker());
        }
        buf.writeBoolean(post.voice() != null);
        if (post.voice() != null) {
            buf.writeUtf(post.voice().sha256(), 64);
            buf.writeVarInt(post.voice().byteSize());
            buf.writeVarLong(post.voice().durationMillis());
        }
    }

    static Post readPost(FriendlyByteBuf buf) {
        UUID id = buf.readUUID();
        long sequence = buf.readVarLong();
        SpaceSubject author = readSubject(buf);
        long createdAt = buf.readLong();
        PlayerVisibility visibility = author.kind() == SpaceSubject.Kind.PLAYER
                ? buf.readEnum(PlayerVisibility.class) : null;
        String text = readText(buf);
        int count = readImageCount(buf, 0);
        var images = new ArrayList<Image>(count);
        for (int i = 0; i < count; i++) {
            images.add(new Image(buf.readUtf(64), buf.readVarInt(), buf.readBoolean()));
        }
        Voice voice = buf.readBoolean() ? new Voice(buf.readUtf(64), buf.readVarInt(), buf.readVarLong()) : null;
        return Post.withImages(id, sequence, author, createdAt, visibility, text, images, voice);
    }

    static int readImageCount(FriendlyByteBuf buf, int minimum) {
        int count = buf.readVarInt();
        if (count < minimum || count > SpaceModels.MAX_POST_IMAGES) {
            throw new IllegalArgumentException("Invalid space image count");
        }
        return count;
    }

    static void writeView(FriendlyByteBuf buf, PostView view) {
        writePost(buf, view.post());
        buf.writeVarInt(view.likeCount());
        buf.writeBoolean(view.likedByViewer());
        buf.writeVarInt(view.commentCount());
        buf.writeVarInt(view.likers().size());
        for (Liker liker : view.likers()) {
            writeSubject(buf, liker.subject());
            buf.writeUtf(liker.name(), 64);
        }
        buf.writeVarInt(view.recentComments().size());
        view.recentComments().forEach(comment -> writeComment(buf, comment));
    }

    static PostView readView(FriendlyByteBuf buf) {
        Post post = readPost(buf);
        int likes = buf.readVarInt();
        boolean liked = buf.readBoolean();
        int comments = buf.readVarInt();
        int likerCount = readPreviewCount(buf, SpaceModels.MAX_LIKER_PREVIEW);
        var likers = new ArrayList<Liker>(likerCount);
        for (int i = 0; i < likerCount; i++) likers.add(new Liker(readSubject(buf), buf.readUtf(64)));
        int commentCount = readPreviewCount(buf, SpaceModels.MAX_COMMENT_PREVIEW);
        var preview = new ArrayList<Comment>(commentCount);
        for (int i = 0; i < commentCount; i++) preview.add(readComment(buf));
        return new PostView(post, likes, liked, comments, likers, preview);
    }

    private static int readPreviewCount(FriendlyByteBuf buf, int maximum) {
        int count = buf.readVarInt();
        if (count < 0 || count > maximum) throw new IllegalArgumentException("Invalid space preview count");
        return count;
    }

    static void writeComment(FriendlyByteBuf buf, Comment comment) {
        buf.writeUUID(comment.id());
        buf.writeVarLong(comment.sequence());
        writeSubject(buf, comment.author());
        buf.writeLong(comment.createdAtMillis());
        writeText(buf, comment.text());
        var target = comment.replyTo();
        buf.writeBoolean(target != null);
        if (target != null) {
            buf.writeUUID(target.id());
            writeSubject(buf, target.author());
        }
    }

    static Comment readComment(FriendlyByteBuf buf) {
        return new Comment(buf.readUUID(), buf.readVarLong(), readSubject(buf), buf.readLong(), readText(buf),
                buf.readBoolean() ? new ReplyTarget(buf.readUUID(), readSubject(buf)) : null);
    }

    static <T> void writePage(FriendlyByteBuf buf, Page<T> page, BiConsumer<FriendlyByteBuf, T> write) {
        buf.writeVarLong(page.nextCursor());
        buf.writeVarInt(page.entries().size());
        for (T entry : page.entries()) write.accept(buf, entry);
    }

    static <T> Page<T> readPage(FriendlyByteBuf buf, Function<FriendlyByteBuf, T> read) {
        long cursor = buf.readVarLong();
        int count = buf.readVarInt();
        if (cursor < 0 || count < 0 || count > SpaceModels.MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid space response page");
        }
        var entries = new ArrayList<T>(count);
        for (int i = 0; i < count; i++) entries.add(read.apply(buf));
        return new Page<>(entries, cursor);
    }
}
