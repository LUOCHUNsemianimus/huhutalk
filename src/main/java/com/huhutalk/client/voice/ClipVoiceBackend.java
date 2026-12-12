package com.huhutalk.client.voice;

import com.github.tartaricacid.touhoulittlemaid.client.sound.data.Mp3AudioStream;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.voice.PcmEnvelope;
import com.huhutalk.common.voice.VoicePlaybackSession;
import com.huhutalk.core.voice.VoiceAudioInfo;
import net.minecraft.client.Minecraft;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.BooleanControl;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 真实 MP3 → PCM → JavaSound Clip 的后台适配器。
 *
 * <p>解码固定使用 2 线程、4 排队上限的守护线程池；PCM 上限 16 MiB / 120 秒。
 * 每次打开都创建独立 Clip，暂停/继续通过 Clip.stop/start 保留帧位置。取消安全：
 * 调用者持有输出 future；任务开始与关键步骤检查 future 是否已完成，已打开 Clip 在
 * {@code output.complete(handle)} 返回 false（取消/晚到）时立即 close。</p>
 */
final class ClipVoiceBackend {

    private static final int MAX_PCM_BYTES = 16 * 1024 * 1024;
    private static final long MAX_PCM_MILLIS = 120_000L;
    private static final int READ_BUFFER_BYTES = 8192;
    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();
    // Includes opening and closing devices; a stuck device permanently occupies its slot.
    private static final Semaphore DEVICE_SLOTS = new Semaphore(4);

