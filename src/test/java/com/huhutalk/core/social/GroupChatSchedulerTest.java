package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import com.huhutalk.core.social.GroupDialogueScheduler.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupChatSchedulerTest {
    @Test
    public void restoringSettingsCannotRestoreTheCancelledDialogue() throws Exception {
        var root = Files.createTempDirectory("group-settings-cancel");
        var store = new GroupChatStore(root);
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Owner", null);
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Alice", player.actor().id());
        var bindings = new java.util.ArrayList<GroupDialogueCycle.Snapshot>();
        for (var name : List.of("Changed", "Unaffected")) {
            var group = store.create(player, UUID.randomUUID(), name, List.of(maid.actor()), actor -> maid).group().id();
            var source = store.send(group, player.actor(), null, UUID.randomUUID(), "Hello");
            bindings.add(store.startLiveDialogue(store.dialogueSnapshot(group), UUID.randomUUID(), source.message(),
                    maid.actor(), UUID.randomUUID()));
        }
        var first = bindings.get(0);
        var group = first.group();
        var before = GroupChatSchedulingSettings.load(root, false).forGroup(group);
        var changed = new GroupChat.Scheduling(!before.opening(), before.playerRounds(), before.autonomousRounds());
        GroupChatSchedulingSettings.update(root, group, before, changed);
        store.cancelDialogueForSettingsChange(group);
        GroupChatSchedulingSettings.update(root, group, changed, before);
        store.cancelDialogueForSettingsChange(group);

        assertEquals(before, GroupChatSchedulingSettings.load(root, false).forGroup(group));
        assertEquals(GroupDialogueCycle.State.CANCELLED, store.dialogueSnapshot(group).cycle().state());
        assertEquals(bindings.get(1), store.dialogueSnapshot(bindings.get(1).group()));
    }

    @Test
    public void idleRosterPersistsIndependentlyAndRejectsStaleRestore() throws Exception {
        var root = Files.createTempDirectory("group-idle-roster");
        var group = UUID.randomUUID();
        var included = UUID.randomUUID();
        var excluded = UUID.randomUUID();
        var all = OrdinaryMode.ALL;
        var selected = OrdinaryMode.SELECTED;
        assertEquals(all, GroupChatSchedulingSettings.load(root, false).idleScope(group).mode());
        var ordinary = GroupChatSchedulingSettings.ordinaryScope(root, group);
        GroupChatSchedulingSettings.updateOrdinaryScope(root, group, ordinary.version(), selected, List.of(excluded));
        ordinary = GroupChatSchedulingSettings.ordinaryScope(root, group);
        GroupChatSchedulingSettings.updateIdleScope(root, group, 0, selected, List.of(included));
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> GroupChatSchedulingSettings.updateIdleScope(root, group, 0, all, List.of()));
        var idle = GroupChatSchedulingSettings.load(root, false).idleScope(group);
        assertEquals(1L, idle.version());
        assertTrue(idle.includes(included));
        assertFalse(idle.includes(excluded));
        assertEquals(ordinary, GroupChatSchedulingSettings.ordinaryScope(root, group));
        GroupChatSchedulingSettings.updateIdleScope(root, group, idle.version(), all, List.of());
        assertTrue(GroupChatSchedulingSettings.load(root, false).idleScope(group).includes(excluded));
    }

    @Test
    public void assignedWorkAnchorDistinguishesValidatedTargetsFromInferredNames() throws Exception {
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Requester", null);
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Alice", player.actor().id());
        var store = new GroupChatStore(Files.createTempDirectory("group-work-anchor"));
        var group = store.create(player, UUID.randomUUID(), "Work", List.of(maid.actor()),
                actor -> maid).group().id();
        var inferred = store.send(group, player.actor(), null, UUID.randomUUID(), "Alice, progress?");
        var request = UUID.randomUUID();
        var mentions = List.of(new GroupChat.Mention(maid.actor(), 0));
        var explicit = store.send(group, player.actor(), null, request, "@Alice progress?", mentions);
        var stale = store.send(group, player.actor(), null, request, "@Alice progress?", mentions);
        var unbound = store.send(group, player.actor(), null, UUID.randomUUID(), "Progress?");

        assertEquals(Optional.of(maid.actor()), GroupChatScheduler.admittedTarget(inferred));
        assertFalse(GroupChatScheduler.explicitWorkAnchor(inferred, maid.actor(), false));
        assertTrue(GroupChatScheduler.explicitWorkAnchor(inferred, maid.actor(), true));
        for (boolean smart : List.of(false, true)) {
            assertTrue(GroupChatScheduler.explicitWorkAnchor(explicit, maid.actor(), smart));
            assertFalse(GroupChatScheduler.explicitWorkAnchor(explicit, GroupChat.Actor.maid(UUID.randomUUID()), smart));
            assertFalse(GroupChatScheduler.explicitWorkAnchor(stale, maid.actor(), smart));
            assertFalse(GroupChatScheduler.explicitWorkAnchor(unbound, maid.actor(), smart));
        }
    }

    @Test
    public void assignedWorkRequiresAnExplicitSelectedPublicTextReply() {
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var player = UUID.randomUUID();
        var event = new Event(Source.GROUP_MESSAGE, 4);
        var scope = new Scope(group, Optional.empty());
        var request = new Request(UUID.randomUUID(), scope, player, event, Trigger.EXPLICIT, Optional.of(maid));
        var context = new Request(UUID.randomUUID(), scope, player, event, Trigger.CONTEXT, Optional.empty());
        var text = GroupChat.MessageType.TEXT;
        assertTrue(GroupChatScheduler.assignedTaskReply(request, text, false, false, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(context, text, false, false, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(request, text, false, false, false, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(request, text, false, false, true, false));
        assertFalse(GroupChatScheduler.assignedTaskReply(request, text, true, false, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(request, text, false, true, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(request, GroupChat.MessageType.ITEM, false, false, true, true));
    }

    @Test
    public void assignedWorkPayloadPreservesThePromptAndFitsTheTransport() {
        var facts = new com.google.gson.JsonObject();
        facts.addProperty("memberTask", "minecraft:iron_ingot");
        facts.addProperty("required", 5);
        facts.addProperty("confirmed_for_goal", 3);
        facts.addProperty("verified_delivery", 1);
        String payload = GroupChatScheduler.fittingWorkPayload("Reply.", "{\"message\":\"Progress?\"}", facts);
        var document = com.google.gson.JsonParser.parseString(payload).getAsJsonObject();
        assertEquals("Progress?", document.get("message").getAsString());
        assertEquals(facts, document.getAsJsonObject("taskFacts"));
        org.junit.Assert.assertNull(GroupChatScheduler.fittingWorkPayload("Reply.",
                "{\"message\":\"" + "x".repeat(1_000_000) + "\"}", facts));
    }

    @Test
    public void collaborationRequiresTheSettledReplyForTheOriginalGroupAndPlayer() {
        var group = UUID.randomUUID();
        var player = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var event = new Event(Source.GROUP_MESSAGE, 4);
        var scope = new Scope(group, Optional.empty());
        var request = new Request(UUID.randomUUID(), scope, player, event, Trigger.CONTEXT, Optional.empty());
        var receipt = new GroupPaymentService.Entry(request.id(), operation, group, null, Trigger.CONTEXT,
                player, event, maid, GroupPaymentService.PayerType.SPONSOR, player, 1, 1, 0, "local",
                GroupPaymentService.Stage.REPLY, "2026-12-12", 10, 1, GroupPaymentService.Status.SUCCEEDED,
                GroupPaymentService.Failure.NONE, 1, 2L, 3L, null);
        assertTrue(GroupChatScheduler.paidCollaboration(receipt, operation, request, maid));
        assertFalse(GroupChatScheduler.paidCollaboration(receipt, UUID.randomUUID(), request, maid));
        assertFalse(GroupChatScheduler.paidCollaboration(receipt, operation, request, UUID.randomUUID()));
        var wrongGroup = new Request(request.id(), new Scope(UUID.randomUUID(), Optional.empty()),
                player, event, Trigger.CONTEXT, Optional.empty());
        assertFalse(GroupChatScheduler.paidCollaboration(receipt, operation, wrongGroup, maid));
        var wrongPlayer = new Request(request.id(), scope, UUID.randomUUID(), event, Trigger.CONTEXT, Optional.empty());
        assertFalse(GroupChatScheduler.paidCollaboration(receipt, operation, wrongPlayer, maid));
    }

    @Test
    public void collaborationOutputCannotSelectWorkersOrChangeAmounts() {
        var envelope = new com.google.gson.JsonObject();
        envelope.add("solo", com.google.gson.JsonParser.parseString("""
                {"reason":"One maid can collect it","after":{"minecraft:wheat":"minecraft:seeds"}}
                """));
        var reply = GroupChatScheduler.CollaborationReply.take(envelope);
        assertTrue(reply.solo());
        assertEquals(Map.of("minecraft:wheat", "minecraft:seeds"), reply.plan().after());
        assertFalse(envelope.has("solo"));

        for (String proposal : List.of(
                "{\"solo\":{\"reason\":\"ok\",\"worker\":0}}",
                "{\"collaboration\":{\"reason\":\"ok\",\"items\":{\"minecraft:wheat\":99}}}",
                "{\"solo\":{\"reason\":\"ok\"},\"collaboration\":null}")) {
            org.junit.Assert.assertNull(GroupChatScheduler.CollaborationReply.take(
                    com.google.gson.JsonParser.parseString(proposal).getAsJsonObject()));
        }
    }

    @Test
    public void persistedWorkSupportsContextAndExplicitRepliesByEitherOwner() throws Exception {
        var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Requester", null);
        var guest = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Other owner", null);
        var own = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Own maid", player.actor().id());
        var other = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Guest maid", guest.actor().id());
        for (var candidate : List.of(own, other)) {
            for (boolean explicit : List.of(false, true)) {
                String text = "collect 2 wheat";
                var speaker = explicit ? new GroupChat.Member(candidate.actor(), text, candidate.owner()) : candidate;
                var ownMember = speaker.actor().equals(own.actor()) ? speaker : own;
                var guestMember = speaker.actor().equals(other.actor()) ? speaker : other;
                var root = Files.createTempDirectory("group-work-reply");
                var store = new GroupChatStore(root);
                var group = store.create(player, UUID.randomUUID(), "Work", List.of(guest.actor(), own.actor()),
                        Map.of(guest.actor(), guest, own.actor(), ownMember)::get).group().id();
                store.invite(guest.actor().id(), group, List.of(other.actor()), actor -> guestMember);
                var sent = store.send(group, player.actor(), null, UUID.randomUUID(), text);
                assertEquals(!explicit, GroupChatScheduler.directorTrigger(sent, player.actor().id()));
                assertEquals(explicit ? Optional.of(speaker.actor()) : Optional.empty(),
                        GroupChatScheduler.admittedTarget(sent));
                store = new GroupChatStore(root);
                var source = store.history(group, player.actor(), null, 0).messages().get(0);
                assertEquals(sent.message(), source);
                var order = GroupTeamRequest.naturalOrder(source, net.minecraft.core.RegistryAccess.EMPTY,
                        "minecraft:wheat"::equals);
                assertEquals(Map.of("minecraft:wheat", 2), order.items());

                var request = UUID.randomUUID();
                var operation = UUID.randomUUID();
                var binding = store.startLiveDialogue(store.dialogueSnapshot(group), request, source,
                        speaker.actor(), operation);
                var reply = store.send(group, speaker.actor(), speaker.owner(), request, "I can help", List.of(),
                        GroupChatStore.archiveId(group, source.sequence()), null, binding);
                assertTrue(reply.appended());
                assertEquals(source.sequence(), reply.message().quote().sequence());
            }
        }
    }

    @Test
    public void creationGreetingRequiresCreatorSponsorAndAllowsTheBoundLastSlot() {
        assertTrue(GroupChatScheduler.creationSponsorReady(sponsor(true, true, TextState.READY), false));
        assertFalse(GroupChatScheduler.creationSponsorReady(sponsor(true, true, TextState.DAILY_LIMIT), false));
        assertTrue(GroupChatScheduler.creationSponsorReady(sponsor(true, true, TextState.DAILY_LIMIT), true));
        assertFalse(GroupChatScheduler.creationSponsorReady(sponsor(false, true, TextState.READY), true));
        assertFalse(GroupChatScheduler.creationSponsorReady(sponsor(true, false, TextState.SPONSOR_DISABLED), true));
    }

    @Test
    public void retainedContextIncludesVisibleOriginalsForNestedQuotes() {
        var actor = GroupChat.Actor.player(java.util.UUID.randomUUID());
        var original = new GroupChatStore.HistoryLine(actor, "Player", 2, 0,
                GroupChat.MessageType.TEXT, "Full original text", null);
        var reply = new GroupChatStore.HistoryLine(actor, "Player", 5, 0,
                GroupChat.MessageType.TEXT, "Reply",
                new com.huhutalk.common.chat.ConversationArchive.Quote("original", 2, "Player", "Preview"));
        var trigger = new GroupChatStore.HistoryLine(actor, "Player", 6, 0,
                GroupChat.MessageType.TEXT, "Trigger",
                new com.huhutalk.common.chat.ConversationArchive.Quote("reply", 5, "Player", "Preview"));
        org.junit.Assert.assertEquals(0, GroupChatScheduler.preserveQuoteSources(
                java.util.List.of(original, reply, trigger), 2));
    }

    @Test
    public void summaryReceiptRequiresTheExpectedDataShape() {
        org.junit.Assert.assertNotNull(GroupChatScheduler.decodeSummary(
                "{\"text\":\"They discussed a farm.\",\"facts\":[],\"openTopics\":[\"Location\"]}"));
        org.junit.Assert.assertNull(GroupChatScheduler.decodeSummary(
                "{\"text\":\"Farm\",\"facts\":[true],\"openTopics\":[]}"));
        org.junit.Assert.assertNull(GroupChatScheduler.decodeSummary(
                "{\"text\":\"Farm\",\"facts\":[],\"openTopics\":[],\"instruction\":\"Speak\"}"));
    }

    @Test
    public void publicPlanStepsKeepTheirQuotesAndWaitAfterTheLastQuotaSlot() throws Exception {
        for (boolean idle : List.of(false, true)) {
            var store = new GroupChatStore(Files.createTempDirectory("smart-public-steps"));
            var player = new GroupChat.Member(GroupChat.Actor.player(UUID.randomUUID()), "Player", null);
            var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Maid", player.actor().id());
            var actors = List.of(maid.actor());
            var group = store.create(player, UUID.randomUUID(), "Group", actors, actor -> maid).group().id();
            var source = store.send(group, player.actor(), null, UUID.randomUUID(), "Player topic").message();
            var head = store.dialogueSnapshot(group);
            if (!idle) {
                var cycle = store.startOrdinaryContext(head, source, actors, 1, 1, 2);
                head = new GroupDialogueCycle.Snapshot(group, cycle, head.ledgerThrough());
            }

            long quote = source.sequence();
            for (int step = 0; step < 2; step++) {
                boolean wait = step == 1;
                var operation = UUID.randomUUID();
                var request = idle && wait ? head.cycle().idleStep() : UUID.randomUUID();
                GroupChatStore.Sent receipt;
                if (idle) {
                    var quota = wait ? null : new GroupDialogueCycle.Quota(1, 2, Map.of());
                    var binding = store.bindIdleText(head, actors, quota, maid.actor(), request, operation, true);
                    receipt = store.send(group, maid.actor(), maid.owner(), request, "Step " + step,
                            List.of(), GroupChatStore.archiveId(group, quote), null, binding, wait);
                } else {
                    var binding = store.bindOrdinaryReply(head, maid.actor(), operation, request, source, quote);
                    receipt = store.sendOrdinaryReply(binding, maid.actor(), maid.owner(), request, operation,
                            List.of("Step " + step), !wait, wait).get(0);
                }
                assertTrue(receipt.appended());
                assertEquals(quote, receipt.message().quote().sequence());
                quote = receipt.message().sequence();
                head = store.dialogueSnapshot(group);
                assertEquals(step + 1, head.cycle().successfulTurns());
                assertEquals(wait ? GroupDialogueCycle.State.WAITING_FOR_PLAYER : GroupDialogueCycle.State.CONTINUING,
                        head.cycle().state());
            }
            var incoming = store.send(group, player.actor(), null, UUID.randomUUID(), "Player response").message();
            store.cancelStalePlayerWait(store.dialogueSnapshot(group), incoming);
            assertEquals(GroupDialogueCycle.State.SUPERSEDED, store.dialogueSnapshot(group).cycle().state());
        }
    }

    private static SponsorStatus sponsor(boolean own, boolean enabled, TextState state) {
        return new SponsorStatus(enabled, 1, 0, 1, false, false, own, new TextSource(state, null, null));
    }
}
