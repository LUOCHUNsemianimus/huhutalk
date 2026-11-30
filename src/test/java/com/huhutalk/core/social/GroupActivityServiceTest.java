package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.social.GroupActivity.Block;
import com.huhutalk.core.social.GroupActivity.Consent;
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
