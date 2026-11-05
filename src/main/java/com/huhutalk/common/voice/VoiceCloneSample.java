package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.core.voice.VoiceMp3Info;

import java.util.Base64;
import java.util.Set;

/**
 * 音色克隆样本的纯 Java 校验。
 *
 * <p>支持与玩家原声严格 16 kHz / 20 秒规则<b>相互独立</b>的克隆子集：</p>
 * <ul>
 *   <li>WAV：PCM 16-bit，单/双声道，采样率 16/22.05/24/32/44.1/48 kHz；</li>
 *   <li>MP3：复用 {@link VoiceMp3Info} 的完整帧解析；</li>
 *   <li>公共约束：时长 5..60 秒，总字节 ≤2 MiB。</li>
 * </ul>
 * <p>不削弱 {@code VoiceAudioInfo} 的旧录音校验；本类只用于下一张卡的克隆上传。</p>
 */
public final class VoiceCloneSample {

    public static final int MIN_DURATION_MILLIS = 5_000;
    public static final int MAX_DURATION_MILLIS = 60_000;
    public static final int MAX_AUDIO_BYTES = VoiceMp3Info.MAX_AUDIO_BYTES;

    public static final String CODEC_WAV = "wav";
    public static final String CODEC_MP3 = "mp3";
    public static final String MIME_WAV = "audio/wav";
    public static final String MIME_MP3 = "audio/mpeg";

    private static final int RIFF_HEADER_BYTES = 12;
    private static final int PCM_FORMAT = 1;
    private static final int MIN_FMT_BYTES = 16;
    private static final int MAX_FMT_BYTES = 18;
    private static final Set<Integer> WAV_SAMPLE_RATES =
            Set.of(16_000, 22_050, 24_000, 32_000, 44_100, 48_000);

    private final byte[] audio;
    private final String codec;
    private final String mimeType;
    private final int sampleRate;
    private final int channels;
    private final int bitsPerSample;
    private final long durationMillis;

    private VoiceCloneSample(byte[] audio, String codec, String mimeType, int sampleRate,
                             int channels, int bitsPerSample, long durationMillis) {
        this.audio = audio.clone();
        this.codec = codec;
        this.mimeType = mimeType;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bitsPerSample = bitsPerSample;
        this.durationMillis = durationMillis;
    }

