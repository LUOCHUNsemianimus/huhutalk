package com.huhutalk.client.voice;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.VoiceActivityDetector;
import com.huhutalk.common.voice.VoiceCallCaptureState;
import com.huhutalk.common.voice.VoiceDeviceSlots;
import com.huhutalk.core.voice.VoiceAudioInfo;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.client.MaidCallSpeechBridge;
import net.minecraft.client.Minecraft;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 实时通话的本地录音、VAD 与 STT 入口。
 *
 * <p>录音使用 JavaSound {@link TargetDataLine}，格式固定为 16 kHz / mono / 16-bit LE，
 * 每 20ms 一帧。设备选择通过女仆集成桥复用 TLM 的麦克风选择，从而遵从
 * {@code AIConfig.STT_MICROPHONE}。完整一句先封成合法 WAV，再通过 prepared ticket
 * 让 TLM 原有 STTClient（ALIYUN/TENCENT/SILICONFLOW）发送请求；mixin 在
 * {@code MicrophoneManager.startRecord} HEAD 消费该 WAV 并取消第二路真实录音。</p>
 *
 * <p>每次 capture 是一个独立 {@link Job}：token、detector、listener、turn/epoch 和
 * line 都属于该 job。worker 只触碰自己的 job；状态与回调回到主线程后再次核对 job，
 * 旧 worker/finally/失败/识别都不能清除新 job。录音线程只负责 open/read，stop/close
 * 交给独立有界 closer，避免 close 排在阻塞 read 后面把取消卡住。</p>
 */
public final class CallSpeechInput {

    public static final AudioFormat FORMAT = new AudioFormat(16_000.0F, 16, 1, true, false);
    public static final int MAX_TRANSCRIPT_CHARS = 500;
    public static final long RECOGNITION_TIMEOUT_MILLIS = 30_000L;
    public static final int MAX_WAV_PCM_BYTES = 600 * 1024;

