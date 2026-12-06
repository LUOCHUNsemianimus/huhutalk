package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.*;
import com.huhutalk.common.space.SpaceModels;
import org.junit.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class DemoSpaceMediaTest {
    private static UUID id(long n) { return new UUID(0, n); }
    private static byte[] png(int color) throws Exception {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, color);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", out));
        return out.toByteArray();
    }
    private static DemoSpaceSource source() {
        var source = new DemoSpaceSource();
        source.putActor(new Actor(id(1), ActorKind.PLAYER, "Player", null));
        return source;
    }
    @Test public void galleryAndRepliesPreserveMediaAndOriginalText() throws Exception {
        var source = source();
        byte[] bytes = png(123);
        byte[] original = bytes.clone();
        var first = new Media(bytes, false);
        bytes[0] = 0;
        first.png()[0] = 0;
        assertArrayEquals(original, first.png());
        assertEquals(first, new Media(original, false));
        assertEquals(first.hashCode(), new Media(original, false).hashCode());
        assertNotEquals(first, new Media(original, true));
        var list = new ArrayList<Media>();
        list.add(first);
        list.add(new Media(png(456), false));
        var post = new Post(id(2), id(1), 1, "", list);
        list.clear();
        source.putPost(post);
        assertEquals(2, source.detail(id(2)).post().images().size());
        String hash = source.detail(id(2)).post().images().getFirst().sha256();
        byte[] fetched = source.image(id(2), hash);
        assertArrayEquals(original, fetched);
        fetched[0] = 0;
        assertArrayEquals(original, source.image(id(2), hash));
        var sticker = new Media(png(789), true);
        source.putComment(new Comment(id(3), id(2), id(1), 2, "", null, sticker));
        source.putComment(new Comment(id(4), id(2), id(1), 3, "caption", id(3), first));
        source.putComment(new Comment(id(5), id(2), id(1), 4, "last", id(4)));
        assertEquals("", source.commentText(id(3)));
        assertEquals("caption", source.commentText(id(4)));
        assertEquals("[表情]", source.comments(id(2)).getFirst().text());
        assertTrue(source.commentMedia(id(3)).sticker());
        assertNull(source.commentMedia(id(5)));
        assertArrayEquals(sticker.png(), source.image(id(2), source.commentMedia(id(3)).sha256()));
        assertEquals(id(4), source.comments(id(2)).get(2).replyTo().id());
        long rev = source.revision();
        source.putPost(new Post(id(2), id(1), 1, "", List.of(new Media(original, false), new Media(png(456), false))));
        source.putComment(new Comment(id(3), id(2), id(1), 2, "", null, new Media(png(789), true)));
        assertEquals(rev, source.revision());
        source.putPost(new Post(id(6), id(1), 5, "other"));
        assertNull(source.image(id(6), hash));
        assertThrows(IllegalArgumentException.class, () -> source.putComment(new Comment(id(7), id(6), id(1), 6, "", id(3), first)));
        assertTrue(source.comments(id(6)).isEmpty());
        source.close();
        assertThrows(IllegalStateException.class, () -> source.image(id(2), hash));
        assertThrows(IllegalStateException.class, () -> source.commentText(id(3)));
    }
    @Test public void rejectsInvalidMediaAndConflictsAtomically() throws Exception {
        var source = source();
        var good = new Media(png(1), false);
        var bad = new Media(new byte[]{1, 2, 3}, false);
        long rev = source.revision();
        assertThrows(RuntimeException.class, () -> source.putPost(new Post(id(2), id(1), 1, "", List.of(good, bad))));
        assertEquals(rev, source.revision());
        assertThrows(IllegalArgumentException.class, () -> source.detail(id(2)));
        byte[] truncated = Arrays.copyOf(good.png(), 33);
        assertThrows(RuntimeException.class, () -> source.putPost(new Post(id(2), id(1), 1, "", List.of(new Media(truncated, false)))));
        assertThrows(RuntimeException.class, () -> source.putPost(new Post(id(2), id(1), 1, "", List.of(new Media(new byte[1_000_001], false)))));
        var nine = new ArrayList<Media>();
        for (int i = 0; i < 9; i++) nine.add(good);
        source.putPost(new Post(id(2), id(1), 1, "", nine));
        assertEquals(9, source.detail(id(2)).post().images().size());
        rev = source.revision();
        nine.add(good);
        assertThrows(IllegalArgumentException.class, () -> source.putPost(new Post(id(3), id(1), 1, "", nine)));
        assertThrows(IllegalArgumentException.class, () -> source.putPost(new Post(id(3), id(1), 1, "", List.of(good, new Media(good.png(), true)))));
        assertThrows(IllegalArgumentException.class, () -> source.putPost(new Post(id(2), id(1), 1, "conflict")));
        assertThrows(RuntimeException.class, () -> source.putComment(new Comment(id(4), id(2), id(1), 2, "", null, bad)));
        assertEquals(rev, source.revision());
        assertTrue(source.comments(id(2)).isEmpty());
        source.putPost(new Post(id(3), id(1), 1, "", List.of(new Media(good.png(), true))));
        assertTrue(source.detail(id(3)).post().image().sticker());
    }
    @Test public void fullOrderedLikesMatchPreviewAndClose() {
        var source = source();
        source.putPost(new Post(id(2), id(1), 1, "post"));
        for (int i = 10; i < 22; i++) {
            source.putActor(new Actor(id(i), ActorKind.PLAYER, "actor" + i, null));
            source.like(id(2), id(i));
        }
        long rev = source.revision();
        source.like(id(2), id(10));
        assertEquals(rev, source.revision());
        var all = source.likers(id(2));
        assertEquals(12, all.size());
        assertEquals("actor10", all.getFirst().name());
        assertEquals(12, source.detail(id(2)).likeCount());
        assertEquals(all.subList(0, SpaceModels.MAX_LIKER_PREVIEW), source.detail(id(2)).likers());
        assertThrows(IllegalArgumentException.class, () -> source.like(id(2), id(99)));
        assertEquals(rev, source.revision());
        source.close();
        assertThrows(IllegalStateException.class, () -> source.likers(id(2)));
    }
}
