package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.ChatReplyUnits.Unit;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.huhutalk.network.GroupMediaOutletPayloads.Kind.*;
import static org.junit.Assert.*;

public class GroupChatStoreTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private final Member alice = player("Alice");
    private final Member bob = player("Bob");
    private final Member outsider = player("Outsider");
    private final Member first = maid("First", alice);
    private final Member second = maid("Second", bob);

    @Test public void imageFactsBecomeVisibleOnceAndOlderRecognitionCannotTakeOver() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Picture", List.of(first.actor()), ignored -> first).group().id();
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", png);
        var firstImage = store.sendMedia(group, alice.actor(), UUID.randomUUID(),
                GroupChat.MessageType.IMAGE, "Look here", png.toByteArray()).message();
        assertNull(store.admitSmartInput(store.dialogueSnapshot(group), firstImage));
        store.saveImageDescription(group, firstImage, "A yellow tea cup");
        var reopened = new GroupChatStore(world);
        assertEquals("Visual description: A yellow tea cup",
                reopened.identityRows(group, List.of(firstImage)).get(0).attachmentFact());
        assertNotNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), firstImage));
        assertNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), firstImage));

        var delayed = reopened.sendMedia(group, alice.actor(), UUID.randomUUID(),
                GroupChat.MessageType.IMAGE, "", png.toByteArray()).message();
        var newer = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "Different topic").message();
        reopened.saveImageDescription(group, delayed, "A glass of water");
        assertNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), delayed));
        assertNotNull(reopened.admitSmartInput(reopened.dialogueSnapshot(group), newer));
        assertThrows(SecurityException.class, () -> reopened.history(group, outsider.actor(), null, 0));
    }

    @Test public void orderedReplyCommitsOnceAndRejectsConflictingReplay() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var actor = first.actor();
        var maids = List.of(actor);
        var group = store.create(alice, UUID.randomUUID(), "Dialogue", maids, ignored -> first).group().id();
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", output));
        var png = output.toByteArray();
        var sticker = store.sendMedia(group, alice.actor(), UUID.randomUUID(),
                GroupChat.MessageType.STICKER, "", png).message();
        var prompt = store.send(group, alice.actor(), null, UUID.randomUUID(), "Good news!").message();
        store.startOrdinaryContext(store.admitSmartInput(store.dialogueSnapshot(group), prompt), prompt, maids, 0, 0, 0);
        var request = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(group), actor, operation, request, prompt);
        var quote = GroupChatStore.archiveId(group, prompt.sequence());
        var missing = Unit.sticker(UUID.randomUUID().toString());
        var units = List.of(Unit.text("Great!"), missing, Unit.sticker(sticker.attachment().toString()),
                Unit.text("Tell me more."));

        assertThrows(SecurityException.class, () -> store.sendReplyUnits(bound, actor, first.owner(), request,
                UUID.randomUUID(), units, List.of(), quote, false, false));
        assertEquals(bound, store.dialogueSnapshot(group));
        var batch = store.sendReplyUnits(bound, actor, first.owner(), request, operation, units, List.of(),
                quote, false, false);
        assertEquals(List.of("Great!", "", "Tell me more."), batch.stream().map(row -> row.message().text()).toList());
        var copied = batch.get(1).message();
        assertEquals(GroupChat.MessageType.STICKER, copied.type());
        var reopened = new GroupChatStore(world);
        assertArrayEquals(png, reopened.readMedia(group, alice.actor(), copied.sequence(), copied.attachment()).bytes());
        var committed = reopened.dialogueSnapshot(group);
        assertEquals(prompt.sequence() + 3, committed.ledgerThrough());
        assertEquals(1, committed.cycle().successfulTurns());
        assertTrue(reopened.sendReplyUnits(bound, actor, first.owner(), request, operation, units, List.of(),
                quote, false, false).stream().noneMatch(GroupChatStore.Sent::appended));
        assertThrows(IllegalStateException.class, () -> reopened.sendReplyUnits(bound, actor, first.owner(),
                request, operation, List.of(Unit.text("Great!")), List.of(), quote, false, false));
        assertEquals(committed, reopened.dialogueSnapshot(group));
    }

    @Test public void directedStickerCommitsWithDialogueAndReplaysAsGroupMedia() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var maids = List.of(first.actor());
        var group = store.create(alice, UUID.randomUUID(), "Dialogue", maids, ignored -> first).group().id();
        var other = store.create(alice, UUID.randomUUID(), "Other", maids, ignored -> first).group().id();
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", output));
        var png = output.toByteArray();
        var type = GroupChat.MessageType.STICKER;
        var asset = store.sendMedia(group, alice.actor(), UUID.randomUUID(), type, "Cheers", png).message();
        var foreign = store.sendMedia(other, alice.actor(), UUID.randomUUID(), type, "", png).message();
        assertEquals(Map.of(asset.attachment(), "Cheers"), store.directorStickers(group, first.actor(), first.owner()));

        var prompt = store.send(group, alice.actor(), null, UUID.randomUUID(), "Good news!").message();
        var checkpoint = store.admitSmartInput(store.dialogueSnapshot(group), prompt);
        store.startOrdinaryContext(checkpoint, prompt, maids, 0, 0, 0);
        var quote = GroupChatStore.archiveId(group, prompt.sequence());
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(group), first.actor(), UUID.randomUUID(), request, prompt);
        var posted = store.send(group, first.actor(), first.owner(), request, "Great!", List.of(),
                quote, null, bound, false, prompt, asset.attachment()).message();
        var reopened = new GroupChatStore(world);
        var committed = reopened.dialogueSnapshot(group);
        assertEquals(type, posted.type());
        assertEquals(prompt.sequence() + 1, posted.sequence());
        assertEquals(posted.sequence(), committed.cycle().committedThrough());
        assertEquals(1, committed.cycle().successfulTurns());
        assertArrayEquals(png, reopened.readMedia(group, alice.actor(), posted.sequence(), posted.attachment()).bytes());
        assertFalse(reopened.send(group, first.actor(), first.owner(), request, "Great!", List.of(),
                quote, null, bound, false, prompt, asset.attachment()).appended());
        assertEquals(committed, reopened.dialogueSnapshot(group));

        var secondRequest = UUID.randomUUID();
        var second = reopened.bindDialogueReply(committed, first.actor(), UUID.randomUUID(), secondRequest, prompt);
        var fallback = reopened.send(group, first.actor(), first.owner(), secondRequest, "Nice work.", List.of(),
                quote, null, second, false, prompt, foreign.attachment()).message();
        assertEquals(GroupChat.MessageType.TEXT, fallback.type());
        assertEquals("Nice work.", fallback.text());

        var thirdRequest = UUID.randomUUID();
        var third = reopened.bindDialogueReply(reopened.dialogueSnapshot(group), first.actor(),
                UUID.randomUUID(), thirdRequest, prompt);
        var unknown = reopened.send(group, first.actor(), first.owner(), thirdRequest, "Well done.", List.of(),
                quote, null, third, false, prompt, UUID.randomUUID()).message();
        assertEquals(GroupChat.MessageType.TEXT, unknown.type());
        assertEquals("Well done.", unknown.text());
    }

    @Test public void smartInputSupersedesWaitingAndRejectsLateOrDuplicateWorkAcrossReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()),
                ignored -> first).group().id();
        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Topic").message();
        store.startHighProfile(store.dialogueSnapshot(id), prompt, List.of(first.actor()));
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(),
                UUID.randomUUID(), request, prompt);
        store.send(id, first.actor(), first.owner(), request, "Which option?", List.of(),
                GroupChatStore.archiveId(id, prompt.sequence()), null, bound, true);
        var waiting = store.dialogueSnapshot(id).cycle();
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.state());

        var incoming = store.send(id, alice.actor(), null, UUID.randomUUID(), "New topic").message();
        var checkpoint = store.admitSmartInput(store.dialogueSnapshot(id), incoming);
        assertEquals(waiting.id(), checkpoint.cycle().id());
        assertEquals(waiting.version() + 1, checkpoint.cycle().version());
        assertNull(checkpoint.cycle().paymentOperation());
        var cycle = store.startOrdinaryContext(checkpoint, incoming, List.of(first.actor()), 0, 0, 0);
        assertEquals(waiting.id(), cycle.id());
        assertTrue(cycle.quota().unbounded());
        var firstStep = UUID.randomUUID();
        var firstBound = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(),
                UUID.randomUUID(), firstStep, incoming);
        var firstReply = store.send(id, first.actor(), first.owner(), firstStep, "First reply", List.of(),
                GroupChatStore.archiveId(id, incoming.sequence()), null, firstBound, false).message();
        var continued = store.dialogueSnapshot(id);
        assertEquals(firstReply.sequence(), continued.ledgerThrough());
        assertEquals(1, continued.cycle().successfulTurns());
        assertTrue(continued.cycle().mayBind(first.actor()));
        assertThrows(IllegalStateException.class, () -> store.bindDialogueReply(firstBound, first.actor(),
                UUID.randomUUID(), UUID.randomUUID(), incoming));

        var late = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(),
                UUID.randomUUID(), UUID.randomUUID(), incoming);

        var newest = store.send(id, alice.actor(), null, UUID.randomUUID(), "Latest topic").message();
        var latest = store.admitSmartInput(store.dialogueSnapshot(id), newest);
        var reopened = new GroupChatStore(world);
        assertEquals(latest, reopened.dialogueSnapshot(id));
        assertNull(reopened.admitSmartInput(latest, newest));
        assertThrows(IllegalStateException.class, () -> reopened.send(id, first.actor(), first.owner(),
                late.cycle().activeRequest(), "Late", List.of(), GroupChatStore.archiveId(id, incoming.sequence()),
                null, late, false));
        assertEquals(5, reopened.history(id, alice.actor(), null, 0).messages().size());
    }

    @Test public void simulatedPublicRepliesCommitInOrderAndDoNotAdvanceOnDuplicate() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var second = maid("Second", alice);
        var actors = List.of(first.actor(), second.actor());
        var group = store.create(alice, UUID.randomUUID(), "Group", actors,
                actor -> actor.equals(first.actor()) ? first : second).group().id();
        var source = store.send(group, alice.actor(), null, UUID.randomUUID(), "Topic").message();
        store.startOrdinaryContext(store.dialogueSnapshot(group), source, actors, 2, 2, 1);
        var firstRequest = UUID.randomUUID();
        var firstOperation = UUID.randomUUID();
        var firstBinding = store.bindOrdinaryReply(store.dialogueSnapshot(group), first.actor(),
                firstOperation, firstRequest, source, source.sequence());
        var response = """
                {"messages":[{"type":"text","text":"First."},{"type":"text","text":"Your turn."}],"nextActor":"%s"}
                """.formatted(second.actor().id());
        var reply = GroupChatScheduler.commitOrdinaryResult(store, firstBinding, first, firstRequest,
                firstOperation, response, List.of(second.actor().id()));
        assertEquals(second.actor(), reply.next());
        assertEquals(List.of("First.", "Your turn."),
                reply.messages().stream().map(sent -> sent.message().text()).toList());
        var committed = store.dialogueSnapshot(group);
        assertFalse(committed.cycle().mayBind(first.actor()));
        assertTrue(committed.cycle().mayBind(second.actor()));
        assertNull(GroupChatScheduler.commitOrdinaryResult(store, firstBinding, first, firstRequest,
                firstOperation, response, List.of(second.actor().id())).next());
        assertEquals(committed, store.dialogueSnapshot(group));
        var history = store.directorWindow(group, second, ignored -> true);
        assertEquals("Your turn.", history.messages().get(history.messages().size() - 1).text());
        var secondRequest = UUID.randomUUID();
        var secondOperation = UUID.randomUUID();
        var secondBinding = store.bindOrdinaryReply(committed, second.actor(), secondOperation, secondRequest,
                source, committed.ledgerThrough());
        var last = GroupChatScheduler.commitOrdinaryResult(store, secondBinding, second, secondRequest,
                secondOperation, "Second.", List.of());
        assertNull(last.next());
        assertEquals(committed.ledgerThrough(), last.messages().get(0).message().quote().sequence());
        var ended = store.dialogueSnapshot(group).cycle();
        assertEquals(2, ended.successfulTurns());
        assertEquals(GroupDialogueCycle.State.ENDED, ended.state());
    }

    @Test public void imageDescriptionIsProjectedOnlyForVisibleOriginalMessage() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var group = store.create(alice, UUID.randomUUID(), "Pictures", List.of(first.actor()),
                ignored -> first).group().id();
        var png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", png));
        var source = store.sendMedia(group, alice.actor(), UUID.randomUUID(),
                GroupChat.MessageType.IMAGE, "Caption", png.toByteArray()).message();
        var history = store.authorizedHistory(group, first, List.of(first), 0, source.sequence()).messages();
        var row = history.get(0);
        assertNull(store.directorImageDescription(group, alice.actor(), row));

        store.saveImageDescription(group, source, "A red\nflower");
        var line = GroupChatIdentityProjection.lines(history, first.actor()).get(0);
        var described = line.withImageDescription(store.directorImageDescription(group, alice.actor(), row));
        assertEquals("A red flower", described.imageDescription());
        assertEquals(source.text(), described.text());
        assertEquals(source.sequence(), described.sequence());
        assertThrows(SecurityException.class, () -> store.directorImageDescription(group, outsider.actor(), row));
        assertEquals(List.of(source), store.history(group, alice.actor(), null, 0).messages());
        assertArrayEquals(png.toByteArray(),
                store.readMedia(group, alice.actor(), source.sequence(), source.attachment()).bytes());
        store.clear(group, alice.actor(), source.sequence());
        assertNull(store.directorImageDescription(group, alice.actor(), row));
    }

    @Test public void callRecordsKeepTheHostAndSessionAcrossReopenAndHistoryClear() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Calls", List.of(bob.actor(), first.actor()),
                actor -> actor.equals(bob.actor()) ? bob : first).group().id();
        var old = store.send(group, bob.actor(), null, UUID.randomUUID(), "Before call").message();
        var call = UUID.randomUUID();
        assertNull(store.recordCall(group, call, outsider.actor().id(), 1));
        var record = store.recordCall(group, call, alice.actor().id(), 3661).message();
        assertEquals(GroupChat.MessageType.CALL_RECORD, record.type());
        assertEquals(call, record.attachment());
        assertEquals(alice.actor(), record.sender());
        assertEquals("01:01:01", record.text());
        assertEquals(List.of(old.sequence()), historySequences(
                store.authorizedHistory(group, first, List.of(first), 0, record.sequence())));
        assertEquals(0, store.inbox(bob.actor(), null).get(0).unread());

        var reopened = new GroupChatStore(world);
        assertNull(reopened.recordCall(group, call, bob.actor().id(), 5));
        assertEquals(List.of(old, record), reopened.history(group, bob.actor(), null, 0).messages());
        reopened.clear(group, bob.actor(), record.sequence());
        assertNull(reopened.recordCall(group, call, alice.actor().id(), 5));
        assertTrue(reopened.history(group, bob.actor(), null, 0).messages().isEmpty());

        reopened.remove(group, alice.actor(), alice.actor());
        var brief = reopened.recordCall(group, UUID.randomUUID(), alice.actor().id(), 0).message();
        assertEquals(alice.actor(), brief.sender());
        assertEquals("00:00", brief.text());
        assertEquals(record.sequence() + 1, brief.sequence());
        assertNull(reopened.remove(group, bob.actor(), bob.actor()));
        assertNull(new GroupChatStore(world).recordCall(group, UUID.randomUUID(), alice.actor().id(), 10));
    }

    @Test public void eventReceiptRequiresPersistedPublicMaidTextAndSurvivesUtcRollover() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Receipts", List.of(first.actor()),
                ignored -> first).group().id();
        var budget = new SocialPolicyStore(world).groupEvents();
        budget.setLimit(1);
        var event = UUID.randomUUID();
        var request = UUID.randomUUID();
        var ticket = budget.reserve(event, group, -1);
        assertNotNull(ticket);
        assertEquals("1969-12-31", ticket.day());
        assertEquals(0, budget.balance(-1).remaining());
        assertEquals(1, budget.balance(0).remaining());
        assertTrue(budget.bind(ticket, request));
        assertTrue(budget.bind(ticket, request));
        assertFalse(budget.bind(ticket, UUID.randomUUID()));
        store.send(group, alice.actor(), null, request, "Player text");
        var reopened = new SocialPolicyStore(world).groupEvents();
        var chat = new GroupChatStore(world);
        assertFalse(chat.hasCommittedPublicReply(group, request));
        reopened.recover(chat);
        assertEquals(0, reopened.balance(-1).used());

        store.send(group, first.actor(), alice.actor().id(), request, "Maid reply");
        var file = world.resolve("huhutalk_group_chat").resolve(group + ".json");
        var publicLedger = Files.readString(file);
        var privateLedger = JsonParser.parseString(publicLedger).getAsJsonObject();
        var permission = new com.google.gson.JsonObject();
        permission.addProperty("owner", first.owner().toString());
        permission.addProperty("maid", first.actor().id().toString());
        permission.addProperty("revision", UUID.randomUUID().toString());
        privateLedger.getAsJsonArray("entries").get(1).getAsJsonObject().add("privatePermission", permission);
        Files.writeString(file, privateLedger.toString());
        reopened.recover(chat);
        assertEquals(0, reopened.balance(-1).used());

        Files.writeString(file, publicLedger);
        reopened.recover(chat);
        reopened.reconcile(ticket, chat, true);
        assertEquals(1, reopened.balance(-1).used());
        assertEquals(0, reopened.balance(0).used());
        var reloaded = new SocialPolicyStore(world).groupEvents();
        assertEquals(1, reloaded.balance(-1).used());
        assertNull(reloaded.reserve(event, group, 0));
    }

    @Test public void restartSettlesBoundOpeningOnceAndReleasesInterruptedTicket() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Opening", List.of(first.actor()),
                ignored -> first).group().id();
        var budget = new SocialPolicyStore(world).groupEvents();
        budget.setLimit(2);
        var snapshot = store.dialogueSnapshot(group);
        var request = GroupDialogueCycle.openingEvent(group, snapshot.ledgerThrough()).id();
        var ticket = budget.reserve(request, group, 0);
        assertTrue(budget.bind(ticket, request));
        var bound = store.startOpening(snapshot, first.actor(), UUID.randomUUID());
        assertTrue(store.send(group, first.actor(), first.owner(), request, "Hello", List.of(),
                null, null, bound).appended());
        assertNotNull(budget.reserve(UUID.randomUUID(), UUID.randomUUID(), 0));
        assertEquals(0, budget.balance(0).remaining());

        var reopened = new SocialPolicyStore(world).groupEvents();
        var chat = new GroupChatStore(world);
        reopened.closeInterrupted(chat);
        reopened.closeInterrupted(chat);
        assertEquals(1, reopened.balance(0).used());
        assertEquals(1, reopened.balance(0).remaining());
    }

    @Test public void identityRowsResolveOnlyMatchingReferencesFromVisibleMessages() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var group = store.create(alice, UUID.randomUUID(), "Identity", List.of(bob.actor()), ignored -> bob).group().id();
        var source = store.send(group, alice.actor(), null, UUID.randomUUID(), "Visible text").message();
        var quote = new com.huhutalk.common.chat.ConversationArchive.Quote(
                GroupChatStore.archiveId(group, source.sequence()), source.sequence(), "Stale author", "Stale text");
        var reply = new Message(source.sequence() + 1, bob.actor(), "Reply", 1, GroupChat.MessageType.TEXT, null, quote);
        var resolved = store.identityRows(group, List.of(source, reply)).get(1);
        assertEquals(alice.actor(), resolved.quoteSender());
        assertEquals("Alice", resolved.quote().author());
        assertEquals("Visible text", resolved.quote().preview());

        var hidden = store.identityRows(group, List.of(reply)).get(0);
        assertNull(hidden.quote());
        assertNull(hidden.quoteSender());

        var wrongId = new com.huhutalk.common.chat.ConversationArchive.Quote(
                GroupChatStore.archiveId(UUID.randomUUID(), source.sequence()), source.sequence(), "Alice", "Visible text");
        var wrongReply = new Message(reply.sequence(), reply.sender(), reply.text(), reply.timestampMillis(),
                reply.type(), null, wrongId);
        var mismatched = store.identityRows(group, List.of(source, wrongReply)).get(1);
        assertNull(mismatched.quote());
        assertNull(mismatched.quoteSender());
    }

    @Test public void outletPacingSurvivesReopeningAndHistoryWritesWithoutCrossTypeBlocking() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Tempo", List.of(bob.actor()), ignored -> bob).group().id();
        var second = store.create(alice, UUID.randomUUID(), "Other", List.of(bob.actor()), ignored -> bob).group().id();
        var legacy = world.resolve("huhutalk_group_chat").resolve(group + ".json");
        var doc = JsonParser.parseString(Files.readString(legacy)).getAsJsonObject();
        doc.remove("outletTempo");
        Files.writeString(legacy, doc.toString());
        var original = Files.readString(legacy);

        assertTrue(store.tryClaimOutletTempo(group, PRIVATE, 100, 0));
        assertEquals(original, Files.readString(legacy));
        assertTrue(store.tryClaimOutletTempo(group, PRIVATE, 100, 3));
        assertTrue(store.tryClaimOutletTempo(group, VIDEO, 101, 3));
        assertTrue(store.tryClaimOutletTempo(group, SPACE, 102, 3));
        assertTrue(store.tryClaimOutletTempo(second, PRIVATE, 103, 3));
        store.send(group, alice.actor(), null, UUID.randomUUID(), "History survives");

        var reopened = new GroupChatStore(world);
        assertFalse(reopened.tryClaimOutletTempo(group, PRIVATE, 99, 3));
        assertFalse(reopened.tryClaimOutletTempo(group, PRIVATE, 159, 3));
        assertTrue(reopened.tryClaimOutletTempo(group, PRIVATE, 160, 3));
        assertFalse(reopened.tryClaimOutletTempo(group, VIDEO, 160, 3));
        assertTrue(reopened.tryClaimOutletTempo(group, VIDEO, 161, 3));
        assertFalse(reopened.tryClaimOutletTempo(group, SPACE, 161, 3));
        assertTrue(reopened.tryClaimOutletTempo(group, SPACE, 162, 3));
        assertThrows(IllegalArgumentException.class, () -> reopened.tryClaimOutletTempo(group, SPACE, 162, 3601));
        assertEquals("History survives", reopened.history(group, alice.actor(), null, 0).messages().get(0).text());
    }

    @Test public void spaceReferenceChecksAudienceAndReplaysAcrossStoreReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Space", List.of(bob.actor()), ignored -> bob).group().id();
        var request = UUID.randomUUID();
        var post = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> store.forwardPost(group, outsider.actor(), request, post, ignored -> true));
        assertThrows(SecurityException.class, () -> store.forwardPost(group, alice.actor(), request, post, ignored -> false));
        assertTrue(store.history(group, alice.actor(), null, 0).messages().isEmpty());

        var original = store.forwardPost(group, alice.actor(), request, post,
                audience -> audience.members().equals(List.of(alice, bob)));
        assertTrue(original.appended());
        var reopened = new GroupChatStore(world);
        assertFalse(reopened.forwardPost(group, alice.actor(), request, post, ignored -> true).appended());
        assertThrows(IllegalStateException.class, () ->
                reopened.forwardPost(group, alice.actor(), request, UUID.randomUUID(), ignored -> true));
        assertEquals(List.of(original.message()), reopened.history(group, bob.actor(), null, 0).messages());
        assertEquals(GroupChat.MessageType.SPACE_POST, original.message().type());
        assertEquals(post, original.message().attachment());
        assertEquals("", original.message().text());

        var visible = GroupSpaceForwardService.projection(original.message(), true, true);
        assertEquals(GroupChat.MessageType.SPACE_POST, visible.type());
        assertEquals(post, visible.attachment());
        var hidden = GroupSpaceForwardService.projection(original.message(), true, false);
        assertEquals(GroupChat.MessageType.SPACE_POST, hidden.type());
        assertEquals(GroupChat.UNAVAILABLE_SPACE_POST_ID, hidden.attachment());
        assertEquals(GroupChat.SPACE_POST_UNAVAILABLE, hidden.text());
        var legacy = GroupSpaceForwardService.projection(original.message(), false, true);
        assertEquals(GroupChat.MessageType.TEXT, legacy.type());
        assertNull(legacy.attachment());
        assertEquals(GroupChat.SPACE_POST_PLACEHOLDER, legacy.text());

        assertTrue(reopened.forwardPost(group, alice.actor(), UUID.randomUUID(), post, ignored -> true).appended());
        assertEquals(2, reopened.history(group, alice.actor(), null, 0).messages().size());
    }

    @Test public void creationGreetingPersistsAuthorizedSelectionAndInheritsForLaterJoins() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var request = UUID.randomUUID();
        var third = maid("Third", alice);
        var selection = List.of(third.actor(), bob.actor(), first.actor());
        var roster = Map.of(third.actor(), third, bob.actor(), bob, first.actor(), first);
        assertThrows(SecurityException.class, () ->
                store.create(alice, request, "Greetings", selection, actor -> null, false, true));
        assertTrue(store.createGreetingGroups().isEmpty());

        var id = store.create(alice, request, "Greetings", selection, roster::get, false, true).group().id();
        var reopened = new GroupChatStore(world);
        assertEquals(java.util.Set.of(id), reopened.createGreetingGroups());
        var wave = reopened.pendingGreetings(id, member -> true).get(0);
        assertEquals(request, wave.request());
        assertEquals(alice.actor().id(), wave.initiator());
        assertEquals(0, wave.joinedAfter());
        assertEquals(List.of(third, first), wave.newcomers());
        assertEquals(List.of(alice), wave.existing());
        assertTrue(wave.creationOrigin());
        assertFalse(reopened.create(alice, request, "Greetings", selection, actor -> null, false, true).changed());
        assertThrows(IllegalStateException.class, () ->
                reopened.create(alice, request, "Greetings", selection, roster::get));
        assertEquals(List.of(wave), reopened.pendingGreetings(id, member -> true));

        var fourth = maid("Fourth", alice);
        var fifth = maid("Fifth", alice);
        reopened.invite(alice.actor().id(), id, List.of(fourth.actor()), ignored -> fourth, request);
        reopened.addMaids(alice.actor().id(), id, List.of(fifth.actor()), ignored -> fifth, UUID.randomUUID());
        var waves = new GroupChatStore(world).pendingGreetings(id, member -> true);
        assertEquals(List.of(List.of(third, first), List.of(fourth), List.of(fifth)),
                waves.stream().map(GroupGreetingWave::newcomers).toList());
        assertEquals(List.of(true, false, false), waves.stream().map(GroupGreetingWave::creationOrigin).toList());
        assertNotEquals(wave.id(), waves.get(1).id());
    }

    @Test public void laterJoinCanReuseCreationRequestAtEmptyLedger() throws Exception {
        for (boolean optIn : List.of(false, true)) {
            var world = temporary.newFolder().toPath();
            var store = new GroupChatStore(world);
            var request = UUID.randomUUID();
            var selection = optIn ? bob : first;
            UUID id = store.create(alice, request, "Greetings", List.of(selection.actor()),
                    ignored -> selection, false, optIn).group().id();
            assertTrue(store.pendingGreetings(id, member -> true).isEmpty());
            var newcomer = maid("Newcomer", alice);
            if (optIn) {
                assertTrue(store.addMaids(alice.actor().id(), id, List.of(newcomer.actor()),
                        ignored -> newcomer, request).changed());
            } else {
                var settings = world.resolve("huhutalk_group_scheduling.json");
                GroupChatSchedulingSettings.load(world, true);
                var config = JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
                var overrides = new com.google.gson.JsonObject();
                overrides.addProperty(id.toString(), true);
                config.add("groupGreetingOverrides", overrides);
                Files.writeString(settings, config.toString());
                assertTrue(store.invite(alice.actor().id(), id, List.of(newcomer.actor()),
                        ignored -> newcomer, request).changed());
            }

            var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
            var document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            var row = document.getAsJsonArray("greetingWaves").get(0).getAsJsonObject();
            assertFalse(row.remove("creationOrigin").getAsBoolean());
            Files.writeString(file, document.toString());
            var waves = new GroupChatStore(world).pendingGreetings(id, member -> true);
            assertEquals(1, waves.size());
            var wave = waves.get(0);
            assertFalse(wave.creationOrigin());
            assertEquals(request, wave.request());
            assertEquals(0, wave.joinedAfter());
            assertEquals(List.of(newcomer), wave.newcomers());
        }
    }

    @Test public void maidJoinsPersistOrderedGreetingsAndRejectReplays() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Greetings", List.of(first.actor()),
                actor -> first).group().id();
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var legacy = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertFalse(store.createGreeting(id));
        legacy.remove("createGreeting");
        legacy.remove("greetingWaves");
        Files.writeString(file, legacy.toString());
        assertTrue(store.pendingGreetings(id, member -> true).isEmpty());

        var third = maid("Third", alice);
        var fourth = maid("Fourth", alice);
        var selected = List.of(fourth.actor(), third.actor(), first.actor());
        var roster = Map.of(third.actor(), third, fourth.actor(), fourth, first.actor(), first);
        var settings = world.resolve("huhutalk_group_scheduling.json");
        GroupChatSchedulingSettings.load(world, true);
        var config = JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
        var overrides = new com.google.gson.JsonObject();
        config.add("groupGreetingOverrides", overrides);
        overrides.addProperty(id.toString(), true);
        Files.writeString(settings, config.toString());
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Before joining");

        var request = UUID.randomUUID();
        assertThrows(SecurityException.class, () ->
                store.addMaids(alice.actor().id(), id, List.of(second.actor()), actor -> second, request));
        assertTrue(store.pendingGreetings(id, member -> true).isEmpty());
        assertTrue(store.addMaids(alice.actor().id(), id, selected, roster::get, request).changed());
        var reopened = new GroupChatStore(world);
        var wave = reopened.pendingGreetings(id, member -> true).get(0);
        assertEquals(id, wave.group());
        assertEquals(alice.actor().id(), wave.initiator());
        assertEquals(request, wave.request());
        assertEquals(1, wave.joinedAfter());
        assertEquals(List.of(fourth, third), wave.newcomers());
        assertEquals(List.of(alice, first), wave.existing());
        assertFalse(reopened.canSeeMessage(id, fourth.actor(), fourth.owner(), 1));
        assertFalse(reopened.addMaids(alice.actor().id(), id, selected, roster::get, request).changed());
        assertEquals(List.of(wave), reopened.pendingGreetings(id, member -> true));
        assertTrue(reopened.pendingGreetings(id, member -> !member.equals(third)).isEmpty());

        reopened.remove(id, alice.actor(), third.actor());
        assertFalse(reopened.addMaids(alice.actor().id(), id, selected, roster::get, request).changed());
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());
        assertTrue(reopened.addMaids(alice.actor().id(), id, selected, roster::get, UUID.randomUUID()).changed());
        var next = reopened.pendingGreetings(id, member -> true).get(0);
        assertNotEquals(wave.id(), next.id());
        assertEquals(List.of(third), next.newcomers());

        overrides.addProperty(id.toString(), false);
        Files.writeString(settings, config.toString());
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());
        var fifth = maid("Fifth", alice);
        assertTrue(reopened.addMaids(alice.actor().id(), id, List.of(fifth.actor()), actor -> fifth,
                UUID.randomUUID()).changed());
        overrides.addProperty(id.toString(), "true");
        Files.writeString(settings, config.toString());
        var sixth = maid("Sixth", alice);
        assertTrue(reopened.addMaids(alice.actor().id(), id, List.of(sixth.actor()), actor -> sixth,
                UUID.randomUUID()).changed());
        overrides.addProperty(id.toString(), true);
        Files.writeString(settings, config.toString());
        assertEquals(List.of(next), reopened.pendingGreetings(id, member -> true));
        reopened.remove(id, alice.actor(), alice.actor());
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());
    }

    @Test public void mixedInvitePersistsOnlyNewMaidsInSelectionOrder() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var inviter = alice.actor().id();
        var id = store.create(alice, UUID.randomUUID(), "Invites", List.of(first.actor()),
                actor -> first).group().id();
        GroupChatSchedulingSettings.load(world, true);
        var settings = world.resolve("huhutalk_group_scheduling.json");
        var config = JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
        var overrides = new com.google.gson.JsonObject();
        overrides.addProperty(id.toString(), true);
        config.add("groupGreetingOverrides", overrides);
        Files.writeString(settings, config.toString());

        var request = UUID.randomUUID();
        assertTrue(store.invite(inviter, id, List.of(bob.actor()), actor -> bob, request).changed());
        var reopened = new GroupChatStore(world);
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());

        var third = maid("Third", alice);
        var fourth = maid("Fourth", alice);
        var selected = List.of(fourth.actor(), outsider.actor(), third.actor(), first.actor());
        var roster = Map.of(fourth.actor(), fourth, outsider.actor(), outsider,
                third.actor(), third, first.actor(), first);
        assertThrows(SecurityException.class, () -> reopened.invite(inviter, id, selected,
                actor -> actor.equals(outsider.actor()) ? null : roster.get(actor), request));
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());
        assertNull(reopened.history(id, alice.actor(), null, 0).group().member(fourth.actor()));

        assertTrue(reopened.invite(inviter, id, selected, roster::get, request).changed());
        var persisted = new GroupChatStore(world);
        var waves = persisted.pendingGreetings(id, member -> true);
        assertEquals(1, waves.size());
        assertEquals(List.of(fourth, third), waves.get(0).newcomers());
        assertEquals(List.of(alice, first, bob), waves.get(0).existing());
        assertEquals(outsider, persisted.history(id, alice.actor(), null, 0).group().member(outsider.actor()));
        assertFalse(persisted.invite(inviter, id, selected, roster::get, request).changed());
        assertEquals(waves, persisted.pendingGreetings(id, member -> true));

        persisted.remove(id, alice.actor(), third.actor());
        var afterRemoval = new GroupChatStore(world);
        assertFalse(afterRemoval.invite(inviter, id, selected, roster::get, request).changed());
        assertNull(afterRemoval.history(id, alice.actor(), null, 0).group().member(third.actor()));
        assertTrue(afterRemoval.pendingGreetings(id, member -> true).isEmpty());
    }

    @Test public void joinCycleCommitsInOrderWithoutQuoteAndConsumesEventAcrossReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Greeting cycle", List.of(first.actor()),
                actor -> first).group().id();
        var third = maid("Third", alice);
        var fourth = maid("Fourth", alice);
        var roster = Map.of(third.actor(), third, fourth.actor(), fourth);
        var candidates = List.of(fourth.actor(), third.actor(), first.actor());
        var settings = world.resolve("huhutalk_group_scheduling.json");
        GroupChatSchedulingSettings.load(world, true);
        var config = JsonParser.parseString(Files.readString(settings)).getAsJsonObject();
        config.getAsJsonObject().add("groupGreetingOverrides", new com.google.gson.JsonObject());
        config.getAsJsonObject("groupGreetingOverrides").addProperty(id.toString(), true);
        Files.writeString(settings, config.toString());

        store.addMaids(alice.actor().id(), id, candidates.subList(0, 2), roster::get, UUID.randomUUID());
        var wave = store.pendingGreetings(id, member -> true).get(0);
        assertEquals(0, wave.joinedAfter());
        var snapshot = store.dialogueSnapshot(id);
        assertThrows(SecurityException.class,
                () -> store.bindGreeting(snapshot, wave, candidates, third.actor(), UUID.randomUUID()));
        var bound = store.bindGreeting(snapshot, wave, candidates, fourth.actor(), UUID.randomUUID());
        assertEquals(wave.id(), bound.cycle().id());
        assertEquals(0, bound.cycle().triggerSequence());
        var before = new GroupChatStore(world);
        assertTrue(before.pendingGreetings(id, member -> true).isEmpty());
        assertNull(before.recoverableGreeting(before.dialogueSnapshot(id)));
        var greeting = store.send(id, fourth.actor(), fourth.owner(), wave.step(fourth.actor()),
                "Hello!", List.of(), null, null, bound, false);
        assertNull(greeting.message().quote());
        assertFalse(store.send(id, fourth.actor(), fourth.owner(), wave.step(fourth.actor()),
                "Hello!", List.of(), null, null, bound, false).appended());
        var next = store.dialogueSnapshot(id);
        assertEquals(1, next.cycle().successfulTurns());
        assertEquals(greeting.message().sequence(), next.cycle().committedThrough());
        assertTrue(store.publicAuthorizedHistory(id, third, player -> true).messages().stream()
                .anyMatch(row -> row.sequence() == greeting.message().sequence()));
        var between = new GroupChatStore(world);
        assertEquals(next, between.dialogueSnapshot(id));
        assertEquals(wave, between.recoverableGreeting(next));
        assertTrue(between.pendingGreetings(id, member -> true).isEmpty());
        assertTrue(between.publicAuthorizedHistory(id, third, player -> true).messages().stream()
                .anyMatch(row -> row.sequence() == greeting.message().sequence()));
        var nextBound = between.bindGreeting(next, wave, candidates, third.actor(), UUID.randomUUID());
        assertEquals(wave.id(), nextBound.cycle().id());
        assertEquals(wave.step(third.actor()), nextBound.cycle().replyRequest());
        var inFlight = new GroupChatStore(world);
        assertNull(inFlight.recoverableGreeting(inFlight.dialogueSnapshot(id)));
        between.send(id, third.actor(), third.owner(), wave.step(third.actor()), "Glad to join!", List.of(),
                null, null, nextBound, false);
        var reopened = new GroupChatStore(world);
        var committed = reopened.dialogueSnapshot(id);
        assertEquals(2, committed.cycle().successfulTurns());
        assertEquals(wave.id(), committed.cycle().id());
        assertEquals(wave, reopened.recoverableGreeting(committed));
        reopened.send(id, alice.actor(), null, UUID.randomUUID(), "A new player message");
        var interrupted = reopened.dialogueSnapshot(id);
        assertNull(reopened.recoverableGreeting(interrupted));
        reopened.cancelLiveDialogue(interrupted);
        assertTrue(reopened.pendingGreetings(id, member -> true).isEmpty());
        assertThrows(SecurityException.class, () -> reopened.bindGreeting(reopened.dialogueSnapshot(id),
                wave, candidates, first.actor(), UUID.randomUUID()));
    }


    @Test public void firstOpeningCommitsWithoutQuoteAndPreservesWait() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()),
                actor -> first).group().id();
        var empty = store.dialogueSnapshot(id);
        var opening = store.startOpening(empty, first.actor(), UUID.randomUUID());
        assertEquals(0, opening.ledgerThrough());
        assertEquals(0, opening.cycle().successfulTurns());
        var sent = store.send(id, first.actor(), first.owner(), opening.cycle().activeRequest(),
                "Hello everyone", List.of(), null, null, opening, true);
        assertTrue(sent.appended());
        assertNull(sent.message().quote());
        var reopened = new GroupChatStore(world);
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(1, waiting.cycle().successfulTurns());
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        assertFalse(reopened.openingAvailable(waiting));
    }



    @Test public void abandonedOpeningIsConsumedAndCannotPostLate() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()),
                actor -> first).group().id();
        var pending = store.startOpening(store.dialogueSnapshot(id), first.actor(), UUID.randomUUID());
        var reopened = new GroupChatStore(world);
        reopened.cancelLiveDialogue(pending);
        var cancelled = reopened.dialogueSnapshot(id);
        assertEquals(0, cancelled.cycle().successfulTurns());
        assertFalse(reopened.openingAvailable(cancelled));
        assertThrows(IllegalStateException.class, () -> reopened.send(id, first.actor(), first.owner(),
                pending.cycle().activeRequest(), "Late", List.of(), null, null, pending));
        assertEquals(0, reopened.dialogueSnapshot(id).ledgerThrough());
    }


    @Test public void publicMentionsShareTriggerAndRefreshHistoryAfterEachCommit() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var last = maid("Last", alice);
        var members = List.of(first, other, last);
        var actors = members.stream().map(Member::actor).toList();
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", actors,
                actor -> members.get(actors.indexOf(actor))).group().id();
        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Start").message();
        var cycle = store.startPublicMentions(store.dialogueSnapshot(id), prompt, actors, 3, 1);
        var quote = GroupChatStore.archiveId(id, prompt.sequence());
        var firstRequest = UUID.randomUUID();
        var firstBound = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(), UUID.randomUUID(),
                firstRequest, prompt);
        var posted = store.send(id, first.actor(), first.owner(), firstRequest, "First reply",
                List.of(), quote, null, firstBound).message();
        var afterFirst = store.dialogueSnapshot(id);
        assertEquals(cycle.id(), afterFirst.cycle().id());
        assertEquals(posted.sequence(), afterFirst.cycle().committedThrough());
        var history = store.publicAuthorizedHistory(id, other, player -> true);
        assertTrue(history.messages().stream().anyMatch(row -> row.sequence() == posted.sequence()
                && row.text().equals("First reply")));

        var failedRequest = UUID.randomUUID();
        var failed = store.bindDialogueReply(afterFirst, other.actor(), UUID.randomUUID(), failedRequest, prompt);
        store.finishPublicMentionReply(failed);
        var afterFailure = store.dialogueSnapshot(id);
        assertEquals(1, afterFailure.cycle().successfulTurns());
        assertNull(afterFailure.cycle().pendingActor());
        assertThrows(SecurityException.class, () -> store.bindDialogueReply(afterFailure, other.actor(),
                UUID.randomUUID(), failedRequest, prompt));

        var lastRequest = UUID.randomUUID();
        var bound = store.bindDialogueReply(afterFailure, last.actor(), UUID.randomUUID(), lastRequest, prompt);
        store.finishPublicMentionReply(failed);
        assertEquals(bound, store.dialogueSnapshot(id));
        assertTrue(store.send(id, last.actor(), last.owner(), lastRequest, "Last reply",
                List.of(), quote, null, bound).appended());
        var reopened = new GroupChatStore(world).dialogueSnapshot(id);
        assertEquals(cycle.trigger(), reopened.cycle().trigger());
        assertEquals(cycle.id(), reopened.cycle().id());
        assertEquals(2, reopened.cycle().successfulTurns());
        assertEquals(Map.of(first.actor().id(), 1, last.actor().id(), 1), reopened.cycle().quota().used());
    }

    @Test public void pooledDialoguePersistsIndependentQuotasAndWait() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var members = List.of(first, maid("Second", alice), maid("Third", alice),
                maid("Fourth", alice), maid("Fifth", alice));
        var actors = members.stream().map(Member::actor).toList();
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", actors,
                actor -> members.get(actors.indexOf(actor))).group().id();
        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Start").message();
        var event = new GroupDialogueCycle.Event(id, UUID.randomUUID());
        var initial = store.dialogueSnapshot(id);
        assertThrows(IllegalArgumentException.class,
                () -> store.startDialogue(id, initial, event, "text", "Topic", actors, 4, 3));
        assertThrows(IllegalArgumentException.class,
                () -> store.startDialogue(id, initial, event, "text", "Topic", List.of(first.actor(), first.actor()), 5, 3));
        var cycle = store.startDialogue(id, initial, event, "text", "Topic", actors, 5, 3);
        for (int turn = 0; turn < 15; turn++) {
            var member = members.get(turn % members.size());
            var request = UUID.randomUUID();
            var operation = UUID.randomUUID();
            var active = new GroupChatStore(world);
            var before = active.dialogueSnapshot(id);
            var bound = active.bindDialogueReply(before, member.actor(), operation, request, prompt);
            assertEquals(operation, bound.cycle().paymentOperation());
            assertEquals(bound, new GroupChatStore(world).dialogueSnapshot(id));
            var quote = GroupChatStore.archiveId(id, prompt.sequence());
            var text = "Reply " + turn;
            assertThrows(IllegalStateException.class, () -> active.send(id, member.actor(), member.owner(),
                    request, text, List.of(), quote, null,
                    new GroupDialogueCycle.Snapshot(id, bound.cycle(), before.ledgerThrough() - 1)));
            var other = members.get((turn + 1) % members.size());
            assertThrows(SecurityException.class, () -> active.send(id, other.actor(), other.owner(),
                    request, text, List.of(), quote, null, bound));
            assertThrows(SecurityException.class, () -> active.bindDialogueReply(bound, other.actor(),
                    UUID.randomUUID(), UUID.randomUUID(), prompt));

            assertTrue(active.send(id, member.actor(), member.owner(), request, text,
                    List.of(), quote, null, bound, turn == 0).appended());
            var reopened = new GroupChatStore(world);
            var after = reopened.dialogueSnapshot(id);
            assertEquals(cycle.id(), after.cycle().id());
            assertEquals(turn + 1, after.cycle().successfulTurns());
            assertEquals(Integer.valueOf(turn / 5 + 1), after.cycle().quota().used().get(member.actor().id()));
            assertFalse(reopened.send(id, member.actor(), member.owner(), request, text,
                    List.of(), quote, null, bound).appended());
            assertEquals(after, reopened.dialogueSnapshot(id));
            if (turn == 0) {
                assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, after.cycle().state());
                assertThrows(IllegalStateException.class, () -> reopened.resumeDialogue(id, after,
                        alice.actor(), quote, prompt.sequence()));
                var later = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "Continue").message();
                var resumed = reopened.resumeDialogue(id, reopened.dialogueSnapshot(id), alice.actor(),
                        GroupChatStore.archiveId(id, later.sequence()), later.sequence());
                assertEquals(after.cycle().quota(), resumed.quota());
            }
            if (turn >= 10) {
                assertThrows(SecurityException.class, () -> reopened.bindDialogueReply(after, member.actor(),
                        UUID.randomUUID(), UUID.randomUUID(), prompt));
            }
        }
        assertEquals(GroupDialogueCycle.State.ENDED, store.dialogueSnapshot(id).cycle().state());
    }

    @Test public void highWaitBindsCommittedQuotedAnswerAcrossReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var second = maid("Second", alice);
        var actors = List.of(first.actor(), second.actor());
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", actors,
                actor -> actor.equals(first.actor()) ? first : second).group().id();
        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Topic").message();
        var cycle = store.startHighProfile(store.dialogueSnapshot(id), prompt, actors);
        var questionRequest = UUID.randomUUID();
        var questionBound = store.bindDialogueReply(store.dialogueSnapshot(id), second.actor(),
                UUID.randomUUID(), questionRequest, prompt);
        var question = store.send(id, second.actor(), second.owner(), questionRequest, "Which option?", List.of(),
                GroupChatStore.archiveId(id, prompt.sequence()), null, questionBound, true).message();

        var unquoted = store.send(id, alice.actor(), null, UUID.randomUUID(), "An aside").message();
        assertNull(store.highWaitQuestion(store.dialogueSnapshot(id), unquoted));
        assertEquals(new GroupChatStore.HighWaitQuestion(second.actor(), questionRequest),
                store.highWaitQuestion(store.dialogueSnapshot(id), unquoted, true));
        var intervening = store.send(id, alice.actor(), null, UUID.randomUUID(), "Another aside").message();
        assertNull(store.highWaitQuestion(store.dialogueSnapshot(id), intervening, true));
        var answerRequest = UUID.randomUUID();
        var answer = store.send(id, alice.actor(), null, answerRequest, "The first option", List.of(),
                GroupChatStore.archiveId(id, question.sequence()), null).message();
        var reopened = new GroupChatStore(world);
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(new GroupChatStore.HighWaitQuestion(second.actor(), questionRequest),
                reopened.highWaitQuestion(waiting, answer));
        var replyRequest = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> reopened.bindHighWaitAnswer(waiting, first.actor(),
                UUID.randomUUID(), replyRequest, answer));

        var bound = reopened.bindHighWaitAnswer(waiting, second.actor(), UUID.randomUUID(), replyRequest, answer);
        assertEquals(cycle.id(), bound.cycle().id());
        assertEquals(cycle.trigger(), bound.cycle().trigger());
        assertEquals(1, bound.cycle().successfulTurns());
        assertEquals(answer.sequence(), bound.cycle().triggerSequence());
        assertEquals(answer.sequence(), bound.cycle().committedThrough());
        assertThrows(IllegalStateException.class, () -> new GroupChatStore(world).bindHighWaitAnswer(waiting,
                second.actor(), UUID.randomUUID(), replyRequest, answer));

        var reply = reopened.send(id, second.actor(), second.owner(), replyRequest, "Understood", List.of(),
                GroupChatStore.archiveId(id, answer.sequence()), null, bound, true).message();
        assertEquals(question.sequence(), answer.quote().sequence());
        assertEquals(answer.sequence(), reply.quote().sequence());
        var after = new GroupChatStore(world).dialogueSnapshot(id);
        assertEquals(cycle.id(), after.cycle().id());
        assertEquals(2, after.cycle().successfulTurns());
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, after.cycle().state());
        assertNull(reopened.highWaitQuestion(after, answer));
    }

    @Test public void highWaitReceiptPreservesRequesterMaidAndPaymentType() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        var topic = store.send(id, alice.actor(), null, UUID.randomUUID(), "Topic").message();
        store.startHighProfile(store.dialogueSnapshot(id), topic, List.of(first.actor(), second.actor()));
        var request = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var pending = store.bindDialogueReply(store.dialogueSnapshot(id), second.actor(), operation, request, topic);
        var question = store.send(id, second.actor(), second.owner(), request, "Which option?", List.of(),
                GroupChatStore.archiveId(id, topic.sequence()), null, pending, true).message();
        var receipt = new GroupPaymentService.Entry(request, operation, id, null, Trigger.CONTEXT,
                alice.actor().id(), new Event(Source.GROUP_MESSAGE, topic.sequence()), second.actor().id(),
                GroupPaymentService.PayerType.SPONSOR, alice.actor().id(), 1, 1, 0, "local",
                GroupPaymentService.Stage.REPLY, "2026-12-12", 10, 1, GroupPaymentService.Status.SUCCEEDED,
                GroupPaymentService.Failure.NONE, 1, 2L, 3L, null);
        var adjacent = store.send(id, alice.actor(), null, UUID.randomUUID(), "First").message();
        var waiting = store.dialogueSnapshot(id);
        var link = store.highWaitQuestion(waiting, adjacent, true);
        assertNotNull(link);
        assertEquals(receipt, GroupChatScheduler.highWaitPayer(List.of(receipt), waiting, adjacent, link, true));
        assertNull(GroupChatScheduler.highWaitPayer(List.of(receipt, receipt), waiting, adjacent, link, true));
        assertNull(GroupChatScheduler.highWaitPayer(List.of(receipt), waiting, adjacent, link, false));
        var personal = new GroupPaymentService.Entry(request, operation, id, null, Trigger.EXPLICIT,
                alice.actor().id(), new Event(Source.GROUP_MESSAGE, topic.sequence()), second.actor().id(),
                GroupPaymentService.PayerType.PERSONAL, alice.actor().id(), 1, 1, 0, "local",
                GroupPaymentService.Stage.REPLY, "2026-12-12", 10, 1, GroupPaymentService.Status.SUCCEEDED,
                GroupPaymentService.Failure.NONE, 1, 2L, 3L, null);

        var quote = GroupChatStore.archiveId(id, question.sequence());
        var other = store.send(id, bob.actor(), null, UUID.randomUUID(), "Second", List.of(), quote, null).message();
        waiting = store.dialogueSnapshot(id);
        link = store.highWaitQuestion(waiting, other);
        assertNotNull(link);
        assertNull(GroupChatScheduler.highWaitPayer(List.of(personal), waiting, other, link, false));

        var answerId = UUID.randomUUID();
        var answer = store.send(id, alice.actor(), null, answerId, "First, exactly.", List.of(), quote, null).message();
        waiting = store.dialogueSnapshot(id);
        link = store.highWaitQuestion(waiting, answer);
        assertEquals(personal, GroupChatScheduler.highWaitPayer(List.of(personal), waiting, answer, link, false));
        assertNull(GroupChatScheduler.highWaitPayer(List.of(receipt), waiting, answer, link, false));
        var replay = store.send(id, alice.actor(), null, answerId, "First, exactly.", List.of(), quote, null);
        assertFalse(replay.appended());
        assertEquals(answer, replay.message());
    }

    @Test public void highWaitSuccessorCommitsSourceAndReplyBindingTogether() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var actor = first.actor();
        var actors = List.of(actor);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", actors, ignored -> first).group().id();
        var topic = store.send(id, alice.actor(), null, UUID.randomUUID(), "Topic").message();
        store.startHighProfile(store.dialogueSnapshot(id), topic, actors);
        var oldRequest = UUID.randomUUID();
        var old = store.bindDialogueReply(store.dialogueSnapshot(id), actor, UUID.randomUUID(), oldRequest, topic);
        store.send(id, actor, first.owner(), oldRequest, "Which option?", List.of(),
                GroupChatStore.archiveId(id, topic.sequence()), null, old, true);
        var previous = store.dialogueSnapshot(id);
        var source = store.send(id, alice.actor(), null, UUID.randomUUID(), "New topic").message();
        var waiting = store.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        var request = UUID.randomUUID();
        var operation = UUID.randomUUID();

        assertThrows(IllegalStateException.class,
                () -> store.startHighProfile(previous, source, actors, actor, operation, request));
        assertThrows(SecurityException.class,
                () -> store.startHighProfile(waiting, topic, actors, actor, operation, request));
        assertThrows(IllegalArgumentException.class,
                () -> store.startHighProfile(waiting, source, List.of(actor, actor), actor, operation, request));
        assertThrows(SecurityException.class,
                () -> store.startHighProfile(waiting, source, actors, actor, operation, oldRequest));
        assertEquals(waiting, new GroupChatStore(world).dialogueSnapshot(id));

        var successor = store.startHighProfile(waiting, source, actors, actor, operation, request);
        assertFalse(waiting.cycle().id().equals(successor.cycle().id()));
        assertEquals(actor, successor.cycle().pendingActor());
        assertEquals(operation, successor.cycle().paymentOperation());
        assertEquals(request, successor.cycle().replyRequest());
        assertEquals(source.sequence(), successor.cycle().triggerSequence());
        assertThrows(IllegalStateException.class,
                () -> store.startHighProfile(waiting, source, actors, actor, operation, request));
        assertThrows(IllegalStateException.class, () -> store.transitionDialogue(id, old, GroupDialogueCycle.State.ENDED));
        assertEquals(successor, new GroupChatStore(world).dialogueSnapshot(id));
    }


    @Test public void pooledDialoguePermissionChangeDoesNotCountAnUnwrittenReply() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()), actor -> first)
                .group().id();
        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Start").message();
        store.startDialogue(id, store.dialogueSnapshot(id), new GroupDialogueCycle.Event(id, UUID.randomUUID()),
                "text", "Topic", List.of(first.actor()), 5, 3);
        var request = UUID.randomUUID();
        var bound = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(), UUID.randomUUID(), request, prompt);
        store.remove(id, alice.actor(), first.actor());
        var reopened = new GroupChatStore(world);
        assertThrows(SecurityException.class, () -> reopened.send(id, first.actor(), first.owner(), request,
                "Unavailable", List.of(), GroupChatStore.archiveId(id, prompt.sequence()), null, bound));
        var after = reopened.dialogueSnapshot(id);
        assertEquals(prompt.sequence(), after.ledgerThrough());
        assertEquals(0, after.cycle().successfulTurns());
        assertTrue(after.cycle().quota().used().isEmpty());
        assertEquals(GroupDialogueCycle.State.ENDED,
                reopened.transitionDialogue(id, after, GroupDialogueCycle.State.ENDED).state());
    }

    @Test public void highIdleKeepsTheOpeningEventAndZeroPlayerTriggerBeyondOrdinaryQuota() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "High idle", List.of(first.actor()),
                actor -> first).group().id();
        var head = store.dialogueSnapshot(id);
        var event = GroupDialogueCycle.openingEvent(id, head.ledgerThrough());
        var budget = new SocialPolicyStore(world).groupEvents();
        var ticket = budget.reserve(event.id(), id, 0);
        assertTrue(budget.bind(ticket, event.id()));
        for (int step = 0; step < 5; step++) {
            var request = step == 0 ? event.id() : head.cycle().idleStep();
            var pending = store.bindIdleText(head, List.of(first.actor()),
                    step == 0 ? GroupDialogueCycle.Quota.withoutLimits() : null,
                    first.actor(), request, UUID.randomUUID());
            assertTrue(pending.cycle().highIdle());
            assertFalse(pending.cycle().highProfile());
            assertEquals(event, pending.cycle().trigger());
            assertEquals(0L, pending.cycle().triggerSequence());
            assertEquals(pending, new GroupChatStore(world).dialogueSnapshot(id));
            assertTrue(store.send(id, first.actor(), first.owner(), request, "Reply " + step,
                    List.of(), null, null, pending, step == 4).appended());
            head = store.dialogueSnapshot(id);
            assertEquals(step == 4 ? GroupDialogueCycle.State.WAITING_FOR_PLAYER
                    : GroupDialogueCycle.State.CONTINUING, head.cycle().state());
        }
        assertEquals(5, head.cycle().successfulTurns());
        var reopened = new SocialPolicyStore(world).groupEvents();
        reopened.closeInterrupted(store);
        reopened.closeInterrupted(store);
        assertEquals(1, reopened.balance(0).used());
        var incoming = store.send(id, alice.actor(), null, UUID.randomUUID(), "Player reply");
        store.cancelStalePlayerWait(store.dialogueSnapshot(id), incoming.message());
        assertEquals(GroupDialogueCycle.State.SUPERSEDED, store.dialogueSnapshot(id).cycle().state());
    }

    @Test public void highIdleCanBindAnotherCycleAfterSilenceAtTheSameWatermark() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var candidates = List.of(first.actor(), other.actor());
        var id = store.create(alice, UUID.randomUUID(), "Idle", candidates,
                actor -> actor.equals(first.actor()) ? first : other).group().id();
        var initial = store.dialogueSnapshot(id);
        assertEquals(0L, initial.ledgerThrough());
        var quota = GroupDialogueCycle.Quota.withoutLimits();
        var firstRequest = UUID.randomUUID();
        var firstOperation = UUID.randomUUID();
        var pending = store.bindIdleText(initial, candidates, quota, first.actor(), firstRequest, firstOperation);
        assertEquals(firstOperation, pending.cycle().paymentOperation());
        store.transitionDialogue(id, pending, GroupDialogueCycle.State.ENDED);

        var reopened = new GroupChatStore(world);
        var silent = reopened.dialogueSnapshot(id);
        assertEquals(initial.ledgerThrough(), silent.ledgerThrough());
        assertEquals(GroupDialogueCycle.State.ENDED, silent.cycle().state());
        assertEquals(0, silent.cycle().successfulTurns());
        assertThrows(SecurityException.class, () -> reopened.bindIdleText(silent, candidates, quota,
                first.actor(), firstRequest, UUID.randomUUID()));

        var nextRequest = UUID.randomUUID();
        var nextOperation = UUID.randomUUID();
        var next = reopened.bindIdleText(silent, candidates, quota, other.actor(), nextRequest, nextOperation);
        assertEquals(nextRequest, next.cycle().id());
        assertEquals(nextRequest, next.cycle().activeRequest());
        assertEquals(nextOperation, next.cycle().paymentOperation());
        assertEquals(next, new GroupChatStore(world).dialogueSnapshot(id));
        assertTrue(reopened.send(id, other.actor(), other.owner(), nextRequest, "A new topic",
                List.of(), null, null, next, true).appended());
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        assertEquals(1, waiting.cycle().successfulTurns());
        assertThrows(SecurityException.class, () -> reopened.bindIdleText(waiting, candidates, quota,
                first.actor(), UUID.randomUUID(), UUID.randomUUID()));
    }

    @Test public void idleTextPersistsQuotaAndReceiptsWithoutPlayerMessages() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var candidates = List.of(first.actor(), other.actor());
        var id = store.create(alice, UUID.randomUUID(), "Idle", candidates,
                actor -> actor.equals(first.actor()) ? first : other).group().id();
        var event = UUID.randomUUID();
        var quota = new GroupDialogueCycle.Quota(2, 2, Map.of());
        var initial = store.dialogueSnapshot(id);
        assertEquals(0L, initial.ledgerThrough());

        var head = initial;
        for (int step = 0; step < 4; step++) {
            var speaker = step % 2 == 0 ? first : other;
            var request = step == 0 ? event : head.cycle().idleStep();
            var pending = store.bindIdleText(head, candidates, step == 0 ? quota : null,
                    speaker.actor(), request, UUID.randomUUID());
            assertEquals(event, pending.cycle().trigger().id());
            assertEquals(pending, new GroupChatStore(world).dialogueSnapshot(id));
            var sent = store.send(id, speaker.actor(), speaker.owner(), request, "Reply " + step,
                    List.of(), null, null, pending);
            assertTrue(sent.appended());
            assertFalse(store.send(id, speaker.actor(), speaker.owner(), request, "Reply " + step,
                    List.of(), null, null, pending).appended());
            head = store.dialogueSnapshot(id);
            assertEquals(step + 1, head.cycle().successfulTurns());
            var listener = speaker.equals(first) ? other : first;
            assertTrue(store.publicAuthorizedHistory(id, listener, ignored -> true).messages().stream()
                    .anyMatch(row -> row.sequence() == sent.message().sequence()));
        }
        assertEquals(GroupDialogueCycle.State.ENDED, head.cycle().state());
        assertEquals(Map.of(first.actor().id(), 2, other.actor().id(), 2), head.cycle().quota().used());
        assertEquals(other.actor(), store.lastIdleTextActor(head));
        var abandoned = store.bindIdleText(head, candidates, quota, first.actor(), UUID.randomUUID(), UUID.randomUUID());
        var reopened = new GroupChatStore(world);
        reopened.cancelLiveDialogue(abandoned);
        var cancelled = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.CANCELLED, cancelled.cycle().state());
        assertThrows(SecurityException.class, () -> reopened.bindIdleText(cancelled, candidates, quota,
                first.actor(), abandoned.cycle().activeRequest(), UUID.randomUUID()));
        var replacement = reopened.bindIdleText(cancelled, candidates, quota,
                first.actor(), UUID.randomUUID(), UUID.randomUUID());
        reopened.remove(id, alice.actor(), other.actor());
        assertEquals(GroupDialogueCycle.State.CANCELLED, reopened.dialogueSnapshot(id).cycle().state());
        assertThrows(IllegalStateException.class, () -> reopened.send(id, first.actor(), first.owner(),
                replacement.cycle().activeRequest(), "Obsolete", List.of(), null, null, replacement));
    }

    @Test public void smartIdlePublishesInOrderAndPersistsInvitationAfterQuotaExhaustion() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var candidates = List.of(first.actor(), other.actor());
        var id = store.create(alice, UUID.randomUUID(), "Smart idle", candidates,
                actor -> actor.equals(first.actor()) ? first : other).group().id();
        var initial = store.dialogueSnapshot(id);
        var opener = UUID.randomUUID();
        var pending = store.bindIdleText(initial, candidates, new GroupDialogueCycle.Quota(2, 1, Map.of()),
                first.actor(), opener, UUID.randomUUID(), true);
        var opening = store.send(id, first.actor(), first.owner(), opener, "A public opening",
                List.of(), null, null, pending);
        assertEquals(1L, opening.message().sequence());
        var after = store.dialogueSnapshot(id);
        var next = after.cycle().idleStep();
        var invitation = store.bindIdleText(after, candidates, null, other.actor(), next, UUID.randomUUID(), true);
        var quote = GroupChatStore.archiveId(id, opening.message().sequence());
        assertTrue(store.send(id, other.actor(), other.owner(), next, "Would you join us?",
                List.of(), quote, null, invitation, true).appended());
        var reopened = new GroupChatStore(world);
        assertFalse(reopened.send(id, other.actor(), other.owner(), next, "Would you join us?",
                List.of(), quote, null, invitation, true).appended());
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(2L, waiting.ledgerThrough());
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        var player = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "New topic");
        reopened.cancelStalePlayerWait(reopened.dialogueSnapshot(id), player.message());
        assertEquals(GroupDialogueCycle.State.SUPERSEDED, reopened.dialogueSnapshot(id).cycle().state());
    }

    @Test public void liveDialogueCommitsReplyAndCountTogether() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor(), other.actor()),
                actor -> actor.equals(first.actor()) ? first : other).group().id();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "First").message();
        var beforeSend = store.send(id, alice.actor(), null, UUID.randomUUID(), "Extra context").message();
        var request = UUID.randomUUID();
        var pending = store.startLiveDialogue(store.dialogueSnapshot(id), request, trigger,
                first.actor(), UUID.randomUUID());
        assertEquals(beforeSend.sequence(), pending.ledgerThrough());
        assertEquals(trigger.sequence(), pending.cycle().triggerSequence());
        var reopened = new GroupChatStore(world);
        assertTrue(reopened.mayStartLiveDialogue(pending, UUID.randomUUID(), beforeSend, first.actor()));
        assertFalse(reopened.mayStartLiveDialogue(pending, request, trigger, first.actor()));
        assertFalse(reopened.mayStartLiveDialogue(pending, UUID.randomUUID(), trigger, first.actor()));
        var newer = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "First, new question").message();
        var quote = GroupChatStore.archiveId(id, trigger.sequence());
        assertThrows(IllegalStateException.class, () -> reopened.send(id, first.actor(), first.owner(),
                request, "Stale", List.of(), quote, null, pending));

        var next = UUID.randomUUID();
        var active = reopened.startLiveDialogue(reopened.dialogueSnapshot(id), next, newer,
                first.actor(), UUID.randomUUID());
        reopened.cancelLiveDialogue(pending);
        assertEquals(active, reopened.dialogueSnapshot(id));
        var newQuote = GroupChatStore.archiveId(id, newer.sequence());
        assertThrows(SecurityException.class, () -> reopened.send(id, other.actor(), other.owner(),
                next, "Wrong candidate", List.of(), newQuote, null, active));
        var sent = reopened.send(id, first.actor(), first.owner(), next, "Answer", List.of(), newQuote, null, active);
        assertTrue(sent.appended());
        assertEquals(newer.sequence(), sent.message().quote().sequence());

        reopened.cancelLiveDialogue(active);
        var restored = new GroupChatStore(world);
        var ended = restored.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.ENDED, ended.cycle().state());
        assertEquals(List.of(first.actor()), ended.cycle().candidates());
        assertEquals(1, ended.cycle().successfulTurns());
        assertEquals(sent.message().sequence(), ended.ledgerThrough());
        assertFalse(restored.send(id, first.actor(), first.owner(), next, "Answer",
                List.of(), newQuote, null, active).appended());
        assertEquals(ended, restored.dialogueSnapshot(id));
        assertFalse(restored.mayStartLiveDialogue(ended, request, trigger, first.actor()));
    }

    @Test public void livePublicReplyCommitsWaitAndResumesSameCycle() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()), actor -> first)
                .group().id();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "Pick a color").message();
        var origin = UUID.randomUUID();
        var active = store.startLiveDialogue(store.dialogueSnapshot(id), origin, trigger, first.actor(),
                UUID.randomUUID());
        var prompt = store.send(id, first.actor(), first.owner(), origin, "Which color?", List.of(),
                GroupChatStore.archiveId(id, trigger.sequence()), null, active, true).message();
        var reopened = new GroupChatStore(world);
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        assertEquals(prompt.sequence(), waiting.cycle().committedThrough());
        assertEquals(1, waiting.cycle().successfulTurns());
        var request = UUID.randomUUID();
        assertFalse(reopened.mayResumeLiveDialogue(waiting, request, trigger, first.actor()));

        var answer = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "Blue").message();
        var beforeResume = reopened.dialogueSnapshot(id);
        reopened.cancelStalePlayerWait(beforeResume, answer);
        assertEquals(beforeResume, reopened.dialogueSnapshot(id));
        var resumed = reopened.resumeLiveDialogue(reopened.dialogueSnapshot(id), request, answer,
                first.actor(), UUID.randomUUID());
        assertEquals(active.cycle().id(), resumed.cycle().id());
        assertEquals(origin, resumed.cycle().trigger().id());
        assertEquals(request, resumed.cycle().activeRequest());
        assertEquals(1, resumed.cycle().successfulTurns());
        var quote = GroupChatStore.archiveId(id, answer.sequence());
        assertTrue(reopened.send(id, first.actor(), first.owner(), request, "Blue it is", List.of(),
                quote, null, resumed).appended());
        var ended = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.ENDED, ended.cycle().state());
        assertEquals(2, ended.cycle().successfulTurns());
        assertFalse(reopened.send(id, first.actor(), first.owner(), request, "Blue it is", List.of(),
                quote, null, resumed).appended());
        assertEquals(ended, reopened.dialogueSnapshot(id));
    }

    @Test public void clearedQuestionAllowsNewTurnAfterReopen() throws Exception {
        stalePlayerWaitAllowsNewTurn(false);
    }

    @Test public void departedCandidateAllowsNewTurnAfterReopen() throws Exception {
        stalePlayerWaitAllowsNewTurn(true);
    }

    private void stalePlayerWaitAllowsNewTurn(boolean removeCandidate) throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var replacement = maid("Replacement", alice);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor(), replacement.actor()),
                actor -> actor.equals(first.actor()) ? first : replacement).group().id();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "Pick a color").message();
        var origin = UUID.randomUUID();
        var active = store.startLiveDialogue(store.dialogueSnapshot(id), origin, trigger, first.actor(),
                UUID.randomUUID());
        var prompt = store.send(id, first.actor(), first.owner(), origin, "Which color?", List.of(),
                GroupChatStore.archiveId(id, trigger.sequence()), null, active, true).message();
        if (removeCandidate) {
            store.remove(id, alice.actor(), first.actor());
        } else {
            store.clear(id, alice.actor(), prompt.sequence());
        }
        var reopened = new GroupChatStore(world);
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        reopened.cancelStalePlayerWait(waiting, trigger);
        assertEquals(waiting, reopened.dialogueSnapshot(id));

        var incoming = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "New question").message();
        assertThrows(IllegalStateException.class, () -> reopened.cancelStalePlayerWait(waiting, incoming));
        reopened.cancelStalePlayerWait(reopened.dialogueSnapshot(id), incoming);
        var cancelled = new GroupChatStore(world).dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.CANCELLED, cancelled.cycle().state());
        assertEquals(active.cycle().id(), cancelled.cycle().id());
        assertEquals(incoming.sequence(), cancelled.cycle().committedThrough());
        var candidate = removeCandidate ? replacement : first;
        var request = UUID.randomUUID();
        assertTrue(reopened.mayStartLiveDialogue(cancelled, request, incoming, candidate.actor()));
        if (!removeCandidate) {
            assertTrue(reopened.publicAuthorizedHistory(id, candidate, player -> true).messages().stream()
                    .noneMatch(row -> row.sequence() == prompt.sequence()));
        }
    }

    @Test public void closedGroupRejectsBoundLiveReplyAfterReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()), actor -> first)
                .group().id();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "Question").message();
        var request = UUID.randomUUID();
        var binding = store.startLiveDialogue(store.dialogueSnapshot(id), request, trigger, first.actor(),
                UUID.randomUUID());

        assertNull(store.remove(id, alice.actor(), alice.actor()));

        var reopened = new GroupChatStore(world);
        assertThrows(SecurityException.class, () -> reopened.dialogueSnapshot(id));
        assertThrows(SecurityException.class, () -> reopened.send(id, first.actor(), first.owner(), request,
                "Late reply", List.of(), GroupChatStore.archiveId(id, trigger.sequence()), null, binding, false));
    }

    @Test public void liveDialogueCancellationUsesCurrentWatermark() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()), actor -> first)
                .group().id();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "Question").message();
        var request = UUID.randomUUID();
        var sent = store.startLiveDialogue(store.dialogueSnapshot(id), request, trigger, first.actor(),
                UUID.randomUUID());
        var newer = store.send(id, alice.actor(), null, UUID.randomUUID(), "Follow-up").message();

        store.cancelLiveDialogue(sent);

        var restored = new GroupChatStore(world);
        var cancelled = restored.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.CANCELLED, cancelled.cycle().state());
        assertEquals(newer.sequence(), cancelled.ledgerThrough());
        assertEquals(0, cancelled.cycle().successfulTurns());
        assertFalse(restored.mayStartLiveDialogue(cancelled, request, trigger, first.actor()));
    }

    @Test public void dialogueWaitPersistsAndRequiresNewVisiblePlayerText() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor()), ignored -> first)
                .group().id();
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var original = Files.readAllBytes(file);
        assertFalse(JsonParser.parseString(Files.readString(file)).getAsJsonObject().has("cycle"));
        assertNull(store.dialogueSnapshot(id).cycle());
        assertArrayEquals(original, Files.readAllBytes(file));

        store.send(id, alice.actor(), null, UUID.randomUUID(), "Original");
        var event = new GroupDialogueCycle.Event(id, UUID.randomUUID());
        var start = store.dialogueSnapshot(id);
        var candidates = List.of(first.actor());
        var cycle = store.startDialogue(id, start, event, "text", "Topic", candidates);
        assertEquals(cycle, store.startDialogue(id, store.dialogueSnapshot(id), event, "text", "Topic", candidates));
        assertThrows(IllegalStateException.class, () -> store.startDialogue(id, start, event, "text", "Topic", candidates));

        var active = store.dialogueSnapshot(id);
        var waiting = store.transitionDialogue(id, active, GroupDialogueCycle.State.WAITING_FOR_PLAYER);
        var reopened = new GroupChatStore(world);
        var pending = reopened.dialogueSnapshot(id);
        assertEquals(waiting, pending.cycle());
        assertThrows(IllegalStateException.class,
                () -> reopened.transitionDialogue(id, pending, GroupDialogueCycle.State.CONTINUING));
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, pending, alice.actor(), GroupChatStore.archiveId(id, 1), 1));
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, pending, alice.actor(), GroupChatStore.archiveId(id, 2), 2));

        reopened.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Maid text");
        var maidPosted = reopened.dialogueSnapshot(id);
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, maidPosted, alice.actor(), GroupChatStore.archiveId(id, 2), 2));
        reopened.send(id, alice.actor(), null, UUID.randomUUID(), "Cleared");
        reopened.clear(id, alice.actor(), 3);
        reopened.setMuted(id, alice.actor(), true);
        var cleared = reopened.dialogueSnapshot(id);
        assertEquals(waiting, cleared.cycle());
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, cleared, alice.actor(), GroupChatStore.archiveId(id, 3), 3));

        UUID request = UUID.randomUUID();
        reopened.send(id, alice.actor(), null, request, "Player response");
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, cleared, alice.actor(), GroupChatStore.archiveId(id, 4), 4));
        var resumed = reopened.resumeDialogue(id, reopened.dialogueSnapshot(id), alice.actor(),
                GroupChatStore.archiveId(id, 4), 4);
        assertEquals(cycle.id(), resumed.id());
        assertEquals(4, resumed.committedThrough());
        assertEquals(0, resumed.successfulTurns());
        var again = reopened.transitionDialogue(id, reopened.dialogueSnapshot(id),
                GroupDialogueCycle.State.WAITING_FOR_PLAYER);
        assertFalse(reopened.send(id, alice.actor(), null, request, "Player response").appended());
        assertThrows(IllegalStateException.class, () -> reopened.resumeDialogue(id,
                reopened.dialogueSnapshot(id), alice.actor(), GroupChatStore.archiveId(id, 4), 4));
        assertEquals(again, reopened.dialogueSnapshot(id).cycle());
        var ended = reopened.transitionDialogue(id, reopened.dialogueSnapshot(id), GroupDialogueCycle.State.ENDED);
        assertEquals(ended, new GroupChatStore(world).dialogueSnapshot(id).cycle());
        assertEquals(List.of("Player response"), reopened.history(id, alice.actor(), null, 0).messages()
                .stream().map(Message::text).toList());
        assertTrue(Files.readString(file).contains("Original"));
    }

    @Test public void dialogueSuccessorsRejectOldEventsAndSnapshots() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var candidates = List.of(first.actor());
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", candidates, ignored -> first).group().id();
        var other = store.create(alice, UUID.randomUUID(), "Other", candidates, ignored -> first).group().id();
        var firstEvent = new GroupDialogueCycle.Event(id, UUID.randomUUID());
        var secondEvent = new GroupDialogueCycle.Event(id, UUID.randomUUID());
        assertThrows(IllegalArgumentException.class,
                () -> store.startDialogue(other, store.dialogueSnapshot(other), firstEvent, "text", "", candidates));
        var firstCycle = store.startDialogue(id, store.dialogueSnapshot(id), firstEvent, "text", "", candidates);
        var old = store.dialogueSnapshot(id);
        assertThrows(IllegalStateException.class,
                () -> store.transitionDialogue(other, old, GroupDialogueCycle.State.CANCELLED));
        assertThrows(IllegalStateException.class,
                () -> store.startDialogue(id, old, secondEvent, "text", "", candidates));
        var replaced = store.transitionDialogue(id, old, GroupDialogueCycle.State.SUPERSEDED);
        assertEquals(replaced, new GroupChatStore(world).dialogueSnapshot(id).cycle());
        var next = store.startDialogue(id, store.dialogueSnapshot(id), secondEvent, "text", "", candidates);
        assertNotEquals(firstCycle.id(), next.id());
        assertThrows(IllegalStateException.class,
                () -> store.transitionDialogue(id, old, GroupDialogueCycle.State.ENDED));
        var cancelled = store.transitionDialogue(id, store.dialogueSnapshot(id), GroupDialogueCycle.State.CANCELLED);
        var reopened = new GroupChatStore(world);
        assertEquals(cancelled, reopened.dialogueSnapshot(id).cycle());
        assertThrows(IllegalStateException.class, () -> reopened.startDialogue(id,
                reopened.dialogueSnapshot(id), firstEvent, "text", "", candidates));
    }

    @Test public void summaryPersistsAndRejectsCompetingCommitsWhileKeepingAppendedHistory() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var both = List.of(first, second);
        var id = store.create(alice, UUID.randomUUID(), "Summary", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "First");
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var original = Files.readAllBytes(file);
        assertTrue(store.readSummary(id, first, both).isEmpty());
        var prepared = store.prepareSummary(id, first, both, 1).orElseThrow();
        assertTrue(prepared.previous().isEmpty());
        assertEquals(0, prepared.afterExclusive());
        assertEquals(List.of("First"), prepared.messages().stream().map(GroupChatStore.HistoryLine::text).toList());
        var competitor = store.prepareSummary(id, first, both, 1).orElseThrow();
        assertArrayEquals(original, Files.readAllBytes(file));
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Appended");
        var content = new GroupHistorySummaryStore.Content("Summary", List.of("Fact"), List.of("Question"));
        var firstSummary = store.commitSummary(id, second, List.of(second, first), prepared, content);
        assertEquals(firstSummary, store.readSummary(id, first, both).orElseThrow());
        assertThrows(IllegalStateException.class, () -> store.commitSummary(id, first, both, prepared, content));
        assertThrows(IllegalStateException.class, () -> store.commitSummary(id, first, both, competitor, content));
        assertTrue(store.readSummary(id, first, List.of(first)).isEmpty());

        var reopened = new GroupChatStore(world);
        assertEquals(firstSummary, reopened.readSummary(id, second, List.of(second, first)).orElseThrow());
        assertTrue(reopened.prepareSummary(id, first, both, 1).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> reopened.prepareSummary(id, first, both, 3));
        var next = reopened.prepareSummary(id, first, both, 2).orElseThrow();
        assertEquals(firstSummary, next.previous().orElseThrow());
        assertEquals(1, next.afterExclusive());
        assertEquals(List.of("Appended"), next.messages().stream().map(GroupChatStore.HistoryLine::text).toList());
        var advanced = reopened.commitSummary(id, first, both, next, content);
        assertNotEquals(firstSummary.version(), advanced.version());
        assertEquals(2, advanced.through());
        assertEquals(advanced, new GroupChatStore(world).readSummary(id, first, both).orElseThrow());
        assertEquals(List.of(1L, 2L), historySequences(reopened.authorizedHistory(id, first, both, 0, 2)));
        assertEquals(List.of("First", "Appended"), reopened.history(id, alice.actor(), null, 0).messages()
                .stream().map(Message::text).toList());
    }

    @Test public void summaryRechecksPermissionLedgerAndCorruption() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var audience = List.of(first);
        var id = store.create(alice, UUID.randomUUID(), "Summary", List.of(first.actor()), ignored -> first)
                .group().id();
        var other = store.create(alice, UUID.randomUUID(), "Other", List.of(first.actor()), ignored -> first)
                .group().id();
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "First");
        var content = new GroupHistorySummaryStore.Content("Summary", List.of(), List.of());
        var prepared = store.prepareSummary(id, first, audience, 1).orElseThrow();
        assertTrue(store.readSummary(other, first, audience).isEmpty());
        assertThrows(SecurityException.class, () -> store.commitSummary(other, first, audience, prepared, content));
        assertThrows(SecurityException.class, () -> store.readSummary(id, second, List.of(second)));
        store.commitSummary(id, first, audience, prepared, content);
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Second");
        var next = store.prepareSummary(id, first, audience, 2).orElseThrow();

        var root = world.resolve("huhutalk_group_chat");
        var file = root.resolve(id + ".json");
        var original = Files.readString(file);
        var ledger = JsonParser.parseString(original).getAsJsonObject();
        ledger.getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonObject("message")
                .addProperty("text", "Changed");
        Files.writeString(file, ledger.toString());
        assertTrue(store.readSummary(id, first, audience).isEmpty());
        assertThrows(IllegalStateException.class, () -> store.commitSummary(id, first, audience, next, content));
        Files.writeString(file, original);

        try (var files = Files.list(root.resolve("summaries").resolve(id.toString()))) {
            var summaryFile = files.findFirst().orElseThrow();
            var valid = Files.readString(summaryFile);
            Files.writeString(summaryFile, "{}");
            assertThrows(java.io.IOException.class, () -> store.readSummary(id, first, audience));
            assertThrows(java.io.IOException.class, () -> store.prepareSummary(id, first, audience, 2));
            assertThrows(java.io.IOException.class, () -> store.commitSummary(id, first, audience, next, content));
            assertEquals("{}", Files.readString(summaryFile));
            Files.writeString(summaryFile, valid);
        }
        store.clear(id, alice.actor(), 1);
        assertTrue(store.readSummary(id, first, audience).isEmpty());
        assertThrows(SecurityException.class, () -> store.commitSummary(id, first, audience, next, content));
        assertEquals(List.of(2L), historySequences(store.authorizedHistory(id, first, audience, 0, 2)));
    }

    @Test public void searchUsesAuthorizedSnapshotAndStableBoundedPages() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Search", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Hidden topic");
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        var one = store.send(id, alice.actor(), null, UUID.randomUUID(), "TOPIC one").message();
        store.send(id, bob.actor(), null, UUID.randomUUID(), "topic private fixture");
        var two = store.send(id, alice.actor(), null, UUID.randomUUID(), "Topic two").message();
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var ledger = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var permission = new com.google.gson.JsonObject();
        permission.addProperty("owner", first.owner().toString());
        permission.addProperty("maid", first.actor().id().toString());
        permission.addProperty("revision", UUID.randomUUID().toString());
        ledger.getAsJsonArray("entries").get(2).getAsJsonObject().add("privatePermission", permission);
        Files.writeString(file, ledger.toString());

        var snapshot = store.searchHistory(id, first, List.of(first, second), "tOpIc", alice.actor(), 0, Long.MAX_VALUE);
        var page = snapshot.page(0, 1);
        assertEquals(List.of(two.sequence()), page.messages().stream().map(GroupChatStore.HistoryLine::sequence).toList());
        assertEquals(alice.actor(), page.messages().get(0).sender());
        assertEquals(alice.name(), page.messages().get(0).author());
        assertEquals(two.timestampMillis(), page.messages().get(0).timestampMillis());
        assertTrue(page.more());
        store.send(id, alice.actor(), null, UUID.randomUUID(), "topic later");
        assertEquals(List.of(one.sequence()), snapshot.page(1, 1).messages().stream()
                .map(GroupChatStore.HistoryLine::sequence).toList());
        assertFalse(snapshot.page(1, 1).more());
        assertThrows(IllegalArgumentException.class, () -> snapshot.page(0, 51));
        assertTrue(store.searchHistory(id, first, List.of(first, second), "hidden", null, 0, Long.MAX_VALUE)
                .page(0, 10).messages().isEmpty());
        assertTrue(store.searchPublicHistory(id, first, ignored -> true, "private fixture", null, 0, Long.MAX_VALUE)
                .page(0, 10).messages().isEmpty());
        assertThrows(SecurityException.class,
                () -> store.searchHistory(id, first, List.of(second), "", null, 0, Long.MAX_VALUE));
        var prepared = store.prepareSummary(id, first, List.of(first, second), two.sequence()).orElseThrow();
        store.commitSummary(id, first, List.of(first, second), prepared,
                new GroupHistorySummaryStore.Content("unique summary", List.of(), List.of()));
        var reopened = new GroupChatStore(world);
        assertTrue(reopened.searchHistory(id, first, List.of(first, second), "unique summary", null, 0, Long.MAX_VALUE)
                .page(0, 10).messages().isEmpty());
        assertEquals(List.of(one.sequence()), reopened.searchHistory(id, first, List.of(first, second), "topic",
                        alice.actor(), one.sequence() - 1, one.sequence()).page(0, 10).messages().stream()
                .map(GroupChatStore.HistoryLine::sequence).toList());
        assertTrue(reopened.searchHistory(id, first, List.of(first, second), "", null, 0, 1)
                .page(0, 10).messages().isEmpty());
    }

    @Test public void authorizedHistoryReopensAndReadsAcrossInvisibleSequences() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "History", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        var original = store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Original").message();
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Private fixture");
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Public quote", List.of(),
                GroupChatStore.archiveId(id, 1));
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Quote of private fixture", List.of(),
                GroupChatStore.archiveId(id, 2));
        for (int sequence = 5; sequence <= 42; sequence++) {
            store.send(id, second.actor(), second.owner(), UUID.randomUUID(), "Message " + sequence);
        }
        // Mark a persisted fixture private without needing a live server or changing its ledger format.
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var ledger = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var permission = new com.google.gson.JsonObject();
        permission.addProperty("owner", first.owner().toString());
        permission.addProperty("maid", first.actor().id().toString());
        permission.addProperty("revision", UUID.randomUUID().toString());
        ledger.getAsJsonArray("entries").get(1).getAsJsonObject().add("privatePermission", permission);
        Files.writeString(file, ledger.toString());

        var reopened = new GroupChatStore(world);
        var head = reopened.authorizedHistory(id, first, List.of(first), 0, 4);
        assertEquals(42, head.committedThrough());
        assertEquals(List.of(1L, 3L, 4L), historySequences(head));
        assertEquals(new GroupChatStore.HistoryLine(first.actor(), first.name(), 1, original.timestampMillis(),
                GroupChat.MessageType.TEXT, "Original", null), head.messages().get(0));
        assertEquals(1, head.messages().get(1).quote().sequence());
        assertNull(head.messages().stream().reduce((earlier, later) -> later).orElseThrow().quote());
        assertThrows(UnsupportedOperationException.class, () -> head.messages().clear());
        var tail = reopened.authorizedHistory(id, first, List.of(first), 4, Long.MAX_VALUE);
        assertEquals(java.util.stream.LongStream.rangeClosed(5, 42).boxed().toList(), historySequences(tail));
        assertEquals(42, tail.committedThrough());
        assertTrue(reopened.authorizedHistory(id, first, List.of(first), 1, 2).messages().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> reopened.authorizedHistory(id, first, List.of(first), 5, 4));
        var page = reopened.history(id, first.actor(), first.owner(), 0);
        assertEquals(GroupChat.PAGE_SIZE, page.messages().size());
        assertTrue(page.more());
        assertEquals(8, reopened.maidMemories(id, first.actor(), first.owner(), 0, "").size());

        var audience = List.of(first, second);
        var shared = reopened.authorizedHistory(id, first, audience, 0, 4);
        assertEquals(List.of(3L, 4L), historySequences(shared));
        assertTrue(shared.messages().stream().allMatch(line -> line.quote() == null));
        reopened.clear(id, bob.actor(), 3);
        assertEquals(List.of(4L), historySequences(reopened.authorizedHistory(id, first, audience, 0, 4)));
        assertThrows(SecurityException.class, () -> reopened.authorizedHistory(id, first, List.of(second), 0, 42));
        assertThrows(SecurityException.class, () -> reopened.authorizedHistory(id, first, List.of(), 0, 42));
        var wrongOwner = new Member(second.actor(), second.name(), alice.actor().id());
        assertThrows(SecurityException.class,
                () -> reopened.authorizedHistory(id, first, List.of(first, wrongOwner), 0, 42));
        var another = reopened.create(alice, UUID.randomUUID(), "Other", List.of(first.actor()), ignored -> first)
                .group().id();
        assertThrows(SecurityException.class, () -> reopened.authorizedHistory(another, first, audience, 0, 42));
        var formerLine = reopened.send(id, second.actor(), second.owner(), UUID.randomUUID(), "Former maid").message();
        reopened.remove(id, alice.actor(), second.actor());
        assertThrows(SecurityException.class, () -> reopened.authorizedHistory(id, first, audience, 0, 42));
        var former = reopened.authorizedHistory(id, first, List.of(first), 42, 43).messages().get(0);
        assertEquals(second.actor(), former.sender());
        assertEquals(second.name(), former.author());
        assertEquals(formerLine.sequence(), former.sequence());
        assertEquals(former, reopened.publicAuthorizedHistory(id, first, ignored -> true).messages().stream().reduce((earlier, later) -> later).orElseThrow());
    }


    @Test public void publicSummaryUsesPublicPrefixAndRevalidatesCurrentView() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Public summary", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Before clear");
        var source = store.send(id, bob.actor(), null, UUID.randomUUID(), "Offline source").message();
        var quoted = store.send(id, alice.actor(), null, UUID.randomUUID(), "Visible reply", List.of(),
                GroupChatStore.archiveId(id, source.sequence())).message();
        var onlineHistory = store.publicAuthorizedHistory(id, first, player -> true);
        var publicReply = onlineHistory.messages().get(onlineHistory.messages().size() - 1);
        assertEquals(bob.actor(), publicReply.quoteSender());
        store.clear(id, bob.actor(), 1);
        java.util.function.Predicate<UUID> online = player -> !player.equals(bob.actor().id());
        var audience = List.of(first);
        var general = store.prepareSummary(id, first, audience, quoted.sequence()).orElseThrow();
        assertEquals(3, general.messages().size());
        assertNotNull(general.messages().stream().reduce((earlier, later) -> later).orElseThrow().quote());
        var generalContent = new GroupHistorySummaryStore.Content("General", List.of(), List.of());
        var generalSummary = store.commitSummary(id, first, audience, general, generalContent);
        assertTrue(store.readPublicSummary(id, first, online).isEmpty());

        var prepared = store.preparePublicSummary(id, first, online, quoted.sequence()).orElseThrow();
        assertTrue(prepared.previous().isEmpty());
        assertEquals(1L, prepared.afterExclusive());
        assertEquals(store.publicAuthorizedHistory(id, first, online).messages(), prepared.messages());
        assertEquals(List.of(quoted.sequence()), prepared.messages().stream().map(GroupChatStore.HistoryLine::sequence).toList());
        assertNull(prepared.messages().get(0).quote());
        assertNull(prepared.messages().get(0).quoteSender());

        var appended = store.send(id, alice.actor(), null, UUID.randomUUID(), "Appended").message();
        var content = new GroupHistorySummaryStore.Content(prepared.messages().get(0).text(), List.of(), List.of());
        var summary = store.commitPublicSummary(id, first, online, prepared, content);
        var reopened = new GroupChatStore(world);
        assertEquals(summary, reopened.readPublicSummary(id, first, online).orElseThrow());
        assertEquals(generalSummary, reopened.readSummary(id, first, audience).orElseThrow());
        assertEquals(appended.sequence(), reopened.publicAuthorizedHistory(id, first, online).committedThrough());
        assertThrows(IllegalStateException.class,
                () -> reopened.commitPublicSummary(id, first, online, prepared, content));

        var next = reopened.preparePublicSummary(id, first, online, appended.sequence()).orElseThrow();
        assertEquals(summary, next.previous().orElseThrow());
        assertEquals("Appended", next.messages().get(0).text());
        assertTrue(reopened.readPublicSummary(id, first, ignored -> true).isEmpty());
        assertThrows(SecurityException.class,
                () -> reopened.commitPublicSummary(id, first, ignored -> true, next, content));
        reopened.invite(alice.actor().id(), id, List.of(outsider.actor()), ignored -> outsider);
        assertTrue(reopened.readPublicSummary(id, first, online).isEmpty());
        assertThrows(SecurityException.class, () -> reopened.commitPublicSummary(id, first, online, next, content));

        var afterJoin = reopened.preparePublicSummary(id, first, online, appended.sequence()).orElseThrow();
        reopened.clear(id, outsider.actor(), quoted.sequence());
        assertThrows(SecurityException.class,
                () -> reopened.commitPublicSummary(id, first, online, afterJoin, content));
        assertEquals(List.of(appended.sequence()),
                historySequences(reopened.publicAuthorizedHistory(id, first, online)));
    }

    private static List<Long> historySequences(GroupChatStore.AuthorizedHistory history) {
        return history.messages().stream().map(GroupChatStore.HistoryLine::sequence).toList();
    }

    @Test public void sharedHistoryRespectsEveryListenerAndTheirClearCursor() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Video", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        var older = store.send(id, alice.actor(), null, UUID.randomUUID(), "Before the maid joined").message();
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        var shared = store.send(id, bob.actor(), null, UUID.randomUUID(), "We talked about autumn leaves").message();

        var listeners = List.of(alice, bob, second);
        assertEquals(List.of(older.sequence(), shared.sequence()), store.sharedTextHistory(id, List.of(alice, bob)).stream()
                .map(GroupChatStore.MaidMemory::sequence).toList());
        assertEquals(List.of(new GroupChatStore.MaidMemory(GroupChatStore.archiveId(id, shared.sequence()),
                        shared.sequence(), bob.actor().id(), bob.name(), shared.timestampMillis(), shared.text())),
                store.sharedTextHistory(id, listeners));
        store.clear(id, bob.actor(), shared.sequence());
        assertTrue(store.sharedTextHistory(id, listeners).isEmpty());
        store.remove(id, alice.actor(), second.actor());
        assertTrue(store.sharedTextHistory(id, listeners).isEmpty());
    }

    @Test public void maidMemoryReadsOriginalGroupMessagesOnlyWithinCurrentMembership() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Memory", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Before joining");
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        var seen = store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "The observatory is east.").message();
        store.send(id, second.actor(), second.owner(), UUID.randomUUID(), "My own message");
        store.send(id, alice.actor(), null, UUID.randomUUID(), "Player message");

        var reopened = new GroupChatStore(world);
        assertEquals(List.of(new GroupChatStore.MaidMemory(GroupChatStore.archiveId(id, seen.sequence()),
                        seen.sequence(), first.actor().id(), first.name(), seen.timestampMillis(), seen.text())),
                reopened.maidMemories(id, second.actor(), second.owner(), 0, "observatory"));
        assertEquals(seen.sequence(), reopened.history(id, second.actor(), second.owner(), 0).messages().get(0).sequence());
        assertThrows(SecurityException.class, () -> reopened.maidMemories(id, second.actor(), alice.actor().id(), 0, ""));
        var another = reopened.create(alice, UUID.randomUUID(), "Other", List.of(first.actor()), ignored -> first).group().id();
        assertThrows(SecurityException.class, () -> reopened.maidMemories(another, second.actor(), second.owner(), 0, ""));

        reopened.remove(id, alice.actor(), second.actor());
        assertThrows(SecurityException.class, () -> reopened.maidMemories(id, second.actor(), second.owner(), 0, ""));
        reopened.send(id, first.actor(), first.owner(), UUID.randomUUID(), "While absent");
        reopened.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        assertTrue(reopened.history(id, second.actor(), second.owner(), 0).messages().isEmpty());
        assertThrows(SecurityException.class, () -> reopened.send(id, second.actor(), second.owner(), UUID.randomUUID(),
                "Quoted message", List.of(), GroupChatStore.archiveId(id, seen.sequence())));
        var after = reopened.send(id, first.actor(), first.owner(), UUID.randomUUID(), "After rejoining").message();
        assertEquals(List.of(after.sequence()), new GroupChatStore(world)
                .maidMemories(id, second.actor(), second.owner(), 0, "").stream()
                .map(GroupChatStore.MaidMemory::sequence).toList());
        reopened.clear(id, bob.actor(), after.sequence());
        assertTrue(reopened.maidMemories(id, second.actor(), second.owner(), 0, "").isEmpty());
    }

    @Test public void maidMemoryHasBoundedLookbackAndPrefersRelevantOlderMessages() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Memory", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group().id();
        store.addMaids(bob.actor().id(), id, List.of(second.actor()), ignored -> second);
        var expired = store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "observatory").message();
        var relevant = store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "observatory east").message();
        for (int i = 0; i < 127; i++) {
            store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "Filler");
        }
        var memories = store.maidMemories(id, second.actor(), second.owner(), 124, "observatory");
        assertEquals(8, memories.size());
        assertEquals(relevant.sequence(), memories.get(0).sequence());
        assertTrue(memories.stream().allMatch(memory -> memory.sequence() > expired.sequence() && memory.sequence() < 124));
    }

    @Test public void groupAvatarIsSharedWithMembersAndOnlyTheOwnerCanReplaceIt() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var id = store.create(alice, UUID.randomUUID(), "Avatars", List.of(bob.actor()), ignored -> bob).group().id();
        var pngOut = new ByteArrayOutputStream();
        var image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB);
        assertTrue(ImageIO.write(image, "png", pngOut));
        byte[] original = pngOut.toByteArray();

        assertNull(store.readAvatar(id, bob.actor()));
        assertThrows(SecurityException.class, () -> store.saveAvatar(id, bob.actor(), original));
        assertThrows(SecurityException.class, () -> store.readAvatar(id, outsider.actor()));
        store.saveAvatar(id, alice.actor(), original);
        var reopened = new GroupChatStore(world);
        assertArrayEquals(original, reopened.readAvatar(id, bob.actor()));
        assertThrows(com.huhutalk.core.archive.ArchiveException.class, () -> reopened.saveAvatar(id, alice.actor(), new byte[]{0}));
        assertArrayEquals(original, reopened.readAvatar(id, bob.actor()));

        pngOut.reset();
        image.setRGB(0, 0, 0xFFFF0000);
        assertTrue(ImageIO.write(image, "png", pngOut));
        reopened.saveAvatar(id, alice.actor(), pngOut.toByteArray());
        assertArrayEquals(pngOut.toByteArray(), store.readAvatar(id, bob.actor()));
    }

    @Test public void oldGroupMessagesAreSearchableAndQuotesFollowEachMembersClearBoundary() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var selected = List.of(bob.actor(), first.actor());
        UUID group = store.create(alice, UUID.randomUUID(), "Quotes", selected,
                actor -> actor.equals(bob.actor()) ? bob : first).group().id();
        UUID other = store.create(alice, UUID.randomUUID(), "Other", selected,
                actor -> actor.equals(bob.actor()) ? bob : first).group().id();
        var original = store.send(group, first.actor(), alice.actor().id(), UUID.randomUUID(),
                "Original full text " + "L".repeat(275)).message();
        store.send(other, alice.actor(), null, UUID.randomUUID(), "Different first message");
        for (int i = 0; i < 42; i++) {
            store.send(group, bob.actor(), null, UUID.randomUUID(), "Same searchable body " + i);
        }
        var op = bob.actor();
        var archive = store.archive(group, op);
        var firstPage = com.huhutalk.common.chat.ConversationArchive.search(archive, "searchable", 0);
        var nextPage = com.huhutalk.common.chat.ConversationArchive.search(archive, "BOB", firstPage.nextCursor());
        assertEquals(16, firstPage.rows().size());
        assertEquals(16, nextPage.rows().size());
        assertTrue(nextPage.rows().get(0).sequence() < firstPage.rows().stream().reduce((earlier, later) -> later).orElseThrow().sequence());
        var result = com.huhutalk.common.chat.ConversationArchive.search(archive, "FIRST", 0).rows().get(0);
        assertEquals(original.text(), result.text());
        assertEquals(result, com.huhutalk.common.chat.ConversationArchive.around(archive, result.id()).rows().get(0));
        var around = com.huhutalk.common.chat.ConversationArchive.Direction.AROUND;
        var bounded = store.timeline(group, op, around, result.sequence(), result.id()).window();
        assertEquals(original, bounded.rows().get(0));
        assertEquals(16, bounded.rows().size());
        assertFalse(bounded.older());
        assertTrue(bounded.newer());
        var newer = store.timeline(group, op, com.huhutalk.common.chat.ConversationArchive.Direction.NEWER,
                bounded.rows().stream().reduce((earlier, later) -> later).orElseThrow().sequence(), null).window();
        assertEquals(bounded.rows().stream().reduce((earlier, later) -> later).orElseThrow().sequence() + 1, newer.rows().get(0).sequence());
        assertThrows(IllegalArgumentException.class, () -> store.timeline(other, op, around, result.sequence(), result.id()));
        assertThrows(SecurityException.class, () -> store.timeline(group, outsider.actor(), around, result.sequence(), result.id()));
        assertThrows(SecurityException.class, () -> store.archive(group, outsider.actor()));
        assertThrows(SecurityException.class, () -> store.send(other, op, null, UUID.randomUUID(), "forged", List.of(), result.id()));
        assertThrows(SecurityException.class, () -> store.send(group, op, null, UUID.randomUUID(), "forged",
                List.of(), GroupChatStore.archiveId(group, 900)));

        UUID request = UUID.randomUUID();
        var sent = store.send(group, op, null, request, "Reply", List.of(), result.id());
        assertEquals(first.name(), sent.message().quote().author());
        assertEquals(result.id(), sent.message().quote().id());
        assertEquals(java.util.Set.of(first.actor()), sent.replyTargets());
        assertEquals(original.text(), store.maidQuote(group, first.actor(), alice.actor().id(), sent.message().quote()).text());
        var reopened = new GroupChatStore(world);
        assertEquals(sent.message(), reopened.send(group, op, null, request, "Reply", List.of(), result.id()).message());
        assertThrows(IllegalStateException.class, () -> reopened.send(group, op, null, request, "Reply"));

        reopened.clear(group, alice.actor(), original.sequence());
        assertNull(reopened.history(group, alice.actor(), null, 0).messages().stream().reduce((earlier, later) -> later).orElseThrow().quote());
        assertNull(reopened.history(group, first.actor(), alice.actor().id(), 0).messages().stream().reduce((earlier, later) -> later).orElseThrow().quote());
        assertNotNull(reopened.history(group, bob.actor(), null, 0).messages().stream().reduce((earlier, later) -> later).orElseThrow().quote());
        assertNull(reopened.maidQuote(group, first.actor(), alice.actor().id(), sent.message().quote()));
        assertThrows(IllegalArgumentException.class, () -> com.huhutalk.common.chat.ConversationArchive.around(
                reopened.archive(group, alice.actor()), result.id()));
        assertThrows(SecurityException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "cleared", List.of(), result.id()));
    }

    @Test public void groupNamesAndNicknamesPersistFromLegacyDocumentsWithoutChangingMentionIdentity() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID creation = UUID.randomUUID();
        var selected = List.of(bob.actor());
        UUID id = store.create(alice, creation, "Original", selected, ignored -> bob).group().id();
        var file = world.resolve("huhutalk_group_chat").resolve(id + ".json");
        var legacy = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        legacy.remove("creationName");
        Files.writeString(file, legacy.toString());

        assertThrows(SecurityException.class, () -> store.updateName(id, bob.actor(), "Forged", true));
        assertThrows(SecurityException.class, () -> store.updateName(id, outsider.actor(), "Forged", false));
        assertThrows(IllegalArgumentException.class, () -> store.updateName(id, bob.actor(), "  ", false));
        assertThrows(IllegalArgumentException.class, () -> store.updateName(id, alice.actor(),
                "a".repeat(GroupChat.MAX_NAME + 1), true));
        assertTrue(store.updateName(id, alice.actor(), "Renamed", true).changed());
        assertTrue(store.updateName(id, bob.actor(), "  Nickname  ", false).changed());
        assertFalse(store.updateName(id, bob.actor(), "Nickname", false).changed());

        var reopened = new GroupChatStore(world);
        var loaded = reopened.history(id, bob.actor(), null, 0).group();
        assertEquals("Renamed", loaded.name());
        assertEquals("Nickname", loaded.member(bob.actor()).name());
        assertEquals(alice.name(), loaded.member(alice.actor()).name());
        assertEquals(loaded, reopened.create(alice, creation, "Original", selected, ignored -> failResolve()).group());
        var sent = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "@Nickname!",
                List.of(new Mention(bob.actor(), 0)));
        assertTrue(sent.targets().contains(bob.actor()));
    }

    @Test public void groupMediaSharesHistoryWithTextAndEnforcesCurrentMembershipAndMessageIdentity() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = store.create(alice, UUID.randomUUID(), "Media", List.of(bob.actor()), ignored -> bob).group().id();
        UUID other = store.create(alice, UUID.randomUUID(), "Other", List.of(bob.actor()), ignored -> bob).group().id();
        var pngOut = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", pngOut));
        byte[] png = pngOut.toByteArray();
        ByteBuffer wav = ByteBuffer.allocate(44 + 3200).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(wav.capacity() - 8);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000);
        wav.putShort((short) 2).putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(3200);
        var text = store.send(group, alice.actor(), null, UUID.randomUUID(), "Text").message();
        var sticker = store.sendMedia(group, alice.actor(), UUID.randomUUID(), GroupChat.MessageType.STICKER, "", png).message();
        UUID request = UUID.randomUUID();
        var picture = store.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Caption", png).message();
        var recording = store.sendMedia(group, bob.actor(), UUID.randomUUID(), GroupChat.MessageType.VOICE, "", wav.array()).message();

        var reopened = new GroupChatStore(world);
        assertEquals(List.of(text, sticker, picture, recording), reopened.history(group, bob.actor(), null, 0).messages());
        assertArrayEquals(png, reopened.readMedia(group, bob.actor(), sticker.sequence(), sticker.attachment()).bytes());
        assertArrayEquals(png, reopened.readMedia(group, bob.actor(), picture.sequence(), picture.attachment()).bytes());
        assertArrayEquals(wav.array(), reopened.readMedia(group, alice.actor(), recording.sequence(), recording.attachment()).bytes());
        assertFalse(reopened.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Caption", png).appended());
        assertThrows(IllegalStateException.class,
                () -> reopened.sendMedia(group, alice.actor(), request, GroupChat.MessageType.IMAGE, "Different", png));
        assertThrows(SecurityException.class,
                () -> reopened.sendMedia(group, outsider.actor(), UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", png));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, outsider.actor(), picture.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(other, bob.actor(), picture.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), sticker.sequence(), picture.attachment()));
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), text.sequence(), picture.attachment()));
        reopened.clear(group, bob.actor(), picture.sequence());
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), picture.sequence(), picture.attachment()));
        reopened.remove(group, alice.actor(), bob.actor());
        assertThrows(SecurityException.class, () -> reopened.readMedia(group, bob.actor(), recording.sequence(), recording.attachment()));
        assertArrayEquals(png, reopened.readMedia(group, alice.actor(), picture.sequence(), picture.attachment()).bytes());
    }

    @Test public void maidMediaRoundTripsWithIdentityQuoteAndRetry() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = store.create(alice, UUID.randomUUID(), "Maid Media", List.of(bob.actor(), first.actor()),
                actor -> actor.equals(bob.actor()) ? bob : first).group().id();
        var prompt = store.send(group, bob.actor(), null, UUID.randomUUID(), "Send us something").message();
        var quote = store.maidReplyQuote(group, first.actor(), alice.actor().id(), prompt);
        var image = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB), "png", image));
        var mp3 = new byte[417];
        // MPEG-1 Layer III frame header, 128 kbps at 44.1 kHz, mono.
        ByteBuffer.wrap(mp3).putInt(0xFFFB90C0);
        var media = Map.of(GroupChat.MessageType.VOICE, mp3, GroupChat.MessageType.IMAGE, image.toByteArray(),
                GroupChat.MessageType.STICKER, image.toByteArray());
        var reopened = new GroupChatStore(world);
        for (var entry : media.entrySet()) {
            UUID request = UUID.randomUUID();
            var type = entry.getKey();
            byte[] bytes = entry.getValue();
            var sent = store.sendMedia(group, first.actor(), alice.actor().id(), request, type, "Caption", bytes, quote);
            assertTrue(sent.appended());
            var message = reopened.history(group, bob.actor(), null, 0).messages().stream().reduce((earlier, later) -> later).orElseThrow();
            assertEquals(sent.message(), message);
            assertEquals(first.actor(), message.sender());
            assertEquals(bob.name(), message.quote().author());
            assertEquals(prompt.text(), message.quote().preview());
            assertArrayEquals(bytes, reopened.readMedia(group, bob.actor(), message.sequence(), message.attachment()).bytes());
            assertFalse(reopened.sendMedia(group, first.actor(), alice.actor().id(),
                    request, type, "Caption", bytes, quote).appended());
            assertThrows(SecurityException.class, () -> reopened.readMedia(group, outsider.actor(),
                    message.sequence(), message.attachment()));
            assertThrows(SecurityException.class, () -> reopened.sendMedia(group, first.actor(), bob.actor().id(), request,
                    type, "Caption", bytes, quote));
        }
        assertThrows(SecurityException.class, () -> reopened.sendMedia(group, second.actor(), bob.actor().id(),
                UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", image.toByteArray(), null));
        assertThrows(com.huhutalk.core.archive.ArchiveException.class, () -> reopened.sendMedia(group, first.actor(),
                alice.actor().id(), UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", new byte[8], null));
        assertEquals(4, reopened.history(group, bob.actor(), null, 0).messages().size());

        reopened.remove(group, alice.actor(), first.actor());
        var afterRemoval = new GroupChatStore(world);
        var formerMaidMedia = afterRemoval.history(group, bob.actor(), null, 0).messages().subList(1, 4);
        for (var message : formerMaidMedia) {
            assertEquals(first.actor(), message.sender());
            assertArrayEquals(media.get(message.type()),
                    afterRemoval.readMedia(group, bob.actor(), message.sequence(), message.attachment()).bytes());
        }
        assertThrows(SecurityException.class, () -> afterRemoval.history(group, first.actor(), first.owner(), 0));
        assertThrows(SecurityException.class, () -> afterRemoval.sendMedia(group, first.actor(), first.owner(),
                UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", image.toByteArray(), null));
    }

    @Test public void maidVisionReadsOnlyImagesWithinCurrentGroupVisibility() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        UUID group = store.create(alice, UUID.randomUUID(), "Visible images", List.of(bob.actor(), first.actor()),
                actor -> actor.equals(bob.actor()) ? bob : first).group().id();
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), "png", output));
        byte[] png = output.toByteArray();
        var image = store.sendMedia(group, bob.actor(), UUID.randomUUID(), GroupChat.MessageType.IMAGE, "", png).message();
        var sticker = store.sendMedia(group, bob.actor(), UUID.randomUUID(), GroupChat.MessageType.STICKER, "", png).message();
        String imageId = GroupChatStore.archiveId(group, image.sequence());
        String stickerId = GroupChatStore.archiveId(group, sticker.sequence());

        assertArrayEquals(png, store.readMaidImage(group, first.actor(), first.owner(), imageId));
        assertNull(store.maidImageSource(group, first.actor(), first.owner(), stickerId));
        assertThrows(SecurityException.class, () -> store.readMaidImage(group, first.actor(), bob.actor().id(), imageId));
        assertThrows(SecurityException.class, () -> store.readMaidImage(group, first.actor(), first.owner(),
                GroupChatStore.archiveId(UUID.randomUUID(), image.sequence())));
        store.addMaids(bob.actor().id(), group, List.of(second.actor()), ignored -> second);
        assertThrows(SecurityException.class, () -> store.readMaidImage(group, second.actor(), second.owner(), imageId));
        store.clear(group, alice.actor(), image.sequence());
        assertThrows(SecurityException.class, () -> store.readMaidImage(group, first.actor(), first.owner(), imageId));
        store.remove(group, alice.actor(), first.actor());
        assertThrows(SecurityException.class, () -> store.maidImageSource(group, first.actor(), first.owner(), stickerId));
    }

    @Test public void fourMembersShareOneSequenceAcrossReopen() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID createRequest = UUID.randomUUID();
        var initial = List.of(bob.actor(), first.actor());
        var group = store.create(alice, createRequest, "Test group", initial, Map.of(bob.actor(), bob, first.actor(), first)::get).group();
        UUID gid = group.id();
        assertEquals(List.of(group), store.groups(bob.actor(), null, null));
        var withBothMaids = store.addMaids(bob.actor().id(), gid, List.of(second.actor()), ignored -> second).group();
        assertEquals(List.of(alice, bob, first, second), withBothMaids.members());
        var repeatedAddition = store.addMaids(bob.actor().id(), gid, List.of(second.actor()), ignored -> failResolve());
        assertEquals(withBothMaids, repeatedAddition.group());
        assertFalse(repeatedAddition.changed());

        UUID request = UUID.randomUUID();
        var a = store.send(gid, alice.actor(), null, request, "Alice");
        var b = store.send(gid, bob.actor(), null, request, "Bob");
        var m1 = store.send(gid, first.actor(), first.owner(), request, "First maid");
        var m2 = store.send(gid, second.actor(), second.owner(), request, "Second maid");
        assertTrue(m2.appended());

        var reopened = new GroupChatStore(world);
        assertEquals(withBothMaids, reopened.create(alice, createRequest, "Test group", initial, ignored -> failResolve()).group());
        assertThrows(IllegalStateException.class,
                () -> reopened.create(alice, createRequest, "Different name", initial, ignored -> failResolve()));
        var retry = reopened.send(gid, second.actor(), second.owner(), request, "Second maid");
        assertFalse(retry.appended());
        assertEquals(m2.message(), retry.message());
        assertThrows(IllegalStateException.class, () -> reopened.send(gid, second.actor(), second.owner(), request, "changed"));
        List<Message> expected = List.of(a.message(), b.message(), m1.message(), m2.message());
        assertEquals(List.of(1L, 2L, 3L, 4L), expected.stream().map(Message::sequence).toList());
        for (Member member : withBothMaids.members()) {
            assertEquals(expected, reopened.history(gid, member.actor(), member.owner(), 0).messages());
        }
        var other = reopened.create(alice, UUID.randomUUID(), "Independent", List.of(bob.actor()), ignored -> bob).group();
        assertNotEquals(gid, other.id());
        assertEquals(1L, reopened.send(other.id(), alice.actor(), null, request, "Independent").message().sequence());
        assertEquals(5L, reopened.send(gid, bob.actor(), null, UUID.randomUUID(), "After restart").message().sequence());
    }

    @Test public void membershipAndActorKindPreventUnauthorizedReadsAndWrites() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        assertThrows(SecurityException.class, () -> store.create(alice, UUID.randomUUID(), "Forbidden",
                List.of(second.actor()), ignored -> second));
        assertThrows(SecurityException.class, () -> store.create(alice, UUID.randomUUID(), "Forged",
                List.of(outsider.actor()), ignored -> bob));
        var group = store.create(alice, UUID.randomUUID(), "Private", List.of(bob.actor(), first.actor()),
                Map.of(bob.actor(), bob, first.actor(), first)::get).group();
        UUID id = group.id();
        assertTrue(store.groups(outsider.actor(), null, null).isEmpty());
        assertThrows(SecurityException.class, () -> store.history(id, outsider.actor(), null, 0));
        assertThrows(SecurityException.class, () -> store.send(id, outsider.actor(), null, UUID.randomUUID(), "intrusion"));
        assertThrows(SecurityException.class, () -> store.history(id, first.actor(), bob.actor().id(), 0));
        assertThrows(SecurityException.class, () -> store.send(id, first.actor(), null, UUID.randomUUID(), "wrong owner"));
        assertThrows(SecurityException.class, () -> store.send(id, Actor.player(first.actor().id()), null, UUID.randomUUID(), "wrong kind"));
        assertThrows(SecurityException.class, () -> store.addMaids(outsider.actor().id(), id, List.of(second.actor()), ignored -> second));
        assertThrows(SecurityException.class, () -> store.addMaids(alice.actor().id(), id, List.of(second.actor()), ignored -> second));
        assertTrue(store.history(id, alice.actor(), null, 0).messages().isEmpty());
    }

    @Test public void historyCursorIsExclusiveAndReturnsAscendingPages() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Pages", List.of(bob.actor()), ignored -> bob).group().id();
        for (int index = 0; index < GroupChat.PAGE_SIZE + 1; index++) {
            store.send(id, alice.actor(), null, UUID.randomUUID(), "message " + index);
        }
        var latest = store.history(id, bob.actor(), null, 0);
        assertTrue(latest.more());
        assertEquals(GroupChat.PAGE_SIZE, latest.messages().size());
        assertEquals(2, latest.messages().get(0).sequence());
        assertEquals(GroupChat.PAGE_SIZE + 1, latest.messages().stream().reduce((earlier, later) -> later).orElseThrow().sequence());
        var older = store.history(id, bob.actor(), null, latest.messages().get(0).sequence());
        assertFalse(older.more());
        assertEquals(List.of(1L), older.messages().stream().map(Message::sequence).toList());
    }

    @Test public void autoNamedCreationAndInboxReusePersistedAuthorizationAndReadReceipts() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var old = store.create(alice, UUID.randomUUID(), "Old group", List.of(bob.actor()), ignored -> bob).group();
        UUID request = UUID.randomUUID();
        assertThrows(SecurityException.class, () -> store.create(alice, request, "", List.of(outsider.actor()),
                Map.of(bob.actor(), bob)::get, true));
        var created = store.create(alice, request, "", List.of(bob.actor()), Map.of(bob.actor(), bob)::get, true);
        assertEquals("Alice, Bob", created.group().name());
        var latest = store.send(created.group().id(), bob.actor(), null, UUID.randomUUID(), "Latest").message();
        var reopened = new GroupChatStore(world);
        assertFalse(reopened.create(alice, request, "", List.of(bob.actor()), ignored -> failResolve(), true).changed());
        var rows = reopened.inbox(alice.actor(), null);
        assertTrue(rows.stream().anyMatch(row -> row.group().equals(old) && row.latest() == null));
        var summary = rows.stream().filter(row -> row.group().equals(created.group())).findFirst().orElseThrow();
        assertEquals(latest, summary.latest());
        assertEquals(latest.timestampMillis(), summary.activity());
        assertEquals(1, summary.unread());
        assertTrue(reopened.inbox(outsider.actor(), null).isEmpty());
        reopened.markRead(created.group().id(), alice.actor(), latest.sequence());
        assertTrue(reopened.inbox(alice.actor(), null).stream().allMatch(row -> row.unread() == 0));
    }

    @Test public void clearIsPersonalMonotonicAndSurvivesRestart() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID group = store.create(alice, UUID.randomUUID(), "Clear", List.of(bob.actor()), ignored -> bob).group().id();
        UUID original = UUID.randomUUID();
        var old = store.send(group, alice.actor(), null, original, "Before clear").message();
        store.clear(group, alice.actor(), old.sequence());
        assertThrows(SecurityException.class, () -> store.clear(group, outsider.actor(), old.sequence()));
        assertThrows(IllegalArgumentException.class, () -> store.clear(group, alice.actor(), 100));

        var reopened = new GroupChatStore(world);
        assertNull(reopened.inbox(alice.actor(), null).get(0).latest());
        assertEquals(0, reopened.inbox(alice.actor(), null).get(0).unread());
        assertTrue(reopened.history(group, alice.actor(), null, 0).messages().isEmpty());
        assertNull(reopened.send(group, alice.actor(), null, original, old.text()).message());
        assertEquals(List.of(old), reopened.history(group, bob.actor(), null, 0).messages());

        var next = reopened.send(group, bob.actor(), null, UUID.randomUUID(), "New after clear").message();
        reopened.clear(group, alice.actor(), old.sequence());
        var history = reopened.history(group, alice.actor(), null, 0);
        assertEquals(List.of(next), history.messages());
        assertFalse(history.more());
        assertTrue(reopened.history(group, alice.actor(), null, next.sequence()).messages().isEmpty());
        assertEquals(1, reopened.inbox(alice.actor(), null).get(0).unread());
        assertEquals(List.of(old, next), reopened.history(group, bob.actor(), null, 0).messages());
    }

    @Test public void ownerRemovalRetainsHistoryAndTransfersMembershipAuthority() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        UUID creation = UUID.randomUUID();
        UUID group = store.create(alice, creation, "Members", List.of(first.actor(), bob.actor()),
                Map.of(first.actor(), first, bob.actor(), bob)::get).group().id();
        assertThrows(SecurityException.class, () -> store.remove(group, bob.actor(), first.actor()));
        assertThrows(SecurityException.class, () -> store.remove(group, outsider.actor(), bob.actor()));
        var old = store.send(group, first.actor(), first.owner(), UUID.randomUUID(), "Earlier maid message").message();
        assertEquals(List.of(bob), store.remove(group, alice.actor(), alice.actor()).members());
        assertThrows(SecurityException.class,
                () -> store.create(alice, creation, "Members", List.of(first.actor(), bob.actor()), ignored -> failResolve()));
        assertThrows(SecurityException.class, () -> store.history(group, first.actor(), first.owner(), 0));

        var reopened = new GroupChatStore(world);
        assertEquals(List.of(old), reopened.history(group, bob.actor(), null, 0).messages());
        assertEquals(List.of(first), reopened.options(group, bob.actor(), List.of(old)).former());
        assertThrows(SecurityException.class, () -> reopened.invite(bob.actor().id(), group,
                List.of(first.actor()), ignored -> first));
        var withNewMembers = reopened.invite(bob.actor().id(), group, List.of(outsider.actor(), second.actor()),
                Map.of(outsider.actor(), outsider, second.actor(), second)::get).group();
        assertEquals(List.of(bob, outsider, second), withNewMembers.members());
        assertEquals(List.of(bob, second), reopened.remove(group, bob.actor(), outsider.actor()).members());
        assertThrows(SecurityException.class, () -> reopened.history(group, outsider.actor(), null, 0));
        assertNull(reopened.remove(group, bob.actor(), bob.actor()));
        assertNull(new GroupChatStore(world).group(group));
    }

    @Test public void mentionsUseValidatedRangesAndTypedIdentityForTargetedDelivery() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var sameName = new Member(Actor.maid(bob.actor().id()), bob.name(), alice.actor().id());
        UUID group = store.create(alice, UUID.randomUUID(), "Mentions", List.of(bob.actor(), sameName.actor(), outsider.actor()),
                Map.of(bob.actor(), bob, sameName.actor(), sameName, outsider.actor(), outsider)::get).group().id();
        store.setMuted(group, bob.actor(), true);
        store.setMuted(group, outsider.actor(), true);
        assertThrows(SecurityException.class, () -> store.setMuted(group, first.actor(), false));

        var reopened = new GroupChatStore(world);
        assertTrue(reopened.options(group, bob.actor(), List.of()).muted());
        var plain = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "@Bob");
        assertFalse(plain.reminderAdded());
        assertTrue(plain.targets().isEmpty());
        var maidOnly = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "@Bob",
                List.of(new Mention(sameName.actor(), 0)));
        assertEquals(java.util.Set.of(sameName.actor()), maidOnly.targets());
        assertFalse(maidOnly.reminderAdded());
        assertEquals(Notice.NONE, GroupChatStore.notice(maidOnly.muted().contains(bob.actor().id()),
                bob.actor(), maidOnly.targets()));
        var otherMaid = new Member(Actor.maid(UUID.randomUUID()), bob.name(), alice.actor().id());
        var roster = new GroupChat.Group(group, "Same names", List.of(alice, bob, sameName, otherMaid));
        var mixedTargets = GroupChatStore.validateMentions(roster, alice.actor(), "@Bob @Bob @Bob @Bob",
                List.of(new Mention(sameName.actor(), 0), new Mention(bob.actor(), 5),
                        new Mention(otherMaid.actor(), 10), new Mention(sameName.actor(), 15)));
        assertEquals(java.util.Set.of(sameName.actor(), otherMaid.actor()), GroupChatSelection.addressedMaids(mixedTargets));

        var request = UUID.randomUUID();
        var selectedPlayer = List.of(new Mention(bob.actor(), 0));
        var playerOnly = reopened.send(group, alice.actor(), null, request, "@Bob", selectedPlayer);
        assertEquals(java.util.Set.of(bob.actor()), playerOnly.targets());
        assertEquals(Notice.MENTION, GroupChatStore.notice(playerOnly.muted().contains(bob.actor().id()),
                bob.actor(), playerOnly.targets()));
        assertEquals(Notice.NONE, GroupChatStore.notice(playerOnly.muted().contains(outsider.actor().id()),
                outsider.actor(), playerOnly.targets()));
        assertEquals(Notice.NORMAL, GroupChatStore.notice(false, outsider.actor(), playerOnly.targets()));
        assertTrue(playerOnly.reminderAdded());
        assertEquals(List.of(bob.actor().id()), reopened.reminders(group, playerOnly.message().timestampMillis())
                .sources().stream().map(GroupReminderSource::recipient).toList());
        assertFalse(reopened.send(group, alice.actor(), null, request, "@Bob", selectedPlayer).appended());
        assertThrows(IllegalStateException.class, () -> reopened.send(group, alice.actor(), null, request, "@Bob",
                List.of(new Mention(sameName.actor(), 0))));

        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Not Bob", selectedPlayer));
        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "a@Bob", List.of(new Mention(bob.actor(), 1))));
        assertThrows(IllegalArgumentException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Bobcat", selectedPlayer));
        reopened.remove(group, alice.actor(), bob.actor());
        assertThrows(SecurityException.class, () -> reopened.send(group, alice.actor(), null, UUID.randomUUID(),
                "@Bob", selectedPlayer));
    }

    private static Member player(String name) {
        return new Member(Actor.player(UUID.randomUUID()), name, null);
    }

    private static Member maid(String name, Member owner) {
        return new Member(Actor.maid(UUID.randomUUID()), name, owner.actor().id());
    }

    private static Member failResolve() {
        throw new AssertionError("A persisted retry must not resolve candidates again");
    }
}
