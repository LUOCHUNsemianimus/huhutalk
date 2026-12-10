package com.huhutalk.client.assist;

import com.huhutalk.client.assist.AskAiMaidDirectory.Entry;
import com.huhutalk.client.assist.AskAiMaidDirectory.Outcome;
import com.huhutalk.client.assist.AskAiMaidDirectory.Result;
import com.huhutalk.client.assist.AskAiMaidDirectory.Scope;
import com.huhutalk.network.AskAiMaidDirectoryPayloads;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Request;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Row;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Status;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * {@link AskAiMaidDirectory} 与 {@link AskAiMaidDirectoryPayloads} 的纯状态机测试：不启动
 * Minecraft、不发送网络包、不读写存档。
 *
 * <p>用合成的联系人 owner 行覆盖 owner 过滤、空目录、数量溢出和非法数据；用合成回执覆盖
 * 单次读取、跨 nonce/跨会话/跨玩家拒绝、超时、缺频道、取消、服务端明确不完整/失败，以及重复
 * ID 的失败关闭。回执只应带 stableId 与清洗后的显示名。</p>
 */
public class AskAiMaidDirectoryTest {
    private static final String OWNER = "11111111-1111-1111-1111-111111111111";
    private static final String OTHER_OWNER = "22222222-2222-2222-2222-222222222222";
    private static final UUID PLAYER = UUID.fromString(OWNER);
    private static final Scope SCOPE = new Scope("synthetic-connection|synthetic-level", PLAYER, "ask-ai:desktop");
    private static final Scope OTHER_SESSION =
            new Scope("other-connection|other-level", PLAYER, "ask-ai:desktop");
    private static final Scope OTHER_PLAYER =
            new Scope("synthetic-connection|synthetic-level", UUID.fromString(OTHER_OWNER), "ask-ai:desktop");
    private static final Scope OTHER_PAGE =
            new Scope("synthetic-connection|synthetic-level", PLAYER, "ask-ai:other-page");
    private static final long NOW = 1_000_000_000L;
    private static final long TIMEOUT = 10_000_000_000L;

    private static final String ALPHA = uuid(1);
    private static final String BETA = uuid(2);
    private static final String FOREIGN = uuid(99);

    /** 单次 future 入口只有一个全局未决槽位，用例之间必须清空。 */
    @Before
    public void clearPendingSlot() {
        AskAiMaidDirectory.PENDING.set(null);
    }

    // ── 服务端过滤/校验 ─────────────────────────────────────────────────────────

    @Test
    public void onlyRequesterOwnedRowsAreReturned() {
        Reply reply = AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER, List.of(
                new Row(BETA, "Beta", OWNER),
                new Row(ALPHA, "Alpha", OWNER),
                new Row(FOREIGN, "Foreign", OTHER_OWNER)));

