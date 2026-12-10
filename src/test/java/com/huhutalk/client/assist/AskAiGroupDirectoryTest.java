package com.huhutalk.client.assist;

import com.huhutalk.client.assist.AskAiGroupDirectory.Entry;
import com.huhutalk.client.assist.AskAiGroupDirectory.Outcome;
import com.huhutalk.client.assist.AskAiGroupDirectory.Result;
import com.huhutalk.client.assist.AskAiGroupDirectory.Scope;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link AskAiGroupDirectory} 的纯状态机测试：不启动 Minecraft、不发送网络包、不读写存档。
 *
 * <p>用合成的连接/玩家/页面作用域和真实的 {@link Request}/{@link Response} 记录类型模拟
 * {@code GroupChatPage.loadGroups} 与 {@code accept(... case LIST)} 的游标行为，覆盖单页、多页、
 * 迟到/外来/过期回执、缺频道、BUSY 有界重试、取消、页数上限和不完整分页。</p>
 */
public class AskAiGroupDirectoryTest {
    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_PLAYER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Scope SCOPE = new Scope("synthetic-connection|synthetic-level", PLAYER, "ask-ai:desktop");
    private static final Scope OTHER_SESSION =
            new Scope("other-connection|other-level", PLAYER, "ask-ai:desktop");
    private static final Scope OTHER_PLAYER_SCOPE =
            new Scope("synthetic-connection|synthetic-level", OTHER_PLAYER, "ask-ai:desktop");
    private static final Scope OTHER_PAGE = new Scope("synthetic-connection|synthetic-level", PLAYER, "group:other");
    private static final long NOW = 1_000_000_000L;
    private static final long TIMEOUT = 10_000_000_000L;

    private static final UUID ALPHA = uuid(1);
    private static final UUID BETA = uuid(2);

