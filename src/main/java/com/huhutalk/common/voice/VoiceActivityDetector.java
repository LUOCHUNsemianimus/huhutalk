package com.huhutalk.common.voice;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/**
 * 纯 Java 的单句语音活动检测（VAD）。
 *
 * <p>输入固定为 16 kHz / mono / 16-bit little-endian PCM 的 20ms 帧（640 bytes）。
 * 只在连续语音达到 100ms 后才真正开始缓存，并保留启动前 200ms 的 pre-roll，确保首字
 * 不被截掉。句尾约 600ms 静音收尾；短噪声（有效语音不足 250ms）静默丢弃。单句最多
 * 18 秒，超过即封顶输出；取消会立即丢弃全部缓冲。静音不会累计到小时级内存。</p>
 *
 * <p>本类独立于 Minecraft / 声卡 / STT，可在录音线程中调用；实例非线程安全。</p>
 */
public final class VoiceActivityDetector {

    public static final int FRAME_BYTES = 640;
    public static final int FRAME_MILLIS = 20;
    public static final int PRE_ROLL_FRAMES = 10;
    public static final int SPEECH_TRIGGER_FRAMES = 5;
    public static final int SILENCE_END_FRAMES = 30;
    public static final int MIN_SPEECH_FRAMES = 13;
    public static final int MAX_FRAMES = 18_000 / FRAME_MILLIS;
    public static final float THRESHOLD_DBFS = -38.0F;

    public enum Event {
        NONE,
        STARTED,
        COMPLETED,
        DISCARDED
    }

    private final int maxFrames;
    private float threshold = THRESHOLD_DBFS;
    private int silenceEndFrames = SILENCE_END_FRAMES;
    private boolean manual;

    public void configure(float thresholdDbfs, int silenceMillis) {
        threshold = Float.isFinite(thresholdDbfs) ? Math.clamp(thresholdDbfs, -65, -10) : THRESHOLD_DBFS;
        silenceEndFrames = Math.clamp(silenceMillis / FRAME_MILLIS, 10, 125);
    }

    public void startManual() {
        cancel();
        trigger();
        speechFrames = 0;
        manual = true;
    }

    public Event stopManual() {
        if (!manual) return Event.NONE;
        return finish();
    }

    public VoiceActivityDetector() {
        this(MAX_FRAMES);
    }

    public VoiceActivityDetector(int maxFrames) {
        this.maxFrames = maxFrames;
    }

    private final byte[] partial = new byte[FRAME_BYTES];
    private int partialFill;
    private final ArrayDeque<byte[]> preRoll = new ArrayDeque<>(PRE_ROLL_FRAMES);
    private ByteArrayOutputStream utterance;
    private int utteranceFrames;
    private int speechFrames;
    private int silenceFrames;
    private int consecutiveSpeech;
    private boolean triggered;
    private byte[] completed;

    /**
     * 输入任意长度的 PCM 片段；内部聚合成 640-byte 帧。返回本片段产生的最后一个事件。
     */
    public Event accept(byte[] pcm, int offset, int length) {
        if (pcm == null || offset < 0 || length <= 0 || offset > pcm.length - length) {
            return Event.NONE;
        }
        Event last = Event.NONE;
        int index = offset;
        int remaining = length;
        while (remaining > 0) {
            int copy = Math.min(remaining, FRAME_BYTES - partialFill);
            System.arraycopy(pcm, index, partial, partialFill, copy);
            partialFill += copy;
            index += copy;
            remaining -= copy;
            if (partialFill == FRAME_BYTES) {
                Event event = processFrame(partial.clone());
                partialFill = 0;
                if (event != Event.NONE) {
                    last = event;
                }
                if (event == Event.COMPLETED || event == Event.DISCARDED) {
                    return last;
                }
            }
        }
        return last;
    }

    public boolean isTriggered() {
        return triggered;
    }

    public boolean isFinished() {
        return completed != null;
    }

    /** 仅 COMPLETED 后可用；返回不含 WAV 头的裸 PCM 副本，否则 null。 */
    public byte[] audio() {
        return completed == null ? null : completed.clone();
    }

    /** 立即丢弃当前句；后续帧从静音/新句开始。 */
    public void cancel() {
        reset();
        completed = null;
    }

    private Event processFrame(byte[] frame) {
        boolean speech = frameDbfs(frame) > threshold;
        if (!triggered) {
            preRoll.addLast(frame);
            while (preRoll.size() > PRE_ROLL_FRAMES) {
                preRoll.removeFirst();
            }
            if (speech) {
                consecutiveSpeech++;
                if (consecutiveSpeech >= SPEECH_TRIGGER_FRAMES) {
                    trigger();
                    return Event.STARTED;
                }
            } else {
                consecutiveSpeech = 0;
            }
            return Event.NONE;
        }

        append(frame);
        if (speech) {
            speechFrames++;
            silenceFrames = 0;
        } else {
            silenceFrames++;
        }
        if (utteranceFrames >= maxFrames || !manual && silenceFrames >= silenceEndFrames) {
            return finish();
        }
        return Event.NONE;
    }

    private void trigger() {
        triggered = true;
        utterance = new ByteArrayOutputStream(maxFrames * FRAME_BYTES);
        for (byte[] frame : preRoll) {
            utterance.write(frame, 0, frame.length);
        }
        utteranceFrames = preRoll.size();
        preRoll.clear();
        // pre-roll 的末尾正好是触发所需的连续语音帧。
        speechFrames = SPEECH_TRIGGER_FRAMES;
        silenceFrames = 0;
    }

    private void append(byte[] frame) {
        utterance.write(frame, 0, frame.length);
        utteranceFrames++;
    }

    private Event finish() {
        byte[] pcm = utterance == null ? null : utterance.toByteArray();
        boolean valid = pcm != null && pcm.length >= FRAME_BYTES
                && speechFrames >= MIN_SPEECH_FRAMES;
        reset();
        if (!valid) {
            completed = null;
            return Event.DISCARDED;
        }
        completed = pcm;
        return Event.COMPLETED;
    }

    private void reset() {
        partialFill = 0;
        preRoll.clear();
        utterance = null;
        utteranceFrames = 0;
        speechFrames = 0;
        silenceFrames = 0;
        consecutiveSpeech = 0;
        triggered = false;
        manual = false;
    }

    /** 一帧 16-bit little-endian PCM 的 RMS 响度（dBFS，相对满幅）。 */
    public static float frameDbfs(byte[] frame) {
        if (frame == null || frame.length < 2) {
            return PcmEnvelope.SILENCE_DBFS;
        }
        int samples = frame.length / 2;
        double sum = 0.0d;
        for (int i = 0; i < samples; i++) {
            int lo = frame[i * 2] & 0xFF;
            int hi = frame[i * 2 + 1] & 0xFF;
            int sample = (short) (hi << 8 | lo);
            sum += (double) sample * (double) sample;
        }
        if (samples <= 0 || sum <= 0.0d) {
            return PcmEnvelope.SILENCE_DBFS;
        }
        double dbfs = 20.0d * Math.log10(Math.sqrt(sum / samples) / 32768.0d);
        if (!Double.isFinite(dbfs) || dbfs <= PcmEnvelope.SILENCE_DBFS) {
            return PcmEnvelope.SILENCE_DBFS;
        }
        return (float) Math.min(0.0d, dbfs);
    }
}
