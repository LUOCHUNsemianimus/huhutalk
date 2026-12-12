package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidAgreementStore.Milestone;
import com.huhutalk.core.social.SocialPolicyStore.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AgreementDispatchAccountingTest {
    private static final long NOW = 86_400_000L;
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void onePrivateDeliveryPerMilestoneEvenAfterReopening() throws Exception {
        var root = folder.getRoot().toPath();
        var policy = new SocialPolicyStore(root);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 4));
        var scope = new Scope(UUID.randomUUID(), "maid");
        UUID maid = UUID.randomUUID();
        UUID agreement = UUID.randomUUID();
        var delivered = new HashSet<UUID>();
        MaidAgreementNotice.Delivery delivery = (id, body) -> {
            assertEquals("Progress", body);
            assertTrue(delivered.add(id));
            return true;
        };
        SocialModel model = (prompt, input) -> CompletableFuture.completedFuture(success());
        var notice = new MaidAgreementNotice();
        for (Milestone milestone : Milestone.values()) {
            notice.consider(policy, scope, maid, agreement, milestone, "facts", model, Runnable::run,
                    () -> NOW, () -> true, delivery);
        }
        assertEquals(2, delivered.size());
        var reopened = new SocialPolicyStore(root);
        for (Milestone milestone : Milestone.values()) {
            notice.consider(reopened, scope, maid, agreement, milestone, "facts", model, Runnable::run,
                    () -> NOW, () -> true, delivery);
        }
        assertEquals(2, reopened.usedToday(Stage.AGREEMENT_PROGRESS, NOW));
    }

    @Test
    public void authorizationAndCurrentBindingAreCheckedAtTransportAndDelivery() throws Exception {
        var root = folder.getRoot().toPath();
        var policy = new SocialPolicyStore(root);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 3));
        var scope = new Scope(UUID.randomUUID(), "maid");
        UUID maid = UUID.randomUUID();
        var notice = new MaidAgreementNotice();
        for (boolean revokeBeforeSend : new boolean[] {true, false}) {
            UUID agreement = UUID.randomUUID();
            var transport = new AtomicReference<SocialModel.DispatchObserver>();
            var reply = new CompletableFuture<SocialModel.Reply>();
            var bound = new java.util.concurrent.atomic.AtomicBoolean(true);
            SocialModel.Tracked model = (prompt, input, observer) -> {
                transport.set(observer);
                return reply;
            };
            notice.consider(policy, scope, maid, agreement, Milestone.NEAR, "facts", model, Runnable::run,
                    () -> NOW, () -> true, bound::get, (id, body) -> {
                        throw new AssertionError("Delivery after revocation or binding replacement");
                    });
            if (revokeBeforeSend) policy.setOwnerRestrictions(scope.owner(), new Restrictions(false, true));
            assertEquals(!revokeBeforeSend, transport.get().beforeSend("provider", "model"));
            if (revokeBeforeSend) {
                policy.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
                reply.complete(new SocialModel.Reply(Status.FAILED, null, "dispatch_denied", null));
            } else {
                bound.set(false);
                reply.complete(success());
                transport.get().response(200, new Usage(7));
                transport.get().response(200, new Usage(99));
            }
            UUID message = stableId(agreement + "/" + Milestone.NEAR);
            UUID key = stableId(Stage.AGREEMENT_PROGRESS + "/" + scope.key() + "/" + agreement + "/" + message + "/1");
            var receipt = new SocialPolicyStore(root).receipt(key).orElseThrow();
            assertEquals(revokeBeforeSend ? DispatchState.RELEASED : DispatchState.RESPONDED,
                    receipt.dispatch().state());
            assertEquals(revokeBeforeSend ? null : new Usage(7), receipt.usage());
        }
        assertEquals(1, policy.usedToday(NOW));
    }

    private static UUID stableId(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    private static SocialModel.Reply success() {
        return new SocialModel.Reply(Status.SUCCEEDED, "{\"outlet\":\"PRIVATE\",\"body\":\"Progress\"}",
                "response", null);
    }
}
