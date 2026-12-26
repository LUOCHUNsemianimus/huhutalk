package com.huhutalk.core.social;

import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.core.social.SocialPolicyStore.*;
import com.huhutalk.core.social.GroupDialogueScheduler.*;
import java.lang.ref.WeakReference;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class InteractionReplay40Test {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static List<Integer> replay(PaceProfile profile, int minutes, int interruptAt) {
        long[] now = {0};
        var room = new RoomState(false,false,false,false);
        var scheduler = new GroupDialogueScheduler(new GroupDialogueScheduler.Scope(UUID.randomUUID(),Optional.empty()), () -> now[0], 0);
        var clock = GroupPacePolicy.Progress.fresh(1);
        var times = new ArrayList<Integer>();
        long sequence = 0;
        for (int second=0;second<=14400;second++) {
            now[0]=second*1_000_000_000L;
            if (second==interruptAt) sequence++;
            if (second!=0) clock=clock.advance(1,1);
            if (!scheduler.openingDue(sequence,profile.quiet*1_000_000_000L,room)) continue;
            var hint=clock.select(profile,List.of(),second*1000L,false,false,false,minutes);
            if (hint==null) continue;
            var slot=clock.slot(profile);
            var decision=clock.debit(slot,hint,true,false,false,minutes);
            assertNotNull(decision);
            clock=decision.debit(slot,null,false,true,false,minutes);
            assertNotNull(clock);
            times.add(second);
            sequence++;
        }
        System.out.printf("profile=%s interval=%d interrupt=%d count=%d debits=%d times=%s%n",
                profile,minutes,interruptAt,times.size(),clock.total(),times);
        assertEquals(times.size()*2,clock.total());
        return times;
    }

    @Test public void compareAllProfilesAndSharedFloor() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        for (var profile:PaceProfile.values()) {
            var mode = Rhythm.valueOf(profile.name());
            assertFalse(replay(profile,0,-1).isEmpty());
            assertTrue(store.setUnifiedRhythm(mode));
            int gap=GroupRhythm.effective(GroupRhythm.preset(mode),store.controls(),store.world().activity());
            assertEquals(240/gap,replay(profile,gap,-1).size());
        }
        assertEquals(5,replay(PaceProfile.DAILY,45,-1).size());
        assertEquals(920,(int)replay(PaceProfile.ACTIVE,15,890).get(0));
        assertTrue(store.setUnifiedRhythm(Rhythm.SAVE));
        var slow=GroupRhythm.preset(Rhythm.SAVE);
        var fast=GroupRhythm.preset(Rhythm.ACTIVE);
        assertEquals(4,replay(PaceProfile.ACTIVE,GroupRhythm.effective(fast,store.controls(),store.world().activity()),-1).size());
        assertTrue(store.raiseGroupRhythm(15,Rhythm.ACTIVE));
        assertEquals(16,replay(PaceProfile.ACTIVE,GroupRhythm.effective(fast,store.controls(),store.world().activity()),-1).size());
        assertEquals(4,replay(PaceProfile.SAVE,GroupRhythm.effective(slow,store.controls(),store.world().activity()),-1).size());
    }

    @Test public void managerOnlyAndSameConnection() throws Exception {
        for (var access: Access.values()) {
            assertEquals(access!=Access.VIEW,GroupPlanService.mayRaise(access,true,false,false,60,15));
            assertFalse(GroupPlanService.mayRaise(access,true,true,false,60,15));
            assertFalse(GroupPlanService.mayRaise(access,true,false,true,60,15));
            assertFalse(GroupPlanService.mayRaise(access,false,false,false,60,15));
            assertFalse(GroupPlanService.mayRaise(access,true,false,false,15,30));
        }
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        assertFalse(GroupPlanService.mayRaise(Access.ADMIN,true,false,false,60,4));
        assertTrue(GroupPlanService.mayRaise(Access.ADMIN,true,false,false,60,5));
        assertTrue(GroupPlanService.mayRaise(Access.LOCAL,true,false,false,241,240));
        assertFalse(GroupPlanService.mayRaise(Access.LOCAL,true,false,false,242,241));
        Object connection = new Object();
        var ref = new WeakReference<>(connection);
        var scope=new GroupChatSchedulingSettings.OrdinaryScope(0,null,List.of());
        var g=new GroupPlanService.RhythmGuard(ref,null,null,scope,store.world(),store.controls(),1);
        assertTrue(g.matches(g));
        assertFalse(g.matches(new GroupPlanService.RhythmGuard(new WeakReference<>(new Object()),null,null,scope,store.world(),store.controls(),1)));
        assertFalse(g.matches(new GroupPlanService.RhythmGuard(ref,null,null,scope,store.world(),store.controls(),2)));
        store.setIntervals(50,60,70);
        assertFalse(g.matches(new GroupPlanService.RhythmGuard(ref,null,null,scope,store.world(),store.controls(),1)));
        java.lang.ref.Reference.reachabilityFence(connection);
    }
}
