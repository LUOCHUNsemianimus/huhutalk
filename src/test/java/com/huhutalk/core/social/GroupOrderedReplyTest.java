package com.huhutalk.core.social;

import com.huhutalk.common.chat.ChatReplyUnits.Unit;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.MessageType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupOrderedReplyTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void sameTurnCommitsAllBubblesInOrderAndDoesNotReplayAfterReload() throws Exception {
        var root = temporary.newFolder().toPath();
        var store = new GroupChatStore(root);
        var player = Actor.player(UUID.randomUUID());
        var maid = Actor.maid(UUID.randomUUID());
        var member = new Member(maid, "Fox", player.id());
        var group = store.create(new Member(player, "Owner", null), UUID.randomUUID(), "Tea",
                List.of(maid), ignored -> member).group().id();
        var trigger = store.send(group, player, null, UUID.randomUUID(), "Tea?").message();
        var quote = store.maidReplyQuote(group, maid, player.id(), trigger);
        var request = UUID.randomUUID();
        var units = List.of(Unit.text("Oh? Yes!"), Unit.sticker(UUID.randomUUID().toString()), Unit.text("Let's go."));
        var batch = store.sendReply(group, maid, player.id(), request, "Oh? Yes!\nLet's go.", List.of(),
                quote, null, null, false, null, null, units);

        assertEquals(List.of("Oh? Yes!", "Let's go."), batch.messages().stream().map(row -> row.text()).toList());
        assertNotNull(batch.messages().getFirst().quote());
        assertNull(batch.messages().getLast().quote());
        assertEquals(3, batch.last().message().sequence());
        assertTrue(batch.messages().stream().allMatch(row -> request.equals(row.replyTurn())));

        store = new GroupChatStore(root);
        var replay = store.sendReply(group, maid, player.id(), request, "Oh? Yes!\nLet's go.", List.of(),
                quote, null, null, false, null, null, units);
        assertFalse(replay.last().appended());
        assertEquals(batch.last().message(), replay.last().message());
        assertTrue(store.hasCommittedPublicReply(group, request));
        assertEquals(4, store.send(group, player, null, UUID.randomUUID(), "Okay.").message().sequence());
    }

    @Test public void mediaBatchConsumesOneAutonomousSlotAndStaleTurnCannotPublish() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var budget = new SocialPolicyStore(world).groupEvents();
        budget.setLimit(2);
        var owner = Actor.player(UUID.randomUUID());
        var maid = Actor.maid(UUID.randomUUID());
        var member = new Member(maid, "Fox", owner.id());
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Farm",
                List.of(maid), ignored -> member).group().id();
        var png = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(
                new java.awt.image.BufferedImage(3, 3, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", png));
        var asset = store.sendMedia(group, owner, UUID.randomUUID(), MessageType.STICKER, "Cheers", png.toByteArray()).message();
        var request = UUID.randomUUID();
        long now = System.currentTimeMillis();
        var ticket = budget.reserve(request, group, now);
        assertTrue(budget.bind(ticket, request));
        var head = store.dialogueSnapshot(group);
        var active = store.bindIdleText(head, List.of(maid), GroupDialogueCycle.Quota.withoutLimits(),
                maid, request, UUID.randomUUID());
        var units = List.of(Unit.sticker(asset.attachment().toString()), Unit.text("Hooray! It's ready."));
        var batch = store.sendReply(group, maid, owner.id(), request, "Hooray! It's ready.", List.of(), null, null,
                active, false, null, null, units);
        var after = store.dialogueSnapshot(group);
        assertEquals(List.of(MessageType.STICKER, MessageType.TEXT),
                batch.messages().stream().map(row -> row.type()).toList());
        assertEquals(active.cycle().version() + 1, after.cycle().version());
        assertEquals(1, after.cycle().successfulTurns());
        var image = batch.messages().getFirst();
        assertArrayEquals(png.toByteArray(), store.readMedia(group, owner, image.sequence(), image.attachment()).bytes());

        var recovered = new SocialPolicyStore(world).groupEvents();
        recovered.recover(store);
        recovered.reconcile(ticket, store, true);
        assertEquals(new GroupEventBudget.Balance(2, 1, 1), recovered.balance(now));

        var next = after.cycle().idleStep();
        var stale = store.bindIdleText(after, List.of(maid), null, maid, next, UUID.randomUUID());
        var player = store.send(group, owner, null, UUID.randomUUID(), "Wait!").message();
        assertThrows(RuntimeException.class, () -> store.sendReply(group, maid, owner.id(), next, "Old reply",
                List.of(), null, null, stale, false, null, null, List.of(Unit.text("Old reply"))));
        assertEquals(player.sequence(), store.dialogueSnapshot(group).ledgerThrough());
    }
}
