package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidAgreementStore.Binding;
import com.huhutalk.core.social.MaidAgreementStore.Metric;
import com.huhutalk.core.social.MaidAgreementStore.Milestone;
import com.huhutalk.core.social.MaidAgreementStore.Source;
import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MaidAgreementTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();
    private final UUID owner = UUID.randomUUID();
    private final UUID maid = UUID.randomUUID();
    private final String maidId = "maid";
    private final Scope scope = new Scope(owner, maidId);

    @Test
    public void relinksDraftAndPersistsNearAndCompletionForAnotherItem() throws Exception {
        var root = directory.newFolder().toPath();
        var store = new MaidAgreementStore(root);
        var binding = new Binding("minecraft:overworld", 42, UUID.randomUUID());
        var designation = new Source("world", "turn1", "message1");
        var confirmation = new Source("world", "turn2", "message2");
        var draft = store.designate(owner, maid, maidId, designation, binding, "minecraft:carrot", "supplies");
        store = new MaidAgreementStore(root);
        var agreement = store.confirm(owner, maid, maidId, confirmation, Metric.BOUND_ITEM_COUNT, binding,
                "minecraft:carrot", "supplies", 12, "make dinner together", 2, 100);
        assertEquals(draft.id(), agreement.id());
        assertEquals(designation, agreement.designatedBy());
        assertEquals(confirmation, agreement.confirmedBy());
        assertNull(store.current(UUID.randomUUID(), maid, maidId));
        assertNull(agreement.milestone(2));
        agreement = store.sample(agreement, 9, 200);
        assertEquals(Milestone.NEAR, agreement.milestone(9));
        agreement = store.sample(agreement, 12, 400);
        assertEquals(Milestone.COMPLETE, agreement.milestone(12));
        store = new MaidAgreementStore(root);
        agreement = store.current(owner, maid, maidId);
        assertNull(store.sample(agreement, 9, 600).milestone(9));
        agreement = store.current(owner, maid, maidId);
        assertEquals(Milestone.COMPLETE, store.sample(agreement, 12, 800).milestone(12));
        assertEquals(draft.id(), store.confirm(owner, maid, maidId, confirmation, Metric.BOUND_ITEM_COUNT,
                binding, "minecraft:carrot", "supplies", 12, "make dinner together", 12, 800).id());
    }

    @Test
    public void verifiesFreshWorkWithoutContainerAndDoesNotCountDuplicateEvents() throws Exception {
        var root = directory.newFolder().toPath();
        var store = new MaidAgreementStore(root);
        var agreement = store.confirm(owner, maid, maidId, new Source("world", "turn", "message"),
                Metric.VERIFIED_WORK_OUTPUT, null, "minecraft:oak_log", "cut timber", 5, "build together", 0, 0);
        var output = List.of(new MaidLifeFacts.ItemCount("minecraft:oak_log", 2),
                new MaidLifeFacts.ItemCount("minecraft:birch_log", 20));
        store.recordWork(UUID.randomUUID(), maid, maidId, "other-owner", output, 100);
        store.recordWork(owner, maid, maidId, "first", output, 120);
        store = new MaidAgreementStore(root);
        store.recordWork(owner, maid, maidId, "first", output, 140);
        var progress = store.current(owner, maid, maidId);
        assertEquals(agreement.id(), progress.id());
        assertEquals(Long.valueOf(2), progress.count());
        assertEquals(120, progress.observedAt());
        assertEquals(Milestone.NEAR, progress.milestone(2));
        store.recordWork(owner, maid, maidId, "second",
                List.of(new MaidLifeFacts.ItemCount("minecraft:oak_log", 3)), 160);
        assertEquals(Milestone.COMPLETE, store.current(owner, maid, maidId).milestone(5));
    }

    @Test
    public void milestonesHaveSeparateBudgetReceiptsAndRecheckBeforePrivateDelivery() throws Exception {
        var root = directory.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        var notice = new MaidAgreementNotice();
        long now = 86_400_000L;
        var agreement = UUID.randomUUID();
        var calls = new AtomicInteger();
        var sent = new AtomicInteger();
        var completion = new CompletableFuture<SocialModel.Reply>();
        SocialModel model = (instruction, input) -> {
            assertTrue(instruction.contains("private phone"));
            calls.incrementAndGet();
            return input.equals("near") ? CompletableFuture.completedFuture(new SocialModel.Reply(
                    Status.SUCCEEDED, "{\"outlet\":\"SILENT\"}", "response", new Usage(120))) : completion;
        };
        MaidAgreementNotice.Delivery deliver = (id, body) -> sent.incrementAndGet() > 0;
        policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
        policy.reserveLifeFacts(scope, UUID.randomUUID(), now);
        notice.consider(policy, scope, maid, agreement, Milestone.NEAR, "near", model, Runnable::run,
                () -> now, () -> true, deliver);
        policy.setWorld(new WorldPolicy(Activity.DAILY, 3));
        policy.setOwnerRestrictions(owner, new Restrictions(false, true));
        notice.consider(policy, scope, maid, agreement, Milestone.NEAR, "near", model, Runnable::run,
                () -> now, () -> true, deliver);
        assertEquals(0, calls.get());
        policy.setOwnerRestrictions(owner, Restrictions.INHERIT);
        notice.consider(policy, scope, maid, agreement, Milestone.NEAR, "near", model, Runnable::run,
                () -> now, () -> true, deliver);
        notice.consider(policy, scope, maid, agreement, Milestone.COMPLETE, "complete", model, Runnable::run,
                () -> now, () -> false, deliver);
        completion.complete(new SocialModel.Reply(Status.SUCCEEDED,
                "{\"outlet\":\"PRIVATE\",\"body\":\"Ready\"}", "response", new Usage(93)));
        assertEquals(2, calls.get());
        assertEquals(0, sent.get());
        assertEquals(2, policy.usedToday(Stage.AGREEMENT_PROGRESS, now));
        var reloaded = new SocialPolicyStore(root);
        notice.consider(reloaded, scope, maid, agreement, Milestone.COMPLETE, "complete", model, Runnable::run,
                () -> now, () -> true, deliver);
        assertEquals(2, calls.get());
        var result = reloaded.receipt(receiptId(agreement, Milestone.NEAR)).orElseThrow();
        assertEquals("silent", result.result());
        assertEquals("near", result.lifeResult().modelInput());
        assertEquals(new Usage(120), result.usage());
        assertEquals("evidence_or_eligibility_changed",
                reloaded.receipt(receiptId(agreement, Milestone.COMPLETE)).orElseThrow().result());
    }

    private UUID receiptId(UUID agreement, Milestone milestone) {
        UUID id = UUID.nameUUIDFromBytes((agreement + "/" + milestone).getBytes(StandardCharsets.UTF_8));
        String reference = Stage.AGREEMENT_PROGRESS + "/" + owner + "/" + maidId + "/" + agreement + "/" + id + "/1";
        return UUID.nameUUIDFromBytes(reference.getBytes(StandardCharsets.UTF_8));
    }
}
