package com.huhutalk.core.voice;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceExpression;
import com.huhutalk.common.voice.VoiceMessage;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.core.archive.ArchiveAccess;
import com.huhutalk.core.archive.ArchiveService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 语音消息服务端主路径：手动合成、落盘、鉴权、去重与有界分块读取。
 *
 * <h2>冻结接口</h2>
 * <pre>
 * VoiceMessageService.handle(ServerPlayer, VoiceProtocol.Request, Consumer&lt;VoiceProtocol.Response&gt;)
 * VoiceMessageService.onPlayerGone(UUID)
 * VoiceMessageService.onServerStopping(MinecraftServer)
 * </pre>
 * <p>{@code handle} 由网络层在服务端主线程调用；所有回调也只在主线程执行。下一张卡
 * 的客户端 handler 只需把每个 {@link VoiceProtocol.Response} 编码成
 * {@link com.huhutalk.network.S2CVoiceMessagePacket}。</p>
 *
 * <h2>流程</h2>
 * <ul>
 *   <li><b>SYNTHESIZE</b>：先在后台 {@code VoiceAssetStore.read} 判断是否已存在；
 *       仅当明确 {@code NOT_FOUND} 才回主线程重新校验身份并在主线程调用
 *       {@code QwenTtsClient.synthesize}（捕获 TLM 凭据快照），后台 save，主线程送
 *       READY。已有记录直接返回同 ref，不重新付费。</li>
 *   <li><b>READ</b>：只从 store 读取；任何情况下都不会重新合成。读取成功后按
 *       {@value VoiceProtocol#MAX_CHUNK_BYTES} 字节顺序发送 READY + CHUNK。</li>
 * </ul>
 *
 * <h2>线程与资源</h2>
 * <ul>
 *   <li>每服务器一个共享 {@link VoiceAssetStore}、一个共享 {@link QwenTtsClient}、
 *       一个有界 I/O 线程池；状态按 server 实例隔离，不跨世界静态串联。</li>
 *   <li>主线程不做 HTTP/磁盘；凭据解析由 {@code synthesize} 在调用线程（主线程）
 *       完成，后台只持有快照。</li>
 *   <li>每玩家 15 秒合成间隔、至多 1 个合成 inflight、READ 至少 5 tick 间隔且同一
 *       玩家一次 READ 未发完前不再接受第二次；每服务器至多 4 个后台读取任务。</li>
 *   <li>收包与异步完成投递前都复查“当前连接 + 当前 owner/maid 归属 + 世界 id”；
 *       登出/停服取消挂起 future 并清状态。</li>
 * </ul>
 */
public final class VoiceMessageService {

    /** 手动 SYNTHESIZE 的唯一文本；不经过 LLM，不触发 TLM 自动 TTS。 */
    public static final String TEST_SENTENCE = "主人，语音消息已经准备好了。";
    public static final long SYNTHESIS_COOLDOWN_MILLIS = 15_000L;
    public static final int READ_MIN_TICKS = 5;
    public static final int MAX_BACKGROUND_READS_PER_SERVER = 4;

    private static final AtomicLong LOCAL_REQUEST_SEQUENCE = new AtomicLong();

    private static final int IO_THREADS = 2;
    private static final int IO_QUEUE_CAPACITY = 32;
    private static final Path STORE_SUBDIR = Path.of("data", "huhutalk_voice");

    /** 只由服务端主线程访问；key 精确到 server 实例。 */
    private static final Map<MinecraftServer, State> STATES = new HashMap<>();

    private VoiceMessageService() {
    }

    /**
     * 处理一条已通过协议校验的语音请求。<b>必须在服务端主线程调用。</b>
     *
     * @param sink 响应回调；所有调用都发生在主线程
     */
    public static void handle(ServerPlayer player, VoiceProtocol.Request request,
                              Consumer<VoiceProtocol.Response> sink) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(sink, "sink");
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> handle(player, request, sink));
            return;
        }

        State state = STATES.get(server);
        if (state == null) {
            try {
                state = new State(server);
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.error("[HuhuTalk] cannot initialise voice service state");
                emit(sink, error(request, request.expectedServerWorldId(),
                        VoiceProtocol.ErrorCode.INTERNAL));
                return;
            }
            STATES.put(server, state);
        }

        try {
            if (request.operation() == VoiceProtocol.Operation.SYNTHESIZE) {
                handleSynthesize(state, player, request, sink);
            } else {
                handleRead(state, player, request, sink);
            }
        } catch (RuntimeException exception) {
            // 只记录固定类别，不把 Throwable.getMessage / stack / key 送给客户端。
            HuhuTalk.LOGGER.error("[HuhuTalk] unexpected voice request failure for {}",
                    player.getUUID());
            emit(sink, VoiceProtocol.Response.error(request.requestId(), request.maidStableId(),
                    request.messageId(), request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.INTERNAL));
        }
    }

    /**
     * 供后续 tool/上传服务调用的合成入口：复用既有 READ 查找、15 秒限频、有界
     * I/O、鉴权与幂等链路，但把<b>本次调用显式传入的 text</b> 一直传到落盘，绝不读取
     * 可变全局文本。回调与其他入口一样只在主线程执行。
     */
    public static void synthesizeMessage(ServerPlayer player, String maidStableId,
                                         String messageId, String text,
                                         Consumer<VoiceProtocol.Response> sink) {
        synthesizeMessage(player, maidStableId, messageId, text, "", sink);
    }

    /**
     * 带可选场景 instruction 的合成入口。instruction 只在本次调用内规范化并不可变地
     * 传到 HTTP，<b>不</b>写入存档 text。本轮 instruction 非空（规范化后仍非空）时
     * <b>完整取代</b>保存的默认场景；为空时才沿用联系人覆盖 &gt; 全局默认 &gt; 空串的
     * 现有回退。旧重载等价于空 instruction，仍走默认回退。
     */
    public static void synthesizeMessage(ServerPlayer player, String maidStableId,
                                         String messageId, String text, String instruction,
                                         Consumer<VoiceProtocol.Response> sink) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(sink, "sink");
        String requestedText = text;
        String requestedInstruction = instruction;
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            server.execute(() -> synthesizeMessage(player, maidStableId, messageId,
                    requestedText, requestedInstruction, sink));
            return;
        }
        State state = stateFor(server);
        if (state == null) {
            return;
        }
        String worldId;
        try {
            worldId = state.worldId();
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.error("[HuhuTalk] cannot resolve voice world id");
            return;
        }
        VoiceProtocol.Request request;
        String verifiedText;
        String verifiedInstruction;
        try {
            request = localRequest(worldId, maidStableId, messageId);
            verifiedText = QwenTtsClient.validateText(requestedText);
            verifiedInstruction = VoiceExpression.normalizeInstruction(requestedInstruction);
        } catch (VoiceException exception) {
            emitLocalError(sink, worldId, maidStableId, messageId,
                    mapSynthesisError(exception.code()));
            return;
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] rejected local voice synthesis parameters");
            return;
        }
        synthesizeText(state, player, request, sink, verifiedText, verifiedInstruction);
    }

    /** Synthesize with the same settings and owner rate limit, without creating a private message. */
    public static CompletableFuture<byte[]> synthesizeGroupAudio(MinecraftServer server, UUID owner,
                                                                  String maidId, String text) {
        if (!server.isSameThread()) throw new IllegalStateException("Group synthesis requires the server thread");
        var state = stateFor(server);
        if (state == null) throw new VoiceException(VoiceException.Code.IO, "Voice service unavailable");
        String spoken = QwenTtsClient.validateText(text);
        var playerState = playerState(state, owner);
        long now = System.nanoTime();
        if (synthesisLimited(playerState, now)) {
            throw new VoiceException(VoiceException.Code.BUSY, "Voice synthesis rate limited");
        }
        var future = synthesizeConfigured(server, owner, maidId, spoken, "");
        playerState.synthesisInflight = true;
        playerState.lastSynthesisNanos = now;
        playerState.synthesisFuture = future;
        var result = new CompletableFuture<byte[]>();
        future.whenComplete((audio, failure) -> post(state, () -> {
            clearSynthesis(state, owner, playerState, future);
            if (failure == null) result.complete(audio.mp3());
            else result.completeExceptionally(failure);
        }, () -> result.completeExceptionally(new VoiceException(VoiceException.Code.IO, "Voice server unavailable"))));
        return result;
    }

    /**
     * 保存一条玩家 WAV 原声：不读 key、不调用 TTS、不触发 LLM，也不向客户端推送
     * 音频分块。WAV 在后台严格校验后落盘，回调只回 READY(ref,text) 或 ERROR。
     */
    public static void saveRecording(ServerPlayer player, String maidStableId,
                                     String messageId, String text, byte[] wav,
                                     Consumer<VoiceProtocol.Response> sink) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(sink, "sink");
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        if (!server.isSameThread()) {
            byte[] boundedCopy = copyBounded(wav);
            server.execute(() -> saveRecording(player, maidStableId, messageId, text,
                    boundedCopy, sink));
            return;
        }
        State state = stateFor(server);
        if (state == null) {
            return;
        }
        String worldId;
        try {
            worldId = state.worldId();
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.error("[HuhuTalk] cannot resolve voice world id");
            return;
        }
        VoiceProtocol.Request request;
        try {
            request = localRequest(worldId, maidStableId, messageId);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] rejected local voice recording parameters");
            return;
        }
        String safeText;
        try {
            safeText = normalizeRecordingText(text);
        } catch (VoiceException exception) {
            emit(sink, error(request, worldId, mapError(exception.code())));
            return;
        }
        if (wav == null || wav.length == 0) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.AUDIO_CORRUPT));
            return;
        }
        if (wav.length > VoiceAssetStore.MAX_AUDIO_BYTES) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.AUDIO_TOO_LARGE));
            return;
        }
        if (!VoiceAudioInfo.looksLikeWav(wav)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.AUDIO_CORRUPT));
            return;
        }
        // 调用前复制有界 WAV，避免后台任务持有调用方可变数组。
        byte[] audio = wav.clone();
        if (!mayRead(state, player, maidStableId)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.NO_PERMISSION));
            return;
        }
        if (!tryAcquireReadSlot(state)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.BUSY));
            return;
        }

        UUID owner = player.getUUID();
        String maid = maidStableId;
        try {
            state.io.execute(() -> {
                Outcome outcome = saveRecordingAsset(state, worldId, owner, maid,
                        messageId, safeText, audio);
                post(state, () -> finishSaveRecording(state, player, request, sink, outcome),
                        () -> releaseReadSlot(state));
            });
        } catch (RejectedExecutionException exception) {
            releaseReadSlot(state);
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.BUSY));
        }
    }

    /** 玩家登出：取消其挂起合成并清状态；后台读取完成时会因连接/状态不匹配被丢弃。 */
    public static void onPlayerGone(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (State state : STATES.values()) {
            PlayerState playerState = state.players.remove(playerId);
            if (playerState != null) {
                cancel(playerState);
            }
        }
    }

    /** 停服：取消所有挂起任务、关闭自有 I/O 执行器并移除本 server 实例状态。 */
    public static void onServerStopping(MinecraftServer server) {
        if (server == null) {
            return;
        }
        State state = STATES.remove(server);
        if (state == null) {
            return;
        }
        for (PlayerState playerState : state.players.values()) {
            cancel(playerState);
        }
        state.players.clear();
        state.io.shutdownNow();
    }

    // ------------------------------------------------------------------
    // SYNTHESIZE
    // ------------------------------------------------------------------

    private static void handleSynthesize(State state, ServerPlayer player,
                                         VoiceProtocol.Request request,
                                         Consumer<VoiceProtocol.Response> sink) {
        synthesizeText(state, player, request, sink, TEST_SENTENCE, "");
    }

    private static void synthesizeText(State state, ServerPlayer player,
                                       VoiceProtocol.Request request,
                                       Consumer<VoiceProtocol.Response> sink,
                                       String text, String instruction) {
        if (!mayRead(state, player, request.maidStableId())) {
            emit(sink, error(request, request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.NO_PERMISSION));
            return;
        }
        String worldId;
        try {
            // originWorldId 属于 ArchiveService 的主线程契约；每 server 只解析一次并缓存，
            // 之后的语音 store/HTTP 工作全部在后台线程，主线程不再触碰磁盘。
            worldId = state.worldId();
        } catch (RuntimeException exception) {
            emit(sink, error(request, request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.INTERNAL));
            return;
        }
        // 世界握手：expected 不匹配时先回带实际 worldId 的 STALE_WORLD，
        // 不读库、不合成、不产生费用，客户端据此学习后以新 requestId 重发。
        if (!request.expectedServerWorldId().equals(worldId)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        if (!tryAcquireReadSlot(state)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.BUSY));
            return;
        }

        UUID owner = player.getUUID();
        PlayerState playerState = playerState(state, owner);
        String maid = request.maidStableId();
        String messageId = request.messageId();
        String expectedWorldId = request.expectedServerWorldId();
        try {
            state.io.execute(() -> {
                Outcome outcome = lookup(state, worldId, owner, maid, messageId);
                post(state, () -> finishSynthesisLookup(state, player, playerState,
                        request, sink, outcome, text, instruction), () -> releaseReadSlot(state));
            });
        } catch (RejectedExecutionException exception) {
            releaseReadSlot(state);
            emit(sink, error(request, expectedWorldId, VoiceProtocol.ErrorCode.BUSY));
        }
    }

    private static void finishSynthesisLookup(State state, ServerPlayer player,
                                               PlayerState playerState,
                                               VoiceProtocol.Request request,
                                               Consumer<VoiceProtocol.Response> sink,
                                               Outcome outcome,
                                               String text, String instruction) {
        releaseReadSlot(state);
        if (!isCurrentState(state) || state.players.get(player.getUUID()) != playerState) {
            return;
        }
        if (!deliverable(state, player, request)) {
            return;
        }
        if (outcome.error != null) {
            if (outcome.error == VoiceException.Code.NOT_FOUND) {
                startSynthesis(state, player, playerState, request, sink, outcome.worldId,
                        text, instruction);
                return;
            }
            emit(sink, error(request, worldOrExpected(outcome.worldId, request),
                    mapError(outcome.error)));
            return;
        }
        if (!request.expectedServerWorldId().equals(outcome.worldId)) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        // 同一 messageId 已绑定另一段文本：显式拒绝，不静默复用旧语音。
        if (!text.equals(outcome.message.text())) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.CONFLICT));
            return;
        }
        ready(sink, request, outcome);
    }

    private static void startSynthesis(State state, ServerPlayer player,
                                       PlayerState playerState,
                                       VoiceProtocol.Request request,
                                       Consumer<VoiceProtocol.Response> sink,
                                       String worldId,
                                       String text, String instruction) {
        if (!deliverable(state, player, request)) {
            return;
        }
        if (!request.expectedServerWorldId().equals(worldId)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        long now = System.nanoTime();
        if (synthesisLimited(playerState, now)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.RATE_LIMITED));
            return;
        }

        UUID owner = player.getUUID();
        String maid = request.maidStableId();
        CompletableFuture<QwenTtsClient.VoiceSynthesis> future;
        try {
            future = synthesizeConfigured(state.server, owner, maid, text, instruction);
        } catch (VoiceException exception) {
            emit(sink, error(request, worldId, mapSynthesisError(exception.code())));
            return;
        } catch (RuntimeException exception) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.SYNTHESIS_FAILED));
            return;
        }
        playerState.synthesisInflight = true;
        playerState.lastSynthesisNanos = now;
        playerState.synthesisFuture = future;
        emit(sink, VoiceProtocol.Response.generating(request.requestId(),
                request.maidStableId(), request.messageId(), worldId));

        String messageId = request.messageId();
        future.whenComplete((synthesis, failure) -> {
            if (future.isCancelled()) {
                post(state, () -> clearSynthesis(state, player.getUUID(), playerState, future), null);
                return;
            }
            if (failure != null) {
                VoiceException.Code code = voiceCode(failure);
                post(state, () -> finishSynthesisFailure(state, player, playerState,
                        request, sink, worldId, future, code), null);
                return;
            }
            byte[] mp3;
            try {
                mp3 = synthesis.mp3();
            } catch (RuntimeException exception) {
                post(state, () -> finishSynthesisFailure(state, player, playerState,
                        request, sink, worldId, future, null), null);
                return;
            }
            try {
                state.io.execute(() -> {
                    Outcome outcome = synthesizeAndSave(state, owner, maid, messageId,
                            text, mp3, worldId);
                    post(state, () -> finishSynthesis(state, player, playerState,
                            request, sink, future, outcome), null);
                });
            } catch (RejectedExecutionException exception) {
                post(state, () -> finishSynthesisFailure(state, player, playerState,
                        request, sink, worldId, future, VoiceException.Code.BUSY), null);
            }
        });
    }

    private static boolean synthesisLimited(PlayerState state, long now) {
        return state.synthesisInflight || (state.lastSynthesisNanos != 0L
                && now - state.lastSynthesisNanos < TimeUnit.MILLISECONDS.toNanos(SYNTHESIS_COOLDOWN_MILLIS));
    }

    private static CompletableFuture<QwenTtsClient.VoiceSynthesis> synthesizeConfigured(
            MinecraftServer server, UUID owner, String maid, String text, String instruction) {
        var client = VoiceSettingsService.client(server);
        String voice = VoiceSettingsService.resolveVoiceId(server, owner, maid);
        String fallback = VoiceSettingsService.resolveInstruction(server, owner, maid);
        String style = VoiceExpression.normalizeInstruction(instruction);
        return client.synthesize(text, voice, style.isEmpty() ? fallback : style);
    }

    private static Outcome synthesizeAndSave(State state, UUID owner, String maid,
                                             String messageId, String text, byte[] mp3,
                                             String worldId) {
        try {
            VoiceAudioInfo info = VoiceAudioInfo.parse(mp3);
            VoiceMessage message = state.store.save(messageId, owner, maid,
                    text, System.currentTimeMillis(), mp3);
            return Outcome.found(message, info, worldId, null);
        } catch (VoiceException exception) {
            return Outcome.failure(exception.code(), worldId);
        } catch (RuntimeException exception) {
            return Outcome.failure(VoiceException.Code.IO, worldId);
        }
    }

    private static Outcome saveRecordingAsset(State state, String worldId, UUID owner,
                                              String maid, String messageId, String text,
                                              byte[] wav) {
        try {
            // 持久化查重：同一 owner+maid+messageId 已存在时不再 READY，避免重连/重启重放
            // 触发第二次客户端投递或 LLM。Store.save 自身的幂等语义保持不变（女仆合成仍用它）。
            try {
                state.store.read(owner, maid, messageId);
                return Outcome.failure(VoiceException.Code.CONFLICT, worldId);
            } catch (VoiceException missing) {
                if (missing.code() != VoiceException.Code.NOT_FOUND) {
                    return Outcome.failure(missing.code(), worldId);
                }
            }
            if (!VoiceAudioInfo.looksLikeWav(wav)) {
                return Outcome.failure(VoiceException.Code.AUDIO_INVALID, worldId);
            }
            VoiceAudioInfo info = VoiceAudioInfo.parseWav(wav);
            VoiceMessage message = state.store.save(messageId, owner, maid,
                    text, System.currentTimeMillis(), wav);
            return Outcome.found(message, info, worldId, null);
        } catch (VoiceException exception) {
            return Outcome.failure(exception.code(), worldId);
        } catch (RuntimeException exception) {
            // 后台绝不接触 Minecraft / 站点；未知运行时失败保守归为 IO。
            return Outcome.failure(VoiceException.Code.IO, worldId);
        }
    }

    private static void finishSynthesis(State state, ServerPlayer player,
                                        PlayerState playerState,
                                        VoiceProtocol.Request request,
                                        Consumer<VoiceProtocol.Response> sink,
                                        CompletableFuture<?> future,
                                        Outcome outcome) {
        clearSynthesis(state, player.getUUID(), playerState, future);
        if (!isCurrentState(state) || !deliverable(state, player, request)) {
            return;
        }
        if (outcome.error != null) {
            emit(sink, error(request, worldOrExpected(outcome.worldId, request),
                    mapError(outcome.error)));
            return;
        }
        if (!request.expectedServerWorldId().equals(outcome.worldId)) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        ready(sink, request, outcome);
    }

    private static void finishSynthesisFailure(State state, ServerPlayer player,
                                               PlayerState playerState,
                                               VoiceProtocol.Request request,
                                               Consumer<VoiceProtocol.Response> sink,
                                               String worldId,
                                               CompletableFuture<?> future,
                                               VoiceException.Code code) {
        clearSynthesis(state, player.getUUID(), playerState, future);
        if (!isCurrentState(state) || !deliverable(state, player, request)) {
            return;
        }
        emit(sink, error(request, worldOrExpected(worldId, request),
                code == null ? VoiceProtocol.ErrorCode.SYNTHESIS_FAILED
                        : mapSynthesisError(code)));
    }

    private static void clearSynthesis(State state, UUID owner,
                                       PlayerState playerState,
                                       CompletableFuture<?> future) {
        if (!isCurrentState(state)) {
            return;
        }
        PlayerState current = state.players.get(owner);
        if (current != playerState) {
            return;
        }
        if (playerState.synthesisFuture == future) {
            playerState.synthesisFuture = null;
            playerState.synthesisInflight = false;
        }
    }

    // ------------------------------------------------------------------
    // READ
    // ------------------------------------------------------------------

    private static void handleRead(State state, ServerPlayer player,
                                   VoiceProtocol.Request request,
                                   Consumer<VoiceProtocol.Response> sink) {
        PlayerState playerState = playerState(state, player.getUUID());
        long tick = state.server.getTickCount();
        if (playerState.readInflight
                || (playerState.lastReadTick != Long.MIN_VALUE
                && tick - playerState.lastReadTick < READ_MIN_TICKS)) {
            emit(sink, error(request, request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.RATE_LIMITED));
            return;
        }
        if (!mayRead(state, player, request.maidStableId())) {
            emit(sink, error(request, request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.NO_PERMISSION));
            return;
        }
        String worldId;
        try {
            // 只解析一次主线程 originWorldId；真正的音频读取/解析在后台。
            worldId = state.worldId();
        } catch (RuntimeException exception) {
            emit(sink, error(request, request.expectedServerWorldId(),
                    VoiceProtocol.ErrorCode.INTERNAL));
            return;
        }
        // READ 必须在任何后台音频读取之前核验世界，避免先读错世界资产再比较。
        if (!request.expectedServerWorldId().equals(worldId)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        if (!tryAcquireReadSlot(state)) {
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.BUSY));
            return;
        }

        playerState.readInflight = true;
        playerState.lastReadTick = tick;
        UUID owner = player.getUUID();
        String maid = request.maidStableId();
        String messageId = request.messageId();
        try {
            state.io.execute(() -> {
                Outcome outcome = readAsset(state, worldId, owner, maid, messageId);
                post(state, () -> finishRead(state, player, playerState,
                        request, sink, outcome), () -> {
                    playerState.readInflight = false;
                    releaseReadSlot(state);
                });
            });
        } catch (RejectedExecutionException exception) {
            playerState.readInflight = false;
            releaseReadSlot(state);
            emit(sink, error(request, worldId, VoiceProtocol.ErrorCode.BUSY));
        }
    }

    private static Outcome readAsset(State state, String worldId, UUID owner,
                                     String maid, String messageId) {
        try {
            VoiceAssetStore.VoiceAsset asset = state.store.read(owner, maid, messageId);
            byte[] audio = asset.audio();
            VoiceAudioInfo info = VoiceAudioInfo.parse(audio);
            return Outcome.found(asset.message(), info, worldId, audio);
        } catch (VoiceException exception) {
            return Outcome.failure(exception.code(), worldId);
        } catch (RuntimeException exception) {
            return Outcome.failure(VoiceException.Code.IO, worldId);
        }
    }

    private static void finishRead(State state, ServerPlayer player,
                                   PlayerState playerState,
                                   VoiceProtocol.Request request,
                                   Consumer<VoiceProtocol.Response> sink,
                                   Outcome outcome) {
        releaseReadSlot(state);
        if (!isCurrentState(state) || state.players.get(player.getUUID()) != playerState) {
            return;
        }
        playerState.readInflight = false;
        if (!deliverable(state, player, request)) {
            return;
        }
        if (outcome.error != null) {
            emit(sink, error(request, worldOrExpected(outcome.worldId, request),
                    mapError(outcome.error)));
            return;
        }
        if (!request.expectedServerWorldId().equals(outcome.worldId)) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        sendReadyAndChunks(sink, request, outcome);
    }

    /** 保存玩家原声：投递前再次核验状态/鉴权/连接/世界，只回 READY 或 ERROR。 */
    private static void finishSaveRecording(State state, ServerPlayer player,
                                            VoiceProtocol.Request request,
                                            Consumer<VoiceProtocol.Response> sink,
                                            Outcome outcome) {
        releaseReadSlot(state);
        if (!isCurrentState(state) || !deliverable(state, player, request)) {
            return;
        }
        if (outcome.error != null) {
            emit(sink, error(request, worldOrExpected(outcome.worldId, request),
                    mapError(outcome.error)));
            return;
        }
        if (!request.expectedServerWorldId().equals(outcome.worldId)) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.STALE_WORLD));
            return;
        }
        ready(sink, request, outcome);
    }

    // ------------------------------------------------------------------
    // 共用
    // ------------------------------------------------------------------

    private static void ready(Consumer<VoiceProtocol.Response> sink,
                              VoiceProtocol.Request request,
                              Outcome outcome) {
        VoiceMessageRef ref;
        try {
            ref = toRef(outcome.message, outcome.info, outcome.worldId);
        } catch (IllegalArgumentException exception) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.AUDIO_CORRUPT));
            return;
        }
        // 空文本 WAV 原样回传空串；不冒充识别出的文字，也不改变落盘文本。
        emit(sink, VoiceProtocol.Response.ready(request.requestId(), request.maidStableId(),
                outcome.worldId, outcome.message.text(), ref));
    }

    private static void sendReadyAndChunks(Consumer<VoiceProtocol.Response> sink,
                                           VoiceProtocol.Request request,
                                           Outcome outcome) {
        VoiceMessageRef ref;
        try {
            ref = toRef(outcome.message, outcome.info, outcome.worldId);
        } catch (IllegalArgumentException exception) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.AUDIO_CORRUPT));
            return;
        }
        byte[] audio = outcome.assetAudio();
        if (audio == null) {
            emit(sink, error(request, outcome.worldId, VoiceProtocol.ErrorCode.AUDIO_CORRUPT));
            return;
        }
        int chunks = VoiceProtocol.chunkCount(audio.length);
        emit(sink, VoiceProtocol.Response.ready(request.requestId(), request.maidStableId(),
                outcome.worldId, outcome.message.text(), ref));
        for (int index = 0; index < chunks; index++) {
            int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
            int length = Math.min(VoiceProtocol.MAX_CHUNK_BYTES, audio.length - start);
            byte[] chunk = Arrays.copyOfRange(audio, start, start + length);
            emit(sink, VoiceProtocol.Response.chunk(request.requestId(),
                    request.maidStableId(), outcome.worldId, ref, index, chunks, chunk));
        }
    }

    private static VoiceMessageRef toRef(VoiceMessage message, VoiceAudioInfo info, String worldId) {
        return new VoiceMessageRef(message.messageId(), message.contentHash(),
                message.byteSize(), info.durationMillis(), worldId);
    }

    private static Outcome lookup(State state, String worldId, UUID owner,
                                  String maid, String messageId) {
        try {
            VoiceAssetStore.VoiceAsset asset = state.store.read(owner, maid, messageId);
            VoiceAudioInfo info = VoiceAudioInfo.parse(asset.audio());
            return Outcome.found(asset.message(), info, worldId, null);
        } catch (VoiceException exception) {
            return Outcome.failure(exception.code(), worldId);
        } catch (RuntimeException exception) {
            return Outcome.failure(VoiceException.Code.IO, worldId);
        }
    }

    private static boolean mayRead(State state, ServerPlayer player, String maidStableId) {
        if (!isCurrentConnection(state, player)) {
            return false;
        }
        try {
            return ArchiveAccess.mayRead(state.server, player, maidStableId);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static boolean deliverable(State state, ServerPlayer player,
                                       VoiceProtocol.Request request) {
        return mayRead(state, player, request.maidStableId());
    }

    private static boolean isCurrentConnection(State state, ServerPlayer player) {
        if (player.getServer() != state.server) {
            return false;
        }
        return state.server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    private static boolean isCurrentState(State state) {
        return STATES.get(state.server) == state;
    }

    private static PlayerState playerState(State state, UUID owner) {
        return state.players.computeIfAbsent(owner, ignored -> new PlayerState());
    }

    private static boolean tryAcquireReadSlot(State state) {
        if (state.readTasks.get() >= MAX_BACKGROUND_READS_PER_SERVER) {
            return false;
        }
        state.readTasks.incrementAndGet();
        return true;
    }

    private static void releaseReadSlot(State state) {
        state.readTasks.decrementAndGet();
    }

    /**
     * 从后台线程把任务投递回主线程。若 server 已关闭导致投递失败，执行
     * {@code onPostFailure} 释放后台槽位（未持有槽位时传 {@code null}）。
     */
    private static void post(State state, Runnable task, Runnable onPostFailure) {
        try {
            state.server.execute(task);
        } catch (RuntimeException exception) {
            if (onPostFailure != null) {
                onPostFailure.run();
            }
        }
    }

    private static void cancel(PlayerState playerState) {
        CompletableFuture<?> future = playerState.synthesisFuture;
        playerState.synthesisFuture = null;
        playerState.synthesisInflight = false;
        playerState.readInflight = false;
        if (future != null) {
            future.cancel(true);
        }
    }

    private static State stateFor(MinecraftServer server) {
        State state = STATES.get(server);
        if (state == null) {
            try {
                state = new State(server);
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.error("[HuhuTalk] cannot initialise voice service state");
                return null;
            }
            STATES.put(server, state);
        }
        return state;
    }

    /** 为本地入口构造受控 requestId；所有身份字段仍由当前玩家/服务端推导。 */
    private static VoiceProtocol.Request localRequest(String worldId, String maidStableId,
                                                      String messageId) {
        String requestId = "local-" + Long.toHexString(System.nanoTime()) + "-"
                + LOCAL_REQUEST_SEQUENCE.incrementAndGet();
        return new VoiceProtocol.Request(requestId, maidStableId, messageId, worldId,
                VoiceProtocol.Operation.SYNTHESIZE);
    }

    private static void emitLocalError(Consumer<VoiceProtocol.Response> sink, String worldId,
                                       String maidStableId, String messageId,
                                       VoiceProtocol.ErrorCode code) {
        try {
            emit(sink, VoiceProtocol.Response.error(
                    "local-" + Long.toHexString(System.nanoTime()) + "-"
                            + LOCAL_REQUEST_SEQUENCE.incrementAndGet(),
                    maidStableId, messageId, worldId, code));
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped local voice error response");
        }
    }

    /** WAV 原声允许 null/空文本；非空时仍限制在统一 500 字符上限内。 */
    private static String normalizeRecordingText(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() > VoiceAssetStore.MAX_TEXT_CHARS) {
            throw new VoiceException(VoiceException.Code.TEXT_TOO_LONG,
                    "voice message text exceeds " + VoiceAssetStore.MAX_TEXT_CHARS
                            + " characters");
        }
        return text;
    }

    /** 主线程先做有界检查/复制；超限数组不在主线程复制，留给主路径报错。 */
    private static byte[] copyBounded(byte[] audio) {
        if (audio == null || audio.length > VoiceAssetStore.MAX_AUDIO_BYTES) {
            return audio;
        }
        return audio.clone();
    }

    private static VoiceProtocol.Response error(VoiceProtocol.Request request,
                                                String worldId,
                                                VoiceProtocol.ErrorCode code) {
        return VoiceProtocol.Response.error(request.requestId(), request.maidStableId(),
                request.messageId(), worldId, code);
    }

    private static String worldOrExpected(String worldId, VoiceProtocol.Request request) {
        return worldId == null ? request.expectedServerWorldId() : worldId;
    }

    private static void emit(Consumer<VoiceProtocol.Response> sink,
                             VoiceProtocol.Response response) {
        try {
            sink.accept(response);
        } catch (RuntimeException exception) {
            // 投递窗口内连接失效：丢弃并记录固定类型，不把异常内容外泄。
            HuhuTalk.LOGGER.warn("[HuhuTalk] dropped voice response: {}",
                    exception.getClass().getSimpleName());
        }
    }

    private static VoiceException.Code voiceCode(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException
                || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        if (current instanceof VoiceException voiceException) {
            return voiceException.code();
        }
        return null;
    }

    private static VoiceProtocol.ErrorCode mapError(VoiceException.Code code) {
        if (code == null) {
            return VoiceProtocol.ErrorCode.INTERNAL;
        }
        return switch (code) {
            case NOT_FOUND -> VoiceProtocol.ErrorCode.NOT_FOUND;
            case OWNERSHIP -> VoiceProtocol.ErrorCode.NO_PERMISSION;
            case AUDIO_EMPTY, AUDIO_INVALID, CORRUPT -> VoiceProtocol.ErrorCode.AUDIO_CORRUPT;
            case AUDIO_TOO_LARGE -> VoiceProtocol.ErrorCode.AUDIO_TOO_LARGE;
            case NO_CREDENTIALS -> VoiceProtocol.ErrorCode.NO_CREDENTIALS;
            case BUSY -> VoiceProtocol.ErrorCode.BUSY;
            case CONFLICT -> VoiceProtocol.ErrorCode.CONFLICT;
            case VALIDATION, INVALID_IDENTIFIER, UNSUPPORTED_SCHEMA ->
                    VoiceProtocol.ErrorCode.INVALID_REQUEST;
            default -> VoiceProtocol.ErrorCode.INTERNAL;
        };
    }

    private static VoiceProtocol.ErrorCode mapSynthesisError(VoiceException.Code code) {
        if (code == null) {
            return VoiceProtocol.ErrorCode.SYNTHESIS_FAILED;
        }
        return switch (code) {
            case NO_CREDENTIALS -> VoiceProtocol.ErrorCode.NO_CREDENTIALS;
            case BUSY -> VoiceProtocol.ErrorCode.BUSY;
            case AUDIO_EMPTY, AUDIO_INVALID -> VoiceProtocol.ErrorCode.AUDIO_CORRUPT;
            case AUDIO_TOO_LARGE -> VoiceProtocol.ErrorCode.AUDIO_TOO_LARGE;
            case CONFLICT -> VoiceProtocol.ErrorCode.CONFLICT;
            case VALIDATION, INVALID_IDENTIFIER, TEXT_EMPTY, TEXT_TOO_LONG ->
                    VoiceProtocol.ErrorCode.INVALID_REQUEST;
            default -> VoiceProtocol.ErrorCode.SYNTHESIS_FAILED;
        };
    }

    // ------------------------------------------------------------------
    // 每服务器 / 每玩家状态
    // ------------------------------------------------------------------

    private static final class State {
        private final MinecraftServer server;
        private final VoiceAssetStore store;
        private final ExecutorService io;
        private final Map<UUID, PlayerState> players = new HashMap<>();
        private final AtomicInteger readTasks = new AtomicInteger();
        private final String serverWorldId;

        private State(MinecraftServer server) {
            this.server = server;
            // ArchiveService.originWorldId 有主线程契约：State 只在主线程构造，
            // 在此解析一次并写入 final 字段；后台 lookup/save 只读构造时捕获的字符串。
            this.serverWorldId = ArchiveService.originWorldId(server);
            Path root = server.getWorldPath(LevelResource.ROOT).resolve(STORE_SUBDIR);
            this.store = new VoiceAssetStore(root);
            this.io = new ThreadPoolExecutor(
                    IO_THREADS, IO_THREADS, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(IO_QUEUE_CAPACITY),
                    runnable -> {
                        Thread thread = new Thread(runnable, "huhutalk-voice-io");
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
        }

        /** 不可变 originWorldId；仅在主线程构造 State 时解析，后台只读。 */
        private String worldId() {
            return serverWorldId;
        }
    }

    private static final class PlayerState {
        private long lastSynthesisNanos;
        private boolean synthesisInflight;
        private CompletableFuture<?> synthesisFuture;
        private long lastReadTick = Long.MIN_VALUE;
        private boolean readInflight;
    }

    private static final class Outcome {
        private final VoiceMessage message;
        private final VoiceAudioInfo info;
        private final String worldId;
        private final VoiceException.Code error;
        private final byte[] audio;

        private Outcome(VoiceMessage message, VoiceAudioInfo info, String worldId,
                        VoiceException.Code error, byte[] audio) {
            Objects.requireNonNull(worldId, "worldId");
            if (error == null) {
                Objects.requireNonNull(message, "message");
                Objects.requireNonNull(info, "info");
            }
            this.message = message;
            this.info = info;
            this.worldId = worldId;
            this.error = error;
            this.audio = audio == null ? null : audio.clone();
        }

        private static Outcome found(VoiceMessage message, VoiceAudioInfo info, String worldId,
                                     byte[] audio) {
            return new Outcome(message, info, worldId, null, audio);
        }

        private static Outcome failure(VoiceException.Code error, String worldId) {
            // 任何异常路径都必须带明确 code；未分类的运行时失败归为 IO，绝不返回假成功。
            VoiceException.Code code = error == null ? VoiceException.Code.IO : error;
            return new Outcome(null, null, worldId, code, null);
        }

        private byte[] assetAudio() {
            return audio == null ? null : audio.clone();
        }
    }
}
