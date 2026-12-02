package com.huhutalk.common.voice;

import com.huhutalk.common.voice.LipSyncController.MouthPose;
import java.util.Arrays;

/**
 * 有界 16-bit PCM 的 20ms 窗口 RMS 响度包络（dBFS，相对满幅，不是物理声压）。
 *
 * <p>只保存每个窗口的 dBFS 结果，不保留 PCM 数组，也不在按播放位置查询时重新扫描
 * 帧数据。输入数组可以立即释放；构造后修改原数组不会影响本对象。16 KiB 量级的
 * 浮点数组足够 120 秒语音使用，后续 VAD/通话复用时只需读取窗口值。</p>
 *
 * <p>线程安全：构造后不可变，可在任意线程查询。</p>
 */
public final class PcmEnvelope {

    /** 相对 16-bit 满幅的静音门限；低于等于该值统一记为静音。 */
    public static final float SILENCE_DBFS = -100.0F;

    public static final int WINDOW_MILLIS = 20;
    public static final int MAX_PCM_BYTES = 16 * 1024 * 1024;
    public static final long MAX_DURATION_MILLIS = 120_000L;
    public static final int MAX_WINDOWS = 6_001;
    public static final int MIN_SAMPLE_RATE = 8_000;
    public static final int MAX_SAMPLE_RATE = 48_000;

    private final int sampleRate;
    private final int channels;
    private final boolean bigEndian;
    private final long durationMillis;
    private final int framesPerWindow;
    private final float[] windowDbfs;
    private final MouthPose[] mouthPoses;

    private PcmEnvelope(int sampleRate, int channels, boolean bigEndian,
                        long durationMillis, int framesPerWindow, float[] windowDbfs, float[] tone) {
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bigEndian = bigEndian;
        this.durationMillis = durationMillis;
        this.framesPerWindow = framesPerWindow;
        this.windowDbfs = windowDbfs;
        this.mouthPoses = calculateMouthPoses(windowDbfs, tone, System.getenv("HUHUTALK_MOUTH_TRIAL"));
    }

    /**
     * 从一个完整、连续的 16-bit PCM 数组构造包络。
     *
     * @throws IllegalArgumentException 数组为空、格式非法、时长/窗口数超限
     */
    public static PcmEnvelope fromPcm(byte[] pcm, int sampleRate, int channels,
                                      boolean bigEndian) {
        if (pcm == null) {
            throw new IllegalArgumentException("pcm is null");
        }
        return fromPcm(pcm, 0, pcm.length, sampleRate, channels, bigEndian);
    }

    /**
     * 从 PCM 数组的一段构造包络。WAV 可直接传入 data 载荷的 offset/length，避免复制
     * 整个容器；构造函数只读取该范围。
     *
     * @throws IllegalArgumentException 范围或格式非法、时长/窗口数超限
     */
    public static PcmEnvelope fromPcm(byte[] pcm, int offset, int length, int sampleRate,
                                      int channels, boolean bigEndian) {
        validate(pcm, offset, length, sampleRate, channels);
        int frameSize = channels * 2;
        long frames = length / frameSize;
        int framesPerWindow = Math.max(1, Math.round(sampleRate / 50.0F));
        int windows = (int) ((frames + framesPerWindow - 1L) / framesPerWindow);
        long durationMillis = Math.round(frames * 1000.0d / sampleRate);
        if (durationMillis <= 0L || durationMillis > MAX_DURATION_MILLIS) {
            throw new IllegalArgumentException("pcm duration is outside 1.."
                    + MAX_DURATION_MILLIS + " ms");
        }
        if (windows <= 0 || windows > MAX_WINDOWS) {
            throw new IllegalArgumentException("pcm window count is outside 1.."
                    + MAX_WINDOWS);
        }

        float[] windowDbfs = new float[windows];
        float[] tone = new float[windows];
        for (int window = 0; window < windows; window++) {
            long startFrame = (long) window * framesPerWindow;
            long endFrame = Math.min(frames, startFrame + framesPerWindow);
            double sumSquares = 0.0d;
            double differenceSquares = 0.0d;
            int[] previousSamples = new int[channels];
            long sampleCount = 0L;
            for (long frame = startFrame; frame < endFrame; frame++) {
                int frameOffset = offset + (int) (frame * frameSize);
                for (int channel = 0; channel < channels; channel++) {
                    int sampleOffset = frameOffset + channel * 2;
                    int sample = readSample(pcm, sampleOffset, bigEndian);
                    sumSquares += (double) sample * (double) sample;
                    if (frame > startFrame) {
                        double difference = sample - previousSamples[channel];
                        differenceSquares += difference * difference;
                    }
                    previousSamples[channel] = sample;
                    sampleCount++;
                }
            }
            windowDbfs[window] = toDbfs(sumSquares, sampleCount);
            tone[window] = sumSquares > 0.0d ? (float) (differenceSquares / sumSquares) : 0.0F;
        }
        return new PcmEnvelope(sampleRate, channels, bigEndian, durationMillis,
                framesPerWindow, windowDbfs, tone);
    }

