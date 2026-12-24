package com.huhutalk.core.social;

import com.huhutalk.common.chat.PaceProfile;
import org.junit.Test;
import java.util.List;
import java.nio.file.Files;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.GroupPacePolicy.*;

public class InteractionCadenceTest {
    @Test public void customIntervalAndUnlimitedDoNotExhaustOrBurst() {
        var p = PaceProfile.ACTIVE;
        var c = Progress.fresh(4).advance(4, 300);
        for (int i=0; i<50; i++) {
            assertTrue(c.due(p,true,5));
            var slot=c.slot(p);
            c=c.debit(slot,new Hint(Topic.PUBLIC_TALK,i+1),true,false,true,5);
            c=c.debit(slot,null,false,true,true,5);
            assertFalse(c.due(p,true,5));
            c=c.advance(4,300);
        }
        assertTrue(c.online()>p.window()*p.events);
        assertFalse(c.due(p));
        assertTrue(c.due(p,true,5));
    }
    @Test public void dayBoundaryPreservesCooldownAndResetsCounts() {
        var p=PaceProfile.ACTIVE;
        var c=Progress.fresh(10).advance(10,300);
        c=c.debit(c.slot(p),new Hint(Topic.PUBLIC_TALK,7),true,false,true,5);
        c=c.debit(c.slot(p),null,false,true,true,5);
        c=c.advance(11,0);
        assertEquals(0,c.total());
        assertEquals(7,c.seen());
        assertFalse(c.due(p,true,5));
        assertTrue(c.advance(11,300).due(p,true,5));
    }
    @Test public void quietAttemptsAreSpaced() {
        var p=PaceProfile.ACTIVE;
        var c=Progress.fresh(1).advance(1,300);
        var hint=c.select(p,List.of(),0,false,false,true,5);
        assertNotNull(hint);
        c=c.debit(c.slot(p),hint,true,false,true,5);
        assertNull(c.select(p,List.of(),0,false,false,true,5));
    }
    @Test public void legacyWithoutProfileUsesOnlyConfiguredInterval() {
        var c=Progress.fresh(1);
        assertTrue(c.intervalDue(5));
        c=c.attempt();
        assertFalse(c.advance(1,299).intervalDue(5));
        assertTrue(c.advance(1,300).intervalDue(5));
        assertTrue(c.intervalDue(0));
        assertTrue(c.due(PaceProfile.ACTIVE)==Progress.fresh(1).due(PaceProfile.ACTIVE));
    }
    @Test public void legacyAttemptPersistsAcrossRestartAndDay() throws Exception {
        var root=Files.createTempDirectory("group-cadence");
        var id=UUID.randomUUID();
        var store=new GroupPaceStore(root);
        store.advance(id,10,0,true);
        store.markAttempt(id,10,0,true);
        var restarted=new GroupPaceStore(root);
        assertFalse(restarted.advance(id,11,0,true).intervalDue(5));
        for (int tick=1200; tick<=6000; tick+=1200)
            restarted.advance(id,11,tick,true);
        assertTrue(restarted.advance(id,11,6000,true).intervalDue(5));
    }
}

