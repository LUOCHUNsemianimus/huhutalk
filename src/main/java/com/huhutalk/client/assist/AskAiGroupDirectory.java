package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Response;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 问问 AI 桌面入口的群名/ID 只读目录，一次尝试分页读到底。
 *
 * <h2>走哪条既有路径</h2>
 * 每页都复用 {@link GroupChatPayloads.Request} 的 {@link Action#LIST}：请求的群 UUID 参数就是
 * “上一页最后一个群 UUID”游标，服务端 {@code GroupChatService} 先按玩家当前成员关系过滤
 * （{@code GroupChatStore.groups}），再返回最多一页和 {@code more}。本类不新增包类型，也不扩大
 * 协议限制；服务端一行不改。
 *
 * <h2>一次尝试的生命周期</h2>
 * {@link #begin} 固定本次尝试的 {@link Scope}（客户端连接、玩家、页面作用域）并开始计时。
 * 同一时刻只允许一个未决请求 UUID：{@link #nextRequest} 在已有未决请求时返回 {@code null}，
 * 不会重复发送。每页回执经 {@link #accept} 校验同一玩家、仍然存活的会话、请求 UUID、结果
 * {@link Status#OK}、游标前进和截止时间；只有最后一页 {@code more=false} 被接受后才把完整目录
 * 作为 {@link Result#OK} 返回。
 *
 * <h2>什么不会流出</h2>
 * 临时表只保存群 UUID 与群名。回执中的成员列表、候选人和全部消息内容都在本类立即丢弃，
 * 不写入临时表，也不进入结果。{@code GroupInboxClient.rows} 只是带消息的展示缓存，本类不读取、
 * 不写入，也不把它当权威名册。
 *
 * <h2>失败边界</h2>
 * 缺频道、缺页推进、错误状态、超时、页数上限、取消和会话/玩家变化都不会返回部分目录；
 * 临时表在终止时清空，调用方只能得到“不可用”。{@link Status#BUSY} 是服务端 100ms 同类动作
 * 限流的正常结果，只有它按 {@link #MAX_BUSY_RETRIES} 次、每次至少 {@link #BUSY_RETRY_DELAY_NANOS}
 * 的既有节奏重发同一 UUID；重试用尽后仍按不可用收尾。不会提高服务端限流或无限重发。
 *
 * <p>本类只做客户端状态与回执校验，不接按钮、不渲染 UI、不改变任何写路径；公开入口留给后续
 * 卡片以窄回调接入。</p>
 */
public final class AskAiGroupDirectory {

    /** 一次尝试的结局；只有 {@link #OK} 会携带完整目录。 */
    public enum Outcome {
        /** 已收到一页且仍有一页，等待继续发送。 */
        PENDING,
        /** 所有页都已收到，目录完整。 */
        OK,
        /** 服务端限流，允许在节奏窗口后用同一 UUID 重发。 */
        RETRY,
        /** 当前连接没有群列表请求/回执频道。 */
        MISSING_CHANNEL,
        /** 服务端拒绝、出错、超时失败或回执不可用；不携带部分目录。 */
        UNAVAILABLE,
        /** 回执页码/游标没有前进或页内数据不合法。 */
        INVALID,
        /** 连接、玩家或页面作用域已经变化。 */
        SESSION_LOST,
        /** 回执不属于当前未决 UUID，属于迟到或其它路径。 */
        LATE,
        /** 本次尝试的时限已过。 */
        EXPIRED,
        /** 调用方已取消本次尝试。 */
        CANCELLED,
        /** 已到客户端页数上限而服务端仍表示有下一页。 */
        CAP
    }

    /** 允许返回的群目录条目：只有稳定 UUID 与显示名。 */
    public record Entry(UUID id, String name) {
        public Entry {
            Objects.requireNonNull(id, "id");
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("group name must not be blank");
            }
        }
    }

    /** 完整目录；空目录代表玩家当前没有任何群，不是读取失败。 */
    public record Directory(List<Entry> groups) {
        public Directory {
            groups = List.copyOf(groups);
        }
    }

    /** 一次回执的投影结果；非 {@link Outcome#OK} 一律不携带目录。 */
    public record Result(Outcome outcome, Directory directory) {
        public Result {
            Objects.requireNonNull(outcome, "outcome");
            if (outcome == Outcome.OK) {
                Objects.requireNonNull(directory, "directory");
            } else if (directory != null) {
                throw new IllegalArgumentException("Only OK results carry a directory");
            }
        }

        /** 只有完整读完才是可用目录；空目录也算成功。 */
        public boolean hasDirectory() {
            return outcome == Outcome.OK;
        }

        /** 失败时永远为空；不会泄漏已收到的前几页。 */
        public List<Entry> groups() {
            return directory == null ? List.of() : directory.groups();
        }
    }

    /**
     * 本次尝试绑定的页面作用域。{@code session} 是客户端连接会话，{@code player} 是发起读取的
     * 当前玩家，{@code key} 由接入方提供（例如当前问问 AI 页面的窄作用域标识）。
     */
    public record Scope(Object session, Object player, String key) {
        public Scope {
            Objects.requireNonNull(session, "session");
            Objects.requireNonNull(player, "player");
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("scope key must not be blank");
            }
        }
    }

    /** 默认总时限；接入方可在测试或特殊页面传更短/更长的值。 */
    public static final long DEFAULT_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10);
    /** 客户端分页上限，避免无界读取；32 页即协议单页 32 条的上限边界。 */
    static final int MAX_PAGES = 32;
    /** 服务端同类动作 100ms 限流下的最保守重发间隔。 */
    static final long BUSY_RETRY_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(200);
    /** 每次尝试最多重发 2 次 BUSY，不无限重试。 */
    static final int MAX_BUSY_RETRIES = 2;

    private static final AtomicLong NEXT_ATTEMPT = new AtomicLong();

    private AskAiGroupDirectory() {
    }

    /**
     * 一次专用读取尝试。字段刻意保持窄：固定作用域、一个未决 UUID、游标、时限和只含
     * UUID/名称的临时表。
     */
    public static final class Attempt {
        private final long id;
        private final Scope scope;
        private final boolean channelAvailable;
        private final long deadline;
        private final Map<UUID, String> groups = new LinkedHashMap<>();
        private UUID pending;
        private UUID cursor;
        private UUID retryId;
        private long retryNotBefore;
        private int pages;
        private int busyRetries;
        private boolean complete;
        private boolean cancelled;
        private boolean failed;

        private Attempt(long id, Scope scope, boolean channelAvailable, long deadline) {
            this.id = id;
            this.scope = scope;
            this.channelAvailable = channelAvailable;
            this.deadline = deadline;
        }

        public long id() {
            return id;
        }

        public Scope scope() {
            return scope;
        }

        public boolean channelAvailable() {
            return channelAvailable;
        }

        public long deadline() {
            return deadline;
        }

        /** 当前唯一未决请求 UUID；没有未决请求时为 {@code null}。 */
        public UUID requestId() {
            return pending;
        }

        /** 已接受的最后一页最后一个群 UUID；第一页前为 {@code null}。 */
        public UUID cursor() {
            return cursor;
        }

        /** 已接受页数。 */
        public int pages() {
            return pages;
        }

        /** 临时表条目数；失败后为 0，供测试/诊断确认没有残留。 */
        public int groupCount() {
            return groups.size();
        }

        public boolean complete() {
            return complete;
        }

        public boolean cancelled() {
            return cancelled;
        }

        public boolean failed() {
            return failed;
        }

        private void abandon() {
            failed = true;
            pending = null;
            retryId = null;
            cursor = null;
            groups.clear();
        }
    }

    /** 纯入口：用给定作用域与超时开始一次尝试。 */
    public static Attempt begin(Scope scope, boolean channelAvailable) {
        return begin(scope, channelAvailable, DEFAULT_TIMEOUT_NANOS, System.nanoTime());
    }

    /** 测试/特殊页面可显式指定时限与当前时间。 */
    public static Attempt begin(Scope scope, boolean channelAvailable, long timeoutNanos, long now) {
        Objects.requireNonNull(scope, "scope");
        if (timeoutNanos <= 0) {
            throw new IllegalArgumentException("timeoutNanos must be positive");
        }
        long deadline = now + timeoutNanos;
        if (deadline < now) {
            deadline = Long.MAX_VALUE;
        }
        return new Attempt(NEXT_ATTEMPT.incrementAndGet(), scope, channelAvailable, deadline);
    }

    /** 生产入口：绑定当前客户端会话；调用方仍需在页面打开且存活时使用。 */
    public static Attempt begin(Session session, String key, boolean channelAvailable) {
        return begin(scope(session, key), channelAvailable);
    }

    /** 把客户端会话与页面作用域折叠成可比较的 {@link Scope}。 */
    public static Scope scope(Session session, String key) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(session.player(), "session player");
        return new Scope(session, session.player(), key);
    }

    /** 既有客户端能力查询：群列表请求与常规回执频道都可用才可读取。 */
    public static boolean readChannelAvailable(Session session) {
        return session != null && session.connection() != null
                && NetworkRegistry.hasChannel(session.connection(), Request.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(), Response.TYPE.id());
    }

    /**
     * 生成下一页请求并登记为唯一未决 UUID，但不发送。已有未决请求、已终止、已超时或尚未到
     * BUSY 重发窗口时返回 {@code null}，调用方不得据此重复发送。
     */
    public static Request nextRequest(Attempt attempt, Scope currentScope, long now) {
        if (attempt == null) {
            return null;
        }
        if (!attempt.channelAvailable) {
            attempt.abandon();
            return null;
        }
        if (currentScope == null || !currentScope.equals(attempt.scope)) {
            attempt.abandon();
            return null;
        }
        if (attempt.cancelled || attempt.complete || attempt.failed) {
            return null;
        }
        if (now - attempt.deadline > 0) {
            attempt.abandon();
            return null;
        }
        if (attempt.pending != null) {
            // 只有一个未决 UUID：不重复发送。
            return null;
        }
        if (attempt.retryId != null && now - attempt.retryNotBefore < 0) {
            return null;
        }
        UUID requestId = attempt.retryId == null ? UUID.randomUUID() : attempt.retryId;
        attempt.retryId = null;
        attempt.pending = requestId;
        // 与 GroupChatPage.loadGroups 完全一致：LIST 的 group 参数就是 after 游标。
        return new Request(requestId, Action.LIST, attempt.cursor, 0, "", List.of());
    }

    /** 生产入口：核对当前会话后发送下一页；无法发送时返回 {@code false}。 */
    public static boolean request(Session session, Attempt attempt) {
        if (attempt == null || !readChannelAvailable(session) || !session.equals(Session.current())) {
            return false;
        }
        Request request = nextRequest(attempt, scope(session, attempt.scope().key()), System.nanoTime());
        if (request == null) {
            return false;
        }
        PacketDistributor.sendToServer(request);
        return true;
    }

    /**
     * 校验一页回执并推进状态。{@code currentScope} 由调用方按当前连接/玩家/页面重新取得；
     * 只有与 {@link Attempt#scope()} 完全相同才接受。失败、超时、页数上限或非法推进都会清空
     * 临时表并返回无目录结果。
     */
    public static Result accept(Attempt attempt, Scope currentScope, Response receipt, Throwable failure,
                                long now) {
        if (attempt == null) {
            return new Result(Outcome.LATE, null);
        }
        if (attempt.cancelled) {
            return new Result(Outcome.CANCELLED, null);
        }
        if (currentScope == null || !currentScope.equals(attempt.scope)) {
            attempt.abandon();
            return new Result(Outcome.SESSION_LOST, null);
        }
        if (!attempt.channelAvailable) {
            attempt.abandon();
            return new Result(Outcome.MISSING_CHANNEL, null);
        }
        if (now - attempt.deadline > 0) {
            attempt.abandon();
            return new Result(Outcome.EXPIRED, null);
        }
        if (failure != null || receipt == null) {
            attempt.abandon();
            return new Result(Outcome.UNAVAILABLE, null);
        }
        if (attempt.failed) {
            return new Result(Outcome.UNAVAILABLE, null);
        }
        if (attempt.pending == null || !attempt.pending.equals(receipt.request())) {
            // 迟到、旧尝试或其它路径的回执：不消耗当前尝试。
            return new Result(Outcome.LATE, null);
        }
        if (receipt.status() != Status.OK) {
            attempt.pending = null;
            if (receipt.status() == Status.BUSY && attempt.busyRetries < MAX_BUSY_RETRIES) {
                attempt.busyRetries++;
                attempt.retryId = receipt.request();
                attempt.retryNotBefore = now + BUSY_RETRY_DELAY_NANOS;
                return new Result(Outcome.RETRY, null);
            }
            attempt.abandon();
            return new Result(Outcome.UNAVAILABLE, null);
        }

        List<Group> received = receipt.groups();
        UUID previous = attempt.cursor;
        UUID last = previous;
        for (Group group : received) {
            if (group == null || group.id() == null || group.name() == null || group.name().isBlank()) {
                attempt.abandon();
                return new Result(Outcome.INVALID, null);
            }
            // 服务端按 UUID 升序返回；要求严格前进，防止重复页或回退页被拼接。
            if (last != null && group.id().toString().compareTo(last.toString()) <= 0) {
                attempt.abandon();
                return new Result(Outcome.INVALID, null);
            }
            last = group.id();
        }
        if (receipt.more()) {
            if (received.isEmpty() || last == null || last.equals(previous)) {
                attempt.abandon();
                return new Result(Outcome.INVALID, null);
            }
            if (attempt.pages + 1 >= MAX_PAGES) {
                attempt.abandon();
                return new Result(Outcome.CAP, null);
            }
        }
        for (Group group : received) {
            // 只保留 UUID 与名称；成员、候选人和消息均不进入临时表。
            attempt.groups.put(group.id(), group.name());
        }
        attempt.pending = null;
        attempt.cursor = last;
        attempt.pages++;
        if (receipt.more()) {
            return new Result(Outcome.PENDING, null);
        }
        List<Entry> entries = attempt.groups.entrySet().stream()
                .map(entry -> new Entry(entry.getKey(), entry.getValue()))
                .toList();
        attempt.groups.clear();
        attempt.complete = true;
        return new Result(Outcome.OK, new Directory(entries));
    }

    /** 生产入口：按当前客户端会话校验回执；会话已变化时按会话丢失处理。 */
    public static Result accept(Attempt attempt, Session session, Response receipt, Throwable failure) {
        long now = System.nanoTime();
        if (attempt == null) {
            return accept(null, (Scope) null, receipt, failure, now);
        }
        if (session == null || session.player() == null || !session.equals(Session.current())) {
            return accept(attempt, null, receipt, failure, now);
        }
        return accept(attempt, scope(session, attempt.scope().key()), receipt, failure, now);
    }

    /** 取消本次尝试并立即丢弃临时表；之后的回执只会得到 {@link Outcome#CANCELLED}。 */
    public static void cancel(Attempt attempt) {
        if (attempt == null) {
            return;
        }
        attempt.cancelled = true;
        attempt.pending = null;
        attempt.retryId = null;
        attempt.groups.clear();
    }
}