    /** 窗口数（含最后不足 20ms 的窗口）。 */
    public int windowCount() {
        return windowDbfs.length;
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int channels() {
        return channels;
    }

    public boolean bigEndian() {
        return bigEndian;
    }

    public long durationMillis() {
        return durationMillis;
    }

    /** 每个窗口的采样帧数（普通采样率下等价于 20ms）。 */
    public int framesPerWindow() {
        return framesPerWindow;
    }

    /**
     * 按实际播放位置取包络值。负位置取第一窗，超过/等于时长取最后一窗；不会越界
     * 或抛异常，方便播放器在末尾附近反复查询。
     */
    public float dbfsAtMillis(long positionMillis) {
        long window = Math.max(0L, positionMillis) / WINDOW_MILLIS;
        if (window >= windowDbfs.length) {
            window = windowDbfs.length - 1L;
        }
        return windowDbfs[(int) window];
    }

    /** 按播放位置查询构造时预计算的相对响度口型，边界与包络查询一致。 */
    public MouthPose mouthPoseAtMillis(long positionMillis) {
        long window = Math.max(0L, positionMillis) / WINDOW_MILLIS;
        return mouthPoses[(int) Math.min(window, mouthPoses.length - 1L)];
    }

    static MouthPose[] calculateMouthPoses(float[] levels, String trial) {
        return calculateMouthPoses(levels, new float[levels.length], trial);
    }

    private static MouthPose[] calculateMouthPoses(float[] levels, float[] tone, String trial) {
        boolean optionA = "A".equals(trial);
        boolean optionB = "B".equals(trial);
        final float gate = -60.0F;
        float[] active = new float[levels.length];
        int count = 0;
        for (float level : levels) {
            if (level > gate) active[count++] = level;
        }
        MouthPose[] result = new MouthPose[levels.length];
        if (count == 0) {
            Arrays.fill(result, MouthPose.REST_CHILL);
            return result;
        }
        Arrays.sort(active, 0, count);
        float reference = active[(int) Math.floor((count - 1) * 0.9d)];
        float previous = gate;
        boolean falling = false;
        int fallingWindows = 0;
        boolean upperMiddle = false;
        float stableTone = 0.0F;
        int toneWindows = 0;
        for (int i = 0; i < levels.length; i++) {
            if (levels[i] <= gate) {
                result[i] = MouthPose.REST_CHILL;
                previous = gate;
                falling = false;
                fallingWindows = 0;
                upperMiddle = false;
                stableTone = 0.0F;
                toneWindows = 0;
                continue;
            }
            // 三窗中值抑制单窗尖峰；静音仍按原始窗立即闭嘴。
            float before = i > 0 && levels[i - 1] > gate ? levels[i - 1] : levels[i];
            float after = i + 1 < levels.length && levels[i + 1] > gate ? levels[i + 1] : levels[i];
            float filtered = Math.max(Math.min(before, levels[i]),
                    Math.min(Math.max(before, levels[i]), after));
            float delta = filtered - previous;
            if (delta > 0.75F) {
                falling = false;
                fallingWindows = 0;
            } else if (delta < -0.75F) {
                if (++fallingWindows >= 2) falling = true;
            } else {
                fallingWindows = 0;
            }
            float relative = filtered - reference;
            if (optionA || optionB) {
                result[i] = relative < -12.0F ? MouthPose.SOFT_SMILE2
                        : relative >= 0.0F ? MouthPose.WIDE_SURPRISE
                        : optionB ? (relative < -5.0F ? MouthPose.OPEN_SMILE1 : MouthPose.OPEN_SMILE1_INVERTED)
                        : (falling ? MouthPose.OPEN_SMILE1_INVERTED : MouthPose.OPEN_SMILE1);
            } else {
                // Tone changes must persist for two windows; they only release middle-band hysteresis.
                boolean toneChanged = false;
                if (stableTone == 0.0F) stableTone = tone[i];
                if (stableTone > 0.0F && tone[i] > 0.0F
                        && (tone[i] > stableTone * 1.8F || tone[i] < stableTone / 1.8F)
                        && Math.abs(delta) < 1.0F) {
                    if (++toneWindows >= 2) {
                        stableTone = tone[i];
                        toneWindows = 0;
                        toneChanged = true;
                    }
                } else {
                    toneWindows = 0;
                }
                if (relative < -12.0F) {
                    result[i] = MouthPose.SOFT_SMILE2;
                    upperMiddle = false;
                } else if (relative >= 0.0F) {
                    result[i] = MouthPose.WIDE_SURPRISE;
                    upperMiddle = true;
                } else {
                    if (toneChanged) upperMiddle = relative >= -5.0F;
                    else if (relative >= -4.0F) upperMiddle = true;
                    else if (relative < -6.0F || falling) upperMiddle = false;
                    result[i] = upperMiddle ? MouthPose.OPEN_SMILE1_INVERTED : MouthPose.OPEN_SMILE1;
                }
            }
            previous = filtered;
        }
        // Remove isolated voiced pose pulses without extending or filling silence.
        MouthPose[] cleaned = result.clone();
        for (int i = 1; i + 1 < result.length; i++) {
            if (result[i] != MouthPose.REST_CHILL && result[i - 1] != MouthPose.REST_CHILL
                    && result[i - 1] == result[i + 1] && result[i] != result[i - 1]) {
                cleaned[i] = result[i - 1];
            }
        }
        return cleaned;
    }

    /** 直接按窗口索引取值；越界索引会抛 {@link IndexOutOfBoundsException}。 */
    public float dbfsAtWindow(int windowIndex) {
        return windowDbfs[windowIndex];
    }

    private static int readSample(byte[] pcm, int offset, boolean bigEndian) {
        int first = pcm[offset] & 0xFF;
        int second = pcm[offset + 1] & 0xFF;
        int unsigned = bigEndian ? (first << 8) | second : second << 8 | first;
        return (short) unsigned;
    }

    private static float toDbfs(double sumSquares, long sampleCount) {
        if (sampleCount <= 0L || !(sumSquares > 0.0d)) {
            return SILENCE_DBFS;
        }
        double rms = Math.sqrt(sumSquares / sampleCount);
        double dbfs = 20.0d * Math.log10(rms / 32768.0d);
        if (!Double.isFinite(dbfs) || dbfs <= SILENCE_DBFS) {
            return SILENCE_DBFS;
        }
        return (float) Math.min(0.0d, dbfs);
    }

    private static void validate(byte[] pcm, int offset, int length, int sampleRate,
                                 int channels) {
        if (pcm == null || pcm.length == 0) {
            throw new IllegalArgumentException("pcm is empty");
        }
        if (sampleRate < MIN_SAMPLE_RATE || sampleRate > MAX_SAMPLE_RATE) {
            throw new IllegalArgumentException("sample rate is outside "
                    + MIN_SAMPLE_RATE + ".." + MAX_SAMPLE_RATE);
        }
        if (channels < 1 || channels > 2) {
            throw new IllegalArgumentException("channels must be 1 or 2");
        }
        if (offset < 0 || length <= 0 || offset > pcm.length - length) {
            throw new IllegalArgumentException("pcm range is outside the array");
        }
        if (length > MAX_PCM_BYTES) {
            throw new IllegalArgumentException("pcm exceeds " + MAX_PCM_BYTES + " bytes");
        }
        int frameSize = channels * 2;
        if (length % frameSize != 0) {
            throw new IllegalArgumentException("pcm does not contain complete 16-bit frames");
        }
    }
}
