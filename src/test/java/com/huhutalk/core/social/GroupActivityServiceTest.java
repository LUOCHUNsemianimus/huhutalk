package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.GroupActivity.Block;
import com.huhutalk.core.social.GroupActivity.Consent;
import com.huhutalk.core.social.GroupActivity.DiamondStage;
import com.huhutalk.core.social.GroupActivity.End;
import com.huhutalk.core.social.GroupActivity.Member;
import com.huhutalk.core.social.GroupActivity.Original;
import com.huhutalk.core.social.GroupActivity.Participation;
import com.huhutalk.core.social.GroupActivity.Phase;
import com.huhutalk.core.social.GroupActivity.Place;
import com.huhutalk.core.social.GroupActivity.Plan;
import com.huhutalk.core.social.GroupActivity.Priority;
import com.huhutalk.core.social.GroupActivity.Source;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.ActivityPermissions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupActivityServiceTest {
    private static final Place HOME = new Place("minecraft:overworld", new Block(0, 64, 0));
    private static final Place DESTINATION = new Place("minecraft:overworld", new Block(25, 67, 19));
    private final Scope organizer = new Scope(UUID.randomUUID(), UUID.randomUUID().toString());
    private final Scope guest = new Scope(UUID.randomUUID(), UUID.randomUUID().toString());
    private final Scope other = new Scope(UUID.randomUUID(), "other");
    private final Map<Scope, Original> live = new HashMap<>();
    private Path root;
    private SocialPolicyStore policy;
    private GroupActivityService service;
    private long now = 100;

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void freshlyAssignedDiamondWorkerDoesNotNeedLeaderReview() {
        assertNull(GroupMining.diamondReviewSignal(DiamondStage.ASSIGNED, 0, 2500, 0, 0, 0, false));
        assertNull(GroupMining.diamondReviewSignal(DiamondStage.ASSIGNED, 0, 2481, 19, 4, 0, false));
        assertEquals("verified_ingot_1", GroupMining.diamondReviewSignal(
                DiamondStage.ASSIGNED, 1, 2400, 2, 0, 0, false));
    }

    @Test public void evidencedDiamondRetreatTriggersCanReviewWithZeroIngots() {
        assertEquals("repeated_target_failures", GroupMining.diamondReviewSignal(
                DiamondStage.ASSIGNED, 0, 2400, 20, 3, 0, false));
        assertEquals("member_in_danger", GroupMining.diamondReviewSignal(
                DiamondStage.ASSIGNED, 0, 2500, 0, 0, 0, true));
        assertEquals("budget_running_low", GroupMining.diamondReviewSignal(
                DiamondStage.ASSIGNED, 0, 179, 2, 0, 0, false));
        assertEquals("prolonged_regroup", GroupMining.diamondReviewSignal(
                DiamondStage.ASSIGNED, 0, 2400, 12, 0, 200, false));
    }

    @Test public void isolatedSnowFallAndRepeatedDamageProduceDifferentReviewSignals() {
        var damage = new GroupMining.DamageTrend();
        damage.observe(200, 1, "minecraft:fall");
        assertTrue(damage.describe(201).contains("minecraft:fall"));
        assertNull(GroupMining.diamondReviewSignal(DiamondStage.ASSIGNED, 0, 1700, 1, 0, 0,
                damage.worsening(201, 20)));
        damage.observe(220, 1, "minecraft:freeze");
        assertEquals("member_in_danger", GroupMining.diamondReviewSignal(DiamondStage.ASSIGNED, 0, 1700, 1, 0, 0,
                damage.worsening(221, 20)));
        assertFalse(damage.worsening(320, 20));
        damage.observe(320, 5, "minecraft:fall");
        assertTrue(damage.worsening(320, 20));
    }

    @Before public void setup() throws IOException {
        root = temporary.newFolder().toPath();
        for (Scope scope : List.of(organizer, guest, other)) {
            live.put(scope, original(UUID.randomUUID(), Priority.FREE));
        }
        reload();
        policy.setWorld(policy.world().withActivity(Activity.ACTIVE).withFreeWorld(true)
                .withActivityPermissions(new ActivityPermissions(true, true)));
        for (Scope scope : live.keySet()) grant(scope, false);
    }

    @Test public void requiresActiveFreeWorldAndExplicitPermissions() throws IOException {
        var plan = plan(Source.SIMULATED);
        policy.setWorld(policy.world().withActivity(Activity.DAILY));
        assertFalse(service.propose(plan));
        policy.setWorld(policy.world().withActivity(Activity.ACTIVE).withFreeWorld(false));
        assertFalse(service.propose(plan));
        policy.setWorld(policy.world().withFreeWorld(true)
                .withActivityPermissions(new ActivityPermissions(false, true)));
        assertFalse(service.propose(plan));
        policy.setWorld(policy.world().withActivityPermissions(new ActivityPermissions(true, true)));
        assertFalse(service.propose(plan(Source.REAL_AGENT)));
        assertTrue(service.propose(plan));
        policy.setMaidRestrictions(guest, policy.maidRestrictions(guest)
                .withActivityPermissions(ActivityPermissions.DISABLED));
        assertFalse(service.consent(plan.id(), guest, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.DECLINED));
        assertFalse(service.consent(plan.id(), guest, Consent.ACCEPTED));
    }

    @Test public void autonomousOutingNeedsPersistedOwnerApprovalBeforeItsDepartureDelay() throws IOException {
        var source = new GroupActivity.OutingOrigin(UUID.randomUUID(), 1, now);
        var plan = new Plan(UUID.randomUUID(), Source.SIMULATED, UUID.randomUUID(), organizer,
                List.of(organizer, guest), DESTINATION, now + 30, now + 180, source);
        assertTrue(service.propose(plan));
        now = plan.startsAt();
        assertFalse(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertFalse(service.start(plan.id()));
        assertFalse(service.approveOuting(plan.id(), guest, source.proposedAt(), 30));
        assertFalse(service.approveOuting(plan.id(), organizer, source.proposedAt() + 1, 30));
        reload();
        assertTrue(activity(plan).plan().awaitingOwnerApproval());
        assertTrue(activity(plan).members().stream().noneMatch(Member::occupied));
        assertTrue(service.approveOuting(plan.id(), organizer, source.proposedAt(), 30));
        var approved = activity(plan).plan();
        assertEquals(Long.valueOf(now), approved.outingOrigin().ownerApprovedAt());
        assertEquals(now + 30, approved.startsAt());
        assertEquals(plan.endsAt() - plan.startsAt(), approved.endsAt() - approved.startsAt());
        now++;
        assertTrue(service.approveOuting(plan.id(), organizer, source.proposedAt(), 30));
        reload();
        assertEquals(approved, activity(plan).plan());
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
        assertFalse(service.start(plan.id()));
        now = approved.startsAt();
        assertTrue(service.start(plan.id()));
        assertEquals(Phase.ACTIVE, activity(plan).phase());
    }

    @Test public void unapprovedAutonomousOutingExpiresWithoutOccupyingAnyone() throws IOException {
        var source = new GroupActivity.OutingOrigin(UUID.randomUUID(), 1, now);
        var plan = new Plan(UUID.randomUUID(), Source.SIMULATED, UUID.randomUUID(), organizer,
                List.of(organizer, guest), DESTINATION, now + 30, now + 180, source);
        assertTrue(service.propose(plan));
        now = plan.endsAt();
        assertFalse(service.approveOuting(plan.id(), organizer, source.proposedAt(), 30));
        service.reconcile();
        assertEquals(End.EXPIRED, activity(plan).end());
        assertTrue(activity(plan).members().stream().noneMatch(Member::occupied));
    }

    @Test public void capturesOnlyConsentingMembersAndPrioritizesPlayerCommands() throws IOException {
        var plan = plan(Source.SIMULATED);
        assertTrue(service.propose(plan));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), other, Consent.DECLINED));
        assertFalse(service.start(plan.id()));
        now = plan.startsAt();
        var entity = live.get(guest).entity();
        live.put(guest, original(entity, Priority.WORK));
        assertFalse(service.start(plan.id()));
        grant(guest, true);
        policy.setWorld(policy.world().withActivityPermissions(new ActivityPermissions(true, false)));
        assertFalse(service.start(plan.id()));
        policy.setWorld(policy.world().withActivityPermissions(new ActivityPermissions(true, true)));
        live.put(guest, original(entity, Priority.PLAYER));
        assertFalse(service.start(plan.id()));
        live.put(guest, original(entity, Priority.WORK));
        assertTrue(service.start(plan.id()));
        assertEquals(live.get(guest), member(plan, guest).original());
        assertNull(member(plan, other).original());
        assertEquals(Participation.NONE, member(plan, other).participation());
        live.put(guest, original(entity, Priority.PLAYER));
        assertTrue(service.activeMember(plan.id(), guest).isEmpty());
        service.reconcile();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertEquals(End.PLAYER_PRIORITY, member(plan, guest).release());
        assertEquals(End.GROUP_TOO_SMALL, member(plan, organizer).release());
    }

    @Test public void messageBoundProposalSurvivesReplayWithoutStartingWithOnlyTheOrganizer() throws IOException {
        var store = new GroupChatStore(root);
        var owner = new GroupChat.Member(Actor.player(organizer.owner()), "Owner", null);
        var host = new GroupChat.Member(Actor.maid(UUID.fromString(organizer.maidId())), "Host", organizer.owner());
        var guestOwner = new GroupChat.Member(Actor.player(guest.owner()), "Guest owner", null);
        var visitor = new GroupChat.Member(Actor.maid(UUID.fromString(guest.maidId())), "Guest", guest.owner());
        var group = store.create(owner, UUID.randomUUID(), "Outings", List.of(host.actor(), guestOwner.actor()),
                actor -> actor.equals(host.actor()) ? host : guestOwner).group();
        store.addMaids(guest.owner(), group.id(), List.of(visitor.actor()), actor -> visitor);
        UUID turn = UUID.randomUUID();
        String invitation = "Would anyone like a picnic?";
        var saved = store.send(group.id(), host.actor(), host.owner(), turn, invitation).message();
        UUID id = GroupPicnic.proposalId(group.id(), saved.sequence());
        var plan = new Plan(id, Source.SIMULATED, group.id(), organizer, List.of(organizer, guest),
                DESTINATION, 110, 130);
        assertTrue(service.propose(plan));
        assertTrue(service.consent(id, organizer, Consent.ACCEPTED));
        assertTrue(service.consent(id, guest, Consent.DECLINED));

        reload();
        var replay = new GroupChatStore(root).send(group.id(), host.actor(), host.owner(), turn, invitation);
        assertFalse(replay.appended());
        assertEquals(saved, replay.message());
        assertEquals(id, GroupPicnic.proposalId(group.id(), replay.message().sequence()));
        assertNotEquals(id, GroupPicnic.proposalId(group.id(), saved.sequence() + 1));
        assertNotEquals(id, GroupPicnic.proposalId(UUID.randomUUID(), saved.sequence()));
        assertTrue(service.propose(plan));
        assertEquals(1, service.inProgress().size());
        now = plan.startsAt();
        assertFalse(service.start(id));
        assertEquals(Consent.DECLINED, member(plan, guest).consent());
        assertEquals(Phase.PLANNED, activity(plan).phase());
        assertEquals(Participation.NONE, member(plan, organizer).participation());
    }

    @Test public void ownerRecallSurvivesDelayedConsentAndIsScopedToTheOwner() throws IOException {
        var plan = plan(Source.SIMULATED);
        assertTrue(service.propose(plan));
        assertFalse(service.recall(plan.id(), organizer.owner(), guest));
        assertTrue(service.recall(plan.id(), guest.owner(), guest));
        reload();
        assertTrue(service.recall(plan.id(), guest.owner(), guest));
        assertEquals(Consent.WITHDRAWN, member(plan, guest).consent());
        assertFalse(service.consent(plan.id(), guest, Consent.ACCEPTED));
        assertFalse(service.cancel(plan.id(), guest.owner()));
        assertTrue(service.cancel(plan.id(), organizer.owner()));
        assertEquals(Phase.CANCELLED, activity(plan).phase());
    }

    @Test public void activeAndReturningStateRecoverWithoutResnapshotOrDoubleBooking() throws IOException {
        var plan = startActivity();
        var started = activity(plan);
        reload();
        service.reconcile();
        assertEquals(started, activity(plan));
        assertTrue(service.propose(plan));
        assertTrue(service.start(plan.id()));
        var conflicting = new Plan(plan.id(), plan.source(), plan.groupId(), organizer, plan.invitees(), HOME,
                plan.startsAt(), plan.endsAt());
        assertFalse(service.propose(conflicting));
        var simultaneous = plan(Source.SIMULATED);
        acceptPair(simultaneous);
        assertFalse(service.start(simultaneous.id()));

        assertTrue(service.recall(plan.id(), guest.owner(), guest));
        assertTrue(service.recall(plan.id(), guest.owner(), guest));
        assertEquals(End.RECALLED, activity(plan).end());
        var returning = activity(plan);
        reload();
        service.reconcile();
        assertEquals(returning, activity(plan));
        assertFalse(service.start(simultaneous.id()));
        assertTrue(service.acknowledgeReturn(plan.id(), guest, Participation.RESTORED));
        assertTrue(service.acknowledgeReturn(plan.id(), guest, Participation.RESTORED));
        assertFalse(service.acknowledgeReturn(plan.id(), guest, Participation.RELEASED));
        assertTrue(service.acknowledgeReturn(plan.id(), organizer, Participation.RESTORED));
        reload();
        assertEquals(Phase.CANCELLED, activity(plan).phase());
        assertFalse(service.start(plan.id()));
        assertTrue(service.start(simultaneous.id()));
    }

    @Test public void scheduleEndsAfterReloadAndUnavailableMembersKeepTheirOriginal() throws IOException {
        var plan = startActivity();
        var original = live.remove(guest);
        reload();
        service.reconcile();
        assertEquals(Phase.ACTIVE, activity(plan).phase());
        assertTrue(service.activeMember(plan.id(), guest).isEmpty());
        now = plan.endsAt();
        service.reconcile();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertEquals(original, member(plan, guest).original());
        assertTrue(service.acknowledgeReturn(plan.id(), organizer, Participation.RESTORED));
        assertEquals(Phase.RETURNING, activity(plan).phase());
        live.put(guest, original);
        assertTrue(service.acknowledgeReturn(plan.id(), guest, Participation.RESTORED));
        assertEquals(Phase.FINISHED, activity(plan).phase());
        assertTrue(service.inProgress().isEmpty());
    }

    @Test public void revokingFreeWorldEndsExistingParticipation() throws IOException {
        var plan = startActivity();
        policy.setWorld(policy.world().withFreeWorld(false));
        reload();
        assertTrue(service.activeMember(plan.id(), organizer).isEmpty());
        service.reconcile();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertEquals(End.PERMISSION_REVOKED, member(plan, organizer).release());
        assertEquals(End.PERMISSION_REVOKED, member(plan, guest).release());
    }

    @Test public void actualCoPresenceAndSettlementReceiptsSurviveReload() throws IOException {
        var plan = startActivity();
        var id = plan.id();
        assertFalse(service.recordGathering(id, Map.of(organizer, DESTINATION, guest, HOME)));
        assertFalse(service.recordGathering(id, Map.of(guest, DESTINATION, other, DESTINATION)));
        assertNull(service.gathering(id));
        var present = Map.of(organizer, DESTINATION, guest, DESTINATION);
        assertTrue(service.recordGathering(id, present));
        var gathering = service.gathering(id);
        assertEquals(List.of(organizer, guest), gathering.attendees());
        assertEquals(List.of(now, now), gathering.present().stream().map(GroupActivityService.Attendance::at).toList());
        reload();
        assertEquals(gathering, service.gathering(id));
        assertFalse(service.recordGathering(id, present));
        assertTrue(service.pendingSettlements().isEmpty());

        now = plan.endsAt();
        service.reconcile();
        assertFalse(service.acknowledgeReturn(id, organizer, Participation.RESTORED, DESTINATION));
        assertTrue(service.acknowledgeReturn(id, organizer, Participation.RESTORED, HOME));
        reload();
        assertEquals(new GroupActivity.Return(HOME, now), member(plan, organizer).returned());
        assertTrue(service.pendingSettlements().isEmpty());
        assertTrue(service.acknowledgeReturn(id, guest, Participation.RESTORED, HOME));
        assertEquals(List.of(id), service.pendingSettlements());
        service.acknowledgeDelivery(id, GroupActivityService.Delivery.GROUP, organizer);
        service.acknowledgeDelivery(id, GroupActivityService.Delivery.SPACE, organizer);
        service.acknowledgeDelivery(id, GroupActivityService.Delivery.ARCHIVE, organizer);

        reload();
        assertEquals(List.of(id), service.pendingSettlements());
        assertEquals(1, service.gathering(id).archived().size());
        service.acknowledgeDelivery(id, GroupActivityService.Delivery.ARCHIVE, organizer);
        service.acknowledgeDelivery(id, GroupActivityService.Delivery.ARCHIVE, guest);
        reload();
        assertTrue(service.pendingSettlements().isEmpty());
        assertEquals(2, service.gathering(id).archived().size());
    }

    @Test public void cancelWithoutCoPresenceReturnsButDoesNotSettle() throws IOException {
        var plan = startActivity();
        assertTrue(service.cancel(plan.id(), organizer.owner()));
        reload();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertTrue(service.acknowledgeReturn(plan.id(), organizer, Participation.RESTORED, HOME));
        assertTrue(service.acknowledgeReturn(plan.id(), guest, Participation.RELEASED, DESTINATION));
        reload();
        assertEquals(End.CANCELLED_BY_OWNER, activity(plan).end());
        assertEquals(DESTINATION, member(plan, guest).returned().position());
        assertTrue(service.pendingSettlements().isEmpty());
    }

    @Test public void versionOneActivityResumesWithoutInventingAttendance() throws IOException {
        var plan = startActivity();
        Path journal = root.resolve("huhutalk_social/group_activities.json");
        var old = JsonParser.parseString(Files.readString(journal)).getAsJsonObject();
        old.addProperty("schema", 1);
        old.remove("gatherings");
        Files.writeString(journal, old.toString());
        reload();
        assertEquals(Phase.ACTIVE, activity(plan).phase());
        assertNull(service.gathering(plan.id()));
        assertTrue(service.recall(plan.id(), guest.owner(), guest));
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertTrue(service.pendingSettlements().isEmpty());
    }

    private Plan startActivity() throws IOException {
        var plan = plan(Source.SIMULATED);
        acceptPair(plan);
        now = plan.startsAt();
        assertTrue(service.start(plan.id()));
        return plan;
    }

    @Test public void miningBudgetAndPhysicalReceiptsSurviveReloadWithoutStartingAgain() throws IOException {
        var plan = plan(Source.REAL_AGENT);
        assertTrue(service.proposeMining(plan, 2, 3));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertFalse(service.start(plan.id()));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
        now = plan.startsAt();
        assertTrue(service.start(plan.id()));
        assertEquals(now, activity(plan).mining().startedAt());
        assertFalse(service.debitMiningCall(plan.id(), guest));
        assertTrue(service.debitMiningCall(plan.id(), organizer));
        assertTrue(service.debitMiningCall(plan.id(), organizer));
        assertFalse(service.debitMiningCall(plan.id(), organizer));
        service.recordMining(plan.id(), Map.of(organizer.maidId(), 2), Map.of(organizer.maidId(), List.of(HOME.position())));
        assertFalse(service.recordGathering(plan.id(), Map.of(organizer, DESTINATION, guest, DESTINATION)));

        reload();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertEquals(End.SERVER_RELOADED, activity(plan).end());
        assertEquals(2, activity(plan).mining().used());
        assertEquals(Map.of(organizer.maidId(), 2), activity(plan).mining().rawIron());
        assertEquals(HOME, member(plan, organizer).original().position());
        assertFalse(service.start(plan.id()));
        assertFalse(service.debitMiningCall(plan.id(), organizer));
        assertTrue(service.acknowledgeReturn(plan.id(), organizer, Participation.RESTORED, HOME));
        assertTrue(service.acknowledgeReturn(plan.id(), guest, Participation.RESTORED, HOME));
        assertEquals(Phase.CANCELLED, activity(plan).phase());
    }

    @Test public void diamondGroupTextRecognizesTheTwoRequests() {
        assertTrue(GroupMining.isDiamondRequest("等找到第一颗钻石就带回来"));
        assertTrue(GroupMining.isDiamondRequest(" 一起去找一颗钻石，找到后带回来。 "));
        assertFalse(GroupMining.isDiamondRequest("上次说等找到第一颗钻石就带回来"));
        assertFalse(GroupMining.isDiamondRequest("一起去找一颗钻石，然后丢掉"));
    }

    @Test public void trackedMiningDebitsOnlyActiveOrganizerAtWorldStart() throws IOException {
        var plan = plan(Source.REAL_AGENT);
        assertTrue(service.proposeMining(plan, 1, 3));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
        now = plan.startsAt();
        long wall = 86_400_000;
        String trigger = plan.id() + "/iron/1";
        var wrong = policy.reserveMining(guest, trigger, wall).request();
        assertFalse(service.beginMiningCall(plan.id(), guest, policy, wrong, wall, "provider", "model"));
        policy.releaseMining(wrong);
        policy.releaseMining(wrong);
        assertEquals(0, policy.usedToday(wall));
        assertEquals(0, activity(plan).mining().used());

        assertTrue(service.start(plan.id()));
        assertTrue(service.canDebitMiningCall(plan.id(), organizer));
        assertFalse(service.canDebitMiningCall(plan.id(), guest));
        policy.setWorld(policy.world().withDailyLimit(1));
        var held = policy.reserveMining(organizer, trigger, wall).request();
        assertEquals(0, activity(plan).mining().used());
        assertTrue(service.beginMiningCall(plan.id(), organizer, policy, held, wall, "provider", "model"));
        assertFalse(service.beginMiningCall(plan.id(), organizer, policy, held, wall, "provider", "model"));
        assertFalse(service.canDebitMiningCall(plan.id(), organizer));
        assertEquals(1, activity(plan).mining().used());
        assertEquals(1, policy.usedToday(wall));
    }

    @Test public void zeroMiningBudgetStartsNormallyAndRejectsLeaderDebit() throws IOException {
        var plan = new Plan(UUID.randomUUID(), Source.REAL_AGENT, UUID.randomUUID(), organizer,
                List.of(organizer, guest), HOME, 110, 200);
        assertTrue(service.proposeMining(plan, 0, 1));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
        now = plan.startsAt();
        assertTrue(service.start(plan.id()));
        assertFalse(service.debitMiningCall(plan.id(), organizer));
        assertEquals(0, activity(plan).mining().reserved());
        assertEquals(0, activity(plan).mining().used());
    }

    @Test public void diamondWorkKeepsAssignmentBudgetPartialHandoffAndTrailOnReload() throws IOException {
        var worker = new Scope(organizer.owner(), guest.maidId());
        live.put(worker, live.get(guest));
        grant(worker, false);
        var plan = new Plan(UUID.randomUUID(), Source.REAL_AGENT, UUID.randomUUID(), organizer,
                List.of(organizer, worker), HOME, 110, 110 + GroupMining.DIAMOND_DURATION);
        assertFalse(service.proposeDiamond(new Plan(UUID.randomUUID(), Source.REAL_AGENT, plan.groupId(), organizer,
                List.of(organizer, guest), HOME, 110, plan.endsAt())));
        assertTrue(service.proposeDiamond(plan));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), worker, Consent.ACCEPTED));
        now = plan.startsAt();
        assertTrue(service.start(plan.id()));
        assertFalse(service.debitMiningCall(plan.id(), worker));
        for (int i = 0; i < 12; i++) assertTrue(service.debitMiningCall(plan.id(), organizer));
        assertFalse(service.debitMiningCall(plan.id(), organizer));

        service.finishMining(plan.id(), End.MINING_COMPLETE);
        assertEquals(Phase.ACTIVE, activity(plan).phase());
        service.recordDiamond(plan.id(), new GroupActivity.Diamond(GroupActivity.DiamondStage.ASSIGNED, 0, 0, null, "assigned", ""));
        for (int produced = 1; produced <= 3; produced++) {
            var stage = produced < 3 ? GroupActivity.DiamondStage.ASSIGNED : GroupActivity.DiamondStage.HANDOFF;
            service.recordDiamond(plan.id(), new GroupActivity.Diamond(stage, produced, 0, null, "smelted", ""));
        }
        var handoff = new GroupActivity.Diamond(GroupActivity.DiamondStage.HANDOFF, 3, 2, null, "iron_handoff", "");
        service.recordDiamond(plan.id(), handoff);
        var trail = List.of(HOME.position(), new Block(2, 62, 0));
        service.recordMining(plan.id(), Map.of(), Map.of(worker.maidId(), trail));

        reload();
        assertEquals(Phase.RETURNING, activity(plan).phase());
        assertEquals(handoff.failed("server_reloaded"), activity(plan).mining().diamond());
        assertEquals(12, activity(plan).mining().used());
        assertEquals(trail, activity(plan).mining().trails().get(worker.maidId()));
        assertEquals(List.of(organizer, worker), activity(plan).plan().invitees());
    }

    @Test public void terminatedDiamondCommissionDoesNotReserveTheNextCommissionsBudget() throws IOException {
        var worker = new Scope(organizer.owner(), guest.maidId());
        live.put(worker, live.get(guest));
        grant(worker, false);
        var group = UUID.randomUUID();
        var old = new Plan(UUID.randomUUID(), Source.REAL_AGENT, group, organizer,
                List.of(organizer, worker), HOME, 110, 210);
        var next = new Plan(UUID.randomUUID(), Source.REAL_AGENT, group, organizer,
                old.invitees(), HOME, 120, 220);
        assertTrue(service.proposeDiamond(old));
        assertFalse(service.proposeDiamond(next));
        service.recordDiamond(old.id(), activity(old).mining().diamond().failed("departure_admission_failed"));
        service.finishMining(old.id(), End.MINING_STOPPED);
        reload();
        assertEquals("departure_admission_failed", activity(old).mining().diamond().failure());
        assertTrue(service.proposeDiamond(next));
        assertEquals(12, activity(next).mining().reserved());
        assertEquals(0, activity(next).mining().used());
    }

    private void acceptPair(Plan plan) throws IOException {
        assertTrue(service.propose(plan));
        assertTrue(service.consent(plan.id(), organizer, Consent.ACCEPTED));
        assertTrue(service.consent(plan.id(), guest, Consent.ACCEPTED));
    }

    private GroupActivity activity(Plan plan) {
        return service.find(plan.id()).orElseThrow();
    }

    private Member member(Plan plan, Scope scope) {
        return activity(plan).members().stream().filter(member -> member.scope().equals(scope)).findFirst().orElseThrow();
    }

    private Plan plan(Source source) {
        return new Plan(UUID.randomUUID(), source, UUID.randomUUID(), organizer, List.of(organizer, guest, other),
                DESTINATION, 110, 130);
    }

    private void grant(Scope scope, boolean pauseWork) throws IOException {
        policy.setMaidRestrictions(scope, policy.maidRestrictions(scope)
                .withActivityPermissions(new ActivityPermissions(true, pauseWork)));
    }

    private void reload() throws IOException {
        policy = new SocialPolicyStore(root);
        service = new GroupActivityService(root, policy, () -> now, scope -> Optional.ofNullable(live.get(scope)));
    }

    private static Original original(UUID entity, Priority priority) {
        return new Original(entity, HOME, "touhou_little_maid:farm", "minecraft:work", true, false, false,
                HOME.position(), 8, HOME.position(), null, null, priority);
    }
}
