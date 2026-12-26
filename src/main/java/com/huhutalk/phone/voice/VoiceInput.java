package com.huhutalk.phone.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.ResponseCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTApiType;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTClient;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTConfig;
import com.github.tartaricacid.touhoulittlemaid.ai.service.stt.STTSite;
import com.github.tartaricacid.touhoulittlemaid.config.subconfig.AIConfig;
import com.huhutalk.HuhuTalk;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.client.voice.PlayerVoiceClient;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.voice.VoiceProtocol;
import net.minecraft.client.Minecraft;

import java.net.http.HttpRequest;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 复用车万女仆(TLM)的录音/语音转文字(STT)能力。
 *
 * <p>旧入口 {@link #start(Consumer)} 保持“识别结果交给文字发送”的行为；新入口
 * {@link #startMessage(String, MessageListener)} 只在 ALIYUN/TENCENT/SILICONFLOW
 * 本地麦克风站点启用原声模式：TLM 的 {@code MicrophoneManager.startRecord} 通过
 * mixin 只包装本次调用的 Consumer，把同一份 WAV 原样交给原 STT Consumer，并复制
 * 一份立即开始分块上传。PLAYER2 是远端录音，无法取得本地 WAV，继续走旧文字路径。</p>
 */
public final class VoiceInput {
    public static final long MAX_RECORD_MILLIS = 19_000L;
    public static final long MAX_RECOGNITION_MILLIS = 30_000L;
    /** 与 {@code VoiceUploadProtocol} 的 COMMIT 文本上限一致；超出按识别失败保留原声。 */
    public static final int MAX_TRANSCRIPT_CHARS = 500;

    private static final ScheduledThreadPoolExecutor TIMERS =
            new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-voice-capture-timer");
                thread.setDaemon(true);
                return thread;
            });
    private static final ThreadLocal<VoiceCaptureSession> CAPTURE_HOOK = new ThreadLocal<>();

    private static long sequence;
    private static long connectionEpoch;
    private static volatile Capture active;
    private static ScheduledFuture<?> recordTimer;
    private static ScheduledFuture<?> recognitionTimer;

    // 旧 API 的独立状态：不改动既有文字识别/发送行为。
    private static volatile boolean legacyRecording;
    private static volatile boolean legacyCancelled;
    private static long legacySession;
    private static STTSite legacySite;
    private static ResponseCallback<String> legacyCallback;

    private VoiceInput() {
    }

    /** 录音消息模式的 UI/结果回调；全部在客户端主线程执行。 */
    public interface MessageListener {
        default void onRecordingStarted() {
        }

        default void onUploading() {
        }

        default void onRecognitionFailed(boolean audioKept) {
        }

        default void onRecordingFailed() {
        }

        default void onUploadFailed() {
        }

        default void onDelivered() {
        }

        default void onCancelled() {
        }

        default void onTimedOut() {
        }
    }

    public static boolean isRecording() {
        Capture current = active;
        if (current != null && current.session.isRecording()) {
            return true;
        }
        return legacyRecording;
    }

    /** 是否仍有一次录音/识别/上传会话占用，防止新录音覆盖未结束识别。 */
    public static boolean isBusy() {
        return active != null || legacyRecording;
    }

    /** 当前 TLM STT 是否已配置并启用。 */
    public static boolean isConfigured() {
        try {
            if (!AIConfig.STT_ENABLED.get()) return false;
            STTApiType type = AIConfig.STT_TYPE.get();
            if (type == null) return false;
            STTSite s = AvailableSites.getSTTSite(type.getName());
            return s != null && s.enabled();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 仅本地麦克风三站能取得同一份 WAV；PLAYER2 明确不支持原声。 */
    public static boolean supportsOriginalAudio() {
        try {
            if (!isConfigured()) {
                return false;
            }
            STTApiType type = AIConfig.STT_TYPE.get();
            return type != null && type != STTApiType.PLAYER2;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 旧兼容入口：录音后只把识别文字回调给调用方（PLAYER2/其他文字链路仍可用）。
     */
    public static boolean start(Consumer<String> onText) {
        if (VoiceAudioFocus.isCallActive() || legacyRecording || active != null) return false;
        STTSite s = resolveSite();
        if (s == null) return false;

        legacySite = s;
        legacyCancelled = false;
        final long mySession = ++legacySession;
        final long myEpoch = connectionEpoch;
        final STTClient client = s.client();
        legacyCallback = new ResponseCallback<>() {
            @Override
            public void onSuccess(String text) {
                // 入队后世界可能已经切换：主线程执行时再核对会话/epoch/取消。
                runOnClient(() -> {
                    if (mySession != legacySession || legacyCancelled
                            || myEpoch != connectionEpoch) {
                        return;
                    }
                    legacyRecording = false;
                    if (text != null && !text.isBlank()) {
                        onText.accept(text);
                    }
                });
            }

            @Override
            public void onFailure(HttpRequest request, Throwable throwable, int code) {
                runOnClient(() -> {
                    if (mySession == legacySession && myEpoch == connectionEpoch) {
                        legacyRecording = false;
                    }
                });
            }
        };

        legacyRecording = true;
        try {
            client.startRecord(new STTConfig(), legacyCallback);
            return true;
        } catch (Throwable t) {
            legacyRecording = false;
            legacyCallback = null;
            return false;
        }
    }

    /**
     * 录音消息模式：捕获 WAV 后立即 begin 上传；识别成功 finish(text)，识别失败
     * finish 空串仍发送可听原声。只对本地麦克风站点开放。
     */
    public static boolean startMessage(String maidId, MessageListener listener) {
        if (VoiceAudioFocus.isCallActive()
                || maidId == null || maidId.isBlank() || listener == null
                || active != null || legacyRecording || !supportsOriginalAudio()) {
            return false;
        }
        STTSite site = resolveSite();
        if (site == null) {
            return false;
        }
        VoiceCaptureSession session = new VoiceCaptureSession(++sequence,
                System.currentTimeMillis(), MAX_RECORD_MILLIS, MAX_RECOGNITION_MILLIS);
        Capture capture = new Capture(connectionEpoch, session, site, maidId, listener);
        active = capture;
        capture.callback = new ResponseCallback<>() {
            @Override
            public void onSuccess(String text) {
                runOnClient(() -> handleRecognition(capture, text));
            }

            @Override
            public void onFailure(HttpRequest request, Throwable throwable, int code) {
                runOnClient(() -> handleRecognition(capture, ""));
            }
        };
        try {
            CAPTURE_HOOK.set(session);
            site.client().startRecord(new STTConfig(), capture.callback);
        } catch (Throwable t) {
            CAPTURE_HOOK.remove();
            active = null;
            cancelTimers();
            capture.failureNotified = true;
            safeRecordingFailed(listener);
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice capture start failed: {}",
                    t.getClass().getSimpleName());
            return false;
        } finally {
            CAPTURE_HOOK.remove();
        }
        // 麦克风启动失败可能同步回调并已清理本次票据；不得再假报“已开始”。
        if (!isCurrent(capture) || !capture.session.isRecording()) {
            cancelTimers();
            if (active == capture) {
                active = null;
            }
            if (!capture.failureNotified) {
                capture.failureNotified = true;
                safeRecordingFailed(listener);
            }
            return false;
        }
        scheduleRecordTimeout(capture);
        listener.onRecordingStarted();
        return true;
    }

    /** 由 mixin 在 TLM MicrophoneManager.startRecord HEAD 调用；无本次票据时原样返回。 */
    public static Consumer<byte[]> wrapMicrophoneConsumer(Consumer<byte[]> original) {
        VoiceCaptureSession ticket = CAPTURE_HOOK.get();
        if (ticket == null || original == null) {
            return original;
        }
        return data -> {
            if (receiveWav(ticket, data)) {
                original.accept(data);
            }
        };
    }

    /**
     * 停止录音。cancel=true 禁止后续上传提交或文字发送，已 BEGIN 时补发 CANCEL；
     * cancel=false 正常释放麦克风并等待（最多 30 秒）识别。
     */
    public static void stop(boolean cancel) {
        Capture capture = active;
        if (capture != null) {
            if (capture.session.isRecording()) {
                if (cancel) {
                    capture.session.stop(true, System.currentTimeMillis());
                    cancelTimers();
                    stopMicrophone(capture);
                    safeCancelled(capture.listener);
                    clearActive(capture);
                } else {
                    capture.session.stop(false, System.currentTimeMillis());
                    cancelRecordTimer();
                    stopMicrophone(capture);
                    scheduleRecognitionTimeout(capture);
                }
                return;
            }
            if (cancel) {
                capture.session.cancel();
                PlayerVoiceClient.Token token = tokenOf(capture);
                if (token != null) {
                    PlayerVoiceClient.cancel(token);
                }
                cancelTimers();
                safeCancelled(capture.listener);
                clearActive(capture);
            }
            return;
        }

        // 即使已松开，也要让页面关闭或取消作废尚未送达的识别结果。
        if (cancel) legacyCancelled = true;
        if (!legacyRecording) return;
        legacyRecording = false;
        if (legacySite != null) {
            try {
                legacySite.client().stopRecord(new STTConfig(), legacyCallback);
            } catch (Throwable t) {
                legacyRecording = false;
            }
        }
    }

    /** 仅取消仍在录音的本次会话；等待识别/上传不受页面关闭影响。 */
    public static void cancelRecordingIfActive() {
        Capture capture = active;
        if (capture != null && capture.session.isRecording()) {
            stop(true);
        } else if (legacyRecording) {
            stop(true);
        }
    }

    /** 每客户端 tick：兜底处理上传超时/取消，释放已不可见的会话占用。 */
    public static void tick() {
        Capture capture = active;
        if (capture == null || capture.session.uploadRequestId() == null) {
            return;
        }
        if (PlayerVoiceClient.isBusy()) {
            return;
        }
        PlayerVoiceClient.UploadState state = PlayerVoiceClient.state();
        if (state == PlayerVoiceClient.UploadState.TIMED_OUT) {
            capture.session.markUploadFailed();
            safeTimedOut(capture.listener);
            clearActive(capture);
        } else if (state == PlayerVoiceClient.UploadState.FAILED) {
            capture.session.markUploadFailed();
            safeUploadFailed(capture.listener);
            clearActive(capture);
        } else if (state == PlayerVoiceClient.UploadState.CANCELLED) {
            capture.session.cancel();
            safeCancelled(capture.listener);
            clearActive(capture);
        }
    }

    /** 服务端 READY 且客户端已投递历史；只处理当前票据。 */
    public static void onUploadDelivered(VoiceProtocol.Response response) {
        Capture capture = active;
        if (capture == null || !matches(capture, response)) {
            return;
        }
        capture.session.markDelivered();
        // 只有真正 READY 后才敢提示“识别失败但原声已保留”；否则正常提示已送达。
        if (capture.session.recognitionFailed()) {
            safeRecognitionFailed(capture.listener, true);
        } else {
            safeDelivered(capture.listener);
        }
        clearActive(capture);
    }

    /** 服务端上传 ERROR；只清理匹配的当前票据。 */
    public static void onUploadError(VoiceProtocol.Response response) {
        Capture capture = active;
        if (capture == null || !matches(capture, response)) {
            return;
        }
        capture.session.markUploadFailed();
        safeUploadFailed(capture.listener);
        clearActive(capture);
    }

    /** 换世界/登出：先作废票据/epoch，再停止麦克风、取消上传并丢弃所有过期票据。 */
    public static void connectionReset() {
        connectionEpoch++;
        Capture capture = active;
        active = null;
        cancelTimers();
        CAPTURE_HOOK.remove();
        if (capture != null) {
            PlayerVoiceClient.Token token = tokenOf(capture);
            // 先作废票据，迟到回调会在 isCurrent/receiveWav 处被拒绝，再真正停麦。
            capture.session.cancel();
            if (token != null) {
                PlayerVoiceClient.cancel(token);
            }
            stopMicrophone(capture);
        }
        legacyCancelled = true;
        legacyRecording = false;
        legacySession++;
        // 先作废旧会话标记（迟到回调不发送文字），再停止旧录音，最后丢弃引用。
        stopLegacyMicrophone(legacySite, legacyCallback);
        legacySite = null;
        legacyCallback = null;
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private static boolean receiveWav(VoiceCaptureSession ticket, byte[] data) {
        if (ticket == null || data == null || data.length == 0) {
            return false;
        }
        Capture capture = active;
        if (capture == null || capture.session != ticket
                || capture.epoch != connectionEpoch
                || ticket.isCancelled() || !ticket.isWaitingRecognition()) {
            return false;
        }
        byte[] copy;
        try {
            copy = data.clone();
        } catch (RuntimeException exception) {
            return false;
        }
        runOnClient(() -> handleCaptured(capture, copy));
        return true;
    }

    private static void handleCaptured(Capture capture, byte[] wav) {
        if (!isCurrent(capture)) {
            return;
        }
        if (!capture.session.acceptWav(wav)) {
            return;
        }
        PlayerVoiceClient.Token token;
        try {
            token = PlayerVoiceClient.begin(capture.maidId, capture.session.wav(),
                    HuhuTalkClientSettings.isMaidWhisperEnabled(),
                    HuhuTalkClientSettings.isImmersiveChatEnabled());
        } catch (RuntimeException exception) {
            failUpload(capture);
            return;
        }
        if (token == null) {
            failUpload(capture);
            return;
        }
        if (!capture.session.beginUpload(token.requestId(), token.messageId())) {
            PlayerVoiceClient.cancel(token);
            return;
        }
        if (capture.session.recognitionFinished()) {
            flushRecognition(capture);
        } else {
            safeUploading(capture.listener);
        }
    }

    private static void handleRecognition(Capture capture, String text) {
        if (!isCurrent(capture)) {
            return;
        }
        String safeText = text == null ? "" : text;
        boolean success = !safeText.isBlank();
        if (success && safeText.length() > MAX_TRANSCRIPT_CHARS) {
            // 协议只接受 500 字符；超长按识别失败提交空转写，保留同一份原声。
            safeText = "";
            success = false;
        }
        // 麦克风未启动（同步失败回调）且没有任何 WAV：立刻停录、清 busy、报录音失败。
        if (!capture.session.hasWav() && (capture.session.isRecording() || !success)) {
            failRecording(capture);
            return;
        }
        cancelRecognitionTimer();
        if (!capture.session.finishRecognition(safeText, success)) {
            return;
        }
        flushRecognition(capture);
    }

    private static void flushRecognition(Capture capture) {
        if (!isCurrent(capture)) {
            return;
        }
        PlayerVoiceClient.Token token = tokenOf(capture);
        if (token == null) {
            if (capture.session.uploadFailed()) {
                return;
            }
            // WAV 已捕获但上传 begin 尚未在主线程执行完毕；等 begin 完成后再提交。
            return;
        }
        boolean committed = PlayerVoiceClient.finish(token, capture.session.transcript());
        if (!committed) {
            failUpload(capture);
            return;
        }
        // COMMIT 还没收到 READY：不能谎称原声已保存，只显示处理中；
        // 真正的识别失败提示在 onUploadDelivered 收到 READY 后发出。
        if (capture.session.recognitionFailed()) {
            safeUploading(capture.listener);
        }
    }

    private static void handleRecordTimeout(Capture capture) {
        long now = System.currentTimeMillis();
        // 定时器线程先按当前票据/epoch 判定，再本地停麦；不依赖主线程是否空闲。
        if (!isCurrent(capture) || !capture.session.autoStop(now)) {
            return;
        }
        stopMicrophone(capture);
        runOnClient(() -> {
            // 后台 WAV 可能先到并把 phase 推到 UPLOADING；只要会话仍有效且识别
            // 尚未结束，就必须继续安排识别超时，不能只看 WAITING_RECOGNITION。
            if (isCurrent(capture) && !capture.session.recognitionFinished()) {
                scheduleRecognitionTimeout(capture);
            }
        });
    }

    private static void handleRecognitionTimeout(Capture capture) {
        if (!isCurrent(capture) || capture.session.recognitionFinished()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now < capture.session.recognitionDeadlineMillis()) {
            // 提前触发不能判失败，也不能据此认为丢失 WAV。
            return;
        }
        boolean hasWav = capture.session.timeoutRecognition(now);
        if (!hasWav) {
            failRecording(capture);
            return;
        }
        PlayerVoiceClient.Token token = tokenOf(capture);
        if (token == null) {
            // 有 WAV 但上传从未开始：这不是“原声已保留”，明确报上传失败。
            failUpload(capture);
            return;
        }
        if (PlayerVoiceClient.finish(token, "")) {
            // 空转写已提交但还没 READY：先显示处理中，READY 后再提示原声已保留。
            safeUploading(capture.listener);
        } else {
            failUpload(capture);
        }
    }

    private static void failRecording(Capture capture) {
        if (capture.failureNotified) {
            clearActive(capture);
            return;
        }
        capture.failureNotified = true;
        // 先作废票据+清 active，迟到回调会被拒绝；再停麦并提示录音失败。
        capture.session.cancel();
        clearActive(capture);
        stopMicrophone(capture);
        safeRecordingFailed(capture.listener);
    }

    private static void failUpload(Capture capture) {
        if (active != capture) {
            return;
        }
        PlayerVoiceClient.Token token = tokenOf(capture);
        if (token != null) {
            PlayerVoiceClient.cancel(token);
        }
        capture.session.markUploadFailed();
        safeUploadFailed(capture.listener);
        clearActive(capture);
    }

    private static boolean matches(Capture capture, VoiceProtocol.Response response) {
        if (response == null || !isCurrent(capture)) {
            return false;
        }
        String requestId = capture.session.uploadRequestId();
        String messageId = capture.session.uploadMessageId();
        return requestId != null && messageId != null
                && requestId.equals(response.requestId())
                && messageId.equals(response.messageId())
                && capture.maidId.equals(response.maidStableId());
    }

    private static boolean isCurrent(Capture capture) {
        return capture != null && active == capture
                && capture.epoch == connectionEpoch
                && capture.session.isActive();
    }

    private static PlayerVoiceClient.Token tokenOf(Capture capture) {
        String requestId = capture.session.uploadRequestId();
        String messageId = capture.session.uploadMessageId();
        return requestId == null || messageId == null
                ? null : new PlayerVoiceClient.Token(requestId, messageId);
    }

    private static void clearActive(Capture capture) {
        if (active == capture) {
            active = null;
        }
        cancelTimers();
    }

    private static void cancelTimers() {
        cancelRecordTimer();
        cancelRecognitionTimer();
    }

    private static void cancelRecordTimer() {
        ScheduledFuture<?> timer = recordTimer;
        recordTimer = null;
        if (timer != null) {
            timer.cancel(false);
        }
    }

    private static void cancelRecognitionTimer() {
        ScheduledFuture<?> timer = recognitionTimer;
        recognitionTimer = null;
        if (timer != null) {
            timer.cancel(false);
        }
    }

    private static void scheduleRecordTimeout(Capture capture) {
        cancelRecordTimer();
        try {
            recordTimer = TIMERS.schedule(
                    () -> handleRecordTimeout(capture),
                    MAX_RECORD_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] cannot schedule voice record timeout");
        }
    }

    private static void scheduleRecognitionTimeout(Capture capture) {
        cancelRecognitionTimer();
        try {
            recognitionTimer = TIMERS.schedule(
                    () -> runOnClient(() -> handleRecognitionTimeout(capture)),
                    MAX_RECOGNITION_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] cannot schedule voice recognition timeout");
        }
    }

    private static void stopMicrophone(Capture capture) {
        try {
            capture.site.client().stopRecord(new STTConfig(), capture.callback);
        } catch (Throwable t) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] voice capture stop failed: {}",
                    t.getClass().getSimpleName());
        }
    }

    /** 旧文字入口的停麦；调用方已先作废旧会话标记，迟到回调不会发送文字。 */
    private static void stopLegacyMicrophone(STTSite site, ResponseCallback<String> callback) {
        if (site == null || callback == null) {
            return;
        }
        try {
            site.client().stopRecord(new STTConfig(), callback);
        } catch (Throwable t) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] legacy voice stop failed: {}",
                    t.getClass().getSimpleName());
        }
    }

    private static STTSite resolveSite() {
        try {
            if (!AIConfig.STT_ENABLED.get()) return null;
            STTApiType type = AIConfig.STT_TYPE.get();
            if (type == null) return null;
            STTSite s = AvailableSites.getSTTSite(type.getName());
            return (s != null && s.enabled()) ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void runOnClient(Runnable task) {
        try {
            Minecraft.getInstance().execute(task);
        } catch (RuntimeException exception) {
            // 不能退化为在当前（可能是网络/定时器）线程执行 MC/UI/网络状态。
            HuhuTalk.LOGGER.warn("[HuhuTalk] cannot dispatch voice callback to client thread");
        }
    }

    private static void safeUploading(MessageListener listener) {
        try {
            listener.onUploading();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeRecognitionFailed(MessageListener listener, boolean audioKept) {
        try {
            listener.onRecognitionFailed(audioKept);
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeRecordingFailed(MessageListener listener) {
        try {
            listener.onRecordingFailed();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeUploadFailed(MessageListener listener) {
        try {
            listener.onUploadFailed();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeDelivered(MessageListener listener) {
        try {
            listener.onDelivered();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeCancelled(MessageListener listener) {
        try {
            listener.onCancelled();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void safeTimedOut(MessageListener listener) {
        try {
            listener.onTimedOut();
        } catch (RuntimeException exception) {
            logCallbackFailure(exception);
        }
    }

    private static void logCallbackFailure(RuntimeException exception) {
        HuhuTalk.LOGGER.warn("[HuhuTalk] voice capture UI callback failed: {}",
                exception.getClass().getSimpleName());
    }

    private static final class Capture {
        private final long epoch;
        private final VoiceCaptureSession session;
        private final STTSite site;
        private final String maidId;
        private final MessageListener listener;
        private ResponseCallback<String> callback;
        private volatile boolean failureNotified;

        private Capture(long epoch, VoiceCaptureSession session, STTSite site,
                        String maidId, MessageListener listener) {
            this.epoch = epoch;
            this.session = session;
            this.site = site;
            this.maidId = maidId;
            this.listener = listener;
        }
    }
}
