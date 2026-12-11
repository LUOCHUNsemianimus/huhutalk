package com.huhutalk.client.voice;

import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.init.HuhuTalkSounds;
import com.huhutalk.network.C2SVoiceMessagePacket;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.ChatPage;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;

/**
 * 客户端语音消息控制器（纯客户端状态机，主线程调用）。
 *
 * <p>只由显式 {@link #generate(String)} 触发云合成；{@link #read(String, VoiceMessageRef)}
 * 只读取已落盘音频，绝不自动改写 world 或重新合成。所有响应先按连接代次、请求 nonce、
 * maid/message/world/ref 身份匹配。旧响应直接丢弃；世界不符的错误可明确结束该次读取。
 * pending 最多 2 项（一次生成 + 一次读取）。</p>
 *
 * <p>生成状态：{@link GenerationState}；错误码为服务端 {@link VoiceProtocol.ErrorCode#name()}
 * 或客户端固定码 {@code TIMEOUT}/{@code SEND_FAILED}。</p>
 */
public final class VoiceMessageClient {

    public enum GenerationState {
        IDLE,
        GENERATING,
        READY,
        FAILED
    }

    private static final String BOOTSTRAP_WORLD = "voice-bootstrap";
    private static final long GENERATION_TIMEOUT_MS = 110_000L;
    private static final long READ_TIMEOUT_MS = 20_000L;
    private static final int MAX_READ_RETRIES = 2;
    private static final long READ_RETRY_DELAY_MS = 350L;

    private static long epoch;
    private static long sequence;
    private static long connectionNonce = ThreadLocalRandom.current().nextLong();
    private static GenerationState generationState = GenerationState.IDLE;
    private static String generationError;
    private static int revision;
    private static PendingGeneration generation;
    private static PendingRead read;

    private VoiceMessageClient() {
    }

    /** 显式生成一条新的语音消息（仅在用户操作时调用）。 */
    public static synchronized void generate(String maidId) {
        if (maidId == null || maidId.isBlank()) {
            return;
        }
        // 生成中再次点击不能丢掉原 pending：服务端 READY 回来时若 pending 已被替换，
        // 该响应会被当作过期结果丢弃，语音就不会落盘/出现在聊天页。只有当前没有
        // pending 时才接受新的手动生成请求。
        if (generation != null) {
            return;
        }
        generationError = null;
        PendingGeneration pending = new PendingGeneration(
                epoch, newRequestId(), maidId, newMessageId(), BOOTSTRAP_WORLD, false,
                System.currentTimeMillis() + GENERATION_TIMEOUT_MS);
        generation = pending;
        generationState = GenerationState.GENERATING;
        revision++;
        sendSynthesize(pending);
        PhoneOverlay.requestRedraw();
    }

    public static synchronized GenerationState generationState() {
        return generationState;
    }

    /** 稳定错误码；无错误时为 null。 */
    public static synchronized String generationError() {
        return generationError;
    }

    /** 状态/历史变化计数，供聊天页判断是否需要重绘或合并新语音。 */
    public static synchronized int revision() {
        return revision;
    }

