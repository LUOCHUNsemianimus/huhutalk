package com.huhutalk.core.social;

import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Result;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class GroupWorldCallTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private final UUID group = UUID.randomUUID();
    private final SocialPolicyStore.Scope maid = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");

    private GroupWorldCall reserve(SocialPolicyStore policy, Trigger trigger, Stage stage) throws Exception {
        return GroupWorldCall.reserve(policy, group, UUID.randomUUID(), UUID.randomUUID(), trigger, stage, maid);
    }

    private Result<String> send(GroupWorldCall call, Outcome outcome) throws Exception {
        try (call) {
            assertTrue(call.beforeSend("test", "model"));
            call.response(200, new SocialPolicyStore.Usage(17));
            var result = new Result<String>(outcome, outcome == Outcome.SUCCEEDED ? "ok" : null);
            return call.track(CompletableFuture.completedFuture(result), Runnable::run).toCompletableFuture().join();
        }
    }

    @Test public void lastCallAndPlayerExemption() throws Exception {
        var p = new SocialPolicyStore(files.newFolder().toPath());
        p.setWorld(p.world().withBudget(3, false, false));
        send(reserve(p, Trigger.IDLE, Stage.JUDGMENT), Outcome.SUCCEEDED);
        send(reserve(p, Trigger.IDLE, Stage.REPLY), Outcome.FAILED);
        assertEquals("ok", send(reserve(p, Trigger.CONTEXT, Stage.SUMMARY), Outcome.SUCCEEDED).value());
        assertNull(reserve(p, Trigger.IDLE, Stage.REPLY));
        assertNull(reserve(p, Trigger.IDLE, Stage.JUDGMENT));
        for (var trigger : new Trigger[]{Trigger.EXPLICIT, Trigger.CONTEXT}) {
            send(reserve(p, trigger, Stage.JUDGMENT), Outcome.SUCCEEDED);
            send(reserve(p, trigger, Stage.REPLY), Outcome.SUCCEEDED);
        }
        assertEquals(3, p.usedToday(System.currentTimeMillis()));
        assertTrue(p.resetToday(System.currentTimeMillis()));
        assertEquals("ok", send(reserve(p, Trigger.IDLE, Stage.REPLY), Outcome.SUCCEEDED).value());
        assertEquals(4, p.grossToday(System.currentTimeMillis()));
    }

    @Test public void unsentReleaseDuplicateAndUnknown() throws Exception {
        var p = new SocialPolicyStore(files.newFolder().toPath());
        var turn = UUID.randomUUID();
        try (var call = GroupWorldCall.reserve(p, group, turn, UUID.randomUUID(), Trigger.IDLE, Stage.REPLY, maid)) {
            assertNotNull(call);
            assertNull(GroupWorldCall.reserve(p, group, turn, UUID.randomUUID(), Trigger.IDLE, Stage.REPLY, maid));
            assertFalse(p.resetToday(System.currentTimeMillis()));
        }
        assertEquals(0, p.usedToday(System.currentTimeMillis()));
        try (var call = GroupWorldCall.reserve(p, group, turn, UUID.randomUUID(), Trigger.IDLE, Stage.REPLY, maid)) {
            assertTrue(call.beforeSend("test", "model"));
            assertFalse(call.beforeSend("test", "model"));
        }
        assertEquals(1, p.usedToday(System.currentTimeMillis()));
        assertTrue(p.resetToday(System.currentTimeMillis()));
    }

    @Test public void pausedDuringDispatchSuppressesDelivery() throws Exception {
        var p = new SocialPolicyStore(files.newFolder().toPath());
        try (var call = reserve(p, Trigger.IDLE, Stage.REPLY)) {
            assertTrue(call.beforeSend("test", "model"));
            p.setWorld(p.world().withBudget(64, false, true));
            var result = new Result<String>(Outcome.SUCCEEDED, "hidden");
            assertNull(call.track(CompletableFuture.completedFuture(result), Runnable::run)
                    .toCompletableFuture().join().value());
        }
        assertEquals(1, p.usedToday(System.currentTimeMillis()));
    }
}
