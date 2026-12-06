package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.Actor;
import com.huhutalk.api.phone.demo.DemoPhoneHost.ActorKind;
import com.huhutalk.api.phone.demo.DemoPhoneHost.Group;
import com.huhutalk.api.phone.demo.DemoPhoneHost.GroupMessage;
import com.huhutalk.common.chat.GroupChat;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class DemoGroupSourceTest {
    private static UUID id(long value) { return new UUID(0, value); }

    private static DemoGroupSource source() {
        var actors = new DemoSpaceSource();
        actors.putActor(new Actor(id(1), ActorKind.MAID, "Maid", null));
        actors.putActor(new Actor(id(2), ActorKind.PLAYER, "Player", null));
        actors.putActor(new Actor(id(3), ActorKind.PLAYER, "Other player", null));
        return new DemoGroupSource(actors);
    }

    @Test public void preservesMembersAndAppendsIndependentGroupsInInjectionOrder() {
        var source = source();
        var input = new ArrayList<>(List.of(id(1), id(3), id(2)));
        var mixed = new Group(id(10), "Mixed", input);
        input.clear();
        source.define(mixed);
        source.define(new Group(id(11), "Maids", List.of(id(1))));
        var first = source.view(id(10));
        var second = source.view(id(11));
        assertEquals(List.of(id(1), id(3), id(2)), first.definition().memberIds());
        assertEquals(id(3), first.self());
        assertNull(second.self());
        assertThrows(UnsupportedOperationException.class, () -> mixed.memberIds().clear());

        var firstEvent = new GroupMessage(id(20), id(10), id(1), 40, "Maid first");
        assertTrue(source.add(firstEvent));
        assertTrue(source.add(new GroupMessage(id(21), id(11), id(1), 20, "Other group")));
        assertTrue(source.add(new GroupMessage(id(22), id(10), id(3), 10, "Player second")));
        source.define(mixed);
        assertSame(first, source.view(id(10)));
        assertFalse(source.add(firstEvent));
        assertEquals(List.of("Maid first", "Player second"), first.messages().stream().map(GroupChat.Message::text).toList());
        assertEquals(List.of(1L, 2L), first.messages().stream().map(GroupChat.Message::sequence).toList());
        assertEquals(List.of("Other group"), second.messages().stream().map(GroupChat.Message::text).toList());
        assertThrows(UnsupportedOperationException.class, () -> first.messages().clear());
    }

    @Test public void rejectsInvalidWritesAtomicallyAndClearsOnClose() {
        var source = source();
        UUID groupId = id(10);
        UUID eventId = id(20);
        assertThrows(IllegalArgumentException.class, () -> source.define(new Group(groupId, "Empty", List.of())));
        assertThrows(IllegalArgumentException.class, () -> source.define(new Group(groupId, "Duplicate", List.of(id(1), id(1)))));
        assertThrows(IllegalArgumentException.class, () -> source.define(new Group(groupId, "Unknown", List.of(id(1), id(9)))));
        assertThrows(IllegalArgumentException.class, () -> source.define(new Group(groupId, " ", List.of(id(1)))));
        assertThrows(IllegalArgumentException.class,
                () -> source.define(new Group(groupId, "x".repeat(GroupChat.MAX_NAME + 1), List.of(id(1)))));
        source.define(new Group(groupId, "Valid", List.of(id(1))));
        var view = source.view(groupId);
        var groupConflict = assertThrows(IllegalArgumentException.class,
                () -> source.define(new Group(groupId, "Changed", List.of(id(1)))));
        assertTrue(groupConflict.getMessage().contains(groupId.toString()));
        assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, id(99), id(1), 1, "Unknown group")));
        assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, groupId, id(2), 1, "Outside group")));
        assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, groupId, id(9), 1, "Unknown author")));
        assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, groupId, id(1), 1, " ")));
        assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, groupId, id(1), 1, "x".repeat(GroupChat.MAX_TEXT + 1))));
        assertTrue(view.messages().isEmpty());
        var event = new GroupMessage(eventId, groupId, id(1), 1, "Valid");
        assertTrue(source.add(event));
        var eventConflict = assertThrows(IllegalArgumentException.class,
                () -> source.add(new GroupMessage(eventId, groupId, id(1), 1, "Conflict")));
        assertTrue(eventConflict.getMessage().contains(eventId.toString()));
        assertEquals(1, view.messages().size());

        source.close();
        assertTrue(view.messages().isEmpty());
        assertThrows(IllegalStateException.class, () -> source.add(event));
        assertThrows(IllegalStateException.class, () -> source.view(groupId));
        var next = source();
        next.define(view.definition());
        assertTrue(next.add(event));
    }
}