    /**
     * 自动识别 WAV 或 MP3 并做克隆约束校验。
     *
     * @throws VoiceException AUDIO_EMPTY / AUDIO_TOO_LARGE / AUDIO_INVALID
     */
    public static VoiceCloneSample parse(byte[] audio) {
        if (audio == null || audio.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY,
                    "clone sample is empty");
        }
        if (audio.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                    "clone sample exceeds " + MAX_AUDIO_BYTES + " bytes");
        }
        if (looksLikeWav(audio)) {
            return parseWav(audio);
        }
        VoiceMp3Info mp3 = VoiceMp3Info.parse(audio);
        requireDuration(mp3.durationMillis());
        return new VoiceCloneSample(audio, CODEC_MP3, MIME_MP3,
                mp3.sampleRate(), mp3.channels(), 0, mp3.durationMillis());
    }

    public static boolean looksLikeWav(byte[] audio) {
        return audio != null && audio.length >= RIFF_HEADER_BYTES
                && audio[0] == 'R' && audio[1] == 'I' && audio[2] == 'F' && audio[3] == 'F'
                && audio[8] == 'W' && audio[9] == 'A' && audio[10] == 'V' && audio[11] == 'E';
    }

    private static VoiceCloneSample parseWav(byte[] wav) {
        long riffSize = readUnsignedInt(wav, 4);
        if (riffSize != wav.length - 8L) {
            throw invalid("WAV RIFF size does not match the file length");
        }
        int fmtOffset = -1;
        int fmtSize = 0;
        int dataOffset = -1;
        int dataSize = 0;
        int offset = RIFF_HEADER_BYTES;
        while (offset < wav.length) {
            if (offset + 8 > wav.length) {
                throw invalid("WAV chunk header is truncated");
            }
            long declared = readUnsignedInt(wav, offset + 4);
            if (declared > Integer.MAX_VALUE) {
                throw invalid("WAV chunk is too large");
            }
            int chunkSize = (int) declared;
            long payload = (long) offset + 8L;
            long paddedEnd = payload + chunkSize + (chunkSize & 1L);
            if (paddedEnd > wav.length) {
                throw invalid("WAV chunk payload or padding is truncated");
            }
            if (isChunk(wav, offset, "fmt ")) {
                if (fmtOffset >= 0) {
                    throw invalid("WAV contains duplicate fmt chunks");
                }
                if (chunkSize != MIN_FMT_BYTES && chunkSize != MAX_FMT_BYTES) {
                    throw invalid("WAV fmt chunk size must be 16 or 18");
                }
                fmtOffset = (int) payload;
                fmtSize = chunkSize;
            } else if (isChunk(wav, offset, "data")) {
                if (dataOffset >= 0) {
                    throw invalid("WAV contains duplicate data chunks");
                }
                if (fmtOffset < 0) {
                    throw invalid("WAV data chunk appears before fmt");
                }
                if (chunkSize <= 0) {
                    throw invalid("WAV data chunk is empty");
                }
                dataOffset = (int) payload;
                dataSize = chunkSize;
            }
            offset = (int) paddedEnd;
        }
        if (fmtOffset < 0 || dataOffset < 0) {
            throw invalid("WAV is missing fmt or data chunk");
        }
        if (fmtSize == MAX_FMT_BYTES && readUnsignedShort(wav, fmtOffset + 16) != 0) {
            throw invalid("WAV fmt extension is not PCM");
        }
        int format = readUnsignedShort(wav, fmtOffset);
        int channels = readUnsignedShort(wav, fmtOffset + 2);
        long sampleRate = readUnsignedInt(wav, fmtOffset + 4);
        long byteRate = readUnsignedInt(wav, fmtOffset + 8);
        int blockAlign = readUnsignedShort(wav, fmtOffset + 12);
        int bitsPerSample = readUnsignedShort(wav, fmtOffset + 14);
        if (format != PCM_FORMAT) {
            throw invalid("WAV must be uncompressed PCM");
        }
        if (bitsPerSample != 16) {
            throw invalid("WAV must be 16-bit PCM");
        }
        if (channels != 1 && channels != 2) {
            throw invalid("WAV must be mono or stereo");
        }
        if (!WAV_SAMPLE_RATES.contains((int) sampleRate)) {
            throw invalid("WAV sample rate is not supported for cloning");
        }
        int expectedAlign = channels * bitsPerSample / 8;
        if (blockAlign != expectedAlign) {
            throw invalid("WAV block alignment does not match PCM parameters");
        }
        if (byteRate != sampleRate * expectedAlign) {
            throw invalid("WAV byte rate does not match PCM parameters");
        }
        if (dataSize % expectedAlign != 0) {
            throw invalid("WAV data chunk does not contain complete PCM frames");
        }
        long frames = dataSize / (long) expectedAlign;
        if (frames <= 0L) {
            throw invalid("WAV data chunk has no frames");
        }
        if (frames * 1000L < (long) MIN_DURATION_MILLIS * sampleRate
                || frames * 1000L > (long) MAX_DURATION_MILLIS * sampleRate) {
            throw invalid("clone sample duration is outside "
                    + MIN_DURATION_MILLIS + ".." + MAX_DURATION_MILLIS + " ms");
        }
        long durationMillis = Math.max(MIN_DURATION_MILLIS,
                Math.min(MAX_DURATION_MILLIS,
                        Math.round(frames * 1000.0d / sampleRate)));
        return new VoiceCloneSample(wav, CODEC_WAV, MIME_WAV, (int) sampleRate,
                channels, bitsPerSample, durationMillis);
    }

    private static void requireDuration(long durationMillis) {
        if (durationMillis < MIN_DURATION_MILLIS || durationMillis > MAX_DURATION_MILLIS) {
            throw invalid("clone sample duration is outside "
                    + MIN_DURATION_MILLIS + ".." + MAX_DURATION_MILLIS + " ms");
        }
    }

    private static boolean isChunk(byte[] bytes, int offset, String id) {
        return bytes[offset] == id.charAt(0)
                && bytes[offset + 1] == id.charAt(1)
                && bytes[offset + 2] == id.charAt(2)
                && bytes[offset + 3] == id.charAt(3);
    }

    private static int readUnsignedShort(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
    }

    private static long readUnsignedInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFFL)
                | ((bytes[offset + 1] & 0xFFL) << 8)
                | ((bytes[offset + 2] & 0xFFL) << 16)
                | ((bytes[offset + 3] & 0xFFL) << 24);
    }

    private static VoiceException invalid(String message) {
        return new VoiceException(VoiceException.Code.AUDIO_INVALID, message);
    }

    public String codec() {
        return codec;
    }

    public String mimeType() {
        return mimeType;
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int channels() {
        return channels;
    }

    public int bitsPerSample() {
        return bitsPerSample;
    }

    public long durationMillis() {
        return durationMillis;
    }

    public int byteSize() {
        return audio.length;
    }

    /** 防御性复制。 */
    public byte[] bytes() {
        return audio.clone();
    }

    /** 下一张卡可直接使用的 base64 data URI。 */
    public String dataUri() {
        return "data:" + mimeType + ";base64,"
                + Base64.getEncoder().encodeToString(audio);
    }

    @Override
    public String toString() {
        return "VoiceCloneSample[codec=" + codec + ", sampleRate=" + sampleRate
                + ", channels=" + channels + ", bitsPerSample=" + bitsPerSample
                + ", durationMillis=" + durationMillis + ", byteSize=" + audio.length + "]";
    }
}
