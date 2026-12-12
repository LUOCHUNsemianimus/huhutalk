package com.huhutalk.core.voice;

/**
 * 纯 Java 的 MP3（MPEG-1/2/2.5 Layer III）帧解析与真实时长计算。
 *
 * <p>本类<b>不做 PCM 解码</b>，不依赖 Minecraft/TLM/客户端类，也不新增第三方依赖：
 * 只扫描 ID3v2 标签之后的连续 MPEG Layer III 帧头，按每帧采样数与采样率累加得到
 * 精确时长。解码与播放由下一张卡的客户端播放器负责。</p>
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>空音频、非 MP3、Layer I/II、保留版本/采样率、free bitrate、截断帧、帧间
 *       采样率/声道变化一律拒绝。</li>
 *   <li>单音频 ≤ {@link #MAX_AUDIO_BYTES}，时长 ≤ {@link #MAX_DURATION_MILLIS}
 *       （120 秒）；超限明确失败，不做截断。</li>
 *   <li>接受开头一个或多个 ID3v2 标签、结尾可选 ID3v1 标签或少量 0 填充。</li>
 * </ul>
 *
 * <p><b>线程：</b>纯内存计算，可在后台线程调用。</p>
 */
public final class VoiceMp3Info {

    /** 与 {@link QwenTtsClient#MAX_AUDIO_BYTES}、{@link VoiceAssetStore#MAX_AUDIO_BYTES} 一致。 */
    public static final int MAX_AUDIO_BYTES = 2 * 1024 * 1024;
    public static final long MAX_DURATION_MILLIS = 120_000L;
    /** 结尾允许的 0 填充上限，避免把任意垃圾当成合法尾部。 */
    private static final int MAX_TRAILING_ZERO_BYTES = 1024;
    private static final int ID3V1_LENGTH = 128;

