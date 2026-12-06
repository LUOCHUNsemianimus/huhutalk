package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidAgreementStore.Milestone;
import com.huhutalk.core.social.SocialPolicyStore.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AgreementDispatchAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");
    private final UUID maid = UUID.randomUUID();

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void switchedAgreementKeepsOriginalReceiptForLateUsage() throws Exception {
        var world = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 2));
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var model = new DeferredTransport();
        var notice = new MaidAgreementNotice();
        consider(notice, policy, first, model);
        var original = policy.receipt(receiptId(first)).orElseThrow();
        assertEquals(DispatchState.NOT_ATTEMPTED, original.dispatch().state());
        assertTrue(model.observer.beforeSend("provider", "model"));
        model.observer.response(200, null);

        var replacement = new DeferredTransport();
        consider(new MaidAgreementNotice(), policy, second, replacement);
        assertTrue(replacement.observer.beforeSend("provider", "model"));
        assertEquals(2, policy.usedToday(NOW));
        assertNull(policy.receipt(original.id()).orElseThrow().lifeResult());

        model.reply.complete(new SocialModel.Reply(Status.SUCCEEDED,
                "{\"outlet\":\"PRIVATE\",\"body\":\"old\"}", "response", new Usage(999)));
        model.observer.response(503, new Usage(999));
        model.observer.response(200, new Usage(7));
        model.observer.response(200, new Usage(999));
        var reopened = new SocialPolicyStore(world);
        var receipt = reopened.receipt(original.id()).orElseThrow();
        assertEquals(Status.FAILED, receipt.status());
        assertEquals(Integer.valueOf(200), receipt.dispatch().httpStatus());
        assertEquals(new Usage(7), receipt.usage());
        assertNull(receipt.lifeResult());
        assertEquals(Admission.DUPLICATE, reserveSame(reopened, first).admission());
        assertEquals(2, reopened.usedToday(NOW));
    }

    @Test public void revokedBeforeSendAndUnsentAfterReopenReleaseTheirHolds() throws Exception {
        var world = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
        var first = UUID.randomUUID();
        var denied = new DeferredTransport();
        var notice = new MaidAgreementNotice();
        consider(notice, policy, first, denied);
        var original = policy.receipt(receiptId(first)).orElseThrow();
        policy.setOwnerRestrictions(scope.owner(), new Restrictions(false, true));
        policy.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
        assertFalse(denied.observer.beforeSend("provider", "model"));
        denied.reply.complete(new SocialModel.Reply(Status.FAILED, null, "dispatch_denied", null));
        assertEquals(DispatchState.RELEASED, policy.receipt(original.id()).orElseThrow().dispatch().state());
        assertEquals(0, policy.usedToday(NOW));

        var second = UUID.randomUUID();
        var unsent = new DeferredTransport();
        consider(notice, policy, second, unsent);
        var held = policy.receipt(receiptId(second)).orElseThrow();
        var reopened = new SocialPolicyStore(world);
        assertEquals(Admission.DUPLICATE, reserveSame(reopened, second).admission());
        assertEquals(DispatchState.RELEASED, reopened.receipt(held.id()).orElseThrow().dispatch().state());
        assertEquals(0, reopened.usedToday(NOW));
    }

    @Test public void supersededLegacyReceiptRetainsIdentityWithoutRestoringPrivateContent() throws Exception {
        var world = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 2));
        var first = UUID.randomUUID();
        var old = policy.reserveAgreementProgress(scope, first, milestoneId(first), "old prompt", NOW, false)
                .request();
        var otherOwner = new Scope(UUID.randomUUID(), scope.maidId());
        policy.setOwnerRestrictions(otherOwner.owner(), new Restrictions(false, true));
        assertEquals(Admission.DISABLED, policy.reserveAgreementProgress(
                otherOwner, first, milestoneId(first), "other prompt", NOW, false).admission());
        var replacement = reserveSame(policy, UUID.randomUUID());
        assertEquals(Admission.RESERVED, replacement.admission());
        assertEquals(DispatchState.NOT_ATTEMPTED, replacement.request().dispatch().state());
        assertEquals(2, policy.usedToday(NOW));
        assertFalse(policy.canDeliverLifeDispatch(old, NOW));
        var scrubbed = policy.receipt(old.id()).orElseThrow();
        assertEquals(old.startedAt(), scrubbed.startedAt());
        assertEquals(Status.RESERVED, scrubbed.status());
        assertNull(scrubbed.lifeResult());
        policy.settleLifeFacts(old, Status.FAILED, "late", null, old.lifeResult());

        var reopened = new SocialPolicyStore(world);
        var history = reopened.receipt(old.id()).orElseThrow();
        assertEquals(scope, history.scope());
        assertEquals(old.reference(), history.reference());
        assertEquals(Status.FAILED, history.status());
        assertNull(history.lifeResult());
        assertNull(history.dispatch());
        assertNull(history.usage());
        assertEquals(Admission.DUPLICATE, reserveSame(reopened, first).admission());
        var released = reopened.receipt(replacement.request().id()).orElseThrow();
        assertEquals(DispatchState.RELEASED, released.dispatch().state());
        assertEquals(Status.UNKNOWN, released.status());
        assertEquals("not_dispatched", released.result());
        assertEquals(1, reopened.usedToday(NOW));
    }

    @Test public void maidGuardRunsBeforeSendAndAgainBeforeDelivery() throws Exception {
        for (int replacementPhase = 0; replacementPhase < 3; replacementPhase++) {
            var policy = new SocialPolicyStore(temp.newFolder().toPath());
            policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
            var agreement = UUID.randomUUID();
            var model = new DeferredTransport();
            var frozen = new Object();
            var current = new AtomicReference<>(frozen);
            var delivered = new CompletableFuture<String>();
            new MaidAgreementNotice().consider(policy, scope, maid, agreement, Milestone.NEAR, "private input",
                    model, Runnable::run, () -> NOW, () -> true, () -> current.get() == frozen,
                    (id, body) -> delivered.complete(body));
            if (replacementPhase == 0) current.set(new Object());
            boolean sent = model.observer.beforeSend("provider", "model");
            assertEquals(replacementPhase != 0, sent);
            if (replacementPhase == 1) current.set(new Object());
            if (sent) model.observer.response(200, new Usage(7));
            model.reply.complete(new SocialModel.Reply(Status.SUCCEEDED,
                    "{\"outlet\":\"PRIVATE\",\"body\":\"progress\"}", "response", null));

            var receipt = policy.receipt(receiptId(agreement)).orElseThrow();
            assertEquals(replacementPhase == 2 ? "progress" : null, delivered.getNow(null));
            if (sent) {
                assertEquals(replacementPhase == 2 ? Status.SUCCEEDED : Status.FAILED, receipt.status());
            } else {
                assertEquals(Status.UNKNOWN, receipt.status());
                assertEquals("not_dispatched", receipt.result());
            }
            assertEquals(sent ? DispatchState.RESPONDED : DispatchState.RELEASED, receipt.dispatch().state());
            assertEquals(sent ? new Usage(7) : null, receipt.usage());
            assertEquals(sent ? 1 : 0, policy.usedToday(NOW));
        }
    }

    private void consider(MaidAgreementNotice notice, SocialPolicyStore policy, UUID agreement, DeferredTransport model)
            throws IOException {
        notice.consider(policy, scope, maid, agreement, Milestone.NEAR, "private input", model, Runnable::run,
                () -> NOW, () -> true, () -> true, (id, body) -> {
                    fail("Unexpected delivery");
                    return false;
                });
    }

    private Reservation reserveSame(SocialPolicyStore policy, UUID agreement) throws IOException {
        return policy.reserveAgreementProgress(scope, agreement, milestoneId(agreement), "private input", NOW, true);
    }

    private UUID receiptId(UUID agreement) {
        String key = Stage.AGREEMENT_PROGRESS + "/" + scope.key() + "/" + agreement + "/" + milestoneId(agreement) + "/1";
        return UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static UUID milestoneId(UUID agreement) {
        return UUID.nameUUIDFromBytes((agreement + "/" + Milestone.NEAR)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static final class DeferredTransport implements SocialModel.Tracked {
        final CompletableFuture<Reply> reply = new CompletableFuture<>();
        DispatchObserver observer;

        @Override
        public CompletableFuture<Reply> request(String instruction, String input, DispatchObserver observer) {
            assertNull(this.observer);
            this.observer = observer;
            return reply;
        }
    }
}