    /**
     * 读取一条已持久化引用的音频字节。同一时间只保留一个读取；新的读取会取消旧的。
     * 返回的 future 被取消时立即移除 pending 并释放组装器。
     */
    public static synchronized CompletableFuture<byte[]> read(String maidId, VoiceMessageRef ref) {
        if (maidId == null || maidId.isBlank() || ref == null) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("voice read requires maid and ref"));
        }
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        PendingRead previous = read;
        read = null;
        if (previous != null) {
            previous.future.cancel(false);
        }
        PendingRead pending = new PendingRead(
                epoch, newRequestId(), maidId, ref,
                new VoiceChunkAssembler(ref), result,
                System.currentTimeMillis() + READ_TIMEOUT_MS);
        read = pending;
        result.whenComplete((bytes, failure) -> {
            if (result.isCancelled()) {
                cancelReadIfCurrent(pending);
            }
        });
        sendRead(pending);
        PhoneOverlay.requestRedraw();
        return result;
    }

    private static void sendRead(PendingRead pending) {
        pending.retryAt = 0;
        try {
            send(new VoiceProtocol.Request(pending.requestId, pending.maidId, pending.ref.messageId(),
                    pending.ref.serverWorldId(), VoiceProtocol.Operation.READ));
        } catch (RuntimeException exception) {
            failRead(pending, exception);
        }
    }

    /** 网络处理器投递入口；只有匹配当前 pending 的响应会改变状态。 */
    public static synchronized void onResponse(VoiceProtocol.Response response) {
        Objects.requireNonNull(response, "response");
        PendingGeneration pendingGeneration = generation;
        if (pendingGeneration != null
                && pendingGeneration.requestId.equals(response.requestId())) {
            if (matchesGeneration(pendingGeneration, response, connectionNonce)) {
                handleGeneration(pendingGeneration, response);
            }
            return;
        }
        PendingRead pendingRead = read;
        if (pendingRead != null && pendingRead.retryAt == 0 && pendingRead.requestId.equals(response.requestId())) {
            if (matchesRead(pendingRead, response)) {
                handleRead(pendingRead, response);
            }
        }
    }

    /**
     * 服务端主动投递的已持久化语音（女仆工具合成或玩家原声）。
     *
     * <p>与手动 generation/read pending 完全隔离：只追加历史并递增 revision，绝不自动
     * 播放。同一 messageId 重复投递不产生第二条记录、不重复未读/提示。女仆语音在非当前
     * 聊天页未读 +1；当前页但手机收起时沿用文字消息的界面外提示音。玩家侧不加未读/提示。</p>
     */
    public static synchronized void onDelivered(VoiceProtocol.Response response, boolean isPlayer) {
        Objects.requireNonNull(response, "response");
        if (response.status() != VoiceProtocol.Status.READY || response.ref() == null) {
            throw new IllegalArgumentException("delivered voice must be a READY response with ref");
        }
        String maidId = response.maidStableId();
        String text = response.text() == null ? "" : response.text();
        boolean added = ChatHistoryStorage.appendVoice(maidId, text, isPlayer, response.ref());
        if (!added) {
            return;
        }
        revision++;
        IPhonePage current = PhoneOverlay.getCurrentPage();
        boolean onCurrentChat = current instanceof ChatPage chatPage
                && chatPage.matchesMaid(maidId);
        if (!isPlayer) {
            if (onCurrentChat) {
                // 与文字消息一致：页面在但手机收起时补一声界面外提示音。
                if (!NotificationManager.preferences(NotificationManager.ContactType.MAID, maidId).muted()) {
                    if (PhoneOverlay.isPhoneEntered()) HuhuTalkSounds.playMsgReceiveUi();
                    else HuhuTalkSounds.playMsgReceiveOuter();
                }
            } else {
                NotificationManager.addUnread(maidId);
            }
        }
        PhoneOverlay.requestRedraw();
    }

    /** 每客户端 tick：处理生成/读取超时。 */
    public static synchronized void tick() {
        long now = System.currentTimeMillis();
        PendingGeneration currentGeneration = generation;
        if (currentGeneration != null && now > currentGeneration.deadline) {
            generation = null;
            generationState = GenerationState.FAILED;
            generationError = "TIMEOUT";
            revision++;
            PhoneOverlay.requestRedraw();
        }
        PendingRead currentRead = read;
        if (currentRead != null && (currentRead.future.isDone() || now > currentRead.deadline)) {
            read = null;
            currentRead.assembler = null;
            currentRead.future.completeExceptionally(
                    new TimeoutException("voice read timed out"));
        } else if (currentRead != null && currentRead.retryAt != 0 && now >= currentRead.retryAt) {
            currentRead.requestId = newRequestId();
            sendRead(currentRead);
        }
    }

    /**
     * 登录/登出/换世界：递增连接代次并作废全部 pending。先快照并清空引用，再取消
     * future，避免取消回调在遍历/清理过程中修改状态。
     */
    public static synchronized void onConnectionReset() {
        epoch++;
        connectionNonce = ThreadLocalRandom.current().nextLong();
        sequence = 0L;
        generation = null;
        generationState = GenerationState.IDLE;
        generationError = null;
        PendingRead currentRead = read;
        read = null;
        revision++;
        if (currentRead != null) {
            currentRead.assembler = null;
            currentRead.future.cancel(false);
        }
        PhoneOverlay.requestRedraw();
    }

    private static void handleGeneration(PendingGeneration pending,
                                         VoiceProtocol.Response response) {
        switch (response.status()) {
            case GENERATING -> {
                // 服务端已受理；等待 READY/ERROR，不需要改状态。
            }
            case READY -> {
                VoiceMessageRef ref = response.ref();
                if (ref == null) {
                    return;
                }
                generation = null;
                generationState = GenerationState.READY;
                generationError = null;
                revision++;
                ChatHistoryStorage.appendVoice(pending.maidId, response.text(), ref);
                PhoneOverlay.requestRedraw();
            }
            case ERROR -> {
                VoiceProtocol.ErrorCode error = response.error();
                if (error == VoiceProtocol.ErrorCode.STALE_WORLD
                        && BOOTSTRAP_WORLD.equals(pending.world)
                        && !pending.retried
                        && !BOOTSTRAP_WORLD.equals(response.serverWorldId())) {
                    // 握手只重试一次：同一 messageId、新 requestId、真实 world，不再回 bootstrap。
                    PendingGeneration retry = new PendingGeneration(
                            epoch, newRequestId(), pending.maidId, pending.messageId,
                            response.serverWorldId(), true,
                            System.currentTimeMillis() + GENERATION_TIMEOUT_MS);
                    generation = retry;
                    sendSynthesize(retry);
                    return;
                }
                failGeneration(pending, error == null ? "INTERNAL" : error.name());
            }
            default -> {
                // 生成阶段不接受 CHUNK。
            }
        }
    }

    private static void handleRead(PendingRead pending, VoiceProtocol.Response response) {
        switch (response.status()) {
            case GENERATING -> {
                // READ 不应收到 GENERATING；忽略但保持 pending 到超时。
            }
            case READY -> pending.refreshDeadline();
            case CHUNK -> {
                if (response.ref() == null || !pending.ref.equals(response.ref())) {
                    failRead(pending, new IllegalArgumentException("voice chunk ref mismatch"));
                    return;
                }
                VoiceChunkAssembler.Result result;
                try {
                    result = pending.assembler.accept(response.chunkIndex(),
                            response.chunkCount(), response.ref(), response.data());
                } catch (IllegalArgumentException exception) {
                    failRead(pending, exception);
                    return;
                }
                pending.refreshDeadline();
                if (result == VoiceChunkAssembler.Result.COMPLETE) {
                    byte[] audio = pending.assembler.audio();
                    if (read == pending) {
                        read = null;
                    }
                    pending.assembler = null;
                    pending.future.complete(audio);
                }
            }
            case ERROR -> {
                if (response.error() == VoiceProtocol.ErrorCode.RATE_LIMITED
                        && pending.retryAt == 0 && pending.retries < MAX_READ_RETRIES) {
                    pending.retries++;
                    pending.retryAt = System.currentTimeMillis() + READ_RETRY_DELAY_MS * pending.retries;
                    return;
                }
                failRead(pending, new IllegalStateException(
                    "voice read failed: "
                            + (response.error() == null ? "INTERNAL" : response.error().name())));
            }
        }
    }

    private static boolean matchesGeneration(PendingGeneration pending,
                                             VoiceProtocol.Response response,
                                             long nonce) {
        if (pending.epoch != epoch
                || !pending.requestId.equals(response.requestId())
                || !pending.maidId.equals(response.maidStableId())
                || !pending.messageId.equals(response.messageId())) {
            return false;
        }
        if (BOOTSTRAP_WORLD.equals(pending.world)) {
            // bootstrap 阶段先做完整身份匹配，再接受任何 ERROR：只有 STALE_WORLD 会走一次真实
            // world 握手，其余错误（如配置/额度/内部错误）必须立即 FAILED，不能白等 110 秒超时。
            return nonce == connectionNonce
                    && response.status() == VoiceProtocol.Status.ERROR;
        }
        return nonce == connectionNonce && pending.world.equals(response.serverWorldId());
    }

    private static boolean matchesRead(PendingRead pending, VoiceProtocol.Response response) {
        if (pending.epoch != epoch
                || !pending.requestId.equals(response.requestId())
                || !pending.maidId.equals(response.maidStableId())
                || !pending.ref.messageId().equals(response.messageId())) {
            return false;
        }
        if (response.status() == VoiceProtocol.Status.ERROR && response.error() == VoiceProtocol.ErrorCode.STALE_WORLD) {
            return true;
        }
        if (!pending.ref.serverWorldId().equals(response.serverWorldId())) return false;
        // READ 绝不接受另一个 ref/world；ERROR 没有 ref，其余必须与请求的引用完全一致。
        return response.status() == VoiceProtocol.Status.ERROR
                || pending.ref.equals(response.ref());
    }

    private static void failGeneration(PendingGeneration pending, String code) {
        if (generation == pending) {
            generation = null;
            generationState = GenerationState.FAILED;
            generationError = code;
            revision++;
            PhoneOverlay.requestRedraw();
        }
    }

    private static void failRead(PendingRead pending, Throwable failure) {
        if (read == pending) {
            read = null;
            pending.assembler = null;
            pending.future.completeExceptionally(failure);
        }
    }

    private static void cancelReadIfCurrent(PendingRead pending) {
        synchronized (VoiceMessageClient.class) {
            if (read == pending) {
                read = null;
                pending.assembler = null;
            }
        }
    }

    private static void sendSynthesize(PendingGeneration pending) {
        try {
            send(new VoiceProtocol.Request(pending.requestId, pending.maidId, pending.messageId,
                    pending.world, VoiceProtocol.Operation.SYNTHESIZE));
        } catch (RuntimeException exception) {
            failGeneration(pending, "SEND_FAILED");
        }
    }

    private static void send(VoiceProtocol.Request request) {
        PacketDistributor.sendToServer(new C2SVoiceMessagePacket(request.toJson()));
    }

    private static String newRequestId() {
        // nonce 编入 requestId；响应只能通过精确 requestId 回到对应 pending。
        return "v" + Long.toHexString(connectionNonce) + "-" + Long.toHexString(++sequence);
    }

    private static String newMessageId() {
        return "voice-" + UUID.randomUUID();
    }

    private static final class PendingGeneration {
        private final long epoch;
        private final String requestId;
        private final String maidId;
        private final String messageId;
        private final String world;
        private final boolean retried;
        private final long deadline;

        private PendingGeneration(long epoch, String requestId, String maidId,
                                  String messageId, String world, boolean retried,
                                  long deadline) {
            this.epoch = epoch;
            this.requestId = requestId;
            this.maidId = maidId;
            this.messageId = messageId;
            this.world = world;
            this.retried = retried;
            this.deadline = deadline;
        }
    }

    private static final class PendingRead {
        private final long epoch;
        private String requestId;
        private final String maidId;
        private final VoiceMessageRef ref;
        private final CompletableFuture<byte[]> future;
        private VoiceChunkAssembler assembler;
        private long deadline;
        private int retries;
        private long retryAt;

        private PendingRead(long epoch, String requestId, String maidId,
                            VoiceMessageRef ref, VoiceChunkAssembler assembler,
                            CompletableFuture<byte[]> future, long deadline) {
            this.epoch = epoch;
            this.requestId = requestId;
            this.maidId = maidId;
            this.ref = ref;
            this.assembler = assembler;
            this.future = future;
            this.deadline = deadline;
        }

        private void refreshDeadline() {
            deadline = System.currentTimeMillis() + READ_TIMEOUT_MS;
        }
    }
}