    private static final int WAV_HEADER_BYTES = 44;
    private static final ThreadLocal<Prepared> PREPARED = new ThreadLocal<>();
    private static final ThreadPoolExecutor RECORDER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1),
            runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-call-mic");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    /**
     * 设备关闭的串行执行器：队列 4，且本类只提交“每个 handle 一次”的关闭任务。
     * <p>设备槽位全局最多 2 个，每个 handle 由 {@link Job#handle} 原子摘除后只投递
     * 一次，因此任何时刻在途 + 排队的 close 任务最多 2 个，小于队列容量 4；正常
     * 情况下 {@link #closeAsync} 不会拒绝。执行器 private、不 shutdown，也绝不退回
     * 临时线程、CallerRuns 或主线程同步 close。</p>
     */
    private static final ThreadPoolExecutor CLOSER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4),
            runnable -> {
                Thread thread = new Thread(runnable, "huhutalk-call-mic-close");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private static final ScheduledThreadPoolExecutor TIMER = createTimer();

    public interface Listener {
        default void onDiscarded() {}

        default void onSpeechStarted() {
        }

        /** 成功识别一句；调用方随后应停止录音并发送 TRANSCRIPT。 */
        void onTranscript(String text, int turn, long epoch);

        /** 识别/麦克风失败；reasonKey 是固定翻译键。 */
        void onFailure(String reasonKey, int turn, long epoch);
    }

    private final VoiceCallCaptureState capture = new VoiceCallCaptureState();
    private volatile Job job;

    public int microphoneLevel() {
        var current = job;
        return current != null && isRecording() ? Math.round(current.level) : -100;
    }

    public void releasePushToTalk() {
        var current = job;
        if (current != null && current.manual) current.release = true;
    }

    public boolean isBusy() {
        return capture.isBusy();
    }

    public boolean isRecording() {
        return capture.phase() == VoiceCallCaptureState.Phase.CAPTURING;
    }

    public boolean isRecognizing() {
        return capture.phase() == VoiceCallCaptureState.Phase.RECOGNIZING;
    }

    /** nowNanos 必须是未扣除暂停时长的 System.nanoTime()，与识别 deadline 使用同一时钟。 */
    public boolean isRecognitionTimedOut(long nowNanos) {
        Job current = job;
        return current != null
                && capture.phase() == VoiceCallCaptureState.Phase.RECOGNIZING
                && nowNanos >= current.recognitionDeadlineNanos;
    }

    /** 开始监听一句；调用方必须在客户端主线程调用。 */
    public boolean start(long epoch, int turn, Listener listener) {
        return start(epoch, turn, listener, false);
    }

    public boolean start(long epoch, int turn, Listener listener, boolean manual) {
        if (listener == null) {
            return false;
        }
        long token = capture.begin();
        if (token == 0L) {
            return false;
        }
        Job next = new Job(token, epoch, turn, listener);
        next.manual = manual;
        if (manual) next.detector.startManual();
        job = next;
        try {
            RECORDER.execute(() -> recordLoop(next));
            return true;
        } catch (RejectedExecutionException exception) {
            // 队列有界：拒绝是明确失败，由调用方按一次失败处理；不能丢 line。
            if (job == next) {
                job = null;
            }
            capture.cancel(token);
            return false;
        }
    }

    static TargetDataLine configuredMicrophone() throws javax.sound.sampled.LineUnavailableException {
        Mixer.Info info = MaidCallSpeechBridge.microphoneInfo(FORMAT);
        if (info == null) return null;
        Mixer mixer = AudioSystem.getMixer(info);
        DataLine.Info lineInfo = new DataLine.Info(TargetDataLine.class, FORMAT);
        return mixer.isLineSupported(lineInfo) ? (TargetDataLine) mixer.getLine(lineInfo) : null;
    }

    /** Recognizes a VAD utterance supplied by the caller's already open PCM capture. */
    public void recognizePcm(byte[] pcm, Listener listener) {
        if (pcm == null || pcm.length == 0 || pcm.length > MAX_WAV_PCM_BYTES) return;
        long token = capture.begin();
        if (token == 0L) return;
        Job next = new Job(token, 0, 0, listener);
        job = next;
        if (capture.prepare(token)) beginRecognition(next, buildWav(pcm));
    }

    /** 取消当前整段采集/识别，并让旧 token 的所有晚到回调失效。 */
    public void cancel() {
        Job current = job;
        job = null;
        capture.cancel();
        PREPARED.remove();
        if (current != null) {
            cancelTimeout(current);
            releaseLine(current);
        }
    }

    /** 识别超过 30s：作废旧回调并按固定原因通知一次。 */
    public void failRecognitionTimeout() {
        Job current = job;
        if (current == null) {
            return;
        }
        failJob(current, "message.huhutalk.voice_call.recognition_timeout");
    }

    /**
     * 由 {@code MicrophoneManagerMixin} 在静态 startRecord HEAD 调用。只有当前 job
     * 持有本次 prepared ticket 才消费 WAV 并返回 true；调用方随后 cancel 原录音。
     */
    public static boolean consumePrepared(Consumer<byte[]> original) {
        Prepared prepared = PREPARED.get();
        if (prepared == null || prepared.consumed || original == null
                || !prepared.owner.isCurrent(prepared.job)) {
            return false;
        }
        prepared.consumed = true;
        try {
            original.accept(prepared.wav);
        } catch (RuntimeException exception) {
            prepared.owner.failJob(prepared.job,
                    "message.huhutalk.voice_call.stt_unavailable");
        } finally {
            PREPARED.remove();
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 录音/VAD
    // ------------------------------------------------------------------

    private void recordLoop(Job current) {
        TargetDataLine opened = null;
        VoiceDeviceSlots.Lease lease = null;
        try {
            if (!isCurrent(current)) {
                return;
            }
            if (!MaidModPresence.isLoaded()) {
                postFailure(current, "message.huhutalk.voice_call.no_mic");
                return;
            }
            // 设备/打开中线程的全局准入。满 2 个时立即失败，绝不排队等待或新建线程。
            lease = VoiceDeviceSlots.tryAcquire();
            if (lease == null) {
                postFailure(current, "message.huhutalk.voice_call.mic_busy");
                return;
            }
            opened = configuredMicrophone();
            if (opened == null) {
                postFailure(current, "message.huhutalk.voice_call.no_mic");
                return;
            }
            opened.open(FORMAT);
            // 迟到打开：取消可能发生在 open 期间。先核对 job 再 start，失效则由本 worker
            // 关闭设备且不启动采集，不能把旧 line 发布给新 job。
            if (!isCurrent(current)
                    || capture.phase() != VoiceCallCaptureState.Phase.CAPTURING) {
                return;
            }
            opened.start();
            // 设备与槽位一起绑定到独立 handle；取消只原子摘掉 handle，实际 close 由 closer
            // 完成并归还槽位，不在取消时提前返还容量。
            DeviceHandle handle = new DeviceHandle(opened, lease);
            opened = null;
            lease = null;
            current.handle.set(handle);
            byte[] frame = new byte[VoiceActivityDetector.FRAME_BYTES];
            int fill = 0;
            while (isCurrent(current)
                    && capture.phase() == VoiceCallCaptureState.Phase.CAPTURING) {
                DeviceHandle activeHandle = current.handle.get();
                TargetDataLine active = activeHandle == null ? null : activeHandle.line();
                if (active == null) {
                    return;
                }
                int read = active.read(frame, fill, frame.length - fill);
                if (read <= 0) {
                    if (current.handle.get() == null) {
                        return;
                    }
                    continue;
                }
                fill += read;
                if (fill < frame.length) {
                    continue;
                }
                fill = 0;
                // 读帧可能阻塞很久；醒来后必须再次确认 job 仍有效，detector 只能来自本 job。
                if (!isCurrent(current)
                        || capture.phase() != VoiceCallCaptureState.Phase.CAPTURING) {
                    return;
                }
                current.level = VoiceActivityDetector.frameDbfs(frame);
                var settings = com.huhutalk.client.settings.HuhuTalkClientSettings.groupMicrophone();
                current.detector.configure(settings.thresholdDbfs(), settings.silenceMillis());
                var event = current.release ? current.detector.stopManual()
                        : current.detector.accept(frame, 0, frame.length);
                if (event == VoiceActivityDetector.Event.DISCARDED && current.manual) {
                    post(() -> {
                        if (isCurrent(current)) {
                            cancel();
                            current.listener.onDiscarded();
                        }
                    });
                    return;
                }
                if (event == VoiceActivityDetector.Event.STARTED) {
                    post(() -> {
                        if (isCurrent(current) && current.listener != null
                                && capture.phase() == VoiceCallCaptureState.Phase.CAPTURING) {
                            current.listener.onSpeechStarted();
                        }
                    });
                } else if (event == VoiceActivityDetector.Event.COMPLETED) {
                    byte[] pcm = current.detector.audio();
                    // 立即进入 PREPARING：从 VAD 完成到主线程发起 STT 之间没有 idle 空窗。
                    if (!capture.prepare(current.token)) {
                        return;
                    }
                    releaseLine(current);
                    if (pcm == null || pcm.length > MAX_WAV_PCM_BYTES) {
                        postFailure(current, "message.huhutalk.voice_call.recognition_failed");
                        return;
                    }
                    byte[] wav;
                    try {
                        wav = buildWav(pcm);
                        VoiceAudioInfo.parseWav(wav);
                    } catch (RuntimeException exception) {
                        postFailure(current, "message.huhutalk.voice_call.recognition_failed");
                        return;
                    }
                    post(() -> beginRecognition(current, wav));
                    return;
                }
            }
        } catch (Throwable throwable) {
            postFailure(current, "message.huhutalk.voice_call.recognition_failed");
        } finally {
            if (opened != null) {
                closeAsync(new DeviceHandle(opened, lease));
            } else if (lease != null) {
                // 没有成功拿到设备：worker 自己归还，不制造一个空 closer 任务。
                lease.close();
            }
            releaseLine(current);
        }
    }

    private void beginRecognition(Job current, byte[] wav) {
        if (!isCurrent(current)
                || capture.phase() != VoiceCallCaptureState.Phase.PREPARING) {
            return;
        }
        BiConsumer<Consumer<String>, Runnable> recognizer = MaidModPresence.isLoaded()
                ? MaidCallSpeechBridge.configuredRecognizer() : null;
        if (recognizer == null) {
            failJob(current, "message.huhutalk.voice_call.stt_unavailable");
            return;
        }
        if (!capture.recognize(current.token)) {
            return;
        }
        current.recognitionDeadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(RECOGNITION_TIMEOUT_MILLIS);
        AtomicBoolean finished = new AtomicBoolean(false);
        Consumer<String> onSuccess = text -> {
            if (finished.compareAndSet(false, true)) {
                post(() -> finishTranscript(current, text));
            }
        };
        Runnable onFailure = () -> {
            if (finished.compareAndSet(false, true)) {
                postFailure(current, "message.huhutalk.voice_call.recognition_failed");
            }
        };
        Prepared prepared = new Prepared(this, current, wav);
        try {
            PREPARED.set(prepared);
            recognizer.accept(onSuccess, onFailure);
        } catch (RuntimeException exception) {
            failJob(current, "message.huhutalk.voice_call.stt_unavailable");
            return;
        } finally {
            PREPARED.remove();
        }
        if (!prepared.consumed) {
            // 原 STTClient 没有走到可消费的 startRecord（例如无设备/站点异常），
            // 不能悄悄再开第二路录音。
            failJob(current, "message.huhutalk.voice_call.stt_unavailable");
            return;
        }
        if (!isCurrent(current)
                || capture.phase() != VoiceCallCaptureState.Phase.RECOGNIZING) {
            return;
        }
        current.timeoutFuture = TIMER.schedule(() -> post(() -> {
            if (isCurrent(current)
                    && capture.phase() == VoiceCallCaptureState.Phase.RECOGNIZING) {
                failJob(current, "message.huhutalk.voice_call.recognition_timeout");
            }
        }), RECOGNITION_TIMEOUT_MILLIS + 500L, TimeUnit.MILLISECONDS);
    }

    private void finishTranscript(Job current, String text) {
        if (!isCurrent(current)
                || capture.phase() != VoiceCallCaptureState.Phase.RECOGNIZING) {
            return;
        }
        String safe = text == null ? "" : text.strip();
        if (safe.isBlank() || safe.length() > MAX_TRANSCRIPT_CHARS) {
            failJob(current, safe.length() > MAX_TRANSCRIPT_CHARS
                    ? "message.huhutalk.voice_call.text_too_long"
                    : "message.huhutalk.voice_call.recognition_empty");
            return;
        }
        Listener listener = current.listener;
        clearJob(current);
        if (listener != null) {
            listener.onTranscript(safe, current.turn, current.epoch);
        }
    }

    /** 仅在主线程调用；先核对 job 仍是当前 job，再清理并通知一次。 */
    private void failJob(Job current, String reasonKey) {
        if (!isCurrent(current)) {
            return;
        }
        Listener listener = current.listener;
        clearJob(current);
        if (listener != null) {
            listener.onFailure(reasonKey, current.turn, current.epoch);
        }
    }

    private void clearJob(Job current) {
        if (job == current) {
            job = null;
        }
        capture.finish(current.token);
        cancelTimeout(current);
        releaseLine(current);
    }

    private void postFailure(Job current, String reasonKey) {
        post(() -> failJob(current, reasonKey));
    }

    private static void cancelTimeout(Job current) {
        ScheduledFuture<?> future = current.timeoutFuture;
        current.timeoutFuture = null;
        if (future != null) {
            future.cancel(false);
        }
    }

    private boolean isCurrent(Job current) {
        return current != null && job == current && capture.isCurrent(current.token);
    }

    private static void releaseLine(Job current) {
        DeviceHandle handle = current.handle.getAndSet(null);
        if (handle != null) {
            closeAsync(handle);
        }
    }

    private static void closeAsync(DeviceHandle handle) {
        if (handle == null) {
            return;
        }
        try {
            // 单队列直接投递：容量证明见 CLOSER 注释，正常不会拒绝。
            CLOSER.execute(handle::close);
        } catch (RejectedExecutionException exception) {
            // 不新增线程、不使用 CallerRuns、不在主线程同步 close。只有执行器被外部
            // shutdown 或出现异常状态才可能到这里，保留现场并记录固定告警。
            HuhuTalk.LOGGER.warn("[HuhuTalk] call mic close queue rejected; device left open");
        }
    }

    private static void post(Runnable task) {
        try {
            Minecraft.getInstance().execute(task);
        } catch (RuntimeException exception) {
            HuhuTalk.LOGGER.warn("[HuhuTalk] cannot dispatch call speech callback");
        }
    }

    private static ScheduledThreadPoolExecutor createTimer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "huhutalk-call-stt-timer");
            thread.setDaemon(true);
            return thread;
        });
        // 取消后的定时任务立即从队列移除，长时间通话不会无界残留。
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    /** 16k mono 16-bit little-endian 的规范 WAV 容器。 */
    static byte[] buildWav(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || pcm.length % 2 != 0) {
            throw new IllegalArgumentException("call pcm is empty or not 16-bit aligned");
        }
        int dataSize = pcm.length;
        int riffSize = 36 + dataSize;
        byte[] wav = new byte[WAV_HEADER_BYTES + dataSize];
        writeAscii(wav, 0, "RIFF");
        writeIntLE(wav, 4, riffSize);
        writeAscii(wav, 8, "WAVE");
        writeAscii(wav, 12, "fmt ");
        writeIntLE(wav, 16, 16);
        writeShortLE(wav, 20, 1);
        writeShortLE(wav, 22, 1);
        writeIntLE(wav, 24, 16_000);
        writeIntLE(wav, 28, 32_000);
        writeShortLE(wav, 32, 2);
        writeShortLE(wav, 34, 16);
        writeAscii(wav, 36, "data");
        writeIntLE(wav, 40, dataSize);
        System.arraycopy(pcm, 0, wav, WAV_HEADER_BYTES, dataSize);
        return wav;
    }

    private static void writeAscii(byte[] target, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, target, offset, bytes.length);
    }

    private static void writeShortLE(byte[] target, int offset, int value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void writeIntLE(byte[] target, int offset, int value) {
        target[offset] = (byte) (value & 0xFF);
        target[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        target[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        target[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    /** 包可见仅为纯 fake line 测试；构造与 close 都不属于公开 API。 */
    static final class DeviceHandle {
        private final TargetDataLine line;
        private final VoiceDeviceSlots.Lease lease;
        private final AtomicBoolean closed = new AtomicBoolean();

        DeviceHandle(TargetDataLine line, VoiceDeviceSlots.Lease lease) {
            this.line = line;
            this.lease = lease;
        }

        private TargetDataLine line() {
            return line;
        }

        /**
         * 原子关闭一次：先 stop/close 设备，确认 isOpen() 为 false 后才归还设备槽位。
         * <p>若关闭抛错、仍 open 或查询失败，则保留 lease（最多 2 槽），避免把坏设备
         * 的容量还回去后继续无限打开新设备。</p>
         */
        void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                line.stop();
            } catch (RuntimeException ignored) {
                // 设备可能已由失败路径停止。
            }
            try {
                line.close();
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] call mic line close failed: {}",
                        exception.getClass().getSimpleName());
            }
            boolean stillOpen;
            try {
                stillOpen = line.isOpen();
            } catch (RuntimeException exception) {
                HuhuTalk.LOGGER.warn("[HuhuTalk] call mic line open check failed: {}",
                        exception.getClass().getSimpleName());
                stillOpen = true;
            }
            if (stillOpen) {
                // 固定日志：设备未确认关闭，保留槽位，不再归还容量。
                HuhuTalk.LOGGER.warn("[HuhuTalk] call mic device still open after close; keeping device slot");
                return;
            }
            lease.close();
        }
    }

    private static final class Job {
        private final long token;
        private final long epoch;
        private final int turn;
        private final Listener listener;
        private final VoiceActivityDetector detector = new VoiceActivityDetector();
        private final AtomicReference<DeviceHandle> handle = new AtomicReference<>();
        private boolean manual;
        private volatile boolean release;
        private volatile float level = -100;
        private volatile ScheduledFuture<?> timeoutFuture;
        private volatile long recognitionDeadlineNanos;

        private Job(long token, long epoch, int turn, Listener listener) {
            this.token = token;
            this.epoch = epoch;
            this.turn = turn;
            this.listener = listener;
        }
    }

    private static final class Prepared {
        private final CallSpeechInput owner;
        private final Job job;
        private final byte[] wav;
        private boolean consumed;

        private Prepared(CallSpeechInput owner, Job job, byte[] wav) {
            this.owner = owner;
            this.job = job;
            this.wav = wav;
        }
    }
}
