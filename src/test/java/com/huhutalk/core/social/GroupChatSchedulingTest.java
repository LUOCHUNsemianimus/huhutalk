package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class GroupChatSchedulingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void editsPreserveLegacySettingsAndRejectStaleValues() throws Exception {
        Path world = temporary.newFolder().toPath();
        UUID group = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        Files.writeString(file, """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":3,
                 "autonomousGroups":["%s","%s"],"disabledGroups":["%s"],"disabledMaids":[],
                 "customSetting":"keep"}
                """.formatted(group, other, other));
        var legacy = new Scheduling(true, 2, 3);
        var next = new Scheduling(false, 0, 1);
        assertEquals(legacy, GroupChatSchedulingSettings.load(world, false).forGroup(group));

        GroupChatSchedulingSettings.update(world, group, legacy, next);
        GroupChatSchedulingSettings.update(world, group, legacy, next);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.update(world, group, legacy, new Scheduling(true, 1, 1)));

        var reloaded = GroupChatSchedulingSettings.load(world, false);
        assertEquals(next, reloaded.forGroup(group));
        assertEquals(legacy, reloaded.forGroup(other));
        assertEquals(Set.of(), reloaded.openingCandidates());
        assertFalse(reloaded.allows(group, false));
        assertTrue(Files.readString(file).contains("\"customSetting\": \"keep\""));
    }

    @Test
    public void playerTurnsKeepUsageOutsideTheSharedAutonomousLimit() throws Exception {
        Path world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        long now = System.currentTimeMillis();
        UUID group = UUID.randomUUID();
        var wineFox = new Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        var peer = new Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 0));

        var player = policy.reserveGroup(wineFox, Stage.GROUP_PLAYER, group, UUID.randomUUID(), now);
        assertEquals(Admission.RESERVED, player.admission());
        assertTrue(policy.canDeliverRequest(player.request(), now));
        assertTrue(policy.groupCoolingDown(wineFox, now, 20_000));
        assertTrue(policy.groupCoolingDown(wineFox, now, 0));
        assertTrue(policy.settle(player.request().id(), Status.SUCCEEDED, "committed", new Usage(21), null));
        assertFalse(policy.groupCoolingDown(wineFox, now, 0));
        assertTrue(policy.groupCoolingDown(wineFox, now, 20_000));
        assertEquals(0, policy.usedToday(now));
        assertEquals(Admission.LIMIT, policy.reserveGroup(peer, Stage.GROUP_OPENING, group, UUID.randomUUID(), now).admission());

        policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
        var opening = policy.reserveGroup(peer, Stage.GROUP_OPENING, group, UUID.randomUUID(), now);
        assertEquals(Admission.RESERVED, opening.admission());
        assertTrue(policy.groupOpeningCoolingDown(now, 1_800_000));
        assertEquals(Admission.LIMIT,
                policy.reserveGroup(wineFox, Stage.GROUP_AUTONOMOUS_REPLY, group, UUID.randomUUID(), now).admission());
        assertEquals(1, policy.usedToday(now));

        var reloaded = new SocialPolicyStore(world);
        assertEquals(new Usage(21), reloaded.receipt(player.request().id()).orElseThrow().usage());
        assertEquals(Status.UNKNOWN, reloaded.receipt(opening.request().id()).orElseThrow().status());
        assertEquals(1, reloaded.usedToday(now));
    }

    @Test
    public void directedTurnsUseOnlyMaidIdsFromValidatedMentions() {
        var first = Actor.maid(UUID.randomUUID());
        var second = Actor.maid(UUID.randomUUID());
        var sameUuidPlayer = Actor.player(first.id());
        assertEquals(Set.of(), GroupChatSelection.addressedMaids(Set.of()));
        assertEquals(Set.of(), GroupChatSelection.addressedMaids(Set.of(sameUuidPlayer)));
        assertEquals(Set.of(first, second), GroupChatSelection.addressedMaids(Set.of(first, second, sameUuidPlayer)));
    }

    @Test
    public void chineseGroupTopicsAndExplicitMentionsCanBeRecognized() {
        assertTrue(GroupChatSelection.mentioned("@酒狐 今天东边小麦如何？", "酒狐"));
        assertTrue(GroupChatSelection.mentioned("请＠酒狐补充", "酒狐"));
        assertFalse(GroupChatSelection.mentioned("@Alice2, please reply", "Alice"));
        assertFalse(GroupChatSelection.mentioned("酒狐已经回了", "酒狐"));
        assertTrue(GroupChatSelection.topicOverlap("小麦靠水渠的一侧", "熟悉小麦灌溉和水渠") >= 2);
        assertEquals(0, GroupChatSelection.topicOverlap("矿井入口", "灌溉和水渠"));
    }

    @Test
    public void onlyStructuredModelChoiceSelectsAPicnic() {
        String plain = "我们要不要一起去野餐？";
        assertEquals(new GroupChatSelection.Reply(plain, false), GroupChatSelection.reply(plain));
        assertEquals(new GroupChatSelection.Reply("/picnic", false), GroupChatSelection.reply("/picnic"));
        assertEquals(new GroupChatSelection.Reply("<END>", false), GroupChatSelection.reply("<END>"));
        assertEquals(new GroupChatSelection.Reply(plain, true), GroupChatSelection.reply(
                """
                {"proposal":"picnic","message":"我们要不要一起去野餐？"}
                """));
        assertNull(GroupChatSelection.reply("""
                {"proposal":"outing","message":"Come with me?"}
                """));
        assertNull(GroupChatSelection.reply("""
                {"proposal":"picnic","message":"<END>"}
                """));
        assertNull(GroupChatSelection.reply("""
                {"proposal":"picnic","message":42}
                """));
    }

    @Test
    public void picnicEligibleRepliesMustChooseExactlyOneOutcome() {
        String invitation = "我们要不要一起去野餐？";
        assertEquals(new GroupChatSelection.Reply(invitation, true), GroupChatSelection.structuredReply(
                "{\"choice\":\"propose_picnic\",\"message\":\"" + invitation + "\"}"));
        assertEquals(new GroupChatSelection.Reply(invitation, false), GroupChatSelection.structuredReply(
                "{\"message\":\"" + invitation + "\",\"choice\":\"chat\"}"));
        assertEquals(new GroupChatSelection.Reply("<END>", false), GroupChatSelection.structuredReply(
                """
                {"choice":"silent","message":""}
                """));
        for (String invalid : List.of(invitation, "<END>", "{choice:\"chat\",message:\"hello\"}", """
                {"proposal":"picnic","message":"Come with me?"}
                """, """
                {"choice":"chat","choice":"propose_picnic","message":"Come with me?"}
                """, """
                {"choice":"silent","message":"Come with me?"}
                """, """
                {"choice":"propose_picnic","message":"<END>"}
                """, """
                {"choice":"propose_picnic","message":42}
                """)) {
            assertNull(invalid, GroupChatSelection.structuredReply(invalid));
        }
    }
}
