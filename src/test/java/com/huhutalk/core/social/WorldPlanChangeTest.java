package com.huhutalk.core.social;

import com.huhutalk.common.chat.WorldBudgetPreset.*;
import com.huhutalk.network.GroupBudgetPayloads.*;
import java.io.IOException;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static com.huhutalk.common.chat.WorldBudgetPreset.*;
import static com.huhutalk.core.social.WorldPlanChange.*;
import static org.junit.Assert.*;

public class WorldPlanChangeTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void localRequiresUnpublishedSoloHost() {
        assertEquals(Access.LOCAL,access(true,false,1,false));
        assertEquals(Access.VIEW,access(true,true,1,false));
        assertEquals(Access.VIEW,access(true,false,2,false));
        assertEquals(Access.VIEW,access(false,false,1,false));
        assertEquals(Access.ADMIN,access(true,true,1,true));
        assertEquals(Access.ADMIN,access(false,false,1,true));
    }

    @Test public void linkedGrantIsBoundToBothLimitsAuthorityAndOwner() {
        for (var a : Access.values()) {
            var q = new Quote(3,32,false,a);
            assertEquals(a!=Access.VIEW,permits(q,q,ACTIVE,true,true,false));
            assertFalse(permits(q,q,DAILY,true,true,false));
            assertFalse(permits(q,q,SAVE,true,true,false));
            assertFalse(permits(q,q,CUSTOM,true,true,false));
            assertFalse(permits(q,q,ACTIVE,false,true,false));
            assertFalse(permits(q,q,ACTIVE,true,false,false));
            assertFalse(permits(q,q,ACTIVE,true,true,true));
            assertFalse(permits(null,q,ACTIVE,true,true,false));
            assertFalse(permits(q,new Quote(1,12,false,a),ACTIVE,true,true,false));
            assertFalse(permits(q,new Quote(3,32,false,Access.VIEW),ACTIVE,true,true,false));
        }
        for (var q : new Quote[]{new Quote(3,32,true,Access.LOCAL),new Quote(0,0,false,Access.LOCAL),
                new Quote(2,24,false,Access.ADMIN),new Quote(1,-1,false,Access.ADMIN)})
            assertFalse(permits(q,q,ACTIVE,true,true,false));
    }

    @Test public void recommendedGrantRequiresFreshAuthorizedChangedStandardLimits() {
        var target = com.huhutalk.common.chat.WorldQuotaRecommendation.ACTIVE;
        for (var access : Access.values()) {
            var q = new Quote(4,32,false,access);
            assertEquals(access != Access.VIEW, permitsRecommended(q,q,target,true,true,false));
            assertFalse(permitsRecommended(q,q,target,false,true,false));
            assertFalse(permitsRecommended(q,q,target,true,false,false));
            assertFalse(permitsRecommended(q,q,target,true,true,true));
            assertFalse(permitsRecommended(q,new Quote(3,32,false,access),target,true,true,false));
        }
        for (var q : new Quote[]{new Quote(8,160,false,Access.ADMIN), new Quote(3,64,true,Access.ADMIN),
                new Quote(0,32,false,Access.ADMIN), new Quote(3,-1,false,Access.ADMIN),
                new Quote(2,24,false,Access.ADMIN), new Quote(8,128,false,Access.ADMIN)})
            assertFalse(permitsRecommended(q,q,target,true,true,false));
    }

    @Test public void failedGroupCommitRollsBackBothFiles() throws Exception {
        var path = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(path);
        var before = read(policy,Access.LOCAL);
        assertFalse(apply(policy,before,ACTIVE,() -> false));
        assertEquals(before,read(new SocialPolicyStore(path),Access.LOCAL));
        assertThrows(IOException.class,() -> apply(policy,before,ACTIVE,() -> { throw new IOException(); }));
        assertEquals(before,read(new SocialPolicyStore(path),Access.LOCAL));
        assertTrue(apply(policy,before,ACTIVE,() -> true));
        assertEquals(new Quote(8,80,false,Access.LOCAL),read(new SocialPolicyStore(path),Access.LOCAL));
        assertThrows(IllegalStateException.class,() -> apply(policy,before,ACTIVE,() -> true));
    }

    @Test public void pairedEditPreservesPauseUsageAndRejectsReplays() throws Exception {
        var root = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        long now = System.currentTimeMillis();
        assertNotNull(policy.groupEvents().reserve(UUID.randomUUID(),UUID.randomUUID(),now));
        policy.setWorld(policy.world().withBudget(32,false,true));
        var snap = new Snapshot(UUID.randomUUID(),true,3,0,2,32,0,true,null);
        assertEquals(Status.FORBIDDEN,GroupBudgetService.changePair(policy,false,snap,ACTIVE));
        assertEquals(Status.INVALID,GroupBudgetService.changePair(policy,true,snap,CUSTOM));
        assertEquals(Status.OK,GroupBudgetService.changePair(policy,true,snap,ACTIVE));
        assertEquals(Status.STALE,GroupBudgetService.changePair(policy,true,snap,SAVE));
        var after = new SocialPolicyStore(root);
        assertEquals(new Quote(8,80,true,Access.ADMIN),read(after,Access.ADMIN));
        assertEquals(7,after.groupEvents().balance(now).remaining());
        assertEquals(0,after.usedToday(now));
    }
}