    @Test
    public void singlePageReturnsOnlyUuidAndNameAfterCompletion() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);

        assertNotNull(request);
        assertEquals(Action.LIST, request.action());
        assertNull("第一页没有 after 游标", request.group());
        assertEquals(attempt.requestId(), request.id());
        // 成员和消息随回执到达，但目录只应保留 UUID 与名称。
        Response receipt = new Response(request.id(), Status.OK, List.of(group(ALPHA, "Alpha")),
                List.of(new Member(Actor.player(PLAYER), "Player", null)),
                List.of(new Message(1, Actor.player(PLAYER), "secret message", 1)), false);

        Result result = AskAiGroupDirectory.accept(attempt, SCOPE, receipt, null, NOW + 1);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasDirectory());
        assertEquals(List.of(new Entry(ALPHA, "Alpha")), result.groups());
        assertTrue(attempt.complete());
        assertNull(attempt.requestId());
        assertEquals(0, attempt.groupCount());
    }

    @Test
    public void emptyDirectoryIsStillACompleteRead() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);

        Result result = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(request.id(), Status.OK, List.of(), List.of(), List.of(), false), null, NOW + 1);

        assertEquals(Outcome.OK, result.outcome());
        assertTrue(result.hasDirectory());
        assertEquals(List.of(), result.groups());
    }

    @Test
    public void multiplePagesFollowTheServerCursorAndPublishOnlyAtTheEnd() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);
        Result firstResult = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), true),
                null, NOW + 1);

        assertEquals(Outcome.PENDING, firstResult.outcome());
        assertFalse(firstResult.hasDirectory());
        assertEquals(List.of(), firstResult.groups());
        assertEquals(ALPHA, attempt.cursor());
        assertEquals(1, attempt.groupCount());
        assertNull(attempt.requestId());

        Request second = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 2);
        assertNotNull(second);
        assertNotEquals(first.id(), second.id());
        assertEquals("第二页以第一页最后一个群 UUID 作为 after 游标", ALPHA, second.group());

        Result secondResult = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(second.id(), Status.OK, List.of(group(BETA, "Beta")), List.of(), List.of(), false),
                null, NOW + 3);

        assertEquals(Outcome.OK, secondResult.outcome());
        assertEquals(List.of(new Entry(ALPHA, "Alpha"), new Entry(BETA, "Beta")), secondResult.groups());
        assertEquals(2, attempt.pages());
        assertEquals(0, attempt.groupCount());
    }

    @Test
    public void wrongRequestIdIsLateButDoesNotConsumeTheAttempt() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request request = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);

        Result late = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(UUID.randomUUID(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 1);

        assertEquals(Outcome.LATE, late.outcome());
        assertFalse(late.hasDirectory());
        assertEquals(List.of(), late.groups());
        assertEquals("正确回执仍应被接受", request.id(), attempt.requestId());

        Result accepted = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(request.id(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 2);
        assertEquals(Outcome.OK, accepted.outcome());
        assertEquals(List.of(new Entry(ALPHA, "Alpha")), accepted.groups());
    }

    @Test
    public void foreignSessionOrPlayerAndExpiredDeadlineAreRejected() {
        var sessionAttempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiGroupDirectory.nextRequest(sessionAttempt, SCOPE, NOW);

        Result otherSession = AskAiGroupDirectory.accept(sessionAttempt, OTHER_SESSION,
                new Response(sessionAttempt.requestId(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherSession.outcome());
        assertFalse(otherSession.hasDirectory());
        assertEquals(List.of(), otherSession.groups());
        assertTrue(sessionAttempt.failed());
        assertEquals(0, sessionAttempt.groupCount());
        assertNull(AskAiGroupDirectory.nextRequest(sessionAttempt, SCOPE, NOW + 2));

        var playerAttempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiGroupDirectory.nextRequest(playerAttempt, SCOPE, NOW);
        Result otherPlayer = AskAiGroupDirectory.accept(playerAttempt, OTHER_PLAYER_SCOPE,
                new Response(playerAttempt.requestId(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherPlayer.outcome());

        var pageAttempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        AskAiGroupDirectory.nextRequest(pageAttempt, SCOPE, NOW);
        Result otherPage = AskAiGroupDirectory.accept(pageAttempt, OTHER_PAGE,
                new Response(pageAttempt.requestId(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 1);
        assertEquals(Outcome.SESSION_LOST, otherPage.outcome());

        var expiredAttempt = AskAiGroupDirectory.begin(SCOPE, true, 100, NOW);
        AskAiGroupDirectory.nextRequest(expiredAttempt, SCOPE, NOW);
        Result expired = AskAiGroupDirectory.accept(expiredAttempt, SCOPE,
                new Response(expiredAttempt.requestId(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 101);
        assertEquals(Outcome.EXPIRED, expired.outcome());
        assertFalse(expired.hasDirectory());
        assertEquals(0, expiredAttempt.groupCount());
    }

    @Test
    public void missingChannelNeverCreatesOrSendsARequest() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, false, TIMEOUT, NOW);

        assertNull(AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW));
        assertNull(attempt.requestId());
        Result result = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(UUID.randomUUID(), Status.OK, List.of(group(ALPHA, "Alpha")),
                        List.of(), List.of(), false), null, NOW + 1);

        assertEquals(Outcome.MISSING_CHANNEL, result.outcome());
        assertFalse(result.hasDirectory());
        assertEquals(List.of(), result.groups());
        assertEquals(0, attempt.groupCount());
    }

    @Test
    public void failureAfterAPageNeverPublishesThePartialDirectory() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);
        Result pending = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), true),
                null, NOW + 1);
        assertEquals(Outcome.PENDING, pending.outcome());
        assertEquals(1, attempt.groupCount());

        Result failed = AskAiGroupDirectory.accept(attempt, SCOPE, null,
                new IllegalStateException("group list receipt timed out"), NOW + 2);

        assertEquals(Outcome.UNAVAILABLE, failed.outcome());
        assertFalse(failed.hasDirectory());
        assertEquals(List.of(), failed.groups());
        assertEquals("失败后临时表必须立即清空", 0, attempt.groupCount());
        assertNull(AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 3));
    }

    @Test
    public void nonOkStatusIsUnavailableAndDiscardsEarlierPages() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);
        AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), true),
                null, NOW + 1);

        Request second = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 2);
        Result denied = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(second.id(), Status.DENIED, List.of(), List.of(), List.of(), false),
                null, NOW + 3);

        assertEquals(Outcome.UNAVAILABLE, denied.outcome());
        assertEquals(List.of(), denied.groups());
        assertEquals(0, attempt.groupCount());
    }

    @Test
    public void emptyOrNonAdvancingPaginationFailsClosed() {
        var emptyMore = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(emptyMore, SCOPE, NOW);
        Result noProgress = AskAiGroupDirectory.accept(emptyMore, SCOPE,
                new Response(first.id(), Status.OK, List.of(), List.of(), List.of(), true), null, NOW + 1);
        assertEquals(Outcome.INVALID, noProgress.outcome());
        assertEquals(0, emptyMore.groupCount());

        var duplicatePage = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request pageOne = AskAiGroupDirectory.nextRequest(duplicatePage, SCOPE, NOW);
        AskAiGroupDirectory.accept(duplicatePage, SCOPE,
                new Response(pageOne.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), true),
                null, NOW + 1);
        Request pageTwo = AskAiGroupDirectory.nextRequest(duplicatePage, SCOPE, NOW + 2);
        Result repeated = AskAiGroupDirectory.accept(duplicatePage, SCOPE,
                new Response(pageTwo.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), false),
                null, NOW + 3);
        assertEquals(Outcome.INVALID, repeated.outcome());
        assertEquals(List.of(), repeated.groups());
        assertEquals(0, duplicatePage.groupCount());

        var regressedPage = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request regressionOne = AskAiGroupDirectory.nextRequest(regressedPage, SCOPE, NOW);
        AskAiGroupDirectory.accept(regressedPage, SCOPE,
                new Response(regressionOne.id(), Status.OK, List.of(group(BETA, "Beta")), List.of(), List.of(), true),
                null, NOW + 1);
        Request regressionTwo = AskAiGroupDirectory.nextRequest(regressedPage, SCOPE, NOW + 2);
        Result regressed = AskAiGroupDirectory.accept(regressedPage, SCOPE,
                new Response(regressionTwo.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), false),
                null, NOW + 3);
        assertEquals(Outcome.INVALID, regressed.outcome());
    }

    @Test
    public void repeatedSendIsRefusedWhileARequestIsOutstanding() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);
        assertNotNull(first);

        assertNull("唯一未决 UUID 期间不得重复发送",
                AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 1));
        assertEquals(first.id(), attempt.requestId());
    }

    @Test
    public void busyRetriesAreBoundedAndReuseTheSameRequestId() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);

        Result busy = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.BUSY, List.of(), List.of(), List.of(), false), null, NOW + 1);
        assertEquals(Outcome.RETRY, busy.outcome());
        assertNull(attempt.requestId());

        assertNull("重发间隔未到时不发送", AskAiGroupDirectory.nextRequest(attempt, SCOPE,
                NOW + 1 + AskAiGroupDirectory.BUSY_RETRY_DELAY_NANOS / 2));
        Request retryOne = AskAiGroupDirectory.nextRequest(attempt, SCOPE,
                NOW + 1 + AskAiGroupDirectory.BUSY_RETRY_DELAY_NANOS);
        assertNotNull(retryOne);
        assertEquals("BUSY 重试用同一请求 UUID", first.id(), retryOne.id());
        assertEquals("BUSY 不推进游标", null, retryOne.group());

        Result busyAgain = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(retryOne.id(), Status.BUSY, List.of(), List.of(), List.of(), false), null,
                NOW + 2 + AskAiGroupDirectory.BUSY_RETRY_DELAY_NANOS);
        assertEquals(Outcome.RETRY, busyAgain.outcome());

        Request retryTwo = AskAiGroupDirectory.nextRequest(attempt, SCOPE,
                NOW + 2 + AskAiGroupDirectory.BUSY_RETRY_DELAY_NANOS * 2);
        assertNotNull(retryTwo);
        assertEquals(first.id(), retryTwo.id());

        Result exhausted = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(retryTwo.id(), Status.BUSY, List.of(), List.of(), List.of(), false), null,
                NOW + 3 + AskAiGroupDirectory.BUSY_RETRY_DELAY_NANOS * 2);
        assertEquals(Outcome.UNAVAILABLE, exhausted.outcome());
        assertEquals(List.of(), exhausted.groups());
        assertNull(attempt.requestId());
        assertNull(AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 4));
    }

    @Test
    public void cancelDiscardsPartialPagesAndStopsTheAttempt() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Request first = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW);
        AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), true),
                null, NOW + 1);
        assertEquals(1, attempt.groupCount());

        AskAiGroupDirectory.cancel(attempt);

        assertTrue(attempt.cancelled());
        assertEquals(0, attempt.groupCount());
        assertNull(attempt.requestId());
        assertNull(AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + 2));
        Result cancelled = AskAiGroupDirectory.accept(attempt, SCOPE,
                new Response(first.id(), Status.OK, List.of(group(ALPHA, "Alpha")), List.of(), List.of(), false),
                null, NOW + 3);
        assertEquals(Outcome.CANCELLED, cancelled.outcome());
        assertEquals(List.of(), cancelled.groups());
    }

    @Test
    public void clientPageCapStopsWithoutPublishingTheCollectedPrefix() {
        var attempt = AskAiGroupDirectory.begin(SCOPE, true, TIMEOUT, NOW);
        Result result = null;
        for (int page = 0; page < AskAiGroupDirectory.MAX_PAGES; page++) {
            Request request = AskAiGroupDirectory.nextRequest(attempt, SCOPE, NOW + page * 2L);
            assertNotNull("第 " + page + " 页应可发送", request);
            result = AskAiGroupDirectory.accept(attempt, SCOPE,
                    new Response(request.id(), Status.OK, List.of(group(uuid(page + 1L), "Group " + page)),
                            List.of(), List.of(), true),
                    null, NOW + page * 2L + 1);
        }

        assertNotNull(result);
        assertEquals(Outcome.CAP, result.outcome());
        assertFalse(result.hasDirectory());
        assertEquals(List.of(), result.groups());
        assertEquals(0, attempt.groupCount());
        assertTrue(attempt.failed());
    }

    private static Group group(UUID id, String name) {
        return new Group(id, name, List.of(new Member(Actor.player(PLAYER), "Player", null)));
    }

    private static UUID uuid(long value) {
        return new UUID(0L, value);
    }
}