    private static final int[][] BITRATES_KBPS = {
            // MPEG-1 Layer III：index 0 为 free，1..14 有效
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},
            // MPEG-2 / MPEG-2.5 Layer III
            {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160}
    };
    private static final int[][] SAMPLE_RATES = {
            {44100, 48000, 32000}, // MPEG-1
            {22050, 24000, 16000}, // MPEG-2
            {11025, 12000, 8000}   // MPEG-2.5
    };

    private final int sampleRate;
    private final int channels;
    private final int frameCount;
    private final long durationMillis;
    private final int byteSize;

    private VoiceMp3Info(int sampleRate, int channels, int frameCount,
                         long durationMillis, int byteSize) {
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.frameCount = frameCount;
        this.durationMillis = durationMillis;
        this.byteSize = byteSize;
    }

    /**
     * 解析 MP3 并计算时长。
     *
     * @throws VoiceException {@code AUDIO_EMPTY} / {@code AUDIO_TOO_LARGE} /
     *                        {@code AUDIO_INVALID}
     */
    public static VoiceMp3Info parse(byte[] mp3) {
        if (mp3 == null || mp3.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY,
                    "audio is empty");
        }
        if (mp3.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                    "audio exceeds " + MAX_AUDIO_BYTES + " bytes");
        }

        int offset = skipId3v2Tags(mp3);
        int frames = 0;
        long totalSamples = 0L;
        int sampleRate = -1;
        int channels = -1;

        while (offset + 4 <= mp3.length) {
            if (isId3v1(mp3, offset, mp3.length) || isTrailingZeroFiller(mp3, offset)) {
                break;
            }
            int header = readInt(mp3, offset);
            if ((header & 0xFFE00000) != 0xFFE00000) {
                throw invalid("MPEG frame sync is missing at offset " + offset);
            }

            int versionBits = (mp3[offset + 1] >> 3) & 0x03;
            int layerBits = (mp3[offset + 1] >> 1) & 0x03;
            if (versionBits == 1) {
                throw invalid("MPEG version bits are reserved");
            }
            if (layerBits != 1) {
                throw invalid("only MPEG Layer III is supported");
            }
            boolean mpeg1 = versionBits == 3;
            int rateTable = mpeg1 ? 0 : (versionBits == 2 ? 1 : 2);

            int bitrateIndex = (mp3[offset + 2] >> 4) & 0x0F;
            int sampleRateIndex = (mp3[offset + 2] >> 2) & 0x03;
            int padding = (mp3[offset + 2] >> 1) & 0x01;
            int channelMode = (mp3[offset + 3] >> 6) & 0x03;

            if (bitrateIndex == 0 || bitrateIndex == 15) {
                throw invalid("MPEG bitrate index is free or reserved");
            }
            if (sampleRateIndex == 3) {
                throw invalid("MPEG sample rate index is reserved");
            }

            int bitrateKbps = BITRATES_KBPS[mpeg1 ? 0 : 1][bitrateIndex];
            int frameRate = SAMPLE_RATES[rateTable][sampleRateIndex];
            int samplesPerFrame = mpeg1 ? 1152 : 576;
            int coefficient = mpeg1 ? 144 : 72;
            int frameLength = coefficient * bitrateKbps * 1000 / frameRate + padding;
            if (frameLength < 4 || offset + frameLength > mp3.length) {
                throw invalid("MPEG frame is truncated at offset " + offset);
            }

            if (sampleRate < 0) {
                sampleRate = frameRate;
                channels = channelMode == 3 ? 1 : 2;
            } else if (sampleRate != frameRate || channels != (channelMode == 3 ? 1 : 2)) {
                throw invalid("MPEG stream changes sample rate or channel mode");
            }

            totalSamples += samplesPerFrame;
            if (totalSamples * 1000L > MAX_DURATION_MILLIS * frameRate) {
                throw new VoiceException(VoiceException.Code.AUDIO_INVALID,
                        "audio exceeds " + MAX_DURATION_MILLIS + " ms");
            }
            frames++;
            offset += frameLength;
        }

        if (frames == 0) {
            throw invalid("audio contains no MPEG Layer III frame");
        }
        if (!isAcceptableTail(mp3, offset)) {
            throw invalid("audio has trailing data after the last MPEG frame");
        }

        long durationMillis = Math.round(totalSamples * 1000.0d / sampleRate);
        if (durationMillis <= 0L || durationMillis > MAX_DURATION_MILLIS) {
            throw invalid("audio duration is outside 1.." + MAX_DURATION_MILLIS + " ms");
        }
        return new VoiceMp3Info(sampleRate, channels, frames, durationMillis, mp3.length);
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int channels() {
        return channels;
    }

    public int frameCount() {
        return frameCount;
    }

    public long durationMillis() {
        return durationMillis;
    }

    public int byteSize() {
        return byteSize;
    }

    /** 跳过开头连续的一个或多个 ID3v2 标签。 */
    private static int skipId3v2Tags(byte[] mp3) {
        int offset = 0;
        while (offset + 10 <= mp3.length
                && mp3[offset] == 'I' && mp3[offset + 1] == 'D' && mp3[offset + 2] == '3') {
            int major = mp3[offset + 3] & 0xFF;
            int revision = mp3[offset + 4] & 0xFF;
            if (major == 0xFF || revision == 0xFF) {
                throw invalid("ID3v2 version bytes are invalid");
            }
            int flags = mp3[offset + 5] & 0xFF;
            // tag size 是 4 个 7-bit synchsafe 字节，最高位必须为 0。
            for (int i = 6; i <= 9; i++) {
                if ((mp3[offset + i] & 0x80) != 0) {
                    throw invalid("ID3v2 size is not synchsafe");
                }
            }
            long size = ((long) (mp3[offset + 6] & 0x7F) << 21)
                    | ((long) (mp3[offset + 7] & 0x7F) << 14)
                    | ((long) (mp3[offset + 8] & 0x7F) << 7)
                    | (long) (mp3[offset + 9] & 0x7F);
            long total = 10L + size + ((flags & 0x10) != 0 ? 10L : 0L);
            if (total > mp3.length || offset + total > mp3.length) {
                throw invalid("ID3v2 tag is truncated");
            }
            offset += (int) total;
        }
        return offset;
    }

    private static boolean isId3v1(byte[] mp3, int offset, int length) {
        return length - offset == ID3V1_LENGTH
                && mp3[offset] == 'T' && mp3[offset + 1] == 'A' && mp3[offset + 2] == 'G';
    }

    private static boolean isTrailingZeroFiller(byte[] mp3, int offset) {
        int remaining = mp3.length - offset;
        if (remaining <= 0 || remaining > MAX_TRAILING_ZERO_BYTES) {
            return false;
        }
        for (int i = offset; i < mp3.length; i++) {
            if (mp3[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAcceptableTail(byte[] mp3, int offset) {
        if (offset == mp3.length) {
            return true;
        }
        return isId3v1(mp3, offset, mp3.length) || isTrailingZeroFiller(mp3, offset);
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    private static VoiceException invalid(String message) {
        return new VoiceException(VoiceException.Code.AUDIO_INVALID, message);
    }

    @Override
    public String toString() {
        // 只含技术字段，不包含任何音频内容或凭据。
        return "VoiceMp3Info[sampleRate=" + sampleRate + ", channels=" + channels
                + ", frameCount=" + frameCount + ", durationMillis=" + durationMillis
                + ", byteSize=" + byteSize + "]";
    }
}