        assertEquals(Status.OK, reply.status());
        assertEquals(List.of(new Contact(ALPHA, "Alpha"), new Contact(BETA, "Beta")), reply.contacts());
        for (Contact contact : reply.contacts()) {
            assertNotEquals("不得混入其他玩家联系人", FOREIGN, contact.stableId());
            assertNotEquals("不得混入其他玩家联系人", "Foreign", contact.name());
        }
    }

    @Test
    public void emptyOwnedContactsAreACompleteEmptyDirectory() {
        UUID nonce = UUID.randomUUID();
        Reply empty = AskAiMaidDirectoryPayloads.build(nonce, OWNER, List.of());
        Reply nullRows = AskAiMaidDirectoryPayloads.build(nonce, OWNER, null);

        assertEquals(Status.OK, empty.status());
        assertTrue(empty.contacts().isEmpty());
        assertEquals(Status.OK, nullRows.status());
        assertTrue(nullRows.contacts().isEmpty());
        assertEquals(nonce, empty.request());
    }

    @Test
    public void oversizedOwnedDirectoryFailsClosedWithoutAPrefix() {
        List<Row> rows = new ArrayList<>();
        for (int index = 0; index < AskAiMaidDirectoryPayloads.MAX_ENTRIES; index++) {
            rows.add(new Row(uuid(index + 1), "Maid " + index, OWNER));
        }

        Reply full = AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER, rows);
        assertEquals(Status.OK, full.status());
        assertEquals(AskAiMaidDirectoryPayloads.MAX_ENTRIES, full.contacts().size());

        rows.add(new Row(uuid(AskAiMaidDirectoryPayloads.MAX_ENTRIES + 1L), "Overflow", OWNER));
        Reply overflow = AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER, rows);
        assertEquals(Status.INCOMPLETE, overflow.status());
        assertTrue("不完整结果不得携带部分目录", overflow.contacts().isEmpty());
    }

    @Test
    public void invalidOwnedRowsInvalidateTheWholeReplyButForeignRowsAreIgnored() {
        UUID nonce = UUID.randomUUID();

        String overlongId = "x".repeat(AskAiMaidDirectoryPayloads.MAX_STABLE_ID_BYTES + 1);
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(nonce, OWNER,
                List.of(new Row(overlongId, "Too Long Id", OWNER))).status());

        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(nonce, OWNER,
                List.of(new Row(ALPHA, " \n\t ", OWNER))).status());

        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(nonce, OWNER,
                List.of(new Row(ALPHA, "Alpha", OWNER), new Row(ALPHA, "Alpha Again", OWNER))).status());

        String overlongName = "名".repeat(AskAiMaidDirectoryPayloads.MAX_NAME_BYTES);
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(nonce, OWNER,
                List.of(new Row(ALPHA, overlongName, OWNER))).status());

        // 其他玩家名下的非法行先被 owner 过滤，不影响本人结果。
        Reply reply = AskAiMaidDirectoryPayloads.build(nonce, OWNER, List.of(
                new Row(overlongId, "", OTHER_OWNER),
                new Row(ALPHA, "Alpha", OWNER)));
        assertEquals(Status.OK, reply.status());
        assertEquals(List.of(new Contact(ALPHA, "Alpha")), reply.contacts());
    }

    @Test
    public void displayNamesAreSanitizedForLocalUse() {
        Reply reply = AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER,
                List.of(new Row(ALPHA, "  Maid\n\tName\u0000  ", OWNER)));

        assertEquals(Status.OK, reply.status());
        assertEquals("Maid Name", reply.contacts().get(0).name());
        assertFalse(reply.contacts().get(0).name().contains("\n"));
        assertFalse(reply.contacts().get(0).name().contains("\u0000"));
    }

    @Test
    public void wireContactValidatesBoundedIdentifiersAndNames() {
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER,
                List.of(new Row("", "Alpha", OWNER))).status());
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(UUID.randomUUID(), OWNER,
                List.of(new Row(ALPHA, "", OWNER))).status());
        assertFalse(AskAiMaidDirectoryPayloads.validStableId("bad\nid"));
        assertFalse(AskAiMaidDirectoryPayloads.validStableId("x".repeat(
                AskAiMaidDirectoryPayloads.MAX_STABLE_ID_BYTES + 1)));
        assertFalse(AskAiMaidDirectoryPayloads.validName(" "));
        assertTrue(AskAiMaidDirectoryPayloads.validStableId(ALPHA));
        assertTrue(AskAiMaidDirectoryPayloads.validName("Maid"));
    }

    // ── 客户端单次尝试 ─────────────────────────────────────────────────────────

    @Test
    public void singleReplyReturnsOnlyStableIdAndSanitizedName() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);

        assertNotNull(request);
        assertEquals(attempt.requestId(), request.request());
        assertNull("只允许一个未决 nonce", AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW + 1));

        Result result = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(request.request(), Status.OK,
                        List.of(new Contact(ALPHA, " Alpha "), new Contact(BETA, "Beta"))),
                null, NOW + 2);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasDirectory());
        assertEquals(List.of(new Entry(ALPHA, "Alpha"), new Entry(BETA, "Beta")), result.entries());
        assertTrue(attempt.complete());
        assertNull(attempt.requestId());
    }

    @Test
    public void emptyDirectoryIsStillACompleteRead() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);

        Result result = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(request.request(), Status.OK, List.of()), null, NOW + 1);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasDirectory());
        assertEquals(List.of(), result.entries());
    }

    @Test
    public void foreignNonceIsLateButDoesNotConsumeTheAttempt() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);

        Result late = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(UUID.randomUUID(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 1);
        assertEquals(Outcome.LATE, late.outcome());
        assertFalse(late.hasDirectory());
        assertEquals(List.of(), late.entries());
        assertEquals("正确 nonce 仍应被接受", request.request(), attempt.requestId());

        Result accepted = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(request.request(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 2);
        assertEquals(Outcome.OK, accepted.outcome());
        assertEquals(List.of(new Entry(ALPHA, "Alpha")), accepted.entries());
    }

    @Test
    public void foreignSessionPlayerOrPageAndExpiryAreRejected() {
        var sessionAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(sessionAttempt, SCOPE, NOW);
        Result otherSession = AskAiMaidDirectory.accept(sessionAttempt, OTHER_SESSION,
                new Reply(sessionAttempt.requestId(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherSession.outcome());
        assertFalse(otherSession.hasDirectory());
        assertTrue(sessionAttempt.failed());
        assertNull(AskAiMaidDirectory.nextRequest(sessionAttempt, SCOPE, NOW + 2));

        var playerAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(playerAttempt, SCOPE, NOW);
        Result otherPlayer = AskAiMaidDirectory.accept(playerAttempt, OTHER_PLAYER,
                new Reply(playerAttempt.requestId(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherPlayer.outcome());

        var pageAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(pageAttempt, SCOPE, NOW);
        Result otherPage = AskAiMaidDirectory.accept(pageAttempt, OTHER_PAGE,
                new Reply(pageAttempt.requestId(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherPage.outcome());

        var expiredAttempt = AskAiMaidDirectory.begin(SCOPE, true, 100, NOW);
        AskAiMaidDirectory.nextRequest(expiredAttempt, SCOPE, NOW);
        Result expired = AskAiMaidDirectory.accept(expiredAttempt, SCOPE,
                new Reply(expiredAttempt.requestId(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 101);
        assertEquals(Outcome.EXPIRED, expired.outcome());
        assertFalse(expired.hasDirectory());
        assertEquals(List.of(), expired.entries());
    }

    @Test
    public void missingChannelNeverCreatesARequest() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, false, TIMEOUT, NOW);

        assertNull(AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW));
        assertNull(attempt.requestId());
        Result result = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(UUID.randomUUID(), Status.OK, List.of()), null, NOW + 1);

        assertEquals(Outcome.MISSING_CHANNEL, result.outcome());
        assertFalse(result.hasDirectory());
        assertEquals(List.of(), result.entries());
        assertFalse(AskAiMaidDirectory.readChannelAvailable(null));
    }

    @Test
    public void serverIncompleteInvalidAndThrottledRepliesCarryNoPartialDirectory() {
        var incompleteAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request incomplete = AskAiMaidDirectory.nextRequest(incompleteAttempt, SCOPE, NOW);
        assertEquals(Outcome.INCOMPLETE, AskAiMaidDirectory.accept(incompleteAttempt, SCOPE,
                new Reply(incomplete.request(), Status.INCOMPLETE, List.of()), null, NOW + 1).outcome());

        var invalidAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request invalid = AskAiMaidDirectory.nextRequest(invalidAttempt, SCOPE, NOW);
        assertEquals(Outcome.INVALID, AskAiMaidDirectory.accept(invalidAttempt, SCOPE,
                new Reply(invalid.request(), Status.INVALID, List.of()), null, NOW + 1).outcome());

        var throttledAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request throttled = AskAiMaidDirectory.nextRequest(throttledAttempt, SCOPE, NOW);
        Result throttledResult = AskAiMaidDirectory.accept(throttledAttempt, SCOPE,
                new Reply(throttled.request(), Status.THROTTLED, List.of()), null, NOW + 1);
        assertEquals(Outcome.UNAVAILABLE, throttledResult.outcome());
        assertEquals(List.of(), throttledResult.entries());

        var failedAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(failedAttempt, SCOPE, NOW);
        Result failed = AskAiMaidDirectory.accept(failedAttempt, SCOPE, null,
                new IllegalStateException("directory reply timed out"), NOW + 1);
        assertEquals(Outcome.UNAVAILABLE, failed.outcome());
        assertEquals(List.of(), failed.entries());
    }

    @Test
    public void duplicateIdsInAnOkReplyFailClosed() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);

        Result result = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(request.request(), Status.OK,
                        List.of(new Contact(ALPHA, "Alpha"), new Contact(ALPHA, "Alpha Again"))),
                null, NOW + 1);

        assertEquals(Outcome.INVALID, result.outcome());
        assertFalse(result.hasDirectory());
        assertEquals(List.of(), result.entries());
        assertTrue(attempt.failed());
    }

    @Test
    public void cancelStopsTheAttemptAndDiscardsTheResult() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);

        AskAiMaidDirectory.cancel(attempt);

        assertTrue(attempt.cancelled());
        assertNull(attempt.requestId());
        assertNull(AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW + 1));
        Result cancelled = AskAiMaidDirectory.accept(attempt, SCOPE,
                new Reply(request.request(), Status.OK, List.of(new Contact(ALPHA, "Alpha"))),
                null, NOW + 2);
        assertEquals(Outcome.CANCELLED, cancelled.outcome());
        assertEquals(List.of(), cancelled.entries());
    }

    @Test
    public void singleFutureEntryRejectsMissingSessionWithoutSending() throws Exception {
        Result result = AskAiMaidDirectory.read(null, "ask-ai:desktop").get();
        assertEquals(Outcome.SESSION_LOST, result.outcome());
        assertFalse(result.hasDirectory());
    }

    // ── 单次 future 入口的唯一未决槽位 ──────────────────────────────────────────

    @Test
    public void lateOrForeignNonceDoesNotConsumeThePendingRead() throws Exception {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);
        var future = new CompletableFuture<Result>();
        var pending = AskAiMaidDirectory.registerPending(attempt, future);
        assertNotNull(pending);
        assertSame(pending, AskAiMaidDirectory.PENDING.get());

        AskAiMaidDirectory.receive(new Reply(UUID.randomUUID(), Status.OK,
                List.of(new Contact(ALPHA, "Alpha"))), null, true, SCOPE, NOW + 1);

        assertSame("无关 nonce 不得消耗当前尝试", pending, AskAiMaidDirectory.PENDING.get());
        assertFalse(future.isDone());
        assertEquals(request.request(), attempt.requestId());

        // 正确 nonce 仍可完成，并在完成时同步清空槽位。
        AskAiMaidDirectory.receive(new Reply(request.request(), Status.OK,
                List.of(new Contact(ALPHA, "Alpha"))), null, true, SCOPE, NOW + 2);

        assertTrue(future.isDone());
        assertEquals(Outcome.OK, future.get().outcome());
        assertEquals(List.of(new Entry(ALPHA, "Alpha")), future.get().entries());
        assertNull(AskAiMaidDirectory.PENDING.get());
        assertNull(attempt.requestId());
    }

    @Test
    public void nullReceiptDoesNotConsumeThePendingRead() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);
        var future = new CompletableFuture<Result>();
        var pending = AskAiMaidDirectory.registerPending(attempt, future);
        assertNotNull(pending);

        AskAiMaidDirectory.receive(null, null, true, SCOPE, NOW + 1);

        assertSame(pending, AskAiMaidDirectory.PENDING.get());
        assertFalse(future.isDone());
    }

    @Test
    public void changedPlayerOrScopeFailsThePendingReadWithoutDirectory() throws Exception {
        var playerAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request playerRequest = AskAiMaidDirectory.nextRequest(playerAttempt, SCOPE, NOW);
        var playerFuture = new CompletableFuture<Result>();
        assertNotNull(AskAiMaidDirectory.registerPending(playerAttempt, playerFuture));

        AskAiMaidDirectory.receive(new Reply(playerRequest.request(), Status.OK,
                List.of(new Contact(ALPHA, "Alpha"))), null, false, SCOPE, NOW + 1);

        assertTrue(playerFuture.isDone());
        assertEquals(Outcome.SESSION_LOST, playerFuture.get().outcome());
        assertFalse(playerFuture.get().hasDirectory());
        assertEquals(List.of(), playerFuture.get().entries());
        assertTrue(playerAttempt.failed());
        assertNull(AskAiMaidDirectory.PENDING.get());

        var scopeAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request scopeRequest = AskAiMaidDirectory.nextRequest(scopeAttempt, SCOPE, NOW);
        var scopeFuture = new CompletableFuture<Result>();
        assertNotNull(AskAiMaidDirectory.registerPending(scopeAttempt, scopeFuture));

        AskAiMaidDirectory.receive(new Reply(scopeRequest.request(), Status.OK,
                List.of(new Contact(ALPHA, "Alpha"))), null, true, OTHER_SESSION, NOW + 1);

        assertEquals(Outcome.SESSION_LOST, scopeFuture.get().outcome());
        assertFalse(scopeFuture.get().hasDirectory());
        assertNull(AskAiMaidDirectory.PENDING.get());
    }

    @Test
    public void completedOrCancelledFutureClearsThePendingSlotAndAllowsRetry() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);
        var future = new CompletableFuture<Result>();
        assertNotNull(AskAiMaidDirectory.registerPending(attempt, future));
        assertNotNull(AskAiMaidDirectory.PENDING.get());

        // 超时路径：同一 future 完成时必须同步清掉同一候选。
        future.complete(new Result(Outcome.EXPIRED, null));
        assertNull("完成必须清空未决槽位", AskAiMaidDirectory.PENDING.get());

        var cancelledAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request cancelledRequest = AskAiMaidDirectory.nextRequest(cancelledAttempt, SCOPE, NOW);
        var cancelledFuture = new CompletableFuture<Result>();
        assertNotNull(AskAiMaidDirectory.registerPending(cancelledAttempt, cancelledFuture));
        assertTrue(cancelledFuture.cancel(true));
        assertNull("调用方取消也必须清空未决槽位", AskAiMaidDirectory.PENDING.get());
        AskAiMaidDirectory.receive(new Reply(cancelledRequest.request(), Status.OK,
                List.of(new Contact(ALPHA, "Alpha"))), null, true, SCOPE, NOW + 1);
        assertTrue(cancelledFuture.isCancelled());

        // 槽位已清空：下一次读取不会被永久哨兵吞掉。
        var retryAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(retryAttempt, SCOPE, NOW);
        var retryFuture = new CompletableFuture<Result>();
        assertNotNull(AskAiMaidDirectory.registerPending(retryAttempt, retryFuture));
        retryFuture.complete(new Result(Outcome.UNAVAILABLE, null));
        assertNull(AskAiMaidDirectory.PENDING.get());
    }

    @Test
    public void secondRegistrationDoesNotDisturbTheCurrentPendingRead() {
        var attempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(attempt, SCOPE, NOW);
        var future = new CompletableFuture<Result>();
        var pending = AskAiMaidDirectory.registerPending(attempt, future);
        assertNotNull(pending);

        var otherAttempt = AskAiMaidDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiMaidDirectory.nextRequest(otherAttempt, SCOPE, NOW);
        var otherFuture = new CompletableFuture<Result>();
        assertNull("已有未决尝试时不得占用槽位", AskAiMaidDirectory.registerPending(otherAttempt, otherFuture));

        assertSame(pending, AskAiMaidDirectory.PENDING.get());
        assertFalse(future.isDone());
        assertFalse("被拒绝的登记不得留下已完成的假回执", otherFuture.isDone());
    }

    private static String uuid(long value) {
        return new UUID(0L, value).toString();
    }
}
