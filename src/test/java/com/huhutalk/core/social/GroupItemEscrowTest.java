package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.core.social.GroupItemEscrow.Delivery;
import com.huhutalk.core.social.GroupItemEscrow.Stage;
import com.huhutalk.network.GroupChatPayloads.Notice;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupItemEscrowTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final Member sender = player("Sender");
    private final Member recipient = player("Recipient");
    private final Member other = player("Other");
    private final Member outsider = player("Outsider");
    private final Member maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", recipient.actor().id());

    @Test public void targetedItemPublishesOnceAndOnlyOneAuthorizedActorReservesIt() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = create(store);
        var text = store.send(group, sender.actor(), null, UUID.randomUUID(), "old text").message();
        store.setMuted(group, recipient.actor(), true);
        UUID request = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> prepare(store, group, request, List.of(outsider.actor())));
        var prepared = prepare(store, group, request, List.of(maid.actor(), recipient.actor()));
        assertEquals(List.of(text), store.history(group, recipient.actor(), null, 0).messages());
        assertThrows(SecurityException.class, () -> store.item(group, recipient.actor(), prepared.id()));
        assertThrows(IllegalStateException.class, () -> store.send(group, sender.actor(), null, request, "collision"));

        var reopened = new GroupChatStore(world);
        var sent = reopened.finishItemSend(group, prepared, true);
        assertEquals(MessageType.ITEM, sent.message().type());
        assertEquals(prepared.id(), sent.message().attachment());
        assertEquals("Caption", sent.message().text());
        assertEquals(Notice.MENTION, GroupChatStore.notice(true, recipient.actor(), sent.targets()));
        assertEquals(Notice.NONE, GroupChatStore.notice(true, other.actor(), sent.targets()));
        assertThrows(SecurityException.class, () -> reopened.item(group, outsider.actor(), prepared.id()));
        assertThrows(SecurityException.class, () -> reopened.item(UUID.randomUUID(), recipient.actor(), prepared.id()));
        var open = reopened.item(group, recipient.actor(), prepared.id()).item();
        assertThrows(SecurityException.class, () -> reopened.reserveItem(group, open, delivery(other), 101));
        var forgedMaid = new Member(maid.actor(), maid.name(), other.actor().id());
        assertThrows(SecurityException.class, () -> reopened.reserveItem(group, open, delivery(forgedMaid), 101));

        var reserved = reopened.reserveItem(group, open, delivery(maid), 101);
        assertThrows(IllegalStateException.class, () -> reopened.reserveItem(group, open, delivery(recipient), 101));
        var restarted = new GroupChatStore(world);
        assertEquals(reserved, restarted.activeItems(group).getFirst());
        var claimed = restarted.finishItemDelivery(group, reserved, true, open.expires() + 1);
        assertEquals(Stage.CLAIMED, claimed.stage());
        assertFalse(restarted.activeItemGroups().contains(group));
        assertEquals(List.of(text, sent.message()), restarted.history(group, recipient.actor(), null, 0).messages());
        assertEquals(claimed, restarted.outgoing(group, sender.actor(), request, "Caption", List.of(0),
                List.of(maid.actor(), recipient.actor())));
    }

    @Test public void deadlineAndUnconfirmedDeliveryLeaveReturnOnlyForSenderAfterLeavingGroup() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = create(store);
        var prepared = prepare(store, group, UUID.randomUUID(), List.of());
        store.finishItemSend(group, prepared, true);
        var open = store.item(group, other.actor(), prepared.id()).item();
        assertEquals(72_100, open.expires());
        assertEquals(open, store.expireItem(group, open, 72_099));
        var interrupted = store.reserveItem(group, open, delivery(other), 72_099);
        store.remove(group, sender.actor(), sender.actor());

        var reopened = new GroupChatStore(world);
        var returning = reopened.finishItemDelivery(group, interrupted, false, 72_100);
        assertEquals(Stage.RETURN, returning.stage());
        assertThrows(IllegalStateException.class, () -> reopened.reserveItem(group, returning, delivery(other), 72_100));
        assertThrows(SecurityException.class, () -> reopened.item(group, sender.actor(), prepared.id()));
        assertEquals(returning, new GroupChatStore(world).activeItems(group).getFirst());
        var intent = reopened.reserveItem(group, returning, delivery(sender), 72_150);
        assertEquals(Stage.RETURNING, intent.stage());
        assertEquals(Stage.RETURN, reopened.finishItemDelivery(group, intent, false, 72_150).stage());
        var reloaded = new GroupChatStore(world);
        var recoverable = reloaded.activeItems(group).getFirst();
        var finalIntent = reloaded.reserveItem(group, recoverable, delivery(sender), 72_200);
        assertEquals(Stage.RETURNED, reloaded.finishItemDelivery(group, finalIntent, true, 72_200).stage());
        assertTrue(new GroupChatStore(world).activeItems(group).isEmpty());
    }

    @Test public void splitTransferKeepsOnePublicMessageAndIndependentDurableShares() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = create(store);
        var secondMaid = new Member(Actor.maid(UUID.randomUUID()), "Second", sender.actor().id());
        store.addMaids(sender.actor().id(), group, List.of(secondMaid.actor()), ignored -> secondMaid);
        var targets = List.of(maid.actor(), secondMaid.actor());
        var stacks = List.of(new PlayerItemMessage.Stack("minecraft:iron_ingot", 7, "{id:iron}"),
                new PlayerItemMessage.Stack("minecraft:gold_ingot", 3, "{id:gold}"));
        var prepared = store.prepareItem(group, sender.actor(), UUID.randomUUID(), "", List.of(0, 1),
                targets, stacks, 100, true);

        var sent = store.finishItemSend(group, prepared, true);
        var reopened = new GroupChatStore(world);
        var shares = reopened.itemShares(group, prepared);
        assertEquals(List.of(sent.message()), reopened.history(group, sender.actor(), null, 0).messages());
        assertEquals(List.of(4, 1), shares.getFirst().stacks().stream().map(PlayerItemMessage.Stack::count).toList());
        assertEquals(List.of(3, 2), shares.getLast().stacks().stream().map(PlayerItemMessage.Stack::count).toList());
        assertThrows(SecurityException.class, () -> reopened.reserveItem(group, shares.getFirst(), delivery(secondMaid), 101));
        var reserved = reopened.reserveItem(group, shares.getFirst(), delivery(maid), 101);
        reopened.finishItemDelivery(group, reserved, true, 101);
        var fact = reopened.identityRows(group, List.of(sent.message())).getFirst().attachmentFact();
        assertTrue(fact.contains("delivered"));
        assertTrue(fact.contains("delivery not confirmed"));
        assertNotNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), sent.message()));
        assertNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), sent.message()));
    }

    @Test public void unconfirmedDebitPublishesNothingAndAllowsRetry() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = create(store);
        UUID request = UUID.randomUUID();
        var prepared = prepare(store, group, request, List.of());
        var reopened = new GroupChatStore(world);
        assertNull(reopened.finishItemSend(group, prepared, false));
        assertTrue(reopened.history(group, recipient.actor(), null, 0).messages().isEmpty());
        assertEquals(prepared, prepare(reopened, group, request, List.of()));
    }

    private UUID create(GroupChatStore store) throws Exception {
        var members = Map.of(recipient.actor(), recipient, other.actor(), other, maid.actor(), maid);
        var group = store.create(sender, UUID.randomUUID(), "Items", List.of(recipient.actor(), other.actor()), members::get).group();
        store.addMaids(recipient.actor().id(), group.id(), List.of(maid.actor()), members::get);
        return group.id();
    }

    private GroupItemEscrow prepare(GroupChatStore store, UUID group, UUID request, List<Actor> targets) throws Exception {
        return store.prepareItem(group, sender.actor(), request, "Caption", List.of(0), targets,
                List.of(new PlayerItemMessage.Stack("minecraft:iron_ingot", 8, "{id:\"minecraft:iron_ingot\"}")), 100);
    }

    private static Member player(String name) { return new Member(Actor.player(UUID.randomUUID()), name, null); }
    private static Delivery delivery(Member recipient) {
        return new Delivery(recipient, recipient.actor().id(), UUID.randomUUID());
    }
}
