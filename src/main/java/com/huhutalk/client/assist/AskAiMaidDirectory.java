package com.huhutalk.client.assist;

import com.huhutalk.client.social.SocialSettingsClient.Session;
import com.huhutalk.network.AskAiMaidDirectoryPayloads;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Request;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Status;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 问问 AI 桌面入口的女仆名/稳定 ID 只读目录，一次尝试一次回执。
 *
 * <h2>复用哪条路径</h2>
 * 服务端复用 {@code MaidContactBook} 的 owner 比较（与 {@code C2SRequestMaidListPacket} 的权威
 * 过滤一致），因此已加载、离线、死亡、关机等联系人都在目录里，且不会混入其他玩家。客户端只走
 * {@link AskAiMaidDirectoryPayloads} 新增的两个可选只读频道；群聊 CONTACTS 的“仅已加载女仆”名单
 * 与既有女仆列表包都不作为本目录来源。
 *
 * <h2>一次尝试的生命周期</h2>
 * {@link #begin} 固定本此尝试的 {@link Scope}（连接、玩家、页面作用域）并开始计时。
 * {@link #nextRequest} 在已有未决 nonce、已终止、已超时或作用域不符时返回 {@code null}，不会重复
 * 发送；请求 UUID 就是本次尝试的 nonce。{@link #accept} 只接受同一作用域、同一未决 nonce 且
 * 状态为 {@link Status#OK} 的回执；旧玩家、旧页面、旧 nonce（迟到回执）与超时一律拒绝，并在失败
 * 时清空临时表。功能还提供 {@link #read} 单次 future 入口，供后续卡片直接接入，不需要页面先
 * 持有状态机。该入口只保留一个全局未决候选，候选与返回的 future 绑定：成功、失败、超时或取
 * 消都会同步清空同一候选；迟到/无关 nonce 的回执不消耗当前尝试，回执玩家已不是本地玩家时按
 * 上下文变化失败关闭（不携带目录）。
 *
 * <h2>失败边界</h2>
 * 缺频道返回 {@link Outcome#MISSING_CHANNEL}；服务端 {@link Status#INCOMPLETE}（本人联系人超过
 * 上限）返回 {@link Outcome#INCOMPLETE}，{@link Status#INVALID} 返回 {@link Outcome#INVALID}，
 * 节流与其它失败返回 {@link Outcome#UNAVAILABLE}。任何失败都不携带部分目录。回执内条目再次
 * 校验 ID/名称边界并清洗显示名；越界、空名或重复 ID 都按 {@link Outcome#INVALID} 失败关闭。
 *
 * <p>本类只做客户端状态与回执校验，不接按钮、不渲染 UI、不写任何玩家数据，也不把目录发送到
 * Minecraft 之外的任何位置。</p>
 */
public final class AskAiMaidDirectory {

    /** 一次尝试的结局；只有 {@link #OK} 会携带完整目录。 */
    public enum Outcome {
        /** 完整目录（空目录代表当前没有联系人，不是失败）。 */
        OK,
        /** 当前连接没有目录请求/回执频道。 */
        MISSING_CHANNEL,
        /** 服务端拒绝、节流、出错或回执不可用；不携带部分目录。 */
        UNAVAILABLE,
        /** 本人联系人数量超过协议上限，服务端明确表示目录不完整。 */
        INCOMPLETE,
        /** 回执数据非法（越界 ID/名称、空名、重复 ID 或状态矛盾）。 */
        INVALID,
        /** 连接、玩家或页面作用域已经变化。 */
        SESSION_LOST,
        /** 回执 nonce 不属于当前未决请求，是迟到或其它尝试的回执。 */
        LATE,
        /** 本次尝试的时限已过。 */
        EXPIRED,
        /** 调用方已取消本次尝试。 */
        CANCELLED
    }

    /** 允许返回的目录条目：稳定 ID 与已清洗显示名。 */
    public record Entry(String stableId, String name) {
        public Entry {
            if (!AskAiMaidDirectoryPayloads.validStableId(stableId)) {
                throw new IllegalArgumentException("invalid stable id");
            }
            name = AskAiMaidDirectoryPayloads.sanitizeName(name);
            if (!AskAiMaidDirectoryPayloads.validName(name)) {
                throw new IllegalArgumentException("invalid display name");
            }
        }
    }

    /** 完整目录；空目录代表玩家当前没有任何女仆联系人，不是读取失败。 */
    public record Directory(List<Entry> entries) {
        public Directory {
            entries = List.copyOf(entries);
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

        /** 失败时永远为空；不会泄漏已收到的内容。 */
        public List<Entry> entries() {
            return directory == null ? List.of() : directory.entries();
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

    private static final AtomicLong NEXT_ATTEMPT = new AtomicLong();
    /**
     * 单次 future 入口的唯一未决尝试；与状态机共享同一 Attempt 语义。
     *
     * <p>同包测试可直接读取/清空该槽位；生产只经 {@link #read}、{@link #registerPending}、
     * {@link #receive} 与 {@link #cancel} 访问。</p>
     */
    static final AtomicReference<Pending> PENDING = new AtomicReference<>();

    private AskAiMaidDirectory() {
    }

    /** 一次专用读取尝试：固定作用域、一个未决 nonce、时限与终止标志。 */
    public static final class Attempt {
        private final long id;
        private final Scope scope;
        private final boolean channelAvailable;
        private final long deadline;
        private UUID pending;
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

        /** 当前未决请求 nonce；没有未决请求时为 {@code null}。 */
        public UUID requestId() {
            return pending;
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
        }
    }

    /** 纯入口：用给定作用域与默认超时开始一次尝试。 */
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

    /** 既有客户端能力查询：目录请求与回执频道都可用才可读取。 */
    public static boolean readChannelAvailable(Session session) {
        return session != null && session.connection() != null
                && NetworkRegistry.hasChannel(session.connection(), Request.TYPE.id())
                && NetworkRegistry.hasChannel(session.connection(), Reply.TYPE.id());
    }

    /**
     * 生成请求并登记为唯一未决 nonce，但不发送。已有未决请求、已终止、已超时、作用域不符或
     * 缺频道时返回 {@code null}，调用方不得据此重复发送。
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
            // 只有一个未决 nonce：不重复发送。
            return null;
        }
        UUID requestId = UUID.randomUUID();
        attempt.pending = requestId;
        return new Request(requestId);
    }

    /** 生产入口：核对当前会话后发送请求；无法发送时返回 {@code false}。 */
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
     * 校验回执并终止本次尝试。{@code currentScope} 由调用方按当前连接/玩家/页面重新取得；只有与
     * {@link Attempt#scope()} 完全相同才接受。失败、超时、状态不符或数据非法都会终结尝试并返回
     * 无目录结果。
     */
    public static Result accept(Attempt attempt, Scope currentScope, Reply receipt, Throwable failure,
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
        Status status = receipt.status();
        if (status == null) {
            attempt.abandon();
            return new Result(Outcome.INVALID, null);
        }
        switch (status) {
            case INCOMPLETE -> {
                attempt.abandon();
                return new Result(Outcome.INCOMPLETE, null);
            }
            case INVALID -> {
                attempt.abandon();
                return new Result(Outcome.INVALID, null);
            }
            case THROTTLED -> {
                attempt.abandon();
                return new Result(Outcome.UNAVAILABLE, null);
            }
            case OK -> {
                // 继续做数据校验。
            }
        }
        List<Contact> contacts = receipt.contacts();
        if (contacts == null || contacts.size() > AskAiMaidDirectoryPayloads.MAX_ENTRIES) {
            attempt.abandon();
            return new Result(Outcome.INCOMPLETE, null);
        }
        Map<String, Entry> entries = new LinkedHashMap<>();
        try {
            for (Contact contact : contacts) {
                if (contact == null || entries.containsKey(contact.stableId())) {
                    attempt.abandon();
                    return new Result(Outcome.INVALID, null);
                }
                entries.put(contact.stableId(), new Entry(contact.stableId(), contact.name()));
            }
        } catch (IllegalArgumentException exception) {
            // 回执数据越界/空名：显式失败关闭，不把部分条目当成目录。
            attempt.abandon();
            return new Result(Outcome.INVALID, null);
        }
        attempt.pending = null;
        attempt.complete = true;
        return new Result(Outcome.OK, new Directory(List.copyOf(entries.values())));
    }

    /** 生产入口：按当前客户端会话校验回执；会话已变化时按会话丢失处理。 */
    public static Result accept(Attempt attempt, Session session, Reply receipt, Throwable failure) {
        long now = System.nanoTime();
        if (attempt == null) {
            return accept(null, (Scope) null, receipt, failure, now);
        }
        if (session == null || session.player() == null || !session.equals(Session.current())) {
            return accept(attempt, null, receipt, failure, now);
        }
        return accept(attempt, scope(session, attempt.scope().key()), receipt, failure, now);
    }

    /** 取消本次尝试；未决 future 立即以 {@link Outcome#CANCELLED} 结束。 */
    public static void cancel(Attempt attempt) {
        if (attempt == null) {
            return;
        }
        attempt.cancelled = true;
        attempt.pending = null;
        Pending pending = PENDING.get();
        if (pending != null && pending.attempt == attempt && PENDING.compareAndSet(pending, null)) {
            pending.future.complete(new Result(Outcome.CANCELLED, null));
        }
    }

    /**
     * 单次 future 入口：开始一次尝试、发送请求并在回执/超时/取消时完成。调用方拿到
     * {@link Outcome#OK} 才可使用目录；其余结局都不携带部分数据。
     *
     * <p>唯一未决候选与返回的 future 绑定：future 一旦完成（回执、失败、超时）或被调用方取消，
     * 都会通过 {@code whenComplete} 同步把同一候选从 {@link #PENDING} 清掉，不会留下永久哨兵，
     * 之后的重试仍可正常登记。发送失败或抛出 {@link RuntimeException} 时，也用同一个 future 以
     * {@link Outcome#UNAVAILABLE} 结束，而不是另返回一个 future 让旧候选悬挂。</p>
     */
    public static CompletableFuture<Result> read(Session session, String key) {
        if (session == null || session.player() == null || !session.equals(Session.current())) {
            return CompletableFuture.completedFuture(new Result(Outcome.SESSION_LOST, null));
        }
        Scope scope = scope(session, key);
        boolean channelAvailable = readChannelAvailable(session);
        Attempt attempt = begin(scope, channelAvailable);
        if (!channelAvailable) {
            return CompletableFuture.completedFuture(new Result(Outcome.MISSING_CHANNEL, null));
        }
        CompletableFuture<Result> future = new CompletableFuture<>();
        Pending candidate = registerPending(attempt, future);
        if (candidate == null) {
            // 已有另一次尝试在等回执：本次不占用全局槽位，也不把重试吞成永久 pending。
            return CompletableFuture.completedFuture(new Result(Outcome.UNAVAILABLE, null));
        }
        try {
            if (!request(session, attempt)) {
                future.complete(new Result(Outcome.UNAVAILABLE, null));
            }
        } catch (RuntimeException exception) {
            future.complete(new Result(Outcome.UNAVAILABLE, null));
        }
        return future.completeOnTimeout(new Result(Outcome.EXPIRED, null),
                DEFAULT_TIMEOUT_NANOS, TimeUnit.NANOSECONDS);
    }

    /**
     * 登记唯一未决候选；future 的任何完成（含取消）都会清空同一候选。槽位已被占用时返回
     * {@code null} 且不改动既有候选。
     */
    static Pending registerPending(Attempt attempt, CompletableFuture<Result> future) {
        Objects.requireNonNull(attempt, "attempt");
        Objects.requireNonNull(future, "future");
        Pending candidate = new Pending(attempt, future);
        // 先挂清理再占槽：占槽成功后，任何线程完成 future 都会同步清掉同一候选。
        future.whenComplete((result, error) -> PENDING.compareAndSet(candidate, null));
        if (!PENDING.compareAndSet(null, candidate)) {
            return null;
        }
        return candidate;
    }

    /**
     * 网络处理器投递入口。只处理当前唯一未决尝试：先读候选而不清空，null/无关 nonce 的迟到或
     * 未请求回执直接忽略、不消耗当前尝试；nonce 命中后 CAS 同一候选为 null，再按本地玩家快照与
     * 作用域复验并完成 future。玩家/作用域已变化时以 {@link Outcome#SESSION_LOST} 失败关闭，
     * 不携带目录。
     */
    public static void receive(Player packetPlayer, Reply receipt, Throwable failure) {
        Pending candidate = PENDING.get();
        if (candidate == null) {
            // 没有未决尝试时连本地会话都不用取，未请求回执直接丢弃。
            return;
        }
        Session session = Session.current();
        boolean playerMatches = session != null && session.player() != null
                && session.player() == packetPlayer;
        Scope scope = playerMatches ? scope(session, candidate.attempt.scope().key()) : null;
        deliver(candidate, receipt, failure, playerMatches, scope, System.nanoTime());
    }

    /**
     * 与 {@link #receive(Player, Reply, Throwable)} 相同的状态机，读取当前唯一候选后交给
     * {@link #deliver}；便于同包测试确定性覆盖迟到/无关 nonce 与上下文变化。
     */
    static void receive(Reply receipt, Throwable failure, boolean playerMatches, Scope currentScope,
                        long now) {
        deliver(PENDING.get(), receipt, failure, playerMatches, currentScope, now);
    }

    /**
     * 对同一个候选做 nonce 判定、CAS 与完成；{@code candidate} 只读取一次，避免与新的尝试串槽。
     */
    private static void deliver(Pending candidate, Reply receipt, Throwable failure, boolean playerMatches,
                                Scope currentScope, long now) {
        if (candidate == null) {
            return;
        }
        if (failure == null) {
            UUID nonce = receipt == null ? null : receipt.request();
            if (nonce == null || !nonce.equals(candidate.attempt.requestId())) {
                // 迟到、旧尝试或未请求的回执：不消耗当前尝试。
                return;
            }
        }
        if (!PENDING.compareAndSet(candidate, null)) {
            // 已被超时/取消/另一投递处理。
            return;
        }
        // 玩家不一致时以 null 作用域复验，得到 SESSION_LOST 并终结本次尝试。
        Result result = accept(candidate.attempt, playerMatches ? currentScope : null, receipt, failure, now);
        candidate.future.complete(result);
    }

    /** 唯一未决尝试：同一 Attempt 与它的单次 future。 */
    record Pending(Attempt attempt, CompletableFuture<Result> future) {
    }
}
