package com.huhutalk.phone.voice;

/**
 * 一次「按住说话」的纯 Java 票据：只保存录音、识别、上传的会话状态和 WAV，
 * 不触碰 Minecraft、TLM、网络或真实时钟（时间由调用方显式传入）。
 *
 * <p>同一张票据只允许被一个 {@link VoiceInput} 选中的麦克风回调填充 WAV；WAV
 * 防御性复制并保持原字节不变，识别和上传都读取同一个副本。取消/过期后的迟到
 * 回调不能覆盖新票据。</p>
 */
public final class VoiceCaptureSession {

    public enum Phase {
        RECORDING,
        WAITING_RECOGNITION,
        UPLOADING,
        DELIVERED,
        FAILED,
        CANCELLED
    }

    private final long id;
    private final long recordDeadlineMillis;
    private final long recognitionTimeoutMillis;
    private long recognitionDeadlineMillis;

    private Phase phase = Phase.RECORDING;
    private byte[] wav;
    private String uploadRequestId;
    private String uploadMessageId;
    private boolean recognitionFinished;
    private boolean recognitionSucceeded;
    private boolean recognitionTimedOut;
    private boolean uploadFailed;
    private String transcript = "";

    public VoiceCaptureSession(long id, long nowMillis, long recordTimeoutMillis,
                               long recognitionTimeoutMillis) {
        if (id <= 0L || recordTimeoutMillis <= 0L || recognitionTimeoutMillis <= 0L) {
            throw new IllegalArgumentException("invalid voice capture session budget");
        }
        this.id = id;
        this.recordDeadlineMillis = nowMillis + recordTimeoutMillis;
        this.recognitionTimeoutMillis = recognitionTimeoutMillis;
        // 松手/自动停录时才确定识别截止时间；构造时的值只是未停录前的占位。
        this.recognitionDeadlineMillis = nowMillis + recognitionTimeoutMillis;
    }

    public synchronized long id() {
        return id;
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized boolean isRecording() {
        return phase == Phase.RECORDING;
    }

    public synchronized boolean isWaitingRecognition() {
        return phase == Phase.WAITING_RECOGNITION;
    }

    public synchronized boolean isActive() {
        return phase == Phase.RECORDING || phase == Phase.WAITING_RECOGNITION
                || phase == Phase.UPLOADING;
    }

    public synchronized boolean isCancelled() {
        return phase == Phase.CANCELLED;
    }

    public synchronized boolean hasWav() {
        return wav != null;
    }

    public synchronized long recordDeadlineMillis() {
        return recordDeadlineMillis;
    }

    public synchronized long recognitionDeadlineMillis() {
        return recognitionDeadlineMillis;
    }

    /** 正常松手：进入等待识别；取消则立即作废且丢弃已捕获 WAV。 */
    public synchronized boolean stop(boolean cancel, long nowMillis) {
        if (phase != Phase.RECORDING) {
            return false;
        }
        if (cancel) {
            cancelLocked();
        } else {
            phase = Phase.WAITING_RECOGNITION;
            recognitionDeadlineMillis = nowMillis + recognitionTimeoutMillis;
        }
        return true;
    }

    /** 19 秒录音上限：只有仍在录音的票据会转为等待识别并让调用方停麦。 */
    public synchronized boolean autoStop(long nowMillis) {
        if (phase != Phase.RECORDING || nowMillis < recordDeadlineMillis) {
            return false;
        }
        phase = Phase.WAITING_RECOGNITION;
        recognitionDeadlineMillis = nowMillis + recognitionTimeoutMillis;
        return true;
    }

    /**
     * 仅当票据仍在等待识别、尚未收到 WAV 时接收一次。传入数组会被复制，
     * 调用方之后修改原数组不影响本票据。
     */
    public synchronized boolean acceptWav(byte[] data) {
        if (phase != Phase.WAITING_RECOGNITION || wav != null || data == null
                || data.length == 0) {
            return false;
        }
        wav = data.clone();
        return true;
    }

    /** 供上传/识别使用的同一份 WAV 副本；没有 WAV 时返回 null。 */
    public synchronized byte[] wav() {
        return wav == null ? null : wav.clone();
    }

    /** WAV 捕获后立即 begin 上传；重复 begin 或已取消时拒绝。 */
    public synchronized boolean beginUpload(String requestId, String messageId) {
        if ((phase != Phase.WAITING_RECOGNITION && phase != Phase.UPLOADING)
                || wav == null || uploadRequestId != null || requestId == null
                || requestId.isBlank() || messageId == null || messageId.isBlank()) {
            return false;
        }
        uploadRequestId = requestId;
        uploadMessageId = messageId;
        phase = Phase.UPLOADING;
        return true;
    }

    public synchronized String uploadRequestId() {
        return uploadRequestId;
    }

    public synchronized String uploadMessageId() {
        return uploadMessageId;
    }

    /**
     * 记录识别结果（成功文本或空串失败）。只接受第一次；取消/过期/重复回调返回 false。
     */
    public synchronized boolean finishRecognition(String text, boolean success) {
        if (phase != Phase.WAITING_RECOGNITION && phase != Phase.UPLOADING) {
            return false;
        }
        if (recognitionFinished || recognitionTimedOut) {
            return false;
        }
        recognitionFinished = true;
        recognitionSucceeded = success;
        transcript = success && text != null ? text : "";
        return true;
    }

    /**
     * 识别通道 30 秒超时：有 WAV 时仍保留，调用方可提交空转写原声；
     * 没有 WAV 时返回 false 表示这次录音失败。
     */
    public synchronized boolean timeoutRecognition(long nowMillis) {
        if ((phase != Phase.WAITING_RECOGNITION && phase != Phase.UPLOADING)
                || recognitionFinished || recognitionTimedOut
                || nowMillis < recognitionDeadlineMillis) {
            return false;
        }
        recognitionFinished = true;
        recognitionSucceeded = false;
        recognitionTimedOut = true;
        transcript = "";
        return wav != null;
    }

    public synchronized boolean recognitionFinished() {
        return recognitionFinished;
    }

    public synchronized boolean recognitionSucceeded() {
        return recognitionSucceeded;
    }

    public synchronized boolean recognitionTimedOut() {
        return recognitionTimedOut;
    }

    /** 识别已结束但失败（含超时）；只有真正 READY 后才能据此提示“原声已保留”。 */
    public synchronized boolean recognitionFailed() {
        return recognitionFinished && !recognitionSucceeded;
    }

    public synchronized String transcript() {
        return transcript;
    }

    public synchronized boolean uploadFailed() {
        return uploadFailed;
    }

    /** 上传失败/被服务端拒绝：票据结束，不再接受识别结果。 */
    public synchronized void markUploadFailed() {
        if (!isActive()) {
            return;
        }
        uploadFailed = true;
        phase = Phase.FAILED;
    }

    /** 服务端 READY 且已投递到历史：票据正常结束。 */
    public synchronized void markDelivered() {
        if (phase == Phase.UPLOADING || phase == Phase.WAITING_RECOGNITION) {
            phase = Phase.DELIVERED;
        }
    }

    /** 取消任意未结束票据；已结束的迟到取消不会改变结果。 */
    public synchronized boolean cancel() {
        if (!isActive()) {
            return false;
        }
        cancelLocked();
        return true;
    }

    private void cancelLocked() {
        phase = Phase.CANCELLED;
        wav = null;
        transcript = "";
        recognitionFinished = true;
        uploadFailed = false;
    }
}
