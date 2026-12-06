package com.huhutalk.core.social;

import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static com.huhutalk.core.social.SocialPolicyStore.*;
import static org.junit.Assert.*;

public class GroupVideoJudgmentAccountingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void judgmentCanSpendLastWorldSlotAndReplyRequiresItsOwnSlot() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        var call = new GroupScope(UUID.randomUUID(), UUID.randomUUID());
        var turn = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var maid = new Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        store.setWorld(store.world().withBudget(1, false, false));

        var judgment = store.reserveGroupModel(call, Stage.GROUP_JUDGMENT, turn, operation, 1).request();
        assertEquals(operation, judgment.id());
        assertEquals(call, judgment.groupScope());
        assertNull(judgment.scope());
        assertTrue(store.canUseGroupModel(judgment, 1));
        assertTrue(store.beginGroupModelDispatch(judgment, 1, "fixture", "model"));
        store.observeGroupModelResponse(judgment, 200, new Usage(8));
        assertTrue(store.canDeliverGroupModel(judgment, 1));
        GroupVideoService.settleJudgment(store, judgment, Outcome.SUCCEEDED);

        var replyOperation = UUID.randomUUID();
        assertEquals(Admission.LIMIT, store.reserveVideoReply(maid, Stage.GROUP_AUTONOMOUS_REPLY,
                call.groupId(), turn, 1, replyOperation).admission());
        assertTrue(store.receipt(replyOperation).isEmpty());
        assertEquals(Status.SUCCEEDED, store.receipt(operation).orElseThrow().status());
        assertEquals(1, store.usedToday(1));

        store.setWorld(store.world().withBudget(2, false, false));
        var reply = store.reserveVideoReply(maid, Stage.GROUP_AUTONOMOUS_REPLY,
                call.groupId(), turn, 1, replyOperation).request();
        assertEquals(replyOperation, reply.id());
        assertEquals(maid, reply.scope());
        assertEquals(Stage.GROUP_AUTONOMOUS_REPLY, reply.stage());
        assertNull(reply.groupScope());
        assertTrue(store.canUseVideoReply(reply, 1));
        assertFalse(store.canDeliverVideoReply(reply, 1));
    }

    @Test
    public void closeReleasesUnsentJudgmentAndKeepsLateEvidenceOnSentJudgment() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        var call = new GroupScope(UUID.randomUUID(), UUID.randomUUID());
        store.setWorld(store.world().withBudget(1, false, false));
        var unsent = store.reserveGroupModel(call, Stage.GROUP_JUDGMENT, UUID.randomUUID(),
                UUID.randomUUID(), 1).request();
        assertEquals(DispatchState.NOT_ATTEMPTED, unsent.dispatch().state());
        GroupVideoService.settleJudgment(store, unsent, Outcome.UNKNOWN);
        GroupVideoService.settleJudgment(store, unsent, Outcome.UNKNOWN);
        assertEquals(DispatchState.RELEASED, store.receipt(unsent.id()).orElseThrow().dispatch().state());
        assertEquals(0, store.usedToday(1));

        var sent = store.reserveGroupModel(call, Stage.GROUP_JUDGMENT, UUID.randomUUID(),
                UUID.randomUUID(), 1).request();
        assertTrue(store.beginGroupModelDispatch(sent, 1, "fixture", "model"));
        GroupVideoService.settleJudgment(store, sent, Outcome.UNKNOWN);
        assertEquals(Status.UNKNOWN, store.receipt(sent.id()).orElseThrow().status());
        assertFalse(store.canDeliverGroupModel(sent, 1));
        store.observeGroupModelResponse(sent, 200, new Usage(8));
        store.observeGroupModelResponse(sent, 200, new Usage(99));
        GroupVideoService.settleJudgment(store, sent, Outcome.SUCCEEDED);

        var receipt = store.receipt(sent.id()).orElseThrow();
        assertEquals(call, receipt.groupScope());
        assertEquals(new Usage(8), receipt.usage());
        assertEquals(Status.UNKNOWN, receipt.status());
        assertFalse(store.canDeliverGroupModel(sent, 1));
        assertEquals(1, store.usedToday(1));
    }
}