    private static final ExecutorService DECODER = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4),
            command -> {
                Thread thread = new Thread(command,
                        "huhutalk-voice-decode-" + THREAD_SEQUENCE.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    private ClipVoiceBackend() {
    }

    static void openAsync(byte[] mp3, float gain,
                          CompletableFuture<VoicePlaybackSession.AudioHandle> output) {
        openAsync(mp3, gain, output, () -> false);
    }

    static void openAsync(byte[] mp3, float gain,
                          CompletableFuture<VoicePlaybackSession.AudioHandle> output, BooleanSupplier muted) {
        try {
            DECODER.execute(() -> decode(mp3, gain, output, muted, null, false));
        } catch (RejectedExecutionException exception) {
            output.completeExceptionally(exception);
        }
    }

    enum Terminal { PLAYED, FAILED, UNCONFIRMED }

    static void openTracked(byte[] audio, float gain,
                            CompletableFuture<VoicePlaybackSession.AudioHandle> output,
                            BooleanSupplier muted, CompletableFuture<Terminal> terminal) {
        openObserved(audio, gain, output, muted, terminal, true);
    }

    static void openObserved(byte[] audio, float gain,
                             CompletableFuture<VoicePlaybackSession.AudioHandle> output,
                             BooleanSupplier muted, CompletableFuture<Terminal> terminal, boolean tracked) {
        try {
            DECODER.execute(() -> decode(audio, gain, output, muted, terminal, tracked));
        } catch (RejectedExecutionException exception) {
            output.completeExceptionally(exception);
            terminal.complete(Terminal.FAILED);
        }
    }

    private static void decode(byte[] mp3, float gain,
                               CompletableFuture<VoicePlaybackSession.AudioHandle> output, BooleanSupplier muted,
                               CompletableFuture<Terminal> terminal, boolean tracked) {
        if (output.isDone()) {
            if (terminal != null) terminal.complete(Terminal.FAILED);
            // 尚未开始就已取消：不打开流、不占解码时间。
            return;
        }
        if (!DEVICE_SLOTS.tryAcquire()) {
            output.completeExceptionally(new RejectedExecutionException("voice device limit reached"));
            if (terminal != null) terminal.complete(Terminal.FAILED);
            return;
        }
        Clip clip = null;
        boolean transferred = false;
        try {
            DecodedClip decoded = decodeToClip(mp3, gain, output, terminal);
            clip = decoded.clip();
            ClipHandle handle = new ClipHandle(clip, decoded.envelope(), gain, ClipVoiceBackend::currentGain, DEVICE_SLOTS::release, muted, terminal, tracked);
            transferred = true;
            if (!output.complete(handle)) {
                handle.close();
            }
        } catch (Throwable failure) {
            if (clip != null && !transferred) {
                closeDuringOpen(clip, terminal);
            }
            output.completeExceptionally(failure);
            if (terminal != null && !transferred) terminal.complete(Terminal.FAILED);
        } finally {
            if (!transferred) {
                DEVICE_SLOTS.release();
            }
        }
    }

    private static DecodedClip decodeToClip(byte[] audio, float gain,
                                            CompletableFuture<VoicePlaybackSession.AudioHandle> output, CompletableFuture<Terminal> terminal)
            throws Exception {
        if (VoiceAudioInfo.looksLikeWav(audio)) {
            return decodeWavToClip(audio, gain, output, terminal);
        }
        if (!com.huhutalk.integration.maid.MaidModPresence.isLoaded()) {
            throw new IOException("MP3 decoding support is unavailable");
        }
        return decodeMaidMp3ToClip(audio, gain, output, terminal);
    }

    private static DecodedClip decodeMaidMp3ToClip(byte[] audio, float gain,
            CompletableFuture<VoicePlaybackSession.AudioHandle> output,
            CompletableFuture<Terminal> terminal) throws Exception {
        Mp3AudioStream stream = null;
        try {
            stream = new Mp3AudioStream(audio);
            AudioFormat format = stream.getFormat();
            validateFormat(format);

            // 固定上限缓冲区：不会因为坏数据/超长音频无限扩容，也不需要 base64。
            byte[] pcm = new byte[MAX_PCM_BYTES];
            int length = 0;
            while (true) {
                checkCancelled(output);
                ByteBuffer buffer = stream.read(READ_BUFFER_BYTES);
                if (buffer == null) {
                    break;
                }
                int available = buffer.remaining();
                if (available == 0) {
                    break;
                }
                if (available > MAX_PCM_BYTES - length) {
                    throw new IOException("decoded voice audio exceeds 16 MiB");
                }
                buffer.get(pcm, length, available);
                length += available;
            }
            if (length <= 0) {
                throw new IOException("decoded voice audio is empty");
            }
            long frames = length / format.getFrameSize();
            long durationMillis = Math.round(frames * 1000.0d / format.getSampleRate());
            if (durationMillis <= 0L || durationMillis > MAX_PCM_MILLIS) {
                throw new IOException("decoded voice audio duration is out of range");
            }
            checkCancelled(output);
            // 只在这里基于已解码 PCM 建一次小包络；PCM 本体随后交给 Clip，不再保留。
            int envelopeLength = (int) (frames * format.getFrameSize());
            PcmEnvelope envelope = PcmEnvelope.fromPcm(pcm, 0, envelopeLength,
                    Math.round(format.getSampleRate()), format.getChannels(),
                    format.isBigEndian());

            Clip clip = AudioSystem.getClip();
            try {
                clip.open(format, pcm, 0, length);
            } catch (Exception exception) {
                closeDuringOpen(clip, terminal);
                throw exception;
            }
            try {
                applyGain(clip, gain);
            } catch (RuntimeException exception) {
                closeDuringOpen(clip, terminal);
                throw exception;
            }
            if (output.isDone()) {
                closeDuringOpen(clip, terminal);
                throw new CancellationException("voice playback cancelled");
            }
            return new DecodedClip(clip, envelope);
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (Exception exception) {
                    HuhuTalk.LOGGER.warn("[HuhuTalk] failed to close voice mp3 stream: {}",
                            exception.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * WAV 已是 16 kHz / mono / 16-bit little-endian PCM，直接按载荷偏移创建 Clip；
     * 不重新采样、不伪造编码。取消检查与音量/释放语义和 MP3 路径一致。
     */
    private static DecodedClip decodeWavToClip(byte[] wav, float gain,
                                               CompletableFuture<VoicePlaybackSession.AudioHandle> output, CompletableFuture<Terminal> terminal)
            throws Exception {
        checkCancelled(output);
        VoiceAudioInfo info = VoiceAudioInfo.parseWav(wav);
        if (info.pcmLength() > MAX_PCM_BYTES) {
            throw new IOException("decoded voice audio exceeds 16 MiB");
        }
        if (info.durationMillis() > MAX_PCM_MILLIS) {
            throw new IOException("decoded voice audio duration is out of range");
        }
        AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                info.sampleRate(), info.bitsPerSample(), info.channels(),
                info.channels() * info.bitsPerSample() / 8, info.sampleRate(), false);
        checkCancelled(output);
        PcmEnvelope envelope = PcmEnvelope.fromPcm(wav, info.pcmOffset(), info.pcmLength(),
                info.sampleRate(), info.channels(), false);

        Clip clip = AudioSystem.getClip();
        try {
            clip.open(format, wav, info.pcmOffset(), info.pcmLength());
        } catch (Exception exception) {
            closeDuringOpen(clip, terminal);
            throw exception;
        }
        try {
            applyGain(clip, gain);
        } catch (RuntimeException exception) {
            closeDuringOpen(clip, terminal);
            throw exception;
        }
        if (output.isDone()) {
            closeDuringOpen(clip, terminal);
            throw new CancellationException("voice playback cancelled");
        }
        return new DecodedClip(clip, envelope);
    }

    private static void validateFormat(AudioFormat format) throws IOException {
        if (format == null
                || !AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                || format.getSampleSizeInBits() != 16
                || format.getChannels() < 1 || format.getChannels() > 2
                || format.getSampleRate() < 8000.0F || format.getSampleRate() > 48000.0F
                || format.getFrameSize() <= 0) {
            throw new IOException("unsupported decoded audio format");
        }
    }

    /** 读取 MASTER * VOICE 音量；只在主线程 start 播放前调用一次。 */
    static float currentGain() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return 0.0F;
        }
        return minecraft.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER)
                * minecraft.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.VOICE);
    }

    private static void applyGain(Clip clip, float gain) {
        float clamped = clampGain(gain);
        // MASTER_GAIN 的最小值不一定是静音（部分声卡仍会漏音）；支持 MUTE 时按 gain==0
        // 显式静音，非零音量则确保解除静音。
        if (clip.isControlSupported(BooleanControl.Type.MUTE)) {
            BooleanControl mute = (BooleanControl) clip.getControl(BooleanControl.Type.MUTE);
            mute.setValue(clamped <= 0.0001F);
        }
        if (!clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
            return;
        }
        FloatControl control = (FloatControl) clip.getControl(FloatControl.Type.MASTER_GAIN);
        float decibels = clamped <= 0.0001F
                ? control.getMinimum()
                : (float) (20.0d * Math.log10(clamped));
        control.setValue(Math.max(control.getMinimum(),
                Math.min(control.getMaximum(), decibels)));
    }

    private static void checkCancelled(
            CompletableFuture<VoicePlaybackSession.AudioHandle> output) {
        if (output.isDone()) {
            throw new CancellationException("voice playback cancelled");
        }
    }

    private static void closeDuringOpen(Clip clip, CompletableFuture<Terminal> terminal) {
        if (terminal == null) {
            closeQuietly(clip);
        } else if (!closeConfirmed(clip)) {
            terminal.complete(Terminal.UNCONFIRMED);
        }
    }

    private static boolean closeConfirmed(Clip clip) {
        try {
            clip.close();
            return !clip.isOpen();
        } catch (RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not confirm voice device closure", failure);
            return false;
        }
    }

    private static void closeQuietly(Clip clip) {
        try {
            clip.close();
        } catch (RuntimeException ignored) {
            // 释放失败不能把已经离开的页面重新拉回播放状态。
        }
    }

    private static float clampGain(float gain) {
        return Math.max(0.0F, Math.min(1.0F, gain));
    }

    private record DecodedClip(Clip clip, PcmEnvelope envelope) {
    }

    static final class ClipHandle implements VoicePlaybackSession.AudioHandle {
        private final Clip clip;
        private final PcmEnvelope envelope;
        private final Object commands = new Object();
        private volatile Sample sample = new Sample(0L, 0L, VoicePlaybackSession.SILENCE_DBFS, 0L);
        private volatile RuntimeException failure;
        private volatile boolean desiredPlaying;
        private boolean closed;
        private float requestedGain;
        private long revision;
        private volatile Sample readSample = sample;
        private final Supplier<Float> gainSupplier;
        private final Runnable release;
        private final BooleanSupplier muted;
        private final CompletableFuture<Terminal> terminal;
        private final boolean tracked;

        ClipHandle(Clip clip, PcmEnvelope envelope, float gain, Supplier<Float> gainSupplier, Runnable release) {
            this(clip, envelope, gain, gainSupplier, release, () -> false, null);
        }

        ClipHandle(Clip clip, PcmEnvelope envelope, float gain, Supplier<Float> gainSupplier,
                           Runnable release, BooleanSupplier muted, CompletableFuture<Terminal> terminal) {
            this(clip, envelope, gain, gainSupplier, release, muted, terminal, terminal != null);
        }

        ClipHandle(Clip clip, PcmEnvelope envelope, float gain, Supplier<Float> gainSupplier,
                   Runnable release, BooleanSupplier muted, CompletableFuture<Terminal> terminal, boolean tracked) {
            this.clip = clip;
            this.envelope = envelope;
            this.requestedGain = clampGain(gain);
            this.gainSupplier = gainSupplier;
            this.release = release;
            this.muted = muted;
            this.terminal = terminal;
            this.tracked = tracked;
            Thread worker = new Thread(this::run, "huhutalk-voice-device-" + THREAD_SEQUENCE.incrementAndGet());
            worker.setDaemon(true);
            worker.start();
        }

        @Override
        public void start() {
            float gain = clampGain(gainSupplier.get());
            synchronized (commands) {
                if (!closed) {
                    requestedGain = gain;
                    desiredPlaying = true;
                    revision++;
                    commands.notifyAll();
                }
            }
        }

        @Override
        public void pause() {
            synchronized (commands) {
                desiredPlaying = false;
                revision++;
                clearLevel();
                commands.notifyAll();
            }
        }

        @Override
        public PcmEnvelope envelope() { return envelope; }

        @Override
        public long positionMillis() {
            RuntimeException error = failure;
            if (error != null) throw error;
            readSample = sample;
            return readSample.position();
        }

        @Override
        public long durationMillis() {
            return readSample.duration();
        }

        @Override
        public float levelDbfs() {
            Sample current = readSample;
            // Never animate from an old device sample when the audio worker is stalled.
            return !desiredPlaying || System.nanoTime() - current.sampledAt() > TimeUnit.MILLISECONDS.toNanos(250)
                    ? VoicePlaybackSession.SILENCE_DBFS : current.level();
        }

        @Override
        public void close() {
            synchronized (commands) {
                closed = true;
                desiredPlaying = false;
                revision++;
                clearLevel();
                commands.notifyAll();
            }
        }

        private void clearLevel() {
            Sample current = sample;
            sample = new Sample(current.position(), current.duration(), VoicePlaybackSession.SILENCE_DBFS, 0L);
            readSample = sample;
        }

        private void run() {
            boolean playing = false;
            long appliedRevision = -1L;
            float gain = requestedGain;
            boolean wasMuted = false;
            boolean natural = false;
            try {
                while (true) {
                    boolean nextPlaying;
                    long nextRevision;
                    synchronized (commands) {
                        if (closed) break;
                        nextPlaying = desiredPlaying;
                        nextRevision = revision;
                        gain = requestedGain;
                    }
                    boolean mutedNow = muted.getAsBoolean();
                    if (nextPlaying && (nextRevision != appliedRevision || mutedNow != wasMuted)) {
                        applyGain(clip, mutedNow ? 0.0F : gain);
                    }
                    wasMuted = mutedNow;
                    if (tracked && (mutedNow || nextPlaying && gain <= 0.0001F)) break;
                    if (nextRevision != appliedRevision) {
                        if (nextPlaying) {
                            synchronized (commands) {
                                if (closed || revision != nextRevision) continue;
                                // Commit the start before releasing the lock; device calls never hold it.
                            }
                            if (!playing) clip.start();
                        } else if (playing) {
                            clip.stop();
                        }
                        playing = nextPlaying;
                        appliedRevision = nextRevision;
                    }
                    long position = Math.max(0L, clip.getMicrosecondPosition() / 1000L);
                    long duration = Math.max(0L, clip.getMicrosecondLength() / 1000L);
                    float level = VoicePlaybackSession.SILENCE_DBFS;
                    if (playing && !mutedNow && gain > 0.0001F) {
                        float dbfs = envelope.dbfsAtMillis(position);
                        if (dbfs > VoicePlaybackSession.SILENCE_DBFS) {
                            float corrected = dbfs + (float) (20.0d * Math.log10(gain));
                            if (Float.isFinite(corrected)) {
                                level = Math.max(VoicePlaybackSession.SILENCE_DBFS, Math.min(0.0F, corrected));
                            }
                        }
                    }
                    boolean atEnd = tracked && playing && clip.getFrameLength() > 0
                            && clip.getLongFramePosition() >= clip.getFrameLength() && !clip.isRunning();
                    synchronized (commands) {
                        if (atEnd && !closed && revision == appliedRevision) {
                            natural = true;
                            break;
                        }
                        if (!closed && revision == appliedRevision) {
                            sample = new Sample(position, duration, level, System.nanoTime());
                        }
                        if (!closed && revision == appliedRevision) commands.wait(25L);
                    }
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                synchronized (commands) {
                    if (!closed) failure = new IllegalStateException("voice device worker interrupted", exception);
                }
            } catch (RuntimeException exception) {
                synchronized (commands) {
                    if (!closed) failure = exception;
                }
            } finally {
                try {
                    if (terminal == null) {
                        closeQuietly(clip);
                    } else {
                        boolean confirmed = closeConfirmed(clip);
                        synchronized (commands) {
                            terminal.complete(!confirmed ? Terminal.UNCONFIRMED
                                    : natural && !closed && !muted.getAsBoolean() ? Terminal.PLAYED : Terminal.FAILED);
                        }
                    }
                } finally {
                    release.run();
                }
            }
        }

        private record Sample(long position, long duration, float level, long sampledAt) { }
    }
}
