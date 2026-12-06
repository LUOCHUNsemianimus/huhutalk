package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Comment;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Post;
import com.huhutalk.common.space.SpaceSubject;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class DemoSpaceSourceTest {
    private static UUID id(long value) { return new UUID(0, value); }

    @Test public void preservesAuthorOrderAndReplyTargetsAcrossUpdates() {
        var source = new DemoSpaceSource();
        var player = new Actor(id(1), ActorKind.PLAYER, "Player", null);
        var maid = new Actor(id(2), ActorKind.MAID, "Maid", null);
        source.putActor(player);
        source.putActor(maid);
        assertEquals(SpaceSubject.player(id(1)), source.subject(id(1)));
        assertEquals(SpaceSubject.maid(id(2).toString()), source.subject(id(2)));
        var post = new Post(id(3), id(1), 20, "First");
        source.putPost(post);
        var root = new Comment(id(4), id(3), id(2), 21, "Root", null);
        source.putComment(root);
        assertEquals(1, source.posts(source.subject(id(1))).getFirst().commentCount());
        source.putPost(new Post(id(5), id(2), 22, "Maid post"));
        source.putPost(new Post(id(6), id(1), 10, "Appended"));
        source.putComment(new Comment(id(7), id(3), id(1), 23, "Reply", id(4)));
        var secondReply = new Comment(id(8), id(3), id(2), 24, "Second reply", id(7));
        source.putComment(secondReply);
        long revision = source.revision();
        source.putPost(post);
        source.putComment(secondReply);
        assertFalse(source.putActor(maid));
        assertEquals(revision, source.revision());
        assertEquals(List.of(id(6), id(3)), source.posts(source.subject(id(1))).stream()
                .map(view -> view.post().id()).toList());
        assertEquals(id(5), source.posts(source.subject(id(2))).getFirst().post().id());
        assertEquals(3, source.detail(id(3)).commentCount());
        var rows = source.comments(id(3));
        assertEquals(List.of(id(4), id(7), id(8)), rows.stream().map(row -> row.id()).toList());
        assertEquals(id(4), rows.get(1).replyTo().id());
        assertEquals(source.subject(id(2)), rows.get(1).replyTo().author());
        assertEquals(id(7), rows.get(2).replyTo().id());
        assertEquals(rows.subList(1, 3), source.detail(id(3)).recentComments());
    }

    @Test public void rejectsInvalidAndConflictingEventsWithoutChangingState() {
        var source = new DemoSpaceSource();
        source.putActor(new Actor(id(1), ActorKind.PLAYER, "Player", null));
        source.putPost(new Post(id(2), id(1), 1, "First"));
        source.putPost(new Post(id(3), id(1), 2, "Second"));
        source.putComment(new Comment(id(4), id(2), id(1), 3, "Root", null));
        long revision = source.revision();
        assertThrows(IllegalArgumentException.class, () -> source.putPost(new Post(id(2), id(1), 1, "Conflict")));
        assertThrows(IllegalArgumentException.class, () -> source.putPost(new Post(id(5), id(9), 1, "Unknown")));
        assertThrows(IllegalArgumentException.class,
                () -> source.putComment(new Comment(id(6), id(9), id(1), 4, "Unknown post", null)));
        assertThrows(IllegalArgumentException.class,
                () -> source.putComment(new Comment(id(6), id(3), id(1), 4, "Cross post", id(4))));
        assertThrows(IllegalArgumentException.class,
                () -> source.putComment(new Comment(id(6), id(2), id(1), 4, "Unknown target", id(7))));
        assertThrows(IllegalArgumentException.class,
                () -> source.putComment(new Comment(id(4), id(2), id(1), 4, "Conflict", null)));
        assertEquals(revision, source.revision());
        assertEquals(1, source.detail(id(2)).commentCount());
        assertTrue(source.comments(id(3)).isEmpty());
        source.close();
        source.close();
        assertThrows(IllegalStateException.class, () -> source.putPost(new Post(id(5), id(1), 1, "Closed")));
        var next = new DemoSpaceSource();
        assertThrows(IllegalArgumentException.class, () -> next.subject(id(1)));
        assertTrue(next.posts(SpaceSubject.player(id(1))).isEmpty());
    }
}
