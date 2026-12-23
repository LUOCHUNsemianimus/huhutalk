package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.network.GroupChatPayloads.Notice;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.network.GroupTextSchedulingPayloads.Request;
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

    @Test public void callRecordPersistsOnceWithoutBecomingMaidDialogue() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Voice", List.of(first.actor()), ignored -> first).group().id();
        UUID call = UUID.randomUUID();
        var sent = store.recordCall(group, call, alice.actor().id(), 3692);
        assertEquals(GroupChat.MessageType.CALL_RECORD, sent.message().type());
        assertEquals("01:01:32", sent.message().text());
        assertEquals(call, sent.message().attachment());
        assertEquals("[Call] 01:01:32", com.huhutalk.network.GroupChatPayloads.legacyMessage(sent.message()).text());
        var reopened = new GroupChatStore(world);
        assertNull(reopened.recordCall(group, call, alice.actor().id(), 3700));
        assertEquals(List.of(sent.message()), reopened.history(group, alice.actor(), null, 0).messages());
        var chat = reopened.send(group, alice.actor(), null, UUID.randomUUID(), "Back to chat").message();
        assertEquals(List.of(chat.sequence()), historySequences(
                reopened.authorizedHistory(group, first, List.of(first), 0, Long.MAX_VALUE)));
        assertThrows(SecurityException.class, () -> reopened.history(group, outsider.actor(), null, 0));
    }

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
                reopened.identityRows(group, List.of(firstImage)).getFirst().attachmentFact());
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

    @Test public void quietSetupUsesSmartModeAndNewWorldEventDefaultWithoutChangingExplicitLimits() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Quiet", List.of(first.actor()), ignored -> first).group().id();
        GroupChatSchedulingSettings.configureQuietDirector(world, group, true);
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(GroupChatService.OrdinaryMode.SMART, GroupChatSchedulingSettings.ordinaryScope(world, group).mode());
        assertTrue(settings.openingEnabled(group));
        assertEquals(300, settings.autonomySnapshot(group).profile().openingIdleSeconds());
        assertTrue(settings.autonomySnapshot(group).profile().greeting());
        assertTrue(GroupChatSchedulingSettings.quietDirector(world, group));
        var budget = new SocialPolicyStore(world).groupEvents();
        assertEquals(3, budget.balance(0).limit());
        budget.setLimit(12);
        assertEquals(12, new SocialPolicyStore(world).groupEvents().balance(0).limit());
    }

    @Test public void eventBudgetRecoversOnlyCommittedPublicMaidTextOnOriginalUtcDay() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var budget = new SocialPolicyStore(world).groupEvents();
        budget.setLimit(1);
        var group = store.create(alice, UUID.randomUUID(), "Budget", List.of(first.actor()), ignored -> first).group().id();
        var other = store.create(alice, UUID.randomUUID(), "Other", List.of(first.actor()), ignored -> first).group().id();
        long midnight = java.time.Instant.parse("2026-12-11T00:00:00Z").toEpochMilli();
        assertEquals("2026-12-10", GroupEventBudget.utcDay(midnight - 1));
        assertEquals("2026-12-11", GroupEventBudget.utcDay(midnight));

        var ticket = budget.reserve(UUID.randomUUID(), group, midnight - 1);
        assertNull(budget.reserve(UUID.randomUUID(), other, midnight - 1));
        var request = UUID.randomUUID();
        assertTrue(budget.bind(ticket, request));
        store.send(other, first.actor(), first.owner(), request, "Different group");
        store.send(group, alice.actor(), null, request, "Player message");
        var reopened = new SocialPolicyStore(world).groupEvents();
        reopened.recover(new GroupChatStore(world));
        assertEquals(new GroupEventBudget.Balance(1, 0, 0), reopened.balance(midnight - 1));
        assertEquals(new GroupEventBudget.Balance(1, 0, 1), reopened.balance(midnight));

        store.send(group, first.actor(), first.owner(), request, "Autonomous public message");
        reopened.recover(new GroupChatStore(world));
        reopened.reconcile(ticket, store, true);
        reopened.recover(store);
        assertEquals(new GroupEventBudget.Balance(1, 1, 0), reopened.balance(midnight - 1));
        assertEquals(new GroupEventBudget.Balance(1, 0, 1), reopened.balance(midnight));
        assertNull(reopened.reserve(ticket.event(), group, midnight));
        assertEquals(0, new SocialPolicyStore(world).usedToday(midnight));
    }

    @Test public void onlyOneGroupHoldsLastEventAndEmptyAttemptEndsAcrossReload() throws Exception {
        var world = temporary.newFolder().toPath();
        var budget = new SocialPolicyStore(world).groupEvents();
        budget.setLimit(1);
        long now = 1000;
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> budget.reserve(UUID.randomUUID(), UUID.randomUUID(), now));
            var second = workers.submit(() -> budget.reserve(UUID.randomUUID(), UUID.randomUUID(), now));
            var firstTicket = first.get();
            var secondTicket = second.get();
            assertTrue((firstTicket == null) != (secondTicket == null));
            var held = firstTicket != null ? firstTicket : secondTicket;
            var store = new GroupChatStore(world);
            budget.reconcile(held, store, true);
            var reopened = new SocialPolicyStore(world).groupEvents();
            assertEquals(new GroupEventBudget.Balance(1, 0, 1), reopened.balance(now));
            assertNull(reopened.reserve(held.event(), held.group(), now));
        }
        var separate = new SocialPolicyStore(temporary.newFolder().toPath()).groupEvents();
        assertEquals(3, separate.balance(now).remaining());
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
        assertEquals("History survives", reopened.history(group, alice.actor(), null, 0).messages().getFirst().text());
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
        var wave = reopened.pendingGreetings(id, member -> true).getFirst();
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
            var wave = waves.getFirst();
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
        var wave = reopened.pendingGreetings(id, member -> true).getFirst();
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
        var next = reopened.pendingGreetings(id, member -> true).getFirst();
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
        assertEquals(List.of(fourth, third), waves.getFirst().newcomers());
        assertEquals(List.of(alice, first, bob), waves.getFirst().existing());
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
        var wave = store.pendingGreetings(id, member -> true).getFirst();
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

    @Test public void textSchedulingChecksMembershipCreatorAndSnapshot() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var group = store.create(alice, UUID.randomUUID(), "Text", List.of(bob.actor()), ignored -> bob).group().id();
        var requestId = UUID.randomUUID();
        var read = new Request(requestId, group, null, null);
        var denied = GroupChatService.textScheduling(store, world, outsider.actor(), read);
        assertEquals(Status.DENIED, denied.status());
        assertNull(denied.snapshot());
        var member = GroupChatService.textScheduling(store, world, bob.actor(), read);
        assertEquals(Status.OK, member.status());
        assertFalse(member.canEdit());
        assertEquals(requestId, member.id());
        assertEquals(group, member.group());
        var next = new GroupChat.TextProfile(5, 3);
        var save = new Request(UUID.randomUUID(), group, member.snapshot(), next);
        assertEquals(Status.DENIED, GroupChatService.textScheduling(store, world, bob.actor(), save).status());
        var saved = GroupChatService.textScheduling(store, world, alice.actor(), save);
        assertEquals(Status.OK, saved.status());
        assertTrue(saved.canEdit());
        assertEquals(GroupChat.TextProfileSource.GROUP_OVERRIDE, saved.snapshot().source());
        assertEquals(next, GroupChatSchedulingSettings.load(world, false).textForGroup(group));
        assertEquals(Status.CONFLICT, GroupChatService.textScheduling(store, world, alice.actor(), save).status());
        var restore = new Request(UUID.randomUUID(), group, saved.snapshot(), null);
        assertEquals(Status.DENIED, GroupChatService.textScheduling(store, world, bob.actor(), restore).status());
        var restored = GroupChatService.textScheduling(store, world, alice.actor(), restore);
        assertEquals(Status.OK, restored.status());
        assertEquals(member.snapshot(), restored.snapshot());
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

    @Test public void committedOpeningsRotateAfterReopenUntilAPlayerSpeaks() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var other = maid("Other", alice);
        var group = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor(), other.actor()),
                actor -> actor.equals(first.actor()) ? first : other).group();
        var id = group.id();
        assertEquals(group.members(), GroupChatScheduler.openingMembers(group, null));
        for (var speaker : List.of(first, other, first)) {
            var snapshot = store.dialogueSnapshot(id);
            var previous = GroupChatScheduler.committedOpeningActor(snapshot);
            assertEquals(speaker, GroupChatScheduler.openingMembers(group, previous).stream()
                    .filter(member -> member.actor().kind() == GroupChat.Kind.MAID).findFirst().orElseThrow());
            var pending = store.startOpening(snapshot, speaker.actor(), UUID.randomUUID());
            var operation = pending.cycle().activeRequest();
            var sent = store.send(id, speaker.actor(), speaker.owner(), operation,
                    "Idle reply", List.of(), null, null, pending);
            assertTrue(sent.appended());
            store = new GroupChatStore(world);
            assertEquals(speaker.actor(), GroupChatScheduler.committedOpeningActor(store.dialogueSnapshot(id)));
            assertFalse(store.send(id, speaker.actor(), speaker.owner(), operation,
                    "Idle reply", List.of(), null, null, pending).appended());
            assertEquals(sent.message().sequence(), store.dialogueSnapshot(id).ledgerThrough());
        }
        var solo = new GroupChat.Group(id, group.name(), List.of(alice, first));
        assertEquals(List.of(alice), GroupChatScheduler.openingMembers(solo, first.actor()));
        store.send(id, alice.actor(), null, UUID.randomUUID(), "I am back");
        assertNull(GroupChatScheduler.committedOpeningActor(store.dialogueSnapshot(id)));
    }

    @Test public void committedOpeningWithDepartedSpeakerUsesCurrentMemberOrder() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var other = maid("Other", alice);
        var group = store.create(alice, UUID.randomUUID(), "Dialogue", List.of(first.actor(), other.actor()),
                actor -> actor.equals(first.actor()) ? first : other).group();
        var id = group.id();
        var opening = store.startOpening(store.dialogueSnapshot(id), first.actor(), UUID.randomUUID());
        assertTrue(store.send(id, first.actor(), first.owner(), opening.cycle().activeRequest(),
                "Idle opening", List.of(), null, null, opening).appended());
        var current = store.remove(id, alice.actor(), first.actor());
        var previous = GroupChatScheduler.committedOpeningActor(store.dialogueSnapshot(id));
        assertEquals(first.actor(), previous);
        assertEquals(List.of(alice, other), GroupChatScheduler.openingMembers(current, previous));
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

    @Test public void configuredTextLimitAdmitsFiveValidatedMentions() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var members = List.of(first, maid("Two", alice), maid("Three", alice), maid("Four", alice), maid("Five", alice));
        var actors = members.stream().map(Member::actor).toList();
        var group = store.create(alice, UUID.randomUUID(), "Dialogue", actors,
                actor -> members.get(actors.indexOf(actor))).group();
        var settings = GroupChatSchedulingSettings.load(world, true);
        GroupChatSchedulingSettings.updateTextOverride(world, group.id(), settings.textSnapshot(group.id()),
                new com.huhutalk.common.chat.GroupChat.TextProfile(5, 3));
        var effective = GroupChatSchedulingSettings.load(world, false).textForGroup(group.id());
        int limit = effective.participants();
        var text = new StringBuilder();
        var mentions = new java.util.ArrayList<Mention>();
        for (Member member : members) {
            mentions.add(new Mention(member.actor(), text.length()));
            text.append('@').append(member.name()).append(' ');
        }
        var sent = store.send(group.id(), alice.actor(), null, UUID.randomUUID(), text.append("Ready?").toString(), mentions);
        var candidates = GroupChatScheduler.explicitCandidates(group, sent.replyTargets(), limit);
        assertEquals(actors, candidates);
        assertEquals(List.of(first.actor()), GroupChatScheduler.explicitCandidates(group, java.util.Set.of(first.actor()), limit));
        var cycle = store.startPublicMentions(store.dialogueSnapshot(group.id()), sent.message(), candidates, limit,
                effective.repliesPerParticipant());
        assertEquals(actors, cycle.candidates());
        assertEquals(3, cycle.quota().turnsPerActor());
        var quote = GroupChatStore.archiveId(group.id(), sent.message().sequence());
        var requests = new java.util.HashSet<UUID>();
        for (int i = 0; i < 15; i++) {
            var snapshot = store.dialogueSnapshot(group.id());
            var actor = actors.get(i % actors.size());
            var member = members.get(i % members.size());
            if (i >= actors.size()) {
                var model = GroupChatScheduler.parseReply(
                        "{\"mode\":\"public\",\"text\":\"Continue\",\"nextActor\":\"" + actor.id() + "\"}", true);
                assertEquals(actor, GroupChatScheduler.nextPublicActor(snapshot.cycle(), model.nextActor()));
                assertNull(GroupChatScheduler.nextPublicActor(snapshot.cycle(), null));
            }
            var request = GroupChatScheduler.followupRequestId(snapshot.cycle(), actor);
            assertTrue(requests.add(request));
            var bound = store.bindDialogueReply(snapshot, actor, UUID.randomUUID(), request, sent.message());
            assertTrue(store.send(group.id(), actor, member.owner(), request, "Reply " + i,
                    List.of(), quote, null, bound).appended());
            var current = store.dialogueSnapshot(group.id()).cycle();
            assertEquals(i + 1, current.successfulTurns());
            assertEquals(i / actors.size() + 1, current.quota().used().get(actor.id()).intValue());
            store.finishPublicMentionReply(bound);
            assertEquals(current, store.dialogueSnapshot(group.id()).cycle());
        }
        var ended = store.dialogueSnapshot(group.id()).cycle();
        assertEquals(GroupDialogueCycle.State.ENDED, ended.state());
        assertNull(GroupChatScheduler.nextPublicActor(ended, actors.getFirst().id().toString()));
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

    @Test public void highProfileContinuesBeyondOrdinaryLimitsAcrossReopens() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var second = maid("Second", alice);
        var actors = List.of(first.actor(), second.actor());
        var id = store.create(alice, UUID.randomUUID(), "Dialogue", actors,
                actor -> actor.equals(first.actor()) ? first : second).group().id();
        var ordinaryPrompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "Ordinary").message();
        store.startPublicMentions(store.dialogueSnapshot(id), ordinaryPrompt, actors, 2, 1);
        var ordinaryRequest = UUID.randomUUID();
        var ordinary = store.bindDialogueReply(store.dialogueSnapshot(id), first.actor(),
                UUID.randomUUID(), ordinaryRequest, ordinaryPrompt);
        store.send(id, first.actor(), first.owner(), ordinaryRequest, "Ordinary reply", List.of(),
                GroupChatStore.archiveId(id, ordinaryPrompt.sequence()), null, ordinary);
        var reopenedOrdinary = new GroupChatStore(world);
        assertThrows(SecurityException.class, () -> reopenedOrdinary.bindDialogueReply(
                reopenedOrdinary.dialogueSnapshot(id), first.actor(), UUID.randomUUID(),
                UUID.randomUUID(), ordinaryPrompt));
        store.transitionDialogue(id, store.dialogueSnapshot(id), GroupDialogueCycle.State.ENDED);

        var prompt = store.send(id, alice.actor(), null, UUID.randomUUID(), "High profile").message();
        var cycle = store.startHighProfile(store.dialogueSnapshot(id), prompt, actors);
        var quote = GroupChatStore.archiveId(id, prompt.sequence());
        for (int turn = 1; turn <= 6; turn++) {
            var active = new GroupChatStore(world);
            var request = UUID.randomUUID();
            var operation = UUID.randomUUID();
            var bound = active.bindDialogueReply(active.dialogueSnapshot(id), first.actor(), operation, request, prompt);
            assertEquals(operation, bound.cycle().paymentOperation());
            var text = "Reply " + turn;
            assertTrue(active.send(id, first.actor(), first.owner(), request, text, List.of(),
                    quote, null, bound, turn == 6).appended());
            var reopened = new GroupChatStore(world);
            var after = reopened.dialogueSnapshot(id);
            assertEquals(cycle.id(), after.cycle().id());
            assertTrue(after.cycle().highProfile());
            assertEquals(turn, after.cycle().successfulTurns());
            assertEquals(Map.of(first.actor().id(), turn), after.cycle().quota().used());
            if (turn < 6) {
                assertEquals(first.actor(), GroupChatScheduler.nextPublicActor(after.cycle(), first.actor().id().toString()));
                assertEquals(second.actor(), GroupChatScheduler.nextPublicActor(after.cycle(), second.actor().id().toString()));
            } else {
                assertNull(GroupChatScheduler.nextPublicActor(after.cycle(), first.actor().id().toString()));
            }
            assertEquals(after.ledgerThrough(), after.cycle().committedThrough());
            assertFalse(reopened.send(id, first.actor(), first.owner(), request, text, List.of(),
                    quote, null, bound).appended());
            assertEquals(after, reopened.dialogueSnapshot(id));
        }

        var reopened = new GroupChatStore(world);
        var waiting = reopened.dialogueSnapshot(id);
        assertEquals(GroupDialogueCycle.State.WAITING_FOR_PLAYER, waiting.cycle().state());
        assertThrows(SecurityException.class, () -> reopened.bindDialogueReply(waiting, first.actor(),
                UUID.randomUUID(), UUID.randomUUID(), prompt));
        assertThrows(IllegalStateException.class,
                () -> reopened.resumeDialogue(id, waiting, alice.actor(), quote, prompt.sequence()));
        var answer = reopened.send(id, alice.actor(), null, UUID.randomUUID(), "Continue").message();
        var answerQuote = GroupChatStore.archiveId(id, answer.sequence());
        var resumed = reopened.resumeDialogue(id, reopened.dialogueSnapshot(id), alice.actor(),
                answerQuote, answer.sequence());
        assertEquals(waiting.cycle().quota(), resumed.quota());
        assertThrows(SecurityException.class, () -> reopened.bindDialogueReply(reopened.dialogueSnapshot(id),
                second.actor(), UUID.randomUUID(), UUID.randomUUID(), prompt));
        var staleRequest = UUID.randomUUID();
        var stale = reopened.bindDialogueReply(reopened.dialogueSnapshot(id), second.actor(),
                UUID.randomUUID(), staleRequest, answer);
        reopened.send(id, alice.actor(), null, UUID.randomUUID(), "New input");
        assertThrows(IllegalStateException.class, () -> reopened.send(id, second.actor(), second.owner(),
                staleRequest, "Late", List.of(), answerQuote, null, stale));
        var current = reopened.transitionDialogue(id, reopened.dialogueSnapshot(id), GroupDialogueCycle.State.CONTINUING);
        assertEquals(6, current.successfulTurns());
        var request = UUID.randomUUID();
        var bound = reopened.bindDialogueReply(reopened.dialogueSnapshot(id), second.actor(),
                UUID.randomUUID(), request, answer);
        reopened.remove(id, alice.actor(), second.actor());
        assertThrows(SecurityException.class, () -> reopened.send(id, second.actor(), second.owner(),
                request, "Departed", List.of(), answerQuote, null, bound));
        var ended = reopened.transitionDialogue(id, reopened.dialogueSnapshot(id), GroupDialogueCycle.State.ENDED);
        assertEquals(6, ended.successfulTurns());
        assertEquals(ended, new GroupChatStore(world).dialogueSnapshot(id).cycle());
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
                    List.of(), null, null, pending).appended());
            head = store.dialogueSnapshot(id);
            assertEquals(GroupDialogueCycle.State.CONTINUING, head.cycle().state());
        }
        assertEquals(5, head.cycle().successfulTurns());
        assertEquals(GroupDialogueCycle.State.ENDED,
                store.transitionDialogue(id, head, GroupDialogueCycle.State.ENDED).state());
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
        assertEquals(alice.actor(), page.messages().getFirst().sender());
        assertEquals(alice.name(), page.messages().getFirst().author());
        assertEquals(two.timestampMillis(), page.messages().getFirst().timestampMillis());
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
                GroupChat.MessageType.TEXT, "Original", null), head.messages().getFirst());
        assertEquals(1, head.messages().get(1).quote().sequence());
        assertNull(head.messages().getLast().quote());
        var projected = GroupChatIdentityProjection.lines(head.messages(), first.actor());
        assertEquals(GroupChatIdentityProjection.Role.SELF, projected.getFirst().speaker());
        assertEquals(GroupChatIdentityProjection.Role.PLAYER, projected.get(1).speaker());
        assertEquals(first.actor(), projected.get(1).quotedAuthor().actor());
        assertNull(projected.getLast().quotedAuthor());
        var sameName = GroupChatIdentityProjection.identity(second.actor(), first.name(), first.actor());
        assertEquals(GroupChatIdentityProjection.Role.OTHER_MAID, sameName.role());
        assertEquals(projected.getFirst().author(), sameName.name());
        assertFalse(projected.getFirst().sender().equals(sameName.actor()));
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
        var former = reopened.authorizedHistory(id, first, List.of(first), 42, 43).messages().getFirst();
        assertEquals(second.actor(), former.sender());
        assertEquals(second.name(), former.author());
        assertEquals(formerLine.sequence(), former.sequence());
        assertEquals(former, reopened.publicAuthorizedHistory(id, first, ignored -> true).messages().getLast());
    }

    @Test public void publicReplyUsesCommittedHistoryAndFiltersPlayerAuthorsAndQuotes() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var id = store.create(alice, UUID.randomUUID(), "Public", List.of(bob.actor(), outsider.actor(), first.actor()),
                Map.of(bob.actor(), bob, outsider.actor(), outsider, first.actor(), first)::get).group().id();
        var source = store.send(id, bob.actor(), null, UUID.randomUUID(), "Bob's source").message();
        var trigger = store.send(id, alice.actor(), null, UUID.randomUUID(), "@First, hello", List.of(),
                GroupChatStore.archiveId(id, source.sequence())).message();
        for (int index = 0; index < 35; index++) {
            store.send(id, first.actor(), first.owner(), UUID.randomUUID(), "After trigger " + index);
        }
        assertTrue(store.canSeeMessage(id, alice.actor(), null, trigger.sequence()));
        assertTrue(store.canSeeMessage(id, first.actor(), first.owner(), trigger.sequence()));
        var snapshot = store.publicAuthorizedHistory(id, first, ignored -> true);
        var prompt = new java.util.LinkedHashMap<String, Object>();
        GroupChatScheduler.appendPublicReplyHistory(prompt, snapshot, trigger.sequence());
        var json = new com.google.gson.Gson().toJsonTree(prompt).getAsJsonObject();
        var messages = json.getAsJsonArray("messages");
        assertEquals(37, messages.size());
        assertEquals(source.sequence(), json.get("quotedSequence").getAsLong());
        var firstRow = messages.get(0).getAsJsonObject();
        assertEquals(bob.actor().id().toString(), firstRow.getAsJsonObject("sender").get("id").getAsString());
        assertEquals(bob.name(), firstRow.get("author").getAsString());
        assertEquals(source.timestampMillis(), firstRow.get("timestampMillis").getAsLong());
        assertEquals("TEXT", firstRow.get("type").getAsString());
        assertEquals(snapshot.committedThrough(), messages.get(36).getAsJsonObject().get("sequence").getAsLong());

        var offline = store.publicAuthorizedHistory(id, first, player -> !player.equals(bob.actor().id()));
        assertEquals(trigger.sequence(), offline.messages().getFirst().sequence());
        assertNull(offline.messages().getFirst().quote());
        assertFalse(offline.equals(snapshot));

        store.remove(id, alice.actor(), bob.actor());
        assertEquals(offline, store.publicAuthorizedHistory(id, first, ignored -> true));

        store.clear(id, outsider.actor(), trigger.sequence());
        var cleared = store.publicAuthorizedHistory(id, first, ignored -> true);
        assertEquals(trigger.sequence() + 1, cleared.messages().getFirst().sequence());
        assertFalse(offline.equals(cleared));

        store.send(id, alice.actor(), null, UUID.randomUUID(), "New committed message");
        var updated = store.publicAuthorizedHistory(id, first, ignored -> true);
        assertEquals(cleared.committedThrough() + 1, updated.committedThrough());
        assertFalse(cleared.equals(updated));
        store.clear(id, alice.actor(), trigger.sequence());
        assertFalse(store.canSeeMessage(id, alice.actor(), null, trigger.sequence()));
        store.remove(id, alice.actor(), first.actor());
        assertThrows(SecurityException.class, () -> store.publicAuthorizedHistory(id, first, ignored -> true));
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
        store.clear(id, bob.actor(), 1);
        java.util.function.Predicate<UUID> online = player -> !player.equals(bob.actor().id());
        var audience = List.of(first);
        var general = store.prepareSummary(id, first, audience, quoted.sequence()).orElseThrow();
        assertEquals(3, general.messages().size());
        assertNotNull(general.messages().getLast().quote());
        var generalContent = new GroupHistorySummaryStore.Content("General", List.of(), List.of());
        var generalSummary = store.commitSummary(id, first, audience, general, generalContent);
        assertTrue(store.readPublicSummary(id, first, online).isEmpty());

        var prepared = store.preparePublicSummary(id, first, online, quoted.sequence()).orElseThrow();
        assertTrue(prepared.previous().isEmpty());
        assertEquals(1L, prepared.afterExclusive());
        assertEquals(store.publicAuthorizedHistory(id, first, online).messages(), prepared.messages());
        assertEquals(List.of(quoted.sequence()), prepared.messages().stream().map(GroupChatStore.HistoryLine::sequence).toList());
        assertNull(prepared.messages().getFirst().quote());

        var appended = store.send(id, alice.actor(), null, UUID.randomUUID(), "Appended").message();
        var content = new GroupHistorySummaryStore.Content(prepared.messages().getFirst().text(), List.of(), List.of());
        var summary = store.commitPublicSummary(id, first, online, prepared, content);
        var reopened = new GroupChatStore(world);
        assertEquals(summary, reopened.readPublicSummary(id, first, online).orElseThrow());
        assertEquals(generalSummary, reopened.readSummary(id, first, audience).orElseThrow());
        assertEquals(appended.sequence(), reopened.publicAuthorizedHistory(id, first, online).committedThrough());
        assertThrows(IllegalStateException.class,
                () -> reopened.commitPublicSummary(id, first, online, prepared, content));

        var next = reopened.preparePublicSummary(id, first, online, appended.sequence()).orElseThrow();
        assertEquals(summary, next.previous().orElseThrow());
        assertEquals("Appended", next.messages().getFirst().text());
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
        assertEquals(seen.sequence(), reopened.history(id, second.actor(), second.owner(), 0).messages().getFirst().sequence());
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
        assertEquals(relevant.sequence(), memories.getFirst().sequence());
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
        assertTrue(nextPage.rows().getFirst().sequence() < firstPage.rows().getLast().sequence());
        var result = com.huhutalk.common.chat.ConversationArchive.search(archive, "FIRST", 0).rows().getFirst();
        assertEquals(original.text(), result.text());
        assertEquals(result, com.huhutalk.common.chat.ConversationArchive.around(archive, result.id()).rows().getFirst());
        var around = com.huhutalk.common.chat.ConversationArchive.Direction.AROUND;
        var bounded = store.timeline(group, op, around, result.sequence(), result.id()).window();
        assertEquals(original, bounded.rows().getFirst());
        assertEquals(16, bounded.rows().size());
        assertFalse(bounded.older());
        assertTrue(bounded.newer());
        var newer = store.timeline(group, op, com.huhutalk.common.chat.ConversationArchive.Direction.NEWER,
                bounded.rows().getLast().sequence(), null).window();
        assertEquals(bounded.rows().getLast().sequence() + 1, newer.rows().getFirst().sequence());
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
        assertNull(reopened.history(group, alice.actor(), null, 0).messages().getLast().quote());
        assertNull(reopened.history(group, first.actor(), alice.actor().id(), 0).messages().getLast().quote());
        assertNotNull(reopened.history(group, bob.actor(), null, 0).messages().getLast().quote());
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
            var message = reopened.history(group, bob.actor(), null, 0).messages().getLast();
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
        assertEquals(2, latest.messages().getFirst().sequence());
        assertEquals(GroupChat.PAGE_SIZE + 1, latest.messages().getLast().sequence());
        var older = store.history(id, bob.actor(), null, latest.messages().getFirst().sequence());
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
        assertNull(reopened.inbox(alice.actor(), null).getFirst().latest());
        assertEquals(0, reopened.inbox(alice.actor(), null).getFirst().unread());
        assertTrue(reopened.history(group, alice.actor(), null, 0).messages().isEmpty());
        assertNull(reopened.send(group, alice.actor(), null, original, old.text()).message());
        assertEquals(List.of(old), reopened.history(group, bob.actor(), null, 0).messages());

        var next = reopened.send(group, bob.actor(), null, UUID.randomUUID(), "New after clear").message();
        reopened.clear(group, alice.actor(), old.sequence());
        var history = reopened.history(group, alice.actor(), null, 0);
        assertEquals(List.of(next), history.messages());
        assertFalse(history.more());
        assertTrue(reopened.history(group, alice.actor(), null, next.sequence()).messages().isEmpty());
        assertEquals(1, reopened.inbox(alice.actor(), null).getFirst().unread());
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

    @Test public void legacyWorldRetainsItsLimitsAndExhaustsRequestsFirst() throws Exception {
        var world = temporary.newFolder().toPath();
        var chat = new GroupChatStore(world);
        var store = new SocialPolicyStore(world);
        store.setWorld(store.world().withBudget(12, false, false));
        store.groupEvents().setLimit(50);
        store = new SocialPolicyStore(world);
        var budget = store.groupEvents();
        var group = chat.create(alice, UUID.randomUUID(), "Budget", List.of(first.actor()), ignored -> first).group().id();
        var scope = new SocialPolicyStore.Scope(first.owner(), first.actor().id().toString());
        var director = new SocialPolicyStore.GroupScope(group, null);
        long now = System.currentTimeMillis();
        for (int i = 0; i < 6; i++) {
            var ticket = budget.reserve(UUID.randomUUID(), group, now);
            var turn = UUID.randomUUID();
            assertNotNull(store.reserveGroupModel(director, SocialPolicyStore.Stage.GROUP_JUDGMENT,
                    turn, UUID.randomUUID(), now).request());
            assertNotNull(store.reserveGroupModel(scope, SocialPolicyStore.Stage.GROUP_OPENING,
                    group, turn, UUID.randomUUID(), now).request());
            assertTrue(budget.bind(ticket, turn));
            chat.send(group, first.actor(), first.owner(), turn, "Reply " + i);
            budget.reconcile(ticket, chat, true);
        }
        assertEquals(12, store.usedToday(now));
        assertEquals(44, budget.balance(now).remaining());
        assertEquals(SocialPolicyStore.Admission.LIMIT, store.reserveGroupModel(director,
                SocialPolicyStore.Stage.GROUP_JUDGMENT, UUID.randomUUID(), UUID.randomUUID(), now).admission());
    }
}
