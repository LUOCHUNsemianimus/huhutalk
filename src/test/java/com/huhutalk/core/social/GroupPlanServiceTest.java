package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import com.huhutalk.network.GroupPlanPayloads.*;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.List;
import java.util.UUID;
import java.io.IOException;
import static org.junit.Assert.*;

public class GroupPlanServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final UUID id = UUID.randomUUID(), owner = UUID.randomUUID(), token = UUID.randomUUID();
    private final Member creator = new Member(Actor.player(owner), "a", null);
    private final Group group = new Group(id, "test", List.of(creator,
            new Member(Actor.maid(UUID.randomUUID()), "b", owner)));

    private GroupPlanService.Guard guard(Group members, boolean admin, boolean payer, boolean paused, long version) {
        return new GroupPlanService.Guard(members, new Scheduling(false,1,2), timing(), false,
                new LimitKey(owner,version,2,3,50,paused), admin,payer,Funding.SELF,TextState.READY,null);
    }
    private AutonomySnapshot timing() {
        return new AutonomySnapshot(new AutonomyProfile(75,false,0), AutonomySource.LEGACY_WORLD,false);
    }
    private Request request(boolean schedule, boolean limit) {
        return new Request(UUID.randomUUID(), id, token, Plan.ACTIVE, schedule, limit);
    }
    @Test public void creatorAndPayerAreIndependent() {
        var creatorOnly = guard(group,true,false,false,1);
        var payerOnly = guard(group,false,true,false,1);
        assertTrue(creatorOnly.permits(request(true,false)));
        assertFalse(creatorOnly.permits(request(true,true)));
        assertTrue(payerOnly.permits(request(false,true)));
        assertFalse(payerOnly.permits(request(true,true)));
        assertFalse(guard(group,true,true,true,1).permits(request(false,true)));
        assertFalse(guard(new Group(id,"test",List.of(creator)),true,true,false,1).permits(request(true,true)));
    }
    @Test public void staleReceiptsAndCustomAreRejected() {
        var before = guard(group,true,true,false,1);
        var ticket = new GroupPlanService.Ticket(token,100,before);
        var both = request(true,true);
        assertTrue(ticket.valid(both,before,10));
        assertFalse(ticket.valid(both,before,100));
        assertFalse(ticket.valid(both,guard(group,true,true,false,2),10));
        assertFalse(ticket.valid(both,guard(group,false,true,false,1),10));
        var changed = new Group(id,"test",List.of(creator,group.members().get(group.members().size() - 1),
                new Member(Actor.player(UUID.randomUUID()),"c",null)));
        assertFalse(ticket.valid(both,guard(changed,true,true,false,1),10));
        assertFalse(ticket.valid(new Request(both.id(),id,UUID.randomUUID(),Plan.ACTIVE,true,true),before,10));
        assertFalse(before.permits(new Request(both.id(),id,token,Plan.CUSTOM,true,true)));
    }
    @Test public void failedLimitRestoresBothSettings() throws Exception {
        var root = temp.newFolder().toPath();
        var before = GroupChatSchedulingSettings.load(root,true);
        var timing = before.autonomySnapshot(id);
        var schedule = before.forGroup(id);
        for (boolean fail : new boolean[]{true,false}) {
            try {
                GroupChatSchedulingSettings.applyPlan(root,id,schedule,timing,false,120,()-> {
                    if (fail) throw new IOException();
                    return false;
                });
                fail("must reject");
            } catch (IOException | IllegalStateException expected) {
                assertEquals(before,GroupChatSchedulingSettings.load(root,false));
            }
        }
        GroupChatSchedulingSettings.applyPlan(root,id,schedule,timing,false,120,()->true);
        var after = GroupChatSchedulingSettings.load(root,false);
        assertTrue(after.forGroup(id).opening());
        assertEquals(schedule.playerRounds(),after.forGroup(id).playerRounds());
        assertEquals(schedule.autonomousRounds(),after.forGroup(id).autonomousRounds());
        assertEquals(120,after.autonomySnapshot(id).profile().openingIdleSeconds());
        assertEquals(timing.profile().greeting(),after.autonomySnapshot(id).profile().greeting());
        assertEquals(Plan.CUSTOM, Plan.match(true,120,20,true));
        assertEquals(Plan.DAILY,Plan.match(true,120,50,true));
        assertEquals(Plan.SAVE,Plan.match(false,120,20,true));
    }

    @Test public void moreCallsOrMoreRoomNeedExplicitConfirmation() {
        var live = new Values(true,120,50);
        assertTrue(new Values(true,30,50).riskComparedTo(live));
        assertTrue(new Values(true,120,51).riskComparedTo(live));
        assertTrue(new Values(false,120,-1).riskComparedTo(live));
        assertTrue(live.riskComparedTo(new Values(false,120,100)));
        assertFalse(new Values(false,30,20).riskComparedTo(live));
        assertFalse(new Values(true,120,50).riskComparedTo(new Values(true,30,-1)));
    }

    @Test public void customRequestsCannotBorrowPermission() {
        var schedule = guard(group,true,false,false,1);
        var both = new Request(UUID.randomUUID(),id,token,Plan.CUSTOM,true,true);
        var custom = new Values(true,91,23);
        assertFalse(schedule.permits(both,custom));
        assertFalse(guard(group,true,true,true,1).permits(both,custom));
        assertFalse(guard(group,true,true,false,1).permits(both,new Values(true,0,1)));
        assertFalse(guard(group,true,true,false,1).permits(both,new Values(true,1,-2)));
        assertFalse(schedule.permits(request(true,false),custom));
        assertTrue(guard(group,true,true,false,1).permits(both,custom));
        var active = new Values(false,25,7);
        assertEquals(new Values(true,91,7),custom.masked(true,false).restore(active,true,true));
        assertEquals(new Values(false,25,23),custom.masked(false,true).restore(active,true,true));
    }

    @Test public void customValuesPersistPerPlayerGroupAndWorldAndRollbackWithTiming() throws Exception {
        var root = temp.newFolder().toPath();
        var initial = GroupChatSchedulingSettings.load(root,true);
        var custom = new Values(false,93,17);
        GroupChatSchedulingSettings.applyPlan(root,id,initial.forGroup(id),initial.autonomySnapshot(id),
                false,true,custom,owner,custom,()->true);
        assertEquals(custom,GroupChatSchedulingSettings.remembered(root,id,owner));
        assertNull(GroupChatSchedulingSettings.remembered(root,id,UUID.randomUUID()));
        assertNull(GroupChatSchedulingSettings.remembered(root,UUID.randomUUID(),owner));
        assertNull(GroupChatSchedulingSettings.remembered(temp.newFolder().toPath(),id,owner));
        var saved = GroupChatSchedulingSettings.load(root,false);
        assertEquals(93,saved.autonomySnapshot(id).profile().openingIdleSeconds());
        assertFalse(saved.forGroup(id).opening());
        var next = new Values(true,9,150);
        try {
            GroupChatSchedulingSettings.applyPlan(root,id,saved.forGroup(id),saved.autonomySnapshot(id),
                    false,true,next,owner,next,()->false);
            fail("failed payment must reject");
        } catch (IllegalStateException expected) {
            assertEquals(custom,GroupChatSchedulingSettings.remembered(root,id,owner));
            assertEquals(saved,GroupChatSchedulingSettings.load(root,false));
        }
        GroupChatSchedulingSettings.applyPlan(root,id,saved.forGroup(id),saved.autonomySnapshot(id),
                false,true,next,owner,null,()->true);
        assertEquals(custom,GroupChatSchedulingSettings.remembered(root,id,owner));
    }

    @Test public void onlyPrivateSoleOwnerCanInitializeUntouchedScope() throws Exception {
        var root = temp.newFolder().toPath();
        var local = com.huhutalk.common.chat.WorldBudgetPreset.Access.LOCAL;
        var empty = GroupChatSchedulingSettings.ordinaryScope(root,id);
        assertTrue(GroupPlanService.canInitialize(empty,local,true,true));
        assertFalse(GroupPlanService.canInitialize(empty,local,false,true));
        assertFalse(GroupPlanService.canInitialize(empty,local,true,false));
        assertFalse(GroupPlanService.canInitialize(empty,com.huhutalk.common.chat.WorldBudgetPreset.Access.ADMIN,true,true));
        for (var mode : OrdinaryMode.values()) {
            var configured = new GroupChatSchedulingSettings.OrdinaryScope(1,mode,List.of());
            assertFalse(GroupPlanService.canInitialize(configured,local,true,true));
        }
    }

    @Test public void smartScopeCommitsAndRollsBackWithActivePlan() throws Exception {
        var root = temp.newFolder().toPath();
        var before = GroupChatSchedulingSettings.load(root,true);
        var pace = com.huhutalk.common.chat.PaceProfile.ACTIVE;
        var values = new Values(true,pace.quiet,100);
        for (boolean commit : new boolean[]{false,true}) {
            try {
                GroupChatSchedulingSettings.applyPlan(root,id,before.forGroup(id),before.autonomySnapshot(id),
                        false,true,values,owner,null,()->commit,pace,true);
                assertTrue(commit);
            } catch (IllegalStateException ex) { assertFalse(commit); }
            assertEquals(commit ? OrdinaryMode.SMART : null,
                    GroupChatSchedulingSettings.ordinaryScope(root,id).mode());
            assertEquals(commit ? pace : null,GroupChatSchedulingSettings.pace(root,id));
        }
        var now = GroupChatSchedulingSettings.load(root,false);
        GroupChatSchedulingSettings.updateOrdinaryScope(root,id,1,OrdinaryMode.ALL,List.of());
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.applyPlan(root,id,
                now.forGroup(id),now.autonomySnapshot(id),false,true,values,owner,null,()->true,pace,true));
        assertEquals(OrdinaryMode.ALL, GroupChatSchedulingSettings.ordinaryScope(root,id).mode());
    }
}
