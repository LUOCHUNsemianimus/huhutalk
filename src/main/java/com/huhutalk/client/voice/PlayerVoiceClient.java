package com.huhutalk.client.voice;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.network.C2SVoiceUploadPacket;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.client.network.ServerFeatureClient;

import java.util.UUID;

/**
 * 客户端玩家 WAV 上传状态机（主线程调用）。
 *
 * <p>只保留 1 个 pending；WAV 在本地先严格校验，随后 BEGIN + CHUNK 发送同一份音频，
 * 识别结果用 {@link #finish(Token, String)} 发 COMMIT，识别失败传空串。Token 绑定
 * 本次上传，过期回调不能提交或取消新 pending。60 秒 deadline 后自动取消。</p>
 *
 * <p>READY 必须同时匹配 requestId/message/maid 和原始 hash/size/duration 才释放；
 * ERROR 同样匹配身份字段。状态通过 {@link UploadState} / {@link #revision()} /
 * {@link #lastResult()} 可观察，供录音 UI 区分上传、送达、失败、取消、超时。</p>
 */
public final class PlayerVoiceClient {

    private static final long UPLOAD_TIMEOUT_MS = 60_000L;

    private static long epoch;
    private static long sequence;
    private static Pending pending;
    private static UploadState state = UploadState.IDLE;
    private static long revision;
    private static Result lastResult;

    private PlayerVoiceClient() {
    }

    /** 明确的上传句柄；requestId/messageId 都由客户端内部生成。 */
    public record Token(String requestId, String messageId) {
    }

    public enum UploadState {
        IDLE,
        UPLOADING,
        DELIVERED,
        FAILED,
        CANCELLED,
        TIMED_OUT
    }

    /** 最近一次状态变化；不携带服务端错误原文或凭据。 */
    public record Result(UploadState state, Token token, VoiceProtocol.ErrorCode error) {
    }

    public static synchronized boolean isBusy() {
        return pending != null;
    }

    public static synchronized UploadState state() {
        return state;
    }

    public static synchronized long revision() {
        return revision;
    }

    public static synchronized Result lastResult() {
        return lastResult;
    }

