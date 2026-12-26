package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.*;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldBudgetPreset.*;
import com.huhutalk.network.GroupPlanPayloads.Values;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.util.*;
import java.nio.file.Files;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupPacePolicy.*;
import static com.huhutalk.common.chat.PaceProfile.*;

public class GroupPaceTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();

    @Test public void fourHoursQuietAndFlexibleContinuation() {
        for (var p:values()) {
            var clock=Progress.fresh(5);
            int sessions=0;
            for (int second=1;second<=14400;second++) {
                clock=clock.advance(5,1);
                var slot=clock.slot(p);
                if (!clock.due(p)) continue;
                var hint=clock.select(p,List.of(),0,false,false);
                if (hint==null) continue;
                clock=clock.debit(slot,hint,true,false);
                clock=clock.debit(slot,null,false,true);
                sessions++;
                for (int i=2;i<p.replies*2;i++) clock=clock.debit(slot,null,false,false);
            }
            assertEquals(p.events,sessions);
            assertEquals(p.events*p.replies*2,clock.total());
            assertFalse(clock.advance(5,100).due(p));
            assertFalse(clock.advance(6,5).due(p));
            assertEquals(0,clock.advance(6,0).total());
        }
    }

    @Test public void headroomAcrossWindowsAndDays() throws Exception {
        var clock=Progress.fresh(5).advance(5,ACTIVE.window()-1);
        var slot=clock.slot(ACTIVE);
        clock=clock.debit(slot,new Hint(Topic.PUBLIC_TALK,1),true,false);
        assertNotNull(clock.advance(5,12).debit(slot,null,false,true));
        assertNull(clock.advance(6,12).debit(slot,null,false,true));
        var longChat=clock.advance(5,200);
        assertFalse(longChat.onPace(ACTIVE,4));
        assertTrue(longChat.advance(5,3000).onPace(ACTIVE,4));
        assertEquals(30,target(40));
        assertTrue(canJudge(29,40,true));
        assertFalse(canJudge(30,40,true));
        assertTrue(canJudge(38,40,false));
        assertFalse(canJudge(39,40,false));
        assertFalse(canJudge(0,1,true));
        var policy=new SocialPolicyStore(temp.newFolder().toPath());
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.DAILY,2));
        var root=UUID.randomUUID();
        long now=System.currentTimeMillis();
        assertTrue(policy.canJudge(now,true));
        policy.holdReply(root,now);
        assertFalse(policy.canJudge(now,false));
        assertEquals(0,policy.usedToday(now));
        policy.releaseReply(root);
        assertTrue(policy.canJudge(now,true));
        policy.holdReply(root,now);
        assertTrue(policy.canJudge(now+91000,true));
    }

    @Test public void environmentUsesWorldClock() {
        assertEquals("MORNING",GroupChatEnvironment.daypart(24000));
        assertEquals("AFTERNOON",GroupChatEnvironment.daypart(6000));
        assertEquals("EVENING",GroupChatEnvironment.daypart(13000));
        assertEquals("NIGHT",GroupChatEnvironment.daypart(18000));
        assertEquals("DAWN",GroupChatEnvironment.daypart(-1));
        assertNull(GroupChatEnvironment.read(null,null));
    }

    @Test public void restartLogoutNoCatchupAndUtc() throws Exception {
        var path=temp.newFolder().toPath();
        var store=new GroupPaceStore(path);
        var id=UUID.randomUUID();
        store.advance(id,4,0,true);
        for (int i=1;i<=40;i++) store.advance(id,4,i*1200,true);
        var value=store.advance(id,4,48020,true);
        var slot=value.slot(SAVE);
        assertTrue(store.charge(id,4,slot,new Hint(Topic.PUBLIC_TALK,12),true,false));
        assertTrue(store.charge(id,4,slot,null,false,true));
        var restart=new GroupPaceStore(path);
        var saved=restart.advance(id,4,300,false);
        assertEquals(2401,saved.online());
        assertEquals(2,saved.total());
        assertEquals(12,saved.seen());
        assertEquals(saved,restart.advance(id,4,240000,true));
        assertFalse(saved.due(DAILY));
        assertFalse(restart.charge(id,5,slot,null,false,false));
        assertEquals(0,restart.advance(id,5,240020,true).online());
        assertEquals(0,restart.advance(id,3,240040,true).total());
    }

    @Test public void noPrivateOrStaleTopicNoDuplicate() {
        var t=Progress.fresh(3).advance(3,700);
        long now=2000000;
        var player=Actor.player(UUID.randomUUID());
        var valid=new Message(4,player,"hello",now-300000);
        var skipped=List.of(new Message(5,Actor.maid(UUID.randomUUID()),"reply",now),
                new Message(6,player,"old",now-910000),new Message(7,player,"future",now+1));
        assertNull(t.select(SAVE,skipped,now,false,false));
        var pick=t.select(SAVE,List.of(valid),now,true,false);
        assertEquals(new Hint(Topic.PUBLIC_TALK,4),pick);
        t=t.debit(t.slot(SAVE),pick,true,false).advance(3,800);
        assertNull(t.select(SAVE,List.of(valid),now,false,false));
        var work=t.select(SAVE,List.of(),now,true,false);
        assertEquals(Topic.WORKING,work.kind());
        t=t.debit(t.slot(SAVE),work,true,false).advance(3,800);
        assertNull(t.select(SAVE,List.of(),now,true,false));
    }

    @Test public void manualAndLegacyStayUnpacedAndFailedCommitRestores() throws Exception {
        var root=temp.newFolder().toPath();
        var id=UUID.randomUUID();
        var owner=UUID.randomUUID();
        var settings=GroupChatSchedulingSettings.load(root,false);
        assertNull(GroupChatSchedulingSettings.pace(root,id));
        var v=new Values(true,300,20);
        assertThrows(IllegalStateException.class,()->GroupChatSchedulingSettings.applyPlan(root,id,
            settings.forGroup(id),settings.autonomySnapshot(id),false,true,v,owner,null,()->false,SAVE));
        assertNull(GroupChatSchedulingSettings.pace(root,id));
        GroupChatSchedulingSettings.applyPlan(root,id,settings.forGroup(id),settings.autonomySnapshot(id),
                false,true,v,owner,null,()->true,SAVE);
        var cache=new GroupChatSchedulingSettings.ScanCache();
        var fresh=cache.load(root);
        assertEquals(SAVE,cache.pace(id));
        assertTrue(fresh.openingEnabled(id));
        GroupChatSchedulingSettings.applyPlan(root,id,fresh.forGroup(id),fresh.autonomySnapshot(id),
                false,true,new Values(false,300,20),owner,null,()->true);
        assertFalse(cache.load(root).openingEnabled(id));
        assertNull(cache.pace(id));
    }

    @Test public void invalidPaceCannotFallBackToUnpaced() throws Exception {
        var root=temp.newFolder().toPath();
        var id=UUID.randomUUID();
        GroupChatSchedulingSettings.load(root,true);
        var file=root.resolve("huhutalk_group_scheduling.json");
        var json=Files.readString(file);
        Files.writeString(file,json.substring(0,json.lastIndexOf('}'))+",\"groupPaceProfiles\":{\""+id+"\":\"UNKNOWN\"}}");
        assertThrows(java.io.IOException.class,()->GroupChatSchedulingSettings.pace(root,id));
        var cache=new GroupChatSchedulingSettings.ScanCache();
        cache.load(root);
        assertThrows(java.io.IOException.class,()->cache.pace(id));
        assertNull(cache.pace(UUID.randomUUID()));
    }

    @Test public void raisingNeedsExactQuoteAndPermission() {
        var before=new Quote(3,32,false,Access.LOCAL);
        assertTrue(WorldPlanChange.permitsPace(before,before,SAVE,true,true,false));
        assertFalse(WorldPlanChange.permitsPace(before,before,SAVE,true,false,false));
        assertFalse(WorldPlanChange.permitsPace(before,before,SAVE,true,true,true));
        for (var other:List.of(new Quote(3,32,true,Access.LOCAL),new Quote(3,32,false,Access.VIEW),
                new Quote(3,32,false,Access.ADMIN),new Quote(0,0,false,Access.LOCAL),new Quote(2,10,false,Access.LOCAL))) {
            assertFalse(WorldPlanChange.permitsPace(before,other,SAVE,true,true,false));
        }
        assertFalse(ACTIVE.higherThan(new Quote(2,10,false,Access.LOCAL)));
        assertFalse(ACTIVE.higherThan(new Quote(4,-1,false,Access.LOCAL)));
    }
}
