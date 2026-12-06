package com.huhutalk.client.space;

import com.huhutalk.api.phone.demo.DemoPhoneHost.*;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class DemoConversationSourceTest {
    @Test public void inboxIsIsolatedOrderedAndValidatedAtomically() {
        DemoSpaceSource actors = new DemoSpaceSource();
        UUID local = UUID.randomUUID(); actors.putActor(new Actor(local, ActorKind.PLAYER, "Local", null));
        List<Conversation> input = new ArrayList<>(); long now = System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            UUID peer = UUID.randomUUID(); actors.putActor(new Actor(peer, i == 0 ? ActorKind.MAID : ActorKind.PLAYER, "Peer" + i, null));
            var m = new ConversationMessage(UUID.randomUUID(), peer, MessageType.TEXT, "history" + i, now - 3000 + i);
            input.add(new Conversation(UUID.randomUUID(), local, peer, List.of(m)));
        }
        DemoConversationSource source = new DemoConversationSource(actors); source.load(input);
        assertEquals("history2", source.conversations().getFirst().messages().getLast().content());
        assertEquals("history0", source.conversations().getLast().messages().getLast().content());
        assertEquals(source.conversations(), source.conversations());
        var first = input.getFirst(); var message = first.messages().getFirst();
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(first, first)));
        var bad = new ConversationMessage(message.id(), UUID.randomUUID(), MessageType.TEXT, "bad", now);
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(new Conversation(first.id(), local, first.peerActorId(), List.of(bad)))));
        var duplicate = new ConversationMessage(message.id(), local, MessageType.TEXT, "duplicate", now);
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(new Conversation(first.id(), local, first.peerActorId(), List.of(message, duplicate)))));
        assertEquals(3, source.conversations().size());
        source.close(); assertThrows(IllegalStateException.class, source::conversations);
    }
    @Test public void filePayloadIsSnapshottedAndInvalidReplacementIsAtomic() {
        DemoSpaceSource actors = new DemoSpaceSource();
        UUID local = UUID.randomUUID(), peer = UUID.randomUUID();
        actors.putActor(new Actor(local, ActorKind.PLAYER, "Local", null));
        actors.putActor(new Actor(peer, ActorKind.MAID, "Peer", null));
        var item = new com.huhutalk.phone.ItemTransfer.Payload("transfer", new ArrayList<>(List.of(
                new com.huhutalk.phone.ItemTransfer.Preview("minecraft:stone", 12, "{id:stone}"),
                new com.huhutalk.phone.ItemTransfer.Preview("minecraft:diamond", 3, "{id:diamond}"))), 4, 2, true, "effect");
        var message = new ConversationMessage(UUID.randomUUID(), peer, MessageType.FILE, null, System.currentTimeMillis(), item);
        item.previews.getFirst().count = 99; item.previews.clear(); item.pending = -1;
        var copy = message.item();
        assertEquals(2, copy.previews.size()); assertEquals(12, copy.previews.getFirst().count);
        assertEquals("{id:diamond}", copy.previews.getLast().stackNbt);
        assertEquals(4, copy.total); assertEquals(2, copy.pending); assertTrue(copy.used); assertEquals("effect", copy.effectText);
        copy.previews.getFirst().stackNbt = "changed"; copy.total = 0;
        assertEquals("{id:stone}", message.item().previews.getFirst().stackNbt); assertEquals(4, message.item().total);
        var source = new DemoConversationSource(actors);
        var conversation = new Conversation(UUID.randomUUID(), local, peer, List.of(message)); source.load(List.of(conversation));
        var invalid = message.item(); invalid.pending = 5;
        var bad = new ConversationMessage(UUID.randomUUID(), peer, MessageType.FILE, null, System.currentTimeMillis(), invalid);
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(new Conversation(conversation.id(), local, peer, List.of(bad)))));
        invalid.pending = 0; invalid.previews.getFirst().count = 0;
        var badPreview = new ConversationMessage(UUID.randomUUID(), peer, MessageType.FILE, null, System.currentTimeMillis(), invalid);
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(new Conversation(conversation.id(), local, peer, List.of(badPreview)))));
        var wrongType = new ConversationMessage(UUID.randomUUID(), peer, MessageType.TEXT, "text", System.currentTimeMillis(), message.item());
        assertThrows(IllegalArgumentException.class, () -> source.load(List.of(new Conversation(conversation.id(), local, peer, List.of(wrongType)))));
        assertEquals(conversation.id(), source.conversations().getFirst().id());
    }
}