    /**
     * 开始上传一份已录好的 WAV。已有 pending、WAV 不合法或发送失败时返回 {@code null}，
     * 绝不静默替换现有上传。
     */
    public static synchronized Token begin(String maidId, byte[] wav, boolean bubbleMute,
                                           boolean chatBannerMute) {
        if (maidId == null || maidId.isBlank() || wav == null || pending != null
                || !ServerFeatureClient.supportsMaidVoiceUpload()) {
            return null;
        }
        VoiceAudioInfo info;
        try {
            info = VoiceAudioInfo.parseWav(wav);
        } catch (RuntimeException exception) {
            return null;
        }
        String requestId = newRequestId();
        String messageId = UUID.randomUUID().toString();
        String hash;
        VoiceUploadProtocol.Metadata begin;
        try {
            hash = VoiceUploadProtocol.sha256Hex(wav);
            begin = VoiceUploadProtocol.begin(requestId, messageId, maidId,
                    hash, wav.length, (int) info.durationMillis(), bubbleMute,
                    chatBannerMute);
        } catch (RuntimeException exception) {
            return null;
        }
        byte[] audio = wav.clone();
        Token token = new Token(requestId, messageId);
        Pending created = new Pending(epoch, requestId, messageId, maidId,
                hash, wav.length, info.durationMillis(),
                System.currentTimeMillis() + UPLOAD_TIMEOUT_MS);
        pending = created;
        try {
            send(begin, null);
            int count = VoiceUploadProtocol.chunkCount(audio.length);
            int chunkBytes = 0;
            for (int index = 0; index < count; index++) {
                int length = VoiceUploadProtocol.chunkLength(audio.length, index);
                byte[] chunk = java.util.Arrays.copyOfRange(audio, chunkBytes,
                        chunkBytes + length);
                chunkBytes += length;
                send(VoiceUploadProtocol.chunk(requestId, messageId, maidId, index, count),
                        chunk);
            }
        } catch (RuntimeException exception) {
            if (pending == created) {
                pending = null;
            }
            transition(UploadState.FAILED, token, null);
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice upload begin failed: {}",
                    exception.getClass().getSimpleName());
            return null;
        }
        transition(UploadState.UPLOADING, token, null);
        return token;
    }

    /**
     * 发送 COMMIT；只有当前 pending 的 Token 才能提交，过期 Token 不会影响新上传。
     * transcript 可空/空串（识别失败）并受协议 500 字符上限约束。
     */
    public static synchronized boolean finish(Token token, String transcript) {
        Pending current = pending;
        if (current == null || current.committed || !matches(current, token)) {
            return false;
        }
        String text = transcript == null ? "" : transcript;
        VoiceUploadProtocol.Metadata commit;
        try {
            commit = VoiceUploadProtocol.commit(current.requestId, current.messageId,
                    current.maidId, text);
        } catch (RuntimeException exception) {
            return false;
        }
        current.committed = true;
        try {
            send(commit, null);
            return true;
        } catch (RuntimeException exception) {
            if (pending == current) {
                pending = null;
            }
            transition(UploadState.FAILED, token, null);
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice upload commit failed: {}",
                    exception.getClass().getSimpleName());
            return false;
        }
    }

    /** 旧无 Token 入口兼容：只对当前唯一的 pending 生效。 */
    public static synchronized boolean finish(String transcript) {
        Pending current = pending;
        return current == null
                ? false : finish(new Token(current.requestId, current.messageId), transcript);
    }

    /** 识别失败：提交空 transcript，只保留原声，不触发 LLM。 */
    public static synchronized boolean failRecognition(Token token) {
        return finish(token, "");
    }

    /** 旧无 Token 入口兼容。 */
    public static synchronized boolean failRecognition() {
        return finish("");
    }

    /** 只取消匹配的 Token；过期取消不会清掉新 pending。 */
    public static synchronized void cancel(Token token) {
        Pending current = pending;
        if (current == null || !matches(current, token)) {
            return;
        }
        pending = null;
        transition(UploadState.CANCELLED, token, null);
        try {
            send(VoiceUploadProtocol.cancel(current.requestId, current.messageId,
                    current.maidId), null);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice upload cancel failed: {}",
                    exception.getClass().getSimpleName());
        }
    }

    /** 旧无 Token 入口兼容：只取消当前 pending。 */
    public static synchronized void cancel() {
        Pending current = pending;
        if (current != null) {
            cancel(new Token(current.requestId, current.messageId));
        }
    }

    /**
     * 网络层收到上传 ERROR；request/message/maid 全部匹配当前 pending 才清理。
     *
     * @return true 表示确实结束了当前上传
     */
    public static synchronized boolean onError(VoiceProtocol.Response response) {
        if (response == null || response.status() != VoiceProtocol.Status.ERROR) {
            return false;
        }
        Pending current = pending;
        if (current == null
                || current.epoch != epoch
                || !current.requestId.equals(response.requestId())
                || !current.messageId.equals(response.messageId())
                || !current.maidId.equals(response.maidStableId())) {
            return false;
        }
        pending = null;
        transition(UploadState.FAILED,
                new Token(current.requestId, current.messageId), response.error());
        return true;
    }

    /**
     * READY 送达并落历史后清理；request/message/maid 与原始 hash/size/duration
     * 全部匹配才生效。
     *
     * @return true 表示确实结束了当前上传
     */
    public static synchronized boolean onDelivered(VoiceProtocol.Response response) {
        if (response == null || response.status() != VoiceProtocol.Status.READY
                || response.ref() == null) {
            return false;
        }
        Pending current = pending;
        if (current == null
                || current.epoch != epoch
                || !current.requestId.equals(response.requestId())
                || !current.messageId.equals(response.messageId())
                || !current.maidId.equals(response.maidStableId())
                || !current.hash.equals(response.ref().contentHash())
                || current.byteSize != response.ref().byteSize()
                || current.durationMillis != response.ref().durationMillis()) {
            return false;
        }
        pending = null;
        transition(UploadState.DELIVERED,
                new Token(current.requestId, current.messageId), null);
        return true;
    }

    /** 每客户端 tick：超时自动取消并清理，避免永久占用唯一 pending。 */
    public static synchronized void tick() {
        Pending current = pending;
        if (current == null || System.currentTimeMillis() <= current.deadline) {
            return;
        }
        pending = null;
        Token token = new Token(current.requestId, current.messageId);
        transition(UploadState.TIMED_OUT, token, null);
        try {
            send(VoiceUploadProtocol.cancel(current.requestId, current.messageId,
                    current.maidId), null);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice upload timeout cancel failed: {}",
                    exception.getClass().getSimpleName());
        }
    }

    /** 登出/换世界：递增代次并丢弃 pending，不向旧连接补发包。 */
    public static synchronized void onConnectionReset() {
        epoch++;
        sequence = 0L;
        pending = null;
        state = UploadState.IDLE;
        revision++;
        lastResult = null;
    }

    private static boolean matches(Pending current, Token token) {
        return token != null && current.epoch == epoch
                && current.requestId.equals(token.requestId())
                && current.messageId.equals(token.messageId());
    }

    private static void transition(UploadState next, Token token,
                                   VoiceProtocol.ErrorCode error) {
        state = next;
        revision++;
        lastResult = new Result(next, token, error);
    }

    private static void send(VoiceUploadProtocol.Metadata metadata, byte[] data) {
        if (!ServerFeatureClient.supportsMaidVoiceUpload()) {
            throw new IllegalStateException("Maid voice upload is unavailable");
        }
        PacketDistributor.sendToServer(new C2SVoiceUploadPacket(metadata.toJson(), data));
    }

    private static String newRequestId() {
        return "up" + Long.toHexString(epoch) + "-" + Long.toHexString(++sequence);
    }

    private static final class Pending {
        private final long epoch;
        private final String requestId;
        private final String messageId;
        private final String maidId;
        private final String hash;
        private final int byteSize;
        private final long durationMillis;
        private final long deadline;
        private boolean committed;

        private Pending(long epoch, String requestId, String messageId, String maidId,
                        String hash, int byteSize, long durationMillis, long deadline) {
            this.epoch = epoch;
            this.requestId = requestId;
            this.messageId = messageId;
            this.maidId = maidId;
            this.hash = hash;
            this.byteSize = byteSize;
            this.durationMillis = durationMillis;
            this.deadline = deadline;
        }
    }
}
