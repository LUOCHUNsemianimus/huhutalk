package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.ConversationArchive;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class GroupVideoMaidSpeechTest {
    @Rule public TemporaryFolder world = new TemporaryFolder();

    @Test public void videoHoldReleasesWithoutHttpAndAcceptsLateEvidenceAfterDeliveryCloses() throws Exception {
        var policy = new SocialPolicyStore(world.newFolder().toPath());
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.DAILY, 1));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var stage = SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY;
        var group = UUID.randomUUID();
        long now = 86_400_000L;
        var turn = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var hold = policy.reserveVideoReply(scope, stage, group, turn, now, operation).request();
        assertNotNull(hold);
        assertEquals(operation, hold.id());
        assertTrue(policy.canUseVideoReply(hold, now));
        assertFalse(policy.canDeliverVideoReply(hold, now));
        assertEquals(SocialPolicyStore.Admission.DUPLICATE,
                policy.reserveVideoReply(scope, stage, group, turn, now).admission());
        assertEquals(1, policy.usedToday(now));
        assertNull(policy.reserveVideoReply(scope, stage, group, UUID.randomUUID(), now).request());
        GroupVideoMaidSpeech.settle(policy, hold, null, false);
        assertEquals(0, policy.usedToday(now));
        assertEquals(SocialPolicyStore.DispatchState.RELEASED,
                policy.receipt(hold.id()).orElseThrow().dispatch().state());

        assertEquals(SocialPolicyStore.Status.UNKNOWN, policy.receipt(hold.id()).orElseThrow().status());
        assertEquals("not_dispatched", policy.receipt(hold.id()).orElseThrow().result());
        assertEquals(SocialPolicyStore.Admission.DUPLICATE,
                policy.reserveVideoReply(scope, stage, group, turn, now).admission());
        assertEquals(0, policy.usedToday(now));

        var last = policy.reserveVideoReply(scope, stage, group, UUID.randomUUID(), now).request();
        assertTrue(policy.beginVideoReply(last, now, "provider", "model"));
        assertFalse(policy.beginVideoReply(last, now, "provider", "model"));
        assertTrue(policy.canUseVideoReply(last, now));
        assertTrue(policy.canDeliverVideoReply(last, now));
        GroupVideoMaidSpeech.settle(policy, last, null, false);
        assertFalse(policy.canUseVideoReply(last, now));
        policy.observeVideoReply(last, 200, null);
        policy.observeVideoReply(last, 200, new SocialPolicyStore.Usage(7));
        policy.observeVideoReply(last, 200, new SocialPolicyStore.Usage(9));
        assertEquals(7, policy.receipt(last.id()).orElseThrow().usage().totalTokens());
        assertEquals(1, policy.usedToday(now));
    }

    @Test public void legacyVideoModelCanBeginOnceWithUnknownAccountingLabel() throws Exception {
        var policy = new SocialPolicyStore(world.newFolder().toPath());
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.DAILY, 1));
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        long now = 86_400_000L;
        var hold = policy.reserveVideoReply(scope, SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                UUID.randomUUID(), UUID.randomUUID(), now).request();
        assertNotNull(hold);

        assertTrue(policy.beginVideoReply(hold, now, "provider", "custom+preview"));
        assertFalse(policy.beginVideoReply(hold, now, "provider", "custom+preview"));
        assertTrue(policy.canDeliverVideoReply(hold, now));
        GroupVideoMaidSpeech.settle(policy, hold, null, false);
        var receipt = policy.receipt(hold.id()).orElseThrow();
        assertEquals(new SocialPolicyStore.Dispatch(SocialPolicyStore.DispatchState.UNKNOWN, "provider", "", null),
                receipt.dispatch());
        assertEquals(SocialPolicyStore.UsageStatus.UNKNOWN, receipt.usageStatus());
        assertEquals(1, policy.usedToday(now));
    }

    @Test public void liveVideoNamesRespectBoundariesAndPlainNumbersAreNotMentions() {
        var owner = GroupChat.Actor.player(UUID.randomUUID());
        var maid = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Mira", owner.id());
        assertEquals(maid.actor(), GroupChatScheduler.directMaid("Mira，帮个忙", List.of(maid)).orElseThrow());
        assertEquals(maid.actor(), GroupChatScheduler.directMaid("嘿，Mira！", List.of(maid)).orElseThrow());
        assertEquals(maid.actor(), GroupChatScheduler.directMaid("请问 @Mira", List.of(maid)).orElseThrow());
        for (String text : List.of("@Mirabelle", "#42", "Mira在开门", "Mira opened the door", "我看见Mira，门开了")) {
            assertTrue(GroupChatScheduler.directMaid(text, List.of(maid)).isEmpty());
        }
        var player = new GroupChat.Member(owner, "Mira", null);
        var other = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Mira", owner.id());
        assertTrue(GroupChatScheduler.directMaid("Mira，帮个忙", List.of(maid, player)).isEmpty());
        assertTrue(GroupChatScheduler.directMaid("＠Mira", List.of(maid, other)).isEmpty());

        var members = List.of(player, maid, other);
        var group = new GroupChat.Group(UUID.randomUUID(), "Fixture", members);
        var message = new GroupChat.Message(1, player.actor(), "Mira，帮个忙", 0);
        assertTrue(GroupChatScheduler.dialogueTargets(group, message, Set.of()).isEmpty());
        assertEquals(Set.of(other.actor()),
                GroupChatScheduler.dialogueTargets(group, message, Set.of(other.actor())));
        var uniqueGroup = new GroupChat.Group(group.id(), group.name(), List.of(new GroupChat.Member(owner, "Owner", null), maid));
        assertEquals(Set.of(maid.actor()),
                GroupChatScheduler.dialogueTargets(uniqueGroup, message, Set.of()));
        var quoted = new GroupChat.Message(2, owner, message.text(), 0, GroupChat.MessageType.TEXT, null,
                new ConversationArchive.Quote("fixture", 1, "Owner", "Earlier message"));
        assertTrue(GroupChatScheduler.dialogueTargets(uniqueGroup, quoted, Set.of()).isEmpty());
    }

    @Test public void liveVideoInterjectionUsesOneSentenceAndCountsUnicodeCodePoints() {
        assertTrue(GroupVideoService.validReply("𠀀".repeat(17) + "。", true));
        assertFalse(GroupVideoService.validReply("𠀀".repeat(18) + "。", true));
        assertFalse(GroupVideoService.validReply("等等。让我来。", true));
        assertFalse(GroupVideoService.validReply("。", true));
    }

    @Test public void transcriptRequiresCurrentConnectionCallJoinAndGeneration() {
        var connection = new Object();
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var nextJoin = UUID.randomUUID();
        var ingress = new GroupVideoService.TranscriptIngress(connection, call, join);
        var packet = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(call, join, 3, 2, "hello");
        assertFalse(ingress.accept(new Object(), 3, packet, 0));
        assertFalse(ingress.accept(connection, 4, packet, 0));
        assertFalse(ingress.accept(connection, 3,
                new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(UUID.randomUUID(), join, 3, 20, "hello"), 0));
        assertTrue(ingress.accept(connection, 3, packet, 0));
        var v2 = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2(call, join, 3, 2, "hello", 4);
        assertFalse(ingress.accept(connection, 3, v2, 3_000_000_000L));
        var next = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2(call, join, 3, 3, "hello", 4);
        assertTrue(ingress.accept(connection, 3, next, 3_000_000_000L));
        assertFalse(ingress.accept(connection, 3,
                new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(call, join, 3, 3, "hello"), 6_000_000_000L));
        assertFalse(ingress.accept(connection, 3,
                new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(call, join, 3, 1, "hello"), 3_000_000_000L));
        var limited = new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(call, join, 3, 4, "hello");
        assertFalse(ingress.accept(connection, 3, limited, 3_000_000_001L));
        assertFalse(ingress.accept(connection, 3, limited, 6_000_000_000L));
        var rejoined = new GroupVideoService.TranscriptIngress(connection, call, nextJoin);
        assertFalse(rejoined.accept(connection, 3, packet, 3_000_000_000L));
        assertTrue(rejoined.accept(connection, 3,
                new com.huhutalk.network.GroupVideoPayloads.JoinedTranscript(call, nextJoin, 3, 1, "hello"), 3_000_000_000L));
    }

    @Test public void namedPublicAnswerUsesNamedMaidAndAllowsSupplement() {
        var owner = UUID.randomUUID();
        var first = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "First", owner);
        var named = new GroupChat.Member(GroupChat.Actor.maid(UUID.randomUUID()), "Named", owner);
        var candidates = List.of(first, named);
        assertSame(named, GroupVideoMaidSpeech.firstSpeaker("@Named question", candidates, List.of(named), 0));
        assertTrue(GroupVideoMaidSpeech.ordinaryPrompt(null, null));
        assertFalse(GroupVideoMaidSpeech.ordinaryPrompt("private", null));
        assertNull(GroupVideoMaidSpeech.firstSpeaker("@Missing question", candidates, List.of(), 0));
    }

    @Test public void playbackProofMustStillBeAuthorizedWhenRead() {
        var allowed = new AtomicBoolean(true);
        var proof = new GroupVideoMaidSpeech.ProvenLine(new GroupVideoMaidSpeech.Line("Maid", "Answer"),
                view -> allowed.get(), false);
        assertFalse(GroupVideoMaidSpeech.usableProof(null, null));
        assertTrue(GroupVideoMaidSpeech.usableProof(proof, null));
        allowed.set(false);
        assertFalse(GroupVideoMaidSpeech.usableProof(proof, null));
    }

    @Test public void failedFirstPreparationLeavesNoPriorPlayedAnswerForSupplement() {
        var player = new GroupVideoMaidSpeech.Line("Player", "New question");
        var previous = new GroupVideoMaidSpeech.Line("Maid", "Previous spoken answer");
        var transcript = new java.util.ArrayDeque<>(List.of(previous, player));
        var proofs = new java.util.IdentityHashMap<GroupVideoMaidSpeech.Line, GroupVideoMaidSpeech.ProvenLine>();
        proofs.put(previous, new GroupVideoMaidSpeech.ProvenLine(previous, view -> true, false));

        // The first slot establishes the boundary before any preparation can fail.
        GroupVideoMaidSpeech.beginSpeechRound(transcript, proofs);
        assertEquals(List.of(player), List.copyOf(transcript));
        assertTrue(proofs.isEmpty());
    }
}
