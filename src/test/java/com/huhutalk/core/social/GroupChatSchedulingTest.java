package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.core.social.GroupChatSchedulingSettings.IdleTextSource;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupMediaOutletPayloads.Policy;
import com.huhutalk.network.GroupMediaOutletPayloads.Profile;
import com.huhutalk.network.GroupMediaOutletPayloads.Snapshot;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;

import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport;

import static com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.*;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class GroupChatSchedulingTest {
    @Test public void directorOpeningUsesToggleAndCadenceRatherThanLegacyRounds() throws Exception {
        Path world = temporary.newFolder().toPath();
        UUID group = UUID.randomUUID();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        String config = """
                {"autonomousEnabled":true,"playerRounds":0,"autonomousRounds":0,
                 "autonomousGroups":["%s"],"disabledGroups":[],"disabledMaids":[]}
                """.formatted(group);
        Files.writeString(file, config);
        var zeroRounds = GroupChatSchedulingSettings.load(world, false);
        assertTrue(zeroRounds.openingCandidates().contains(group));
        assertFalse(zeroRounds.allows(group, true));
        Files.writeString(file, config.replace("\"autonomousRounds\":0", "\"autonomousRounds\":2"));
        var twoRounds = GroupChatSchedulingSettings.load(world, false);
        assertTrue(GroupChatScheduler.sameDirectorOpening(group, zeroRounds, twoRounds));
        Files.writeString(file, config.replace("\"autonomousEnabled\":true", "\"autonomousEnabled\":false"));
        assertFalse(GroupChatScheduler.sameDirectorOpening(group, zeroRounds,
                GroupChatSchedulingSettings.load(world, false)));
    }


    @Test public void smartPlayerModelStagesUsePaymentWithoutWorldAutonomousReservation() {
        var context = GroupDialogueScheduler.Trigger.CONTEXT;
        var explicit = GroupDialogueScheduler.Trigger.EXPLICIT;
        assertNull(GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.JUDGMENT, context,
                false, false, false, true));
        assertNull(GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.REPLY, context,
                false, false, false, true));
        assertNull(GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.REPLY, explicit,
                false, false, true, true));
        assertEquals(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.REPLY, GroupDialogueScheduler.Trigger.IDLE,
                        false, false, false, true));
    }

    @Test
    public void onlyPlayerTextBypassesAutoCallsIncludingLegacyAndRetrieval() {
        for (var trigger : java.util.List.of(GroupDialogueScheduler.Trigger.CONTEXT,GroupDialogueScheduler.Trigger.EXPLICIT)) {
            assertNull(GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.JUDGMENT,trigger,false,false,false,true));
            assertNull(GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.REPLY,trigger,true,false,true,true));
            assertEquals(SocialPolicyStore.Stage.GROUP_SUMMARY,
                    GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.SUMMARY,trigger,false,false,false,true));
        }
    }

    @Test
    public void metersModelStagesIndependentlyOfTheExplicitPersonalPayer() {
        var reply = GroupPaymentService.Stage.REPLY;
        assertNull(GroupChatScheduler.textWorldStage(reply, GroupDialogueScheduler.Trigger.EXPLICIT, false, false, false));
        assertEquals(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                GroupChatScheduler.textWorldStage(reply, GroupDialogueScheduler.Trigger.EXPLICIT, true, false, false));
        assertEquals(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                GroupChatScheduler.textWorldStage(reply, GroupDialogueScheduler.Trigger.EXPLICIT, false, false, true));
        assertEquals(SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                GroupChatScheduler.textWorldStage(reply, GroupDialogueScheduler.Trigger.IDLE, false, false, false));
        assertEquals(SocialPolicyStore.Stage.GROUP_OPENING,
                GroupChatScheduler.textWorldStage(reply, GroupDialogueScheduler.Trigger.IDLE, false, true, false));
        assertEquals(SocialPolicyStore.Stage.GROUP_JUDGMENT,
                GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.JUDGMENT, GroupDialogueScheduler.Trigger.CONTEXT, false, false, false));
        assertEquals(SocialPolicyStore.Stage.GROUP_SUMMARY,
                GroupChatScheduler.textWorldStage(GroupPaymentService.Stage.SUMMARY, GroupDialogueScheduler.Trigger.EXPLICIT, false, false, false));
    }
    @Test
    public void waitPolicyCasPreservesLegacyHoldAndRejectsReusedVersions() throws Exception {
        Path world = temporary.newFolder().toPath();
        UUID group = UUID.randomUUID();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        var hold = GroupAutonomyPayloads.WaitPolicy.HOLD;
        var resume = GroupAutonomyPayloads.WaitPolicy.RESUME_SAME_SPONSOR;
        var start = GroupAutonomyPayloads.WaitPolicy.START_NEW_TOPIC;
        assertEquals(new GroupAutonomyPayloads.WaitPolicySnapshot(0, hold),
                GroupChatSchedulingSettings.waitPolicy(world, group));

        Files.writeString(file, """
                {"playerRounds":2,"autonomousRounds":2,"autonomousGroups":[],"disabledGroups":[],"disabledMaids":[],
                 "highWaitPolicies":{"%s":{"version":4,"policy":"HOLD"}}}
                """.formatted(group));
        assertEquals(new GroupAutonomyPayloads.WaitPolicySnapshot(4, hold),
                GroupChatSchedulingSettings.waitPolicy(world, group));
        GroupChatSchedulingSettings.updateWaitPolicy(world, group, 4, resume);
        assertThrows(IllegalStateException.class,
                () -> GroupChatSchedulingSettings.updateWaitPolicy(world, group, 4, start));
        assertEquals(new GroupAutonomyPayloads.WaitPolicySnapshot(5, resume),
                GroupChatSchedulingSettings.waitPolicy(world, group));

        GroupChatSchedulingSettings.updateWaitPolicy(world, group, 5, start);
        assertEquals(new GroupAutonomyPayloads.WaitPolicySnapshot(6, start),
                GroupChatSchedulingSettings.waitPolicy(world, group));
        GroupChatSchedulingSettings.updateWaitPolicy(world, group, 6, hold);
        assertEquals(new GroupAutonomyPayloads.WaitPolicySnapshot(7, hold),
                GroupChatSchedulingSettings.waitPolicy(world, group));
        assertTrue(Files.readString(file).contains("HOLD"));
    }

    @Test
    public void ordinaryJudgmentOnlyAcceptsTheTriggerAsPublicQuote() {
        var player = Actor.player(UUID.randomUUID());
        var visible = List.of(new Message(1, player, "Earlier", 1), new Message(2, player, "Current", 2));
        assertNull(GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"interject","candidate":0,"quote":1,"answerRequested":false}
                """, 1, visible, 2));
        assertEquals(new GroupChatScheduler.Decision("interject", 0, 2L), GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"interject","candidate":0,"quote":2,"answerRequested":false}
                """, 1, visible, 2));
        assertNull(GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"interject","candidate":0,"quote":2,"answerRequested":true}
                """, 1, visible, 2));
        assertEquals(new GroupChatScheduler.Decision("followup", 0, 2L), GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"followup","candidate":0,"quote":2,"answerRequested":true}
                """, 1, visible, 2));
        assertEquals(new GroupChatScheduler.Decision("silent", null, null), GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"silent","candidate":null,"quote":null,"answerRequested":false}
                """, 1, visible, 2));
        assertNull(GroupChatScheduler.ordinaryDecision(
                """
                {"kind":"silent","candidate":null,"quote":null,"answerRequested":true}
                """, 1, visible, 2));
    }

    @Test
    public void ordinarySettingsMustStillMatchBeforeDelivery() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 0, GroupChatService.OrdinaryMode.SMART, List.of());
        var submitted = GroupChatSchedulingSettings.ordinaryScope(world, group);
        var settings = GroupChatSchedulingSettings.load(world, false);
        var profile = settings.textForGroup(group);
        assertTrue(GroupChatScheduler.sameOrdinarySettings(group, settings, submitted, submitted,
                profile.participants(), profile.repliesPerParticipant()));
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 1, GroupChatService.OrdinaryMode.SMART, List.of());
        var current = GroupChatSchedulingSettings.ordinaryScope(world, group);
        assertFalse(GroupChatScheduler.sameOrdinarySettings(group, settings, current, submitted,
                profile.participants(), profile.repliesPerParticipant()));
        assertFalse(GroupChatScheduler.sameOrdinarySettings(group, settings, current, current,
                profile.participants() + 1, profile.repliesPerParticipant()));
        assertFalse(GroupChatScheduler.sameOrdinarySettings(group, settings, current, current,
                profile.participants(), profile.repliesPerParticipant() + 1));
        GroupChatSchedulingSettings.updateHighBudget(world, group, settings.highBudgetSnapshot(group), true);
        assertFalse(GroupChatScheduler.sameOrdinarySettings(group, GroupChatSchedulingSettings.load(world, false),
                current, current, profile.participants(), profile.repliesPerParticipant()));
    }

    @Test
    public void onlySavedSmartUsesPlayerLifecycleWithEitherBudgetMode() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var settings = GroupChatSchedulingSettings.load(world, false);
        for (boolean high : List.of(false, true)) {
            if (high) {
                GroupChatSchedulingSettings.updateHighBudget(world, group, settings.highBudgetSnapshot(group), true);
                settings = GroupChatSchedulingSettings.load(world, false);
            }
            for (var mode : GroupChatService.OrdinaryMode.values()) {
                var scope = new GroupChatSchedulingSettings.OrdinaryScope(1, mode, List.of());
                assertEquals(mode == GroupChatService.OrdinaryMode.SMART,
                        GroupChatScheduler.usesSmartLifecycle(settings, group, scope));
            }
            var legacy = new GroupChatSchedulingSettings.OrdinaryScope(0, null, List.of());
            assertFalse(GroupChatScheduler.usesSmartLifecycle(settings, group, legacy));
        }
    }

    @Test
    public void savedAllUsesEligibleRosterWhenOrdinaryCountIsZero() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var initial = GroupChatSchedulingSettings.load(world, false);
        GroupChatSchedulingSettings.update(world, group, initial.forGroup(group), new Scheduling(false, 0, 0));
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(0, settings.ordinaryParticipantLimit(group, GroupChatSchedulingSettings.ordinaryScope(world, group)));
        long version = 0;
        for (var mode : List.of(GroupChatService.OrdinaryMode.SMART, GroupChatService.OrdinaryMode.SELECTED,
                GroupChatService.OrdinaryMode.ALL)) {
            GroupChatSchedulingSettings.updateOrdinaryScope(world, group, version++, mode, List.of());
            var scope = GroupChatSchedulingSettings.ordinaryScope(world, group);
            assertEquals(mode == GroupChatService.OrdinaryMode.ALL ? com.huhutalk.common.chat.GroupChat.MAX_MEMBERS : 0,
                    settings.ordinaryParticipantLimit(group, scope));
        }
        assertEquals(new TextProfile(0, 1), GroupChatSchedulingSettings.load(world, false).textForGroup(group));
    }

    @Test
    public void ordinaryScopeIsVersionedIndependentlyOfTextProfile() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var profile = GroupChatSchedulingSettings.load(world, false).textForGroup(group);
        var legacy = GroupChatSchedulingSettings.ordinaryScope(world, group);
        assertEquals(0, legacy.version());
        assertNull(legacy.mode());
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 0,
                GroupChatService.OrdinaryMode.SELECTED, List.of(maid));
        var selected = GroupChatSchedulingSettings.ordinaryScope(world, group);
        assertEquals(1, selected.version());
        assertTrue(selected.includes(maid));
        assertFalse(selected.includes(UUID.randomUUID()));
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.updateOrdinaryScope(
                world, group, 0, GroupChatService.OrdinaryMode.ALL, List.of()));
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 1,
                GroupChatService.OrdinaryMode.ALL, List.of());
        assertTrue(GroupChatSchedulingSettings.ordinaryScope(world, group).includes(UUID.randomUUID()));
        assertEquals(profile, GroupChatSchedulingSettings.load(world, false).textForGroup(group));
    }

    @Test
    public void outingConfigurationIsOffUntilVersionedLimitsAreSaved() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maids = Set.of(UUID.randomUUID(), UUID.randomUUID());
        var initial = GroupChatSchedulingSettings.outing(world, group);
        assertEquals(0, initial.version());
        assertFalse(initial.policy().enabled());
        assertEquals(24, initial.policy().maxDistance());
        assertEquals(120, initial.policy().maxSeconds());
        assertThrows(IllegalArgumentException.class,
                () -> new GroupChatService.OutingPolicy(true, maids, 1, 24, 120, 10, false));
        assertThrows(IllegalArgumentException.class,
                () -> new GroupChatService.OutingPolicy(true, maids, 2, 25, 120, 10, false));
        assertThrows(IllegalArgumentException.class,
                () -> new GroupChatService.OutingPolicy(true, maids, 2, 24, 121, 10, false));
        assertThrows(IllegalArgumentException.class,
                () -> new GroupChatService.OutingPolicy(true, maids, 2, 24, 120, 0, false));
        var next = new GroupChatService.OutingPolicy(true, maids, 2, 12, 60, 10, false);
        var saved = GroupChatSchedulingSettings.updateOuting(world, group, 0, next);
        assertEquals(1, saved.version());
        assertEquals(saved, GroupChatSchedulingSettings.outing(world, group));
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.updateOuting(world, group, 0, next));
        assertEquals(saved, GroupChatSchedulingSettings.outing(world, group));
        assertFalse(GroupChatSchedulingSettings.outing(world, UUID.randomUUID()).policy().enabled());
    }

    @Test
    public void malformedOutingRowLeavesOtherSchedulingSettingsReadable() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        Files.writeString(world.resolve("huhutalk_group_scheduling.json"), """
                {
                  "playerRounds": 2,
                  "autonomousRounds": 2,
                  "autonomousGroups": [],
                  "disabledGroups": [],
                  "disabledMaids": [],
                  "highBudgetGroups": ["%1$s"],
                  "privateOutletGroups": ["%1$s"],
                  "videoOutletGroups": ["%1$s"],
                  "outingSettings": {"%1$s": []}
                }
                """.formatted(group));

        var settings = GroupChatSchedulingSettings.load(world, false);
        assertTrue(settings.highBudget(group));
        assertTrue(settings.privateOutlet(group));
        assertTrue(settings.videoOutlet(group));
        assertThrows(com.google.gson.JsonSyntaxException.class,
                () -> GroupChatSchedulingSettings.outing(world, group));
        assertFalse(GroupChatSchedulingSettings.outing(world, UUID.randomUUID()).policy().enabled());
    }

    @Test
    public void persistedOutingRequiresExplicitPolicyAndVersion() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var file = world.resolve("huhutalk_group_scheduling.json");
        Files.writeString(file, "{}");
        var legacy = GroupChatSchedulingSettings.outing(world, group);
        assertEquals(0, legacy.version());
        assertFalse(legacy.policy().enabled());

        for (var row : java.util.List.of("null", "{\"version\":1,\"policy\":null}", "{\"version\":1}",
                "{\"policy\":{}}", "{\"version\":null,\"policy\":{}}", "{\"version\":-1,\"policy\":{}}",
                "{\"version\":1.5,\"policy\":{}}", "{\"version\":9223372036854775808,\"policy\":{}}")) {
            Files.writeString(file, """
                    {"outingSettings":{"%s":%s}}
                    """.formatted(group, row));
            assertThrows(row, com.google.gson.JsonSyntaxException.class,
                    () -> GroupChatSchedulingSettings.outing(world, group));
            assertEquals(legacy, GroupChatSchedulingSettings.outing(world, UUID.randomUUID()));
        }
    }

    @Test
    public void outingEventIsBoundToGroupCycleAndProposer() {
        var group = UUID.randomUUID();
        var cycle = UUID.randomUUID();
        var maid = Actor.maid(UUID.randomUUID());
        var key = GroupDialogueOutingIntent.key(group, cycle, maid);
        assertEquals(key, GroupDialogueOutingIntent.key(group, cycle, maid));
        assertFalse(key.equals(GroupDialogueOutingIntent.key(group, UUID.randomUUID(), maid)));
        assertFalse(key.equals(GroupDialogueOutingIntent.key(UUID.randomUUID(), cycle, maid)));
        assertFalse(key.equals(GroupDialogueOutingIntent.key(group, cycle, Actor.maid(UUID.randomUUID()))));
    }


    @Test public void historyRetrievalRequiresAnExplicitEnabledGroup() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var disabled = UUID.randomUUID();
        assertFalse(GroupChatSchedulingSettings.load(world, true).historyRetrieval(group));
        var file = world.resolve("huhutalk_group_scheduling.json");
        var settings = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var gson = new com.google.gson.Gson();
        settings.add("historyRetrievalGroups", gson.toJsonTree(List.of(group, disabled)));
        settings.add("disabledGroups", gson.toJsonTree(List.of(disabled)));
        Files.writeString(file, settings.toString());
        var loaded = GroupChatSchedulingSettings.load(world, false);
        assertTrue(loaded.historyRetrieval(group));
        assertFalse(loaded.historyRetrieval(disabled));
        assertFalse(loaded.historyRetrieval(UUID.randomUUID()));
    }
    @Test public void creationGreetingDefaultSurvivesExplicitOffAndRestore() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var owner = Actor.player(UUID.randomUUID());
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", owner.id());
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Group",
                List.of(maid.actor()), ignored -> maid, false, true).group().id();
        var read = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, null, null);
        var inherited = GroupChatService.autonomy(store, world, owner, read).snapshot();
        assertTrue(inherited.profile().greeting());
        assertEquals(com.huhutalk.common.chat.GroupChat.AutonomySource.LEGACY_GROUP, inherited.source());
        var wave = store.pendingGreetings(group, ignored -> true).getFirst();
        assertTrue(wave.creationOrigin());
        var bound = store.bindGreeting(store.dialogueSnapshot(group), wave, List.of(maid.actor()),
                maid.actor(), UUID.randomUUID());

        var save = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, inherited,
                new AutonomyProfile(inherited.profile().openingIdleSeconds(), false, 0));
        var disabled = GroupChatService.autonomy(store, world, owner, save).snapshot();
        assertFalse(disabled.profile().greeting());
        var reopened = new GroupChatStore(world);
        assertFalse(reopened.greetingValid(bound, wave));
        assertEquals(disabled, GroupChatService.autonomy(reopened, world, owner, read).snapshot());
        reopened.cancelLiveDialogue(bound);
        var restore = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, disabled, null);
        assertEquals(inherited, GroupChatService.autonomy(reopened, world, owner, restore).snapshot());
        assertTrue(reopened.pendingGreetings(group, ignored -> true).isEmpty());
    }

    @Test public void creationGreetingWaitsForItsOwnActiveSponsor() {
        var ready = com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState.READY;
        var source = new com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextSource(ready, null, null);
        assertFalse(GroupChatScheduler.creationGreetingSponsorReady(null, null));
        assertFalse(GroupChatScheduler.creationGreetingSponsorReady(
                new com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus(
                        true, 10, 0, 1, false, false, false, source), null));
        assertFalse(GroupChatScheduler.creationGreetingSponsorReady(
                new com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus(
                        false, 10, 0, 1, true, false, true, source), null));
        assertTrue(GroupChatScheduler.creationGreetingSponsorReady(
                new com.huhutalk.core.social.groupdialogue.GroupPaymentService.SponsorStatus(
                        true, 10, 0, 1, true, false, true, source), null));
    }

    @Test public void autonomySettingsRestoreLegacyAndApplyOnlyToBoundGroup() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var owner = Actor.player(UUID.randomUUID());
        var member = new Member(Actor.player(UUID.randomUUID()), "Member", null);
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Group",
                List.of(member.actor()), ignored -> member).group().id();
        var other = UUID.randomUUID();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var legacy = """
                {"playerRounds":2,"autonomousRounds":2,"autonomousGroups":[],"disabledGroups":[%s],
                 "disabledMaids":[],"openingIdleSeconds":45,"groupGreetingOverrides":{"%s":true}}
                """;
        Files.writeString(file, legacy.formatted("", group));
        var read = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, null, null);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED, GroupChatService.autonomy(store, world, Actor.player(other), read).status());
        var inherited = GroupChatService.autonomy(store, world, member.actor(), read);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.OK, inherited.status());
        assertFalse(inherited.canEdit());
        assertEquals(new AutonomyProfile(45, true, 0), inherited.snapshot().profile());

        var next = new AutonomyProfile(60, false, 4);
        var save = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, inherited.snapshot(), next);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED, GroupChatService.autonomy(store, world, member.actor(), save).status());
        var saved = GroupChatService.autonomy(store, world, owner, save);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.OK, saved.status());
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(Duration.ofSeconds(60).toNanos(), settings.openingIdleNanos(group));
        assertEquals(Duration.ofSeconds(45).toNanos(), settings.openingIdleNanos(other));
        assertEquals(4, settings.greetingFollowups(group));
        assertFalse(settings.greetingCandidates().contains(group));
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.CONFLICT, GroupChatService.autonomy(store, world, owner, save).status());

        var restore = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, saved.snapshot(), null);
        assertEquals(inherited.snapshot(), GroupChatService.autonomy(store, world, owner, restore).snapshot());
        Files.writeString(file, legacy.formatted("\""+group+"\"", group));
        var disabled = GroupChatService.autonomy(store, world, owner, read);
        assertTrue(disabled.snapshot().disabled());
        assertFalse(disabled.snapshot().profile().greeting());
        assertFalse(disabled.canEdit());
        var disabledSave = new GroupAutonomyPayloads.Request(UUID.randomUUID(), group, disabled.snapshot(), next);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED, GroupChatService.autonomy(store, world, owner, disabledSave).status());
    }

    @Test public void openingClockAllowsAnotherQuietOpportunityAtTheSameWatermark() {
        var scope = new GroupDialogueScheduler.Scope(UUID.randomUUID(), Optional.empty());
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var scheduler = new GroupDialogueScheduler(scope, clock::get, 0);
        var free = new GroupDialogueScheduler.RoomState(false, false, false, false);
        var busy = new GroupDialogueScheduler.RoomState(false, false, false, true);
        assertFalse(scheduler.openingDue(0, 30, free));
        clock.set(30);
        assertTrue(scheduler.openingDue(0, 30, free));
        scheduler.openingAttempted();
        clock.set(59);
        assertFalse(scheduler.openingDue(0, 30, free));
        clock.set(60);
        assertFalse(scheduler.openingDue(0, 30, busy));
        assertTrue(scheduler.openingDue(0, 30, free));
    }

    @Test public void highIdleSilenceRequiresAnExplicitValidResponse() {
        for (String body : List.of(
                "{\"mode\":\"silence\",\"text\":\"\"}",
                "{\"mode\":\"silence\",\"text\":\"\",\"dialogueDecision\":\"end_v1\"}")) {
            var object = com.google.gson.JsonParser.parseString(body).getAsJsonObject();
            assertTrue(GroupChatScheduler.explicitOpeningSilence(GroupChatScheduler.parseReply(body, true, true), object));
        }
        for (String body : List.of(
                "{\"mode\":\"public\",\"text\":\"\"}",
                "{\"mode\":\"silence\",\"text\":\"uncommitted\"}",
                "{\"mode\":\"silence\",\"text\":\"\",\"dialogueDecision\":\"wait_for_player_v1\"}",
                "{\"mode\":\"silence\"}")) {
            var object = com.google.gson.JsonParser.parseString(body).getAsJsonObject();
            assertFalse(GroupChatScheduler.explicitOpeningSilence(GroupChatScheduler.parseReply(body, true, true), object));
        }
    }

    @Test public void highBudgetToggleAuthorizesAndPreservesSettings() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var owner = Actor.player(UUID.randomUUID());
        var member = new Member(Actor.player(UUID.randomUUID()), "Member", null);
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Group",
                List.of(member.actor()), ignored -> member).group().id();
        var other = UUID.randomUUID();
        var file = world.resolve("huhutalk_group_scheduling.json");
        String json = """
                {"playerRounds":0,"autonomousRounds":2,"autonomousGroups":[],"disabledGroups":[],"disabledMaids":[],
                 "highBudgetGroups":["%s"],"openingIdleSeconds":45,"groupGreetingOverrides":{"%s":true},
                 "unknown":{"nested":[1,2]}}
                """.formatted(other, group);
        Files.writeString(file, json);
        var before = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        var denied = GroupChatService.highBudget(store, world, Actor.player(UUID.randomUUID()), group, null, null);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED, denied.status());
        var read = GroupChatService.highBudget(store, world, member.actor(), group, null, null);
        assertFalse(read.canEdit());
        assertFalse(read.snapshot().enabled());
        assertTrue(GroupChatSchedulingSettings.load(world, false).highBudgetSnapshot(other).enabled());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED,
                GroupChatService.highBudget(store, world, member.actor(), group, read.snapshot(), true).status());
        var enabled = GroupChatService.highBudget(store, world, owner, group, read.snapshot(), true);
        assertTrue(enabled.canEdit());
        assertTrue(enabled.snapshot().enabled());
        assertTrue(enabled.snapshot().effective());
        assertEquals(enabled.snapshot(), GroupChatService.highBudget(store, world, owner, group, null, null).snapshot());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.CONFLICT,
                GroupChatService.highBudget(store, world, owner, group, read.snapshot(), true).status());
        assertEquals(enabled.snapshot(), GroupChatService.highBudget(store, world, owner, group, enabled.snapshot(), true).snapshot());
        var duplicated = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        duplicated.getAsJsonArray("highBudgetGroups").add(group.toString());
        duplicated.getAsJsonArray("highBudgetGroups").add(group.toString().toUpperCase(java.util.Locale.ROOT));
        Files.writeString(file, duplicated.toString());
        var off = GroupChatService.highBudget(store, world, owner, group, enabled.snapshot(), false);
        assertFalse(off.snapshot().enabled());
        assertEquals(off.snapshot(), GroupChatSchedulingSettings.load(world, false).highBudgetSnapshot(group));
        assertEquals(before, com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject());
        var disabledJson = before.deepCopy();
        disabledJson.getAsJsonArray("disabledGroups").add(group.toString());
        Files.writeString(file, disabledJson.toString());
        var disabled = GroupChatService.highBudget(store, world, owner, group, null, null);
        assertTrue(disabled.snapshot().disabled());
        assertFalse(disabled.canEdit());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED,
                GroupChatService.highBudget(store, world, owner, group, disabled.snapshot(), true).status());
        assertEquals(disabledJson, com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject());
    }

    @Test public void openingRawHistoryKeepsOnlyVisibleRowsFromTheCurrentIdleCycle() {
        var group = UUID.randomUUID();
        var round = UUID.randomUUID();
        var event = new GroupDialogueCycle.Event(group, round);
        var maid = Actor.maid(UUID.randomUUID());
        // Sequence 7 is committed in the cycle but absent from this candidate's history.
        var rows = List.of(5L, 8L, 9L, 10L).stream()
                .map(sequence -> new GroupChatStore.HistoryLine(maid, "Maid", sequence, 0, MessageType.TEXT,
                        "Message " + sequence, null)).toList();
        for (String profile : List.of(GroupDialogueCycle.IDLE_TEXT, GroupDialogueCycle.HIGH_IDLE)) {
            boolean high = profile.equals(GroupDialogueCycle.HIGH_IDLE);
            var quota = new GroupDialogueCycle.Quota(high ? 0 : 1, high ? 0 : 4, Map.of(maid.id(), 4), high);
            var cycle = new GroupDialogueCycle(round, event, profile, 5, 10, "", List.of(maid), 4,
                    GroupDialogueCycle.State.CONTINUING, null, 0, null, quota, null);
            assertEquals(rows.subList(1, 4), GroupChatScheduler.openingRawHistory(rows, 2,
                    new GroupDialogueCycle.Snapshot(group, cycle, 10)));
            assertEquals(rows.subList(2, 4), GroupChatScheduler.openingRawHistory(rows, 2,
                    new GroupDialogueCycle.Snapshot(group, cycle, 11)));
            var ended = new GroupDialogueCycle(round, event, profile, 6, 10, "", List.of(maid), 4,
                    GroupDialogueCycle.State.ENDED, null, 0, null, quota, null);
            assertEquals(rows.subList(2, 4), GroupChatScheduler.openingRawHistory(rows, 2,
                    new GroupDialogueCycle.Snapshot(group, ended, 10)));
        }
        assertEquals(rows.subList(2, 4), GroupChatScheduler.openingRawHistory(rows, 2,
                new GroupDialogueCycle.Snapshot(group, null, 10)));
    }

    @Test public void onlyPreparedHighIdleSuccessorSkipsElapsedForAnUnusedActor() {
        var group = UUID.randomUUID();
        var round = UUID.randomUUID();
        var first = Actor.maid(UUID.randomUUID());
        var next = Actor.maid(UUID.randomUUID());
        var other = Actor.maid(UUID.randomUUID());
        var outsider = Actor.maid(UUID.randomUUID());
        var event = new GroupDialogueCycle.Event(group, round);
        var roster = List.of(first, next, other);
        var quota = new GroupDialogueCycle.Quota(0, 0, Map.of(first.id(), 1), true);
        var cycle = new GroupDialogueCycle(round, event, GroupDialogueCycle.HIGH_IDLE, 3, 1, "",
                roster, 1, GroupDialogueCycle.State.CONTINUING, null, 0, null, quota, null);
        var opening = new GroupDialogueCycle.Snapshot(group, cycle, 1);
        assertTrue(GroupChatScheduler.skipOpeningElapsed(opening, next, next));
        assertTrue(GroupChatScheduler.skipOpeningElapsed(opening, next, first));
        assertFalse(GroupChatScheduler.skipOpeningElapsed(opening, null, next));
        assertFalse(GroupChatScheduler.skipOpeningElapsed(opening, next, other));
        assertFalse(GroupChatScheduler.skipOpeningElapsed(opening, outsider, outsider));
        assertFalse(GroupChatScheduler.skipOpeningElapsed(new GroupDialogueCycle.Snapshot(group, cycle, 2), next, next));
        assertFalse(GroupChatScheduler.skipOpeningElapsed(new GroupDialogueCycle.Snapshot(group, null, 1), next, next));

        var cancelled = new GroupDialogueCycle(round, event, GroupDialogueCycle.HIGH_IDLE, 4, 1, "",
                roster, 1, GroupDialogueCycle.State.CANCELLED, null, 0, null, quota, null);
        assertFalse(GroupChatScheduler.skipOpeningElapsed(
                new GroupDialogueCycle.Snapshot(group, cancelled, 1), next, next));
        var freshRound = UUID.randomUUID();
        var fresh = new GroupDialogueCycle(freshRound, new GroupDialogueCycle.Event(group, freshRound),
                GroupDialogueCycle.HIGH_IDLE, 1, 1, "", roster, 0, GroupDialogueCycle.State.CONTINUING,
                null, 0, null, GroupDialogueCycle.Quota.withoutLimits(), null);
        assertFalse(GroupChatScheduler.skipOpeningElapsed(
                new GroupDialogueCycle.Snapshot(group, fresh, 1), next, next));
    }

    @Test public void cadenceUsesLiveInheritanceAndOwnerCas() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var owner = Actor.player(UUID.randomUUID());
        var member = new Member(Actor.player(UUID.randomUUID()), "Member", null);
        var group = store.create(new Member(owner, "Owner", null), UUID.randomUUID(), "Group",
                List.of(member.actor()), ignored -> member).group().id();
        var missing = GroupChatService.cadence(store, world, Actor.player(UUID.randomUUID()), group, null, null);
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED, missing.status());
        var inherited = GroupChatService.cadence(store, world, member.actor(), group, null, null);
        assertFalse(inherited.canEdit());
        assertEquals(2, inherited.snapshot().seconds());
        assertEquals("DEFAULT", inherited.snapshot().source().name());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED,
                GroupChatService.cadence(store, world, member.actor(), group, inherited.snapshot(), 7).status());
        GroupChatSchedulingSettings.load(world, true);
        var file = world.resolve("huhutalk_group_scheduling.json");
        var document = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        document.addProperty("highBudgetIntervalSeconds", 2);
        Files.writeString(file, document.toString());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.CONFLICT,
                GroupChatService.cadence(store, world, owner, group, inherited.snapshot(), 7).status());
        var fromWorld = GroupChatService.cadence(store, world, owner, group, null, null);
        assertTrue(fromWorld.canEdit());
        assertEquals("WORLD", fromWorld.snapshot().source().name());
        for (int bad : List.of(0, -1)) {
            assertEquals(com.huhutalk.network.GroupChatPayloads.Status.INVALID,
                    GroupChatService.cadence(store, world, owner, group, fromWorld.snapshot(), bad).status());
        }
        var saved = GroupChatService.cadence(store, world, owner, group, fromWorld.snapshot(), 7);
        assertEquals("GROUP", saved.snapshot().source().name());
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertFalse(settings.highBudget(group));
        assertEquals(Duration.ofSeconds(7).toNanos(), settings.highBudgetIntervalNanos(group));
        var edited = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        edited.addProperty("highBudgetIntervalSeconds", 9);
        edited.getAsJsonArray("disabledGroups").add(group.toString());
        Files.writeString(file, edited.toString());
        assertEquals(com.huhutalk.network.GroupChatPayloads.Status.DENIED,
                GroupChatService.cadence(store, world, owner, group, saved.snapshot(), null).status());
        edited.getAsJsonArray("disabledGroups").remove(0);
        Files.writeString(file, edited.toString());
        var restored = GroupChatService.cadence(store, world, owner, group, saved.snapshot(), null);
        assertEquals("WORLD", restored.snapshot().source().name());
        assertEquals(9, restored.snapshot().seconds());
    }

    @Test public void legacySchedulingLoadsWithoutOptionalUuidLists() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var group = UUID.randomUUID();
        var profile = new AutonomyProfile(45, false, 1);
        String legacy = """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "groupHighCadenceOverrides":{"%s":7},
                 "groupTextOverrides":{"%s":{"participants":1,"repliesPerParticipant":2}}}
                """.formatted(group, group);
        Files.writeString(file, legacy);
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(Set.of(), settings.autonomousGroups());
        assertEquals(Set.of(), settings.disabledGroups());
        assertEquals(Set.of(), settings.disabledMaids());
        assertFalse(settings.allows(group, true));
        assertTrue(settings.allows(group, false));
        assertEquals(Duration.ofSeconds(7).toNanos(), settings.highBudgetIntervalNanos(group));
        assertEquals(new TextProfile(1, 2), settings.textForGroup(group));
        assertEquals(legacy, Files.readString(file));

        GroupChatSchedulingSettings.updateAutonomyOverride(world, group, settings.autonomySnapshot(group), profile);
        String saved = Files.readString(file);
        var persisted = com.google.gson.JsonParser.parseString(saved).getAsJsonObject();
        for (String key : List.of("autonomousGroups", "disabledGroups", "disabledMaids")) {
            assertFalse(key, persisted.has(key));
        }
        var reloaded = GroupChatSchedulingSettings.load(world, false);
        assertEquals(profile, reloaded.autonomySnapshot(group).profile());
        assertEquals(settings.cadence(group), reloaded.cadence(group));
        assertEquals(settings.textForGroup(group), reloaded.textForGroup(group));
        assertEquals(saved, Files.readString(file));
    }

    @Test public void explicitSchedulingUuidListsKeepDisablesAndRejectMalformedValues() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var group = UUID.randomUUID();
        var otherGroup = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var document = com.google.gson.JsonParser.parseString("""
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "autonomousGroups":["%s","%s"],"disabledGroups":["%s"],"disabledMaids":["%s"]}
                """.formatted(group, otherGroup, group, maid)).getAsJsonObject();
        Files.writeString(file, document.toString());
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertFalse(settings.allows(group, false));
        assertFalse(settings.allows(group, true));
        assertEquals(Set.of(otherGroup), settings.openingCandidates());
        assertEquals(Set.of(maid), settings.disabledMaids());

        for (String key : List.of("autonomousGroups", "disabledGroups", "disabledMaids")) {
            for (String bad : List.of("null", "{}", "\"text\"", "[null]", "[1]", "[true]", "[{}]",
                    "[\"bad-uuid\"]", "[\"1-1-1-1-1\"]")) {
                var malformed = document.deepCopy();
                malformed.add(key, com.google.gson.JsonParser.parseString(bad));
                String saved = malformed.toString();
                Files.writeString(file, saved);
                assertThrows(key + " = " + bad, java.io.IOException.class,
                        () -> GroupChatSchedulingSettings.load(world, false));
                assertEquals(saved, Files.readString(file));
            }
        }
    }

    @Test public void malformedIdleRostersFailSchedulingLoad() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        assertEquals(GroupChatService.OrdinaryMode.ALL, GroupChatSchedulingSettings.load(world, true).idleScope(group).mode());
        var file = world.resolve("huhutalk_group_scheduling.json");
        var document = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var rows = new com.google.gson.JsonObject();
        document.add("idleParticipation", rows);
        for (String row : List.of(
                """
                {"version":0,"mode":"SMART","selected":[]}
                """,
                """
                {"version":0,"mode":"UNKNOWN","selected":[]}
                """,
                """
                {"mode":"ALL","selected":[]}
                """,
                """
                {"version":-1,"mode":"ALL","selected":[]}
                """,
                """
                {"version":0.5,"mode":"ALL","selected":[]}
                """,
                """
                {"version":0,"mode":"ALL","selected":["%s"]}
                """.formatted(maid),
                """
                {"version":0,"mode":"SELECTED","selected":["%s","%s"]}
                """.formatted(maid, maid))) {
            rows.add(group.toString(), com.google.gson.JsonParser.parseString(row));
            Files.writeString(file, document.toString());
            assertThrows(java.io.IOException.class, () -> GroupChatSchedulingSettings.load(world, false));
        }
    }

    @Test public void highBudgetSettingsAreIndependent() throws Exception {
        Path world = temporary.newFolder().toPath();
        UUID group = UUID.randomUUID();
        var ordinary = GroupChatSchedulingSettings.load(world, true);
        assertFalse(ordinary.highBudget(group));
        assertEquals(Duration.ofSeconds(2).toNanos(), ordinary.highBudgetIntervalNanos());
        Path file = world.resolve("huhutalk_group_scheduling.json");
        String json = """
                {"playerRounds":0,"autonomousRounds":2,"autonomousGroups":[],"disabledGroups":[],"disabledMaids":[],
                 "highBudgetGroups":[%s],"highBudgetIntervalSeconds":5}
                """;
        Files.writeString(file, json.formatted("\"" + group + "\""));
        var high = GroupChatSchedulingSettings.load(world, false);
        assertTrue(high.highBudgetSnapshot(group).enabled());
        assertTrue(high.highBudgetSnapshot(group).effective());
        assertTrue(high.highBudget(group));
        assertEquals(0, high.textParticipantLimit(group));
        assertEquals(new TextProfile(0, 1), high.textForGroup(group));
        assertEquals(Duration.ofSeconds(5).toNanos(), high.highBudgetIntervalNanos());
        Files.writeString(file, json.formatted(""));
        var disabled = GroupChatSchedulingSettings.load(world, false);
        assertFalse(disabled.highBudget(group));
        assertEquals(new TextProfile(0, 1), disabled.textForGroup(group));
        Files.writeString(file, json.formatted("\"" + group + "\"")
                .replace("\"disabledGroups\":[]", "\"disabledGroups\":[\"" + group + "\"]"));
        assertFalse(GroupChatSchedulingSettings.load(world, false).highBudget(group));
    }

    @Test public void modelDirectedWaitAndEndOverrideNextActor() {
        var json = """
                {"mode":"public","text":"Reply","nextActor":"candidate","dialogueDecision":"%s"}
                """;
        var wait = GroupChatScheduler.parseReply(json.formatted("wait_for_player_v1"), true, true);
        assertTrue(wait.waitForPlayer());
        assertNull(wait.nextActor());
        var end = GroupChatScheduler.parseReply(json.formatted("end_v1"), true, true);
        assertFalse(end.waitForPlayer());
        assertNull(end.nextActor());
        assertEquals("candidate", GroupChatScheduler.parseReply(json.formatted(""), true, true).nextActor());
    }

    @Test public void highBudgetFollowupsRequireTheSamePayerAndAuthorization() {
        UUID payer = UUID.randomUUID();
        var original = paymentEntry(payer, 2, 3, true);
        assertTrue(GroupChatScheduler.samePayer(original, paymentEntry(payer, 2, 3, true)));
        assertFalse(GroupChatScheduler.samePayer(original, paymentEntry(payer, 2, 3, false)));
        assertFalse(GroupChatScheduler.samePayer(original, paymentEntry(UUID.randomUUID(), 2, 3, true)));
        assertFalse(GroupChatScheduler.samePayer(original, paymentEntry(payer, 4, 3, true)));
        assertFalse(GroupChatScheduler.samePayer(original, paymentEntry(payer, 2, 4, true)));
        var personal = paymentEntry(payer, 0, 3, false);
        assertTrue(GroupChatScheduler.samePayer(personal, paymentEntry(payer, 0, 3, false)));
    }

    private static GroupPaymentService.Entry paymentEntry(UUID payer, long authorization, long llm, boolean sponsored) {
        return new GroupPaymentService.Entry(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null,
                sponsored ? GroupDialogueScheduler.Trigger.CONTEXT : GroupDialogueScheduler.Trigger.EXPLICIT,
                payer, null, UUID.randomUUID(),
                sponsored ? GroupPaymentService.PayerType.SPONSOR : GroupPaymentService.PayerType.PERSONAL,
                payer, authorization, llm, 0, "provider",
                GroupPaymentService.Stage.REPLY, "2026-12-04", 10, 1,
                GroupPaymentService.Status.RESERVED, null, 0, null, null, null);
    }

    @Test public void compressionBoundaryKeepsRecentRowsAndProtectedPrefix() {
        var sender = Actor.player(UUID.randomUUID());
        var rows = new ArrayList<GroupChatStore.HistoryLine>();
        for (int sequence = 1; sequence <= 40; sequence++) {
            rows.add(new GroupChatStore.HistoryLine(sender, "Player", sequence, 0, MessageType.TEXT, "Message", null));
        }
        assertEquals(0, GroupChatScheduler.compressibleThrough(rows.subList(0, 32), 40));
        assertEquals(8, GroupChatScheduler.compressibleThrough(rows, 40));
        assertEquals(4, GroupChatScheduler.compressibleThrough(rows, 5));
        assertFalse(GroupProviderTransport.shouldCompressHistory("x".repeat(45_875)));
        assertTrue(GroupProviderTransport.shouldCompressHistory("x".repeat(45_876)));
        assertTrue(GroupProviderTransport.fitsLlmInput("", "x".repeat(65_536)));
        assertFalse(GroupProviderTransport.fitsLlmInput("", "x".repeat(65_537)));
    }

    @Test public void summaryRequiresBoundedStringFields() {
        assertEquals(new GroupHistorySummaryStore.Content("Discussed plans", List.of("Alice proposed a walk"),
                List.of("Destination")), GroupChatScheduler.decodeSummary("""
                {"text":"Discussed plans","facts":["Alice proposed a walk"],"openTopics":["Destination"]}
                """));
        assertNull(GroupChatScheduler.decodeSummary("""
                {"text":"Discussed plans","facts":[42],"openTopics":[]}
                """));
        assertNull(GroupChatScheduler.decodeSummary("""
                {"text":"Discussed plans","facts":[],"openTopics":null}
                """));
        assertNull(GroupChatScheduler.decodeSummary("{\"text\":\"" + "x".repeat(2049)
                + "\",\"facts\":[],\"openTopics\":[]}"));
    }

    @Test public void publicReplyDecisionRequiresVersionedPublicWait() {
        assertTrue(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Which one?\",\"dialogueDecision\":\"wait_for_player_v1\"}").waitForPlayer());
        assertFalse(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Done\",\"dialogueDecision\":\"end_v1\"}").waitForPlayer());
        assertFalse(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Done\"}").waitForPlayer());
        assertFalse(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Done\",\"dialogueDecision\":true}").waitForPlayer());
        assertFalse(GroupChatScheduler.parseReply(
                "{\"mode\":\"private\",\"text\":\"Which one?\",\"dialogueDecision\":\"wait_for_player_v1\"}").waitForPlayer());
    }

    @Test
    public void explicitTextRoutesPublicHistorySeparatelyFromPrivateOutput() {
        var trigger = GroupDialogueScheduler.Trigger.EXPLICIT;
        assertEquals(new GroupChatScheduler.ReplyRouting(true, true),
                GroupChatScheduler.replyRouting(trigger, MessageType.TEXT, false, false, true));
        assertEquals(new GroupChatScheduler.ReplyRouting(true, false),
                GroupChatScheduler.replyRouting(trigger, MessageType.TEXT, false, false, false));
        assertEquals(new GroupChatScheduler.ReplyRouting(false, false),
                GroupChatScheduler.replyRouting(trigger, MessageType.TEXT, false, true, true));
        assertEquals(new GroupChatScheduler.ReplyRouting(false, false),
                GroupChatScheduler.replyRouting(trigger, MessageType.TEXT, true, false, false));
    }

    @Test
    public void assignedTaskContextRequiresTheSelectedExplicitPublicTarget() {
        var publicly = new GroupChatScheduler.ReplyRouting(true, false);
        assertTrue(GroupChatScheduler.assignedTaskReply(publicly, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(publicly, false, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(publicly, true, false));
        var optionalOwnerReply = new GroupChatScheduler.ReplyRouting(true, true);
        assertTrue(GroupChatScheduler.assignedTaskReply(optionalOwnerReply, true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(optionalOwnerReply, false, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(optionalOwnerReply, true, false));
        assertFalse(GroupChatScheduler.assignedTaskReply(new GroupChatScheduler.ReplyRouting(false, true), true, true));
        assertFalse(GroupChatScheduler.assignedTaskReply(new GroupChatScheduler.ReplyRouting(false, false), true, true));
    }

    @Test
    public void optionalWorkFitsAlongsideExistingReplyInstructionsAndHistory() {
        var facts = new com.google.gson.JsonObject();
        facts.addProperty("required", 4);
        String instruction = "Allow nextActor, private_owner and video_owner.";
        String payload = "{\"messages\":[]}";
        String enriched = GroupChatScheduler.fittingWorkPayload(instruction, payload, facts);
        var prompt = com.google.gson.JsonParser.parseString(enriched).getAsJsonObject();
        assertEquals(facts, prompt.getAsJsonObject("taskFacts"));
        assertTrue(prompt.getAsJsonArray("messages").isEmpty());

        String fullPayload = "{\"messages\":\"" + "x".repeat(65_521) + "\"}";
        assertTrue(GroupProviderTransport.fitsLlmInput(instruction, fullPayload));
        assertNull(GroupChatScheduler.fittingWorkPayload(instruction, fullPayload, facts));
        assertNull(GroupChatScheduler.fittingWorkPayload("x".repeat(65_536), payload, facts));
    }

    @Test
    public void liveCycleUsesOnlyOrdinarySingleTargetTextRouting() {
        var explicit = GroupDialogueScheduler.Trigger.EXPLICIT;
        var ordinary = GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, false, false, true);
        assertTrue(GroupChatScheduler.liveCycleReply(true, ordinary, true));
        assertFalse(GroupChatScheduler.liveCycleReply(false, ordinary, true));
        assertFalse(GroupChatScheduler.liveCycleReply(true, ordinary, false));
        assertFalse(GroupChatScheduler.liveCycleReply(true,
                GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, true, false, false), true));
        assertFalse(GroupChatScheduler.liveCycleReply(true,
                GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, false, true, true), true));
    }

    @Test
    public void pooledReplyRequiresTwoPublicTextTargets() {
        var explicit = GroupDialogueScheduler.Trigger.EXPLICIT;
        var ordinary = GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, false, false, false);
        assertTrue(GroupChatScheduler.publicMentionReply(ordinary, 2));
        assertFalse(GroupChatScheduler.publicMentionReply(ordinary, 1));
        assertFalse(GroupChatScheduler.publicMentionReply(ordinary, 0));
        assertFalse(GroupChatScheduler.publicMentionReply(
                GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, false, false, true), 2));
        assertFalse(GroupChatScheduler.publicMentionReply(
                GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, false, true, true), 2));
        assertFalse(GroupChatScheduler.publicMentionReply(
                GroupChatScheduler.replyRouting(explicit, MessageType.TEXT, true, false, false), 2));
    }

    @Test
    public void queuedExplicitRepliesKeepTheirOrderAndReadNewerCommittedText() throws Exception {
        var store = new GroupChatStore(temporary.newFolder().toPath());
        var player = Actor.player(UUID.randomUUID());
        var first = new Member(Actor.maid(UUID.randomUUID()), "First", player.id());
        var second = new Member(Actor.maid(UUID.randomUUID()), "Second", player.id());
        var group = store.create(new Member(player, "Player", null), UUID.randomUUID(), "Group",
                List.of(first.actor(), second.actor()), actor -> actor.equals(first.actor()) ? first : second).group();
        var scope = new GroupDialogueScheduler.Scope(group.id(), Optional.empty());
        var scheduler = new GroupDialogueScheduler(scope, () -> 0L, 0);
        var free = new GroupDialogueScheduler.RoomState(false, false, false, false);
        var earlier = store.send(group.id(), player, null, UUID.randomUUID(), "@First, question one",
                List.of(new Mention(first.actor(), 0))).message();
        var earlierRequest = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player.id(),
                new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.GROUP_MESSAGE, earlier.sequence()),
                GroupDialogueScheduler.Trigger.EXPLICIT, Optional.of(first.actor().id()));
        assertEquals(GroupDialogueScheduler.Admission.ACCEPTED, scheduler.submit(earlierRequest, free).admission());

        var later = store.send(group.id(), player, null, UUID.randomUUID(), "@Second, question two",
                List.of(new Mention(second.actor(), 0))).message();
        var laterRequest = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player.id(),
                new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.GROUP_MESSAGE, later.sequence()),
                GroupDialogueScheduler.Trigger.EXPLICIT, Optional.of(second.actor().id()));
        var admission = scheduler.submit(laterRequest, free);
        assertEquals(GroupDialogueScheduler.Admission.ACCEPTED, admission.admission());
        assertTrue(admission.expired().isEmpty());

        assertEquals(Optional.of(earlierRequest), scheduler.poll(free).request());
        var history = store.publicAuthorizedHistory(group.id(), first, ignored -> true);
        var snapshot = store.dialogueSnapshot(group.id());
        assertEquals(later.sequence(), history.committedThrough());
        assertEquals(later.text(), history.messages().getLast().text());
        assertEquals(history.committedThrough(), snapshot.ledgerThrough());
        assertTrue(store.mayStartLiveDialogue(snapshot, earlierRequest.id(), earlier, first.actor()));
        assertEquals(Optional.of(laterRequest), scheduler.poll(free).request());
    }

    @Test
    public void sourceDiagnosticsAreLimitedToTheTriggerLifetime() {
        var deadlines = new HashMap<Long, Long>();
        var first = 1L;
        var second = 2L;
        assertTrue(GroupChatScheduler.claimDiagnostic(deadlines, first, 0));
        assertFalse(GroupChatScheduler.claimDiagnostic(deadlines, first, 1));
        assertTrue(GroupChatScheduler.claimDiagnostic(deadlines, second, 1));
        assertTrue(GroupChatScheduler.claimDiagnostic(deadlines, first, Duration.ofSeconds(90).toNanos()));
    }

    @Test
    public void textReservationsReportOnlyConfigurationFailuresAndUseTheirOwnSource() throws Exception {
        UUID player = UUID.randomUUID();
        UUID sponsor = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        UUID maid = UUID.randomUUID();
        var scope = new GroupDialogueScheduler.Scope(group, Optional.empty());
        var provider = GroupPaymentService.Provider.DASHSCOPE_LLM;
        var slot = GroupPaymentService.Slot.LLM;
        var stage = GroupPaymentService.Stage.REPLY;
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        var authority = new GroupPaymentService.Authority() {
            @Override public Optional<UUID> credentialOwner(Object connection) {
                return player.equals(connection) ? Optional.of(player)
                        : sponsor.equals(connection) ? Optional.of(sponsor) : Optional.empty();
            }
            @Override public boolean maySponsor(UUID groupId, UUID owner) {
                return group.equals(groupId) && sponsor.equals(owner);
            }
            @Override public boolean maySend(GroupDialogueScheduler.Request request,
                                             GroupPaymentService.Stage requestStage, UUID target) {
                return allowed.get();
            }
        };
        var explicit = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player,
                new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.GROUP_MESSAGE, 1),
                GroupDialogueScheduler.Trigger.EXPLICIT, Optional.of(maid));
        var context = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player,
                new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.GROUP_MESSAGE, 2),
                GroupDialogueScheduler.Trigger.CONTEXT, Optional.empty());
        var reasons = new ArrayList<GroupPaymentService.TextState>();
        var calls = new ArrayList<String>();
        Path storage = temporary.newFolder().toPath().toRealPath().resolve("payments");
        var clock = Clock.fixed(java.time.Instant.parse("2026-12-03T10:00:00Z"), java.time.ZoneOffset.UTC);
        try (var payments = GroupPaymentService.open(storage, authority, clock)) {
            assertTrue(payments.reserveText(explicit, stage, maid, player, reasons::add).isEmpty());
            assertTrue(payments.reserveText(context, stage, maid, player, reasons::add).isEmpty());
            assertEquals(List.of(MISSING_CREDENTIAL, SPONSOR_DISABLED), reasons);
            assertEquals(0, payments.sponsorStatus(player, group, true).used());
            reasons.clear();

            allowed.set(false);
            assertTrue(payments.reserveText(explicit, stage, maid, player, reasons::add).isEmpty());
            assertTrue(reasons.isEmpty());
            allowed.set(true);

            assertTrue(payments.changeCredential(player, slot, 0, provider.id(), "test-personal-key"));
            assertTrue(payments.changeCredential(sponsor, slot, 0, provider.id(), "test-sponsor-key"));
            payments.enableSponsor(sponsor, group, 1);
            assertEquals(provider.model(), payments.personalTextSource(player).model());
            var personal = payments.reserveText(explicit, stage, maid, player, reasons::add).orElseThrow();
            assertTrue(payments.send(personal, (model, secret) -> calls.add(secret)));
            assertTrue(payments.reserveText(explicit, stage, maid, player, reasons::add).isEmpty());
            assertTrue(reasons.isEmpty());

            var sponsored = payments.reserveText(context, stage, maid, player, reasons::add).orElseThrow();
            assertTrue(payments.send(sponsored, (model, secret) -> calls.add(secret)));
            assertEquals(List.of("test-personal-key", "test-sponsor-key"), calls);
            assertEquals(DAILY_LIMIT, payments.sponsorStatus(player, group, true).textSource().state());
            long version = payments.status(sponsor, slot).version();
            assertTrue(payments.changeCredential(sponsor, slot, version, provider.id(), "test-rotated-key"));
            assertEquals(SPONSOR_REVOKED, payments.sponsorStatus(player, group, true).textSource().state());
            var idle = new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player,
                    new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.UNANSWERED_SEGMENT, 2),
                    GroupDialogueScheduler.Trigger.IDLE, Optional.empty());
            assertTrue(payments.reserveText(idle, stage, maid, player, reasons::add).isEmpty());
            assertEquals(List.of(SPONSOR_REVOKED), reasons);
            payments.enableSponsor(sponsor, group, 2);
            assertEquals(READY, payments.sponsorStatus(player, group, true).textSource().state());
            var idleReservation = payments.reserveText(idle, stage, maid, player, reasons::add).orElseThrow();
            payments.disableSponsor(sponsor, group);
            assertFalse(payments.send(idleReservation, (model, secret) -> calls.add(secret)));
            assertEquals(2, calls.size());

            var parent = payments.reserveText(new GroupDialogueScheduler.Request(UUID.randomUUID(), scope, player,
                    new GroupDialogueScheduler.Event(GroupDialogueScheduler.Source.GROUP_MESSAGE, 3),
                    GroupDialogueScheduler.Trigger.EXPLICIT, Optional.of(maid)), stage, maid, player,
                    reasons::add).orElseThrow();
            assertTrue(payments.canReserveRetrievalReply(parent, player));
            assertTrue(payments.reserveRetrievalReply(parent, player).isEmpty());
            assertTrue(payments.send(parent, (model, secret) -> calls.add(secret)));
            assertTrue(payments.settle(parent.operationId(), GroupPaymentService.Status.SUCCEEDED, null));
            var reply = payments.reserveRetrievalReply(parent, player).orElseThrow();
            assertTrue(payments.reserveRetrievalReply(parent, player).isEmpty());
            assertFalse(payments.mayDeliverRetrievalReply(parent, reply, maid));
            assertTrue(payments.send(reply, (model, secret) -> calls.add(secret)));
            assertTrue(payments.settle(reply.operationId(), GroupPaymentService.Status.SUCCEEDED, null));
            assertEquals(List.of("test-personal-key", "test-personal-key"), calls.subList(2, 4));
            assertFalse(payments.mayDeliverRetrievalReply(parent, reply, UUID.randomUUID()));
            assertTrue(payments.mayDeliverRetrievalReply(parent, reply, maid));
            allowed.set(false);
            assertFalse(payments.mayDeliverRetrievalReply(parent, reply, maid));
        }
    }

    @Test
    public void idleRosterDefaultsSelectsClearsAndRestoresWithCas() throws Exception {
        var root = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var other = UUID.randomUUID();
        Files.writeString(root.resolve("huhutalk_group_scheduling.json"), """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "autonomousGroups":["%s"],"disabledGroups":[],"disabledMaids":[],"custom":42}
                """.formatted(group));
        var original = GroupChatSchedulingSettings.load(root, false);
        assertTrue(original.idleScope(group).includes(maid));
        GroupChatSchedulingSettings.updateIdleScope(root, group, 0, GroupChatService.OrdinaryMode.SELECTED, List.of(maid));
        var selected = GroupChatSchedulingSettings.load(root, false);
        assertTrue(selected.idleScope(group).includes(maid));
        assertFalse(selected.idleScope(group).includes(other));
        assertFalse(GroupChatScheduler.sameEnabledOpening(group, original, selected));
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.updateIdleScope(
                root, group, 0, GroupChatService.OrdinaryMode.ALL, List.of()));
        GroupChatSchedulingSettings.updateIdleScope(root, group, 1, GroupChatService.OrdinaryMode.SELECTED, List.of());
        var empty = GroupChatSchedulingSettings.load(root, false);
        assertFalse(empty.idleScope(group).includes(maid));
        assertTrue(empty.allows(group, true));
        GroupChatSchedulingSettings.updateIdleScope(root, group, 2, GroupChatService.OrdinaryMode.ALL, List.of());
        var restored = GroupChatSchedulingSettings.load(root, false);
        assertTrue(restored.idleScope(group).includes(other));
        assertTrue(Files.readString(root.resolve("huhutalk_group_scheduling.json")).contains("\"custom\": 42"));
    }

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void historySettingsUseVersionedAtomicUpdates() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var defaults = new GroupAutonomyPayloads.HistoryProfile(0, 32);
        assertEquals(new GroupAutonomyPayloads.HistorySnapshot(0, defaults),
                GroupChatSchedulingSettings.history(world, group));
        assertEquals(0L, GroupChatSchedulingSettings.updateHistory(world, group, 0, defaults).version());
        assertFalse(Files.exists(file));

        Files.writeString(file, """
                {"autonomousEnabled":false,"playerRounds":3,"autonomousRounds":2,
                 "autonomousGroups":[],"disabledGroups":[],"disabledMaids":[],
                 "futureField":{"version":9}}
                """);
        var minimum = new GroupAutonomyPayloads.HistoryProfile(2048, 8);
        var maximum = new GroupAutonomyPayloads.HistoryProfile(65536, 128);
        var first = GroupChatSchedulingSettings.updateHistory(world, group, 0, minimum);
        assertEquals(new GroupAutonomyPayloads.HistorySnapshot(1, minimum), first);
        assertEquals(first, GroupChatSchedulingSettings.history(world, group));
        assertEquals(first, GroupChatSchedulingSettings.updateHistory(world, group, 1, minimum));
        assertThrows(IllegalStateException.class,
                () -> GroupChatSchedulingSettings.updateHistory(world, group, 0, minimum));
        assertThrows(IllegalArgumentException.class,
                () -> GroupChatSchedulingSettings.updateHistory(world, group, -1, maximum));
        for (var invalid : List.of(new GroupAutonomyPayloads.HistoryProfile(-1, 32),
                new GroupAutonomyPayloads.HistoryProfile(2047, 32),
                new GroupAutonomyPayloads.HistoryProfile(65537, 32),
                new GroupAutonomyPayloads.HistoryProfile(0, 7),
                new GroupAutonomyPayloads.HistoryProfile(0, 129))) {
            assertThrows(IllegalArgumentException.class,
                    () -> GroupChatSchedulingSettings.updateHistory(world, group, 1, invalid));
        }
        assertEquals(new GroupAutonomyPayloads.HistorySnapshot(2, maximum),
                GroupChatSchedulingSettings.updateHistory(world, group, 1, maximum));
        assertEquals(3, GroupChatSchedulingSettings.load(world, false).playerRounds());
        assertEquals(defaults, GroupChatSchedulingSettings.history(world, UUID.randomUUID()).profile());
        var document = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(9, document.getAsJsonObject("futureField").get("version").getAsInt());
    }


    @Test
    public void malformedLegacyMediaOutletsRejectReadsAndUpdatesWithoutWriting() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var group = UUID.randomUUID();
        var next = new Profile(new Policy(true, 0), new Policy(false, 0), new Policy(true, 0));
        var expected = new Snapshot(0, new Profile(new Policy(false, 0), new Policy(false, 0), new Policy(true, 0)));
        Files.writeString(file, "{\"privateOutletGroups\":null}");
        assertEquals(expected, GroupChatSchedulingSettings.mediaOutlets(world, group));

        String grant = "\"" + group + "\"";
        for (String key : List.of("privateOutletGroups", "videoOutletGroups")) {
            for (String malformed : List.of(grant, "[" + grant + ",null]", "[{}]",
                    "[[" + grant + "]]", "[123]", "[\"invalid\"]", "[\"1-1-1-1-1\"]")) {
                String json = """
                        {"autonomousEnabled":false,"playerRounds":3,"autonomousRounds":2,
                         "autonomousGroups":[],"disabledGroups":[],"disabledMaids":[],
                         "%s":%s}
                        """.formatted(key, malformed);
                Files.writeString(file, json);
                assertThrows(java.io.IOException.class, () -> GroupChatSchedulingSettings.mediaOutlets(world, group));
                assertEquals(json, Files.readString(file));
                assertThrows(java.io.IOException.class,
                        () -> GroupChatSchedulingSettings.updateMediaOutlets(world, group, 0, next));
                assertEquals(json, Files.readString(file));
            }
        }
    }

    @Test
    public void mediaOutletSettingsUseVersionedAtomicUpdates() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var other = UUID.randomUUID();
        var disabled = UUID.randomUUID();
        var file = world.resolve("huhutalk_group_scheduling.json");
        Files.writeString(file, """
                {"autonomousEnabled":false,"playerRounds":3,"autonomousRounds":2,
                 "autonomousGroups":[],"disabledGroups":["%s"],"disabledMaids":[],
                 "privateOutletGroups":["%s"],"videoOutletGroups":["%s"],
                 "highBudgetGroups":["%s"],"futureField":{"version":9}}
                """.formatted(disabled, group, other, other));
        var on = new Policy(true, 0);
        var off = new Policy(false, 0);
        var inherited = new Snapshot(0, new Profile(on, off, on));
        assertEquals(inherited, GroupChatSchedulingSettings.mediaOutlets(world, group));
        assertEquals(new Snapshot(0, new Profile(off, on, on)),
                GroupChatSchedulingSettings.mediaOutlets(world, other));

        var next = new Profile(off, new Policy(true, 3600), off);
        var secondGroup = GroupChatSchedulingSettings.updateMediaOutlets(world, other, 0, next);
        var updated = GroupChatSchedulingSettings.updateMediaOutlets(world, group, 0, inherited.profile());
        assertEquals(new Snapshot(1, inherited.profile()), updated);
        assertEquals(updated, GroupChatSchedulingSettings.mediaOutlets(world, group));
        assertEquals(secondGroup, GroupChatSchedulingSettings.mediaOutlets(world, other));

        var saved = Files.readString(file);
        assertThrows(IllegalStateException.class,
                () -> GroupChatSchedulingSettings.updateMediaOutlets(world, group, 0, next));
        assertThrows(SecurityException.class,
                () -> GroupChatSchedulingSettings.updateMediaOutlets(world, disabled, 0, next));
        for (var invalid : List.of(new Profile(on, null, off), new Profile(on, off, new Policy(false, -1)),
                new Profile(new Policy(true, 3601), off, on))) {
            assertThrows(IllegalArgumentException.class,
                    () -> GroupChatSchedulingSettings.updateMediaOutlets(world, group, 1, invalid));
        }
        assertEquals(saved, Files.readString(file));
        var document = com.google.gson.JsonParser.parseString(saved).getAsJsonObject();
        assertEquals(9, document.getAsJsonObject("futureField").get("version").getAsInt());
        assertEquals(group.toString(), document.getAsJsonArray("privateOutletGroups").get(0).getAsString());
        assertEquals(other.toString(), document.getAsJsonArray("videoOutletGroups").get(0).getAsString());
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(3, settings.playerRounds());
        assertTrue(settings.highBudget(other));

        var entry = document.getAsJsonObject("groupMediaOutletOverrides").getAsJsonObject(group.toString());
        entry.addProperty("version", Long.MAX_VALUE);
        var exhausted = document.toString();
        Files.writeString(file, exhausted);
        assertThrows(java.io.IOException.class,
                () -> GroupChatSchedulingSettings.updateMediaOutlets(world, group, Long.MAX_VALUE, next));
        assertEquals(exhausted, Files.readString(file));

        entry.getAsJsonObject("profile").getAsJsonObject("spaceOutlet").remove("enabled");
        var incomplete = document.toString();
        Files.writeString(file, incomplete);
        assertThrows(java.io.IOException.class, () -> GroupChatSchedulingSettings.mediaOutlets(world, group));
        assertThrows(java.io.IOException.class,
                () -> GroupChatSchedulingSettings.updateMediaOutlets(world, group, Long.MAX_VALUE, next));
        assertEquals(incomplete, Files.readString(file));
    }

    @Test public void privateRouteHasNoModelSuppliedRecipientOrPublicFallback() {
        var reply = GroupChatSelection.structuredReply("""
                {"choice":"private","message":"a private answer"}
                """);
        assertEquals("a private answer", reply.text());
        assertTrue(reply.privateReply());
        assertFalse(GroupChatSelection.structuredReply("""
                {"choice":"group","message":"a public answer"}
                """).privateReply());
        assertEquals(GroupChatSelection.END, GroupChatSelection.structuredReply("""
                {"choice":"silent","message":""}
                """).text());
        assertNull(GroupChatSelection.structuredReply("""
                {"choice":"private","message":"a private answer","recipient":"another player"}
                """));
        assertNull(GroupChatSelection.structuredReply("""
                {"choice":"private","message":"a private answer","argument":"another player"}
                """));
        assertNull(GroupChatSelection.reply("""
                {"choice":"private","message":"a private answer"}
                """));
    }

    @Test public void openDiscussionRequiresAQuestionAddressedToTheGroup() {
        var player = Actor.player(UUID.randomUUID());
        for (String question : List.of("你们在干嘛", "你们有想去哪里的想法吗", "大家，今天东边小麦哪半边浇过水？",
                "现在各位有什么打算", "What are you all doing?", "Folks, any ideas", "Any ideas, everyone?")) {
            assertTrue(question, GroupChatSelection.groupQuestion(new Message(1, player, question, 1)));
        }
        for (String ordinary : List.of("呼叫呼叫，听得见吗", "你今天去哪儿？", "大家加油！", "大家出发吧",
                "Can you hear me?", "Did Alice tell everyone?", "Hey everyone!")) {
            assertFalse(ordinary, GroupChatSelection.groupQuestion(new Message(1, player, ordinary, 1)));
        }
    }

    @Test public void structuredMaidMediaRequiresOneKnownActionAndTypedArgument() {
        var voice = GroupChatSelection.structuredReply("""
                {"choice":"voice","message":"Caption","argument":"Speak this"}
                """);
        assertEquals(GroupMaidMedia.VOICE, voice.media());
        assertEquals("Caption", voice.text());
        assertEquals("Speak this", voice.argument());
        assertEquals(GroupMaidMedia.STICKER, GroupChatSelection.structuredReply("""
                {"choice":"sticker","message":"","argument":"happy"}
                """).media());
        assertEquals(GroupMaidMedia.SELFIE, GroupChatSelection.structuredReply("""
                {"choice":"selfie","message":"","argument":""}
                """).media());
        assertEquals(GroupMaidMedia.ALBUM, GroupChatSelection.structuredReply("""
                {"choice":"album_photo","message":"","argument":""}
                """).media());
        assertNull(GroupChatSelection.structuredReply("""
                {"choice":"sticker","message":"","argument":"arbitrary/path.png"}
                """));
        assertNull(GroupChatSelection.structuredReply("""
                {"choice":"album_photo","message":"","argument":"private-id"}
                """));
        assertNull(GroupChatSelection.structuredReply("""
                {"choice":"voice","choice":"selfie","message":"","argument":""}
                """));
    }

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
        var opening = GroupChatSchedulingSettings.load(world, false);
        assertEquals(legacy, opening.forGroup(group));
        assertEquals(Set.of(group), opening.openingCandidates());
        assertEquals(java.time.Duration.ofSeconds(30).toNanos(), opening.openingIdleNanos());
        Files.writeString(file, Files.readString(file).replace(
                "\"customSetting\"", "\"openingIdleSeconds\":45,\"customSetting\""));

        GroupChatSchedulingSettings.update(world, group, legacy, next);
        GroupChatSchedulingSettings.update(world, group, legacy, next);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.update(world, group, legacy, new Scheduling(true, 1, 1)));

        var reloaded = GroupChatSchedulingSettings.load(world, false);
        assertEquals(next, reloaded.forGroup(group));
        assertEquals(legacy, reloaded.forGroup(other));
        assertEquals(Set.of(), reloaded.openingCandidates());
        assertEquals(java.time.Duration.ofSeconds(45).toNanos(), reloaded.openingIdleNanos());
        assertFalse(reloaded.allows(group, false));
        assertTrue(Files.readString(file).contains("\"customSetting\": \"keep\""));
    }

    @Test
    public void textProfilesResolveAndPersistIndependentlyOfLegacyEdits() throws Exception {
        Path world = temporary.newFolder().toPath();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        UUID group = UUID.randomUUID();
        UUID disabled = UUID.randomUUID();
        String legacy = """
                {"playerRounds":2,"autonomousRounds":2,"autonomousGroups":[],
                 "disabledGroups":["%s"],"disabledMaids":[],
                 "groupOverrides":{"%s":{"playerRounds":0,"autonomousRounds":1}}%s}
                """;
        Files.writeString(file, legacy.formatted(disabled, group, ""));
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(new com.huhutalk.common.chat.GroupChat.TextProfile(2, 1), settings.textForGroup(UUID.randomUUID()));
        assertEquals(0, settings.textParticipantLimit(group));

        Files.writeString(file, legacy.formatted(disabled, group,
                ",\"textProfile\":{\"participants\":3,\"repliesPerParticipant\":2}"));
        settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(0, settings.textParticipantLimit(disabled));
        var defaults = new com.huhutalk.common.chat.GroupChat.TextProfile(3, 2);
        assertEquals(defaults, settings.textForGroup(group));
        var override = new com.huhutalk.common.chat.GroupChat.TextProfile(5, 3);
        var original = settings.textSnapshot(group);
        GroupChatSchedulingSettings.updateTextOverride(world, group, original, defaults);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.updateTextOverride(world, group, original, null));
        var sameValuesOverride = GroupChatSchedulingSettings.load(world, false).textSnapshot(group);
        GroupChatSchedulingSettings.updateTextOverride(world, group, sameValuesOverride, override);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.updateTextOverride(world, group, sameValuesOverride, null));
        var oldPreference = new Scheduling(false, 0, 1);
        var newPreference = new Scheduling(true, 4, 2);
        GroupChatSchedulingSettings.update(world, group, oldPreference, newPreference);
        var reopened = GroupChatSchedulingSettings.load(world, false);
        assertEquals(override, reopened.textForGroup(group));
        assertEquals(newPreference, reopened.forGroup(group));

        GroupChatSchedulingSettings.updateTextOverride(world, group, reopened.textSnapshot(group), null);
        assertEquals(defaults, GroupChatSchedulingSettings.load(world, false).textForGroup(group));
        Files.writeString(file, legacy.formatted(disabled, group, ",\"textProfile\":{\"participants\":5}"));
        assertThrows(java.io.IOException.class, () -> GroupChatSchedulingSettings.load(world, false));
    }

    @Test
    public void idleTextOverridePersistsIndependentlyAndInvalidatesInFlightOpenings() throws Exception {
        Path world = temporary.newFolder().toPath();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        UUID group = UUID.randomUUID();
        UUID disabled = UUID.randomUUID();
        Files.writeString(file, """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "autonomousGroups":["%s","%s"],"disabledGroups":["%s"],"disabledMaids":[]}
                """.formatted(group, disabled, disabled));
        var legacy = GroupChatSchedulingSettings.load(world, false);
        assertEquals(IdleTextSource.LEGACY_SINGLE, legacy.idleTextSnapshot(group).source());
        assertNull(legacy.openingTextProfile(group));
        assertThrows(SecurityException.class, () -> GroupChatSchedulingSettings.updateIdleTextOverride(
                world, disabled, legacy.idleTextSnapshot(disabled), new TextProfile(2, 2)));
        assertThrows(IllegalArgumentException.class, () -> GroupChatSchedulingSettings.updateIdleTextOverride(
                world, group, legacy.idleTextSnapshot(group), new TextProfile(0, 1)));

        var player = new TextProfile(3, 1);
        GroupChatSchedulingSettings.updateTextOverride(world, group, legacy.textSnapshot(group), player);
        var fallback = GroupChatSchedulingSettings.load(world, false);
        assertEquals(IdleTextSource.TEXT_FALLBACK, fallback.idleTextSnapshot(group).source());
        assertEquals(player, fallback.openingTextProfile(group));
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.updateIdleTextOverride(
                world, group, legacy.idleTextSnapshot(group), player));

        var idle = new TextProfile(2, 2);
        GroupChatSchedulingSettings.updateIdleTextOverride(world, group, fallback.idleTextSnapshot(group), idle);
        var overridden = GroupChatSchedulingSettings.load(world, false);
        assertEquals(IdleTextSource.IDLE_OVERRIDE, overridden.idleTextSnapshot(group).source());
        assertEquals(idle, overridden.openingTextProfile(group));
        assertEquals(player, overridden.textForGroup(group));
        assertFalse(GroupChatScheduler.sameEnabledOpening(group, fallback, overridden));

        var newPlayer = new TextProfile(4, 1);
        GroupChatSchedulingSettings.updateTextOverride(world, group, overridden.textSnapshot(group), newPlayer);
        var reopened = GroupChatSchedulingSettings.load(world, false);
        assertEquals(newPlayer, reopened.textForGroup(group));
        assertEquals(idle, reopened.openingTextProfile(group));
        assertTrue(GroupChatScheduler.sameEnabledOpening(group, overridden, reopened));

        GroupChatSchedulingSettings.updateIdleTextOverride(world, group, reopened.idleTextSnapshot(group), null);
        var restored = GroupChatSchedulingSettings.load(world, false);
        assertEquals(IdleTextSource.TEXT_FALLBACK, restored.idleTextSnapshot(group).source());
        assertTrue(restored.groupIdleTextOverrides().isEmpty());
        assertEquals(newPlayer, restored.openingTextProfile(group));
        assertFalse(GroupChatScheduler.sameEnabledOpening(group, reopened, restored));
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
    public void incidentFollowUpUsesTheMaidWhoActuallyRepliedToTheSamePlayer() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new GroupChatStore(world);
        var dev = Actor.player(UUID.randomUUID());
        var wine = Actor.maid(UUID.randomUUID());
        var cardboard = Actor.maid(UUID.randomUUID());
        var wineMember = new Member(wine, "圣女酒狐", dev.id());
        var cardboardMember = new Member(cardboard, "纸板狐", dev.id());
        var group = store.create(new Member(dev, "Dev", null), UUID.randomUUID(), "Group",
                List.of(wine, cardboard), actor -> actor.equals(wine) ? wineMember : cardboardMember).group();
        for (int sequence = 1; sequence < 11; sequence++) {
            store.send(group.id(), dev, null, UUID.randomUUID(), "Earlier message " + sequence);
        }
        var question = store.send(group.id(), dev, null, UUID.randomUUID(), "@圣女酒狐 在干嘛呀",
                List.of(new Mention(wine, 0))).message();
        var reply = store.send(group.id(), wine, dev.id(), UUID.randomUUID(),
                "I'm just here keeping an eye on the chat and sipping a little wine—nothing exciting! What are you up to, Dev?").message();
        var followUp = store.send(group.id(), dev, null, UUID.randomUUID(), "你怎么不说中文呢").message();
        var reopened = new GroupChatStore(world);
        var exchange = reopened.priorExchange(group.id(), followUp);
        var policy = new SocialPolicyStore(world);
        assertEquals(11, question.sequence());
        assertEquals(12, exchange.reply().sequence());
        assertEquals(13, followUp.sequence());
        assertTrue(GroupChatSelection.singularQuestion(followUp));
        assertEquals(wine, GroupChatSelection.followUpTarget(group, followUp, exchange, 90_000, policy));

        var wrongReply = new Message(12, cardboard, "Answer to an old message", reply.timestampMillis());
        var wrongExchange = new GroupChatStore.PriorExchange(question, exchange.mentions(), wrongReply, exchange.replyRequest());
        assertNull(GroupChatSelection.followUpTarget(group, followUp, wrongExchange, 90_000, policy));
        var otherPlayer = new Message(13, Actor.player(UUID.randomUUID()), followUp.text(), followUp.timestampMillis());
        assertNull(GroupChatSelection.followUpTarget(group, otherPlayer, exchange, 90_000, policy));
        var late = new Message(13, dev, followUp.text(), reply.timestampMillis() + 90_000);
        assertNull(GroupChatSelection.followUpTarget(group, late, exchange, 90_000, policy));
        reopened.clear(group.id(), dev, question.sequence());
        assertNull(reopened.priorExchange(group.id(), followUp));
    }

    @Test
    public void singularQuestionsLeaveGroupAddressesAndOpenQuestionsToOrdinarySelection() {
        var player = Actor.player(UUID.randomUUID());
        for (String text : List.of("那你能再讲一遍吗？", "您怎么看呢", "So, can you say that again?")) {
            assertTrue(text, GroupChatSelection.singularQuestion(new Message(1, player, text, 0)));
        }
        for (String text : List.of("你们怎么看呢？", "你 和大家要去哪？", "你 们为什么都没来？", "大家怎么看？",
                "今天东边小麦哪半边浇过水？", "Can you all explain?", "Why did you and Alex leave?", "@禾苗 你怎么看？")) {
            assertFalse(text, GroupChatSelection.singularQuestion(new Message(1, player, text, 0)));
        }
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
    @Test public void highContextInterjectAllowsNaturalLengthWithTextSafety() {
        String text = "That sounds like a reasonable next step.";
        assertFalse(GroupChatScheduler.validText(text, GroupChatScheduler.shortInterject("interject", false, false)));
        assertTrue(GroupChatScheduler.validText(text, GroupChatScheduler.shortInterject("interject", false, true)));
        assertFalse(GroupChatScheduler.validText("@Somebody", false));
        assertFalse(GroupChatScheduler.validText("First\nSecond", false));
    }

    @Test public void highDiagnosticDistinguishesFormatUpstreamAndChangedState() {
        var success = com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome.SUCCEEDED;
        var failed = com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome.FAILED;
        assertTrue(GroupChatScheduler.quietHighReply(GroupChatScheduler.parseReply(
                "{\"mode\":\"silence\",\"text\":\"\"}")));
        assertTrue(GroupChatScheduler.quietHighReply(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"\",\"dialogueDecision\":\"end_v1\"}")));
        assertFalse(GroupChatScheduler.quietHighReply(GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"\"}")));
        var notSent = com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome.NOT_SENT;
        assertEquals("not_sent", GroupChatScheduler.highDiagnosticReason(notSent, false, false));
        var end = GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Last reply.\",\"dialogueDecision\":\"end_v1\"}");
        assertTrue(GroupChatScheduler.quietHighReply(end, false));
        var invalidEnd = GroupChatScheduler.parseReply(
                "{\"mode\":\"public\",\"text\":\"Last\\nreply\",\"dialogueDecision\":\"end_v1\"}");
        assertFalse(GroupChatScheduler.quietHighReply(invalidEnd, false));
        var emoji = "\uD83D\uDE00";
        assertTrue(GroupChatScheduler.validText(emoji.repeat(18), true));
        assertFalse(GroupChatScheduler.validText(emoji.repeat(19), true));
        assertNull(GroupChatScheduler.highDiagnosticReason(success, false, true));
        assertEquals("changed", GroupChatScheduler.highDiagnosticReason(success, false, false));
        assertEquals("format", GroupChatScheduler.highDiagnosticReason(failed, true, false));
        assertEquals("provider", GroupChatScheduler.highDiagnosticReason(failed, false, false));
    }
}
