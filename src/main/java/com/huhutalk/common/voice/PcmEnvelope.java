package com.huhutalk.common.voice;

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

    private PcmEnvelope(int sampleRate, int channels, boolean bigEndian,
                        long durationMillis, int framesPerWindow, float[] windowDbfs) {
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bigEndian = bigEndian;
        this.durationMillis = durationMillis;
        this.framesPerWindow = framesPerWindow;
        this.windowDbfs = windowDbfs;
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
        for (int window = 0; window < windows; window++) {
            long startFrame = (long) window * framesPerWindow;
            long endFrame = Math.min(frames, startFrame + framesPerWindow);
            double sumSquares = 0.0d;
            long sampleCount = 0L;
            for (long frame = startFrame; frame < endFrame; frame++) {
                int frameOffset = offset + (int) (frame * frameSize);
                for (int channel = 0; channel < channels; channel++) {
                    int sampleOffset = frameOffset + channel * 2;
                    int sample = readSample(pcm, sampleOffset, bigEndian);
                    sumSquares += (double) sample * (double) sample;
                    sampleCount++;
                }
            }
            windowDbfs[window] = toDbfs(sumSquares, sampleCount);
        }
        return new PcmEnvelope(sampleRate, channels, bigEndian, durationMillis,
                framesPerWindow, windowDbfs);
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
