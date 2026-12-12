package com.huhutalk.core.voice;

/**
 * 纯 Java 的语音音频格式识别：MP3（复用 {@link VoiceMp3Info} 的真实帧解析）与
 * 严格的 PCM WAV 校验。
 *
 * <p>本类不依赖 Minecraft / TLM / 客户端类，也不做任何解码；WAV 只校验 RIFF
 * 容器、fmt/data 块边界与 PCM 参数，并暴露 PCM 载荷的偏移/长度供播放层直接创建
 * {@code AudioFormat}/{@code Clip}，避免重录或假编码。</p>
 *
 * <h2>WAV 严格边界</h2>
 * <ul>
 *   <li>RIFF 声明长度必须与文件实际长度一致；必须是 {@code WAVE}。</li>
 *   <li>允许有界未知块和偶数对齐 padding，但块头/载荷/尾 padding 不得越界。</li>
 *   <li>必须且只能有一个 {@code fmt } 和一个 {@code data}，且 {@code fmt } 在
 *       {@code data} 之前；拒绝缺失、重复或截断。</li>
 *   <li>只接受 PCM、单声道、16 bit、16000 Hz、little endian，并核对
 *       byteRate / blockAlign 与采样参数一致。</li>
 *   <li>音频载荷必须是完整帧（长度为 blockAlign 整数倍），时长
 *       {@code >0} 且 {@code <=20 秒}，总字节 {@code <=2 MiB}。</li>
 * </ul>
 *
 * <p><b>线程：</b>纯内存计算，可在后台线程调用。</p>
 */
public final class VoiceAudioInfo {

    public static final String CODEC_MP3 = "mp3";
    public static final String CODEC_WAV = "wav";
    public static final String MIME_MP3 = "audio/mpeg";
    public static final String MIME_WAV = "audio/wav";

    public static final int WAV_SAMPLE_RATE = 16_000;
    public static final int WAV_CHANNELS = 1;
    public static final int WAV_BITS_PER_SAMPLE = 16;
    public static final int WAV_BLOCK_ALIGN = WAV_CHANNELS * WAV_BITS_PER_SAMPLE / 8;
    public static final int WAV_BYTE_RATE = WAV_SAMPLE_RATE * WAV_BLOCK_ALIGN;
    public static final long MAX_WAV_DURATION_MILLIS = 20_000L;
    public static final int MAX_AUDIO_BYTES = VoiceMp3Info.MAX_AUDIO_BYTES;

    private static final int RIFF_HEADER_BYTES = 12;
    private static final int MIN_FMT_BYTES = 16;
    private static final int MAX_FMT_BYTES = 18;
    private static final int PCM_FORMAT = 1;
    private static final int MAX_DATA_CHUNK_BYTES = 2 * 1024 * 1024;

    private final String codec;
    private final String mimeType;
    private final int sampleRate;
    private final int channels;
    private final int bitsPerSample;
    private final long durationMillis;
    private final int byteSize;
    private final int pcmOffset;
    private final int pcmLength;

    private VoiceAudioInfo(String codec, String mimeType, int sampleRate, int channels,
                           int bitsPerSample, long durationMillis, int byteSize,
                           int pcmOffset, int pcmLength) {
        this.codec = codec;
        this.mimeType = mimeType;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bitsPerSample = bitsPerSample;
        this.durationMillis = durationMillis;
        this.byteSize = byteSize;
        this.pcmOffset = pcmOffset;
        this.pcmLength = pcmLength;
    }

    /**
     * 识别并解析一段音频：WAV 走严格 PCM 校验，其余按 MP3 帧解析。
     *
     * @throws VoiceException AUDIO_EMPTY / AUDIO_TOO_LARGE / AUDIO_INVALID
     */
    public static VoiceAudioInfo parse(byte[] audio) {
        requireBounded(audio);
        if (looksLikeWav(audio)) {
            return parseWav(audio);
        }
        VoiceMp3Info mp3 = VoiceMp3Info.parse(audio);
        return new VoiceAudioInfo(CODEC_MP3, MIME_MP3, mp3.sampleRate(), mp3.channels(),
                0, mp3.durationMillis(), mp3.byteSize(), -1, 0);
    }

    /** 仅按 RIFF/WAVE 魔数判断，不做块校验；用于在调用严格解析前分流。 */
    public static boolean looksLikeWav(byte[] audio) {
        return audio != null
                && audio.length >= RIFF_HEADER_BYTES
                && audio[0] == 'R' && audio[1] == 'I' && audio[2] == 'F' && audio[3] == 'F'
                && audio[8] == 'W' && audio[9] == 'A' && audio[10] == 'V' && audio[11] == 'E';
    }

    /**
     * 严格解析 16 kHz / mono / 16-bit PCM WAV。
     *
     * @throws VoiceException AUDIO_EMPTY / AUDIO_TOO_LARGE / AUDIO_INVALID
     */
    public static VoiceAudioInfo parseWav(byte[] wav) {
        requireBounded(wav);
        if (!looksLikeWav(wav)) {
            throw invalid("WAV is missing the RIFF/WAVE header");
        }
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
            boolean fmt = isChunk(wav, offset, "fmt ");
            boolean data = isChunk(wav, offset, "data");
            if (fmt) {
                if (fmtOffset >= 0) {
                    throw invalid("WAV contains duplicate fmt chunks");
                }
                if (chunkSize != MIN_FMT_BYTES && chunkSize != MAX_FMT_BYTES) {
                    throw invalid("WAV fmt chunk size must be 16 or 18");
                }
                fmtOffset = (int) payload;
                fmtSize = chunkSize;
            } else if (data) {
                if (dataOffset >= 0) {
                    throw invalid("WAV contains duplicate data chunks");
                }
                if (fmtOffset < 0) {
                    throw invalid("WAV data chunk appears before fmt");
                }
                if (chunkSize <= 0) {
                    throw invalid("WAV data chunk is empty");
                }
                if (chunkSize > MAX_DATA_CHUNK_BYTES) {
                    throw invalid("WAV data chunk is too large");
                }
                dataOffset = (int) payload;
                dataSize = chunkSize;
            }
            // 未知块允许存在，但仍须满足上面的块边界与 padding 检查。
            offset = (int) paddedEnd;
        }

        if (fmtOffset < 0) {
            throw invalid("WAV is missing the fmt chunk");
        }
        if (dataOffset < 0) {
            throw invalid("WAV is missing the data chunk");
        }
        if (fmtSize == MAX_FMT_BYTES && readUnsignedShort(wav, fmtOffset + 16) != 0) {
            throw invalid("WAV fmt extension is not PCM");
        }

        int audioFormat = readUnsignedShort(wav, fmtOffset);
        int channels = readUnsignedShort(wav, fmtOffset + 2);
        long sampleRate = readUnsignedInt(wav, fmtOffset + 4);
        long byteRate = readUnsignedInt(wav, fmtOffset + 8);
        int blockAlign = readUnsignedShort(wav, fmtOffset + 12);
        int bitsPerSample = readUnsignedShort(wav, fmtOffset + 14);

        if (audioFormat != PCM_FORMAT) {
            throw invalid("WAV audio format is not uncompressed PCM");
        }
        if (channels != WAV_CHANNELS) {
            throw invalid("WAV must be mono");
        }
        if (bitsPerSample != WAV_BITS_PER_SAMPLE) {
            throw invalid("WAV must be 16-bit");
        }
        if (sampleRate != WAV_SAMPLE_RATE) {
            throw invalid("WAV must be 16000 Hz");
        }
        if (blockAlign != WAV_BLOCK_ALIGN) {
            throw invalid("WAV block alignment does not match PCM parameters");
        }
        if (byteRate != (long) WAV_SAMPLE_RATE * WAV_BLOCK_ALIGN) {
            throw invalid("WAV byte rate does not match PCM parameters");
        }
        if (dataSize % WAV_BLOCK_ALIGN != 0) {
            throw invalid("WAV data chunk does not contain complete PCM frames");
        }

        long frames = dataSize / (long) WAV_BLOCK_ALIGN;
        long maxFrames = MAX_WAV_DURATION_MILLIS * WAV_SAMPLE_RATE / 1000L;
        if (frames <= 0L || frames > maxFrames) {
            throw invalid("WAV duration is outside 1.." + MAX_WAV_DURATION_MILLIS + " ms");
        }
        long durationMillis = Math.max(1L,
                Math.round(frames * 1000.0d / WAV_SAMPLE_RATE));
        return new VoiceAudioInfo(CODEC_WAV, MIME_WAV, WAV_SAMPLE_RATE, WAV_CHANNELS,
                WAV_BITS_PER_SAMPLE, durationMillis, wav.length, dataOffset, dataSize);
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
        return byteSize;
    }

    /** PCM 载荷起始偏移；MP3 为 -1。 */
    public int pcmOffset() {
        return pcmOffset;
    }

    /** PCM 载荷字节数；MP3 为 0。 */
    public int pcmLength() {
        return pcmLength;
    }

    private static void requireBounded(byte[] audio) {
        if (audio == null || audio.length == 0) {
            throw new VoiceException(VoiceException.Code.AUDIO_EMPTY, "audio is empty");
        }
        if (audio.length > MAX_AUDIO_BYTES) {
            throw new VoiceException(VoiceException.Code.AUDIO_TOO_LARGE,
                    "audio exceeds " + MAX_AUDIO_BYTES + " bytes");
        }
    }

    private static boolean isChunk(byte[] bytes, int offset, String id) {
        return bytes[offset] == id.charAt(0)
                && bytes[offset + 1] == id.charAt(1)
                && bytes[offset + 2] == id.charAt(2)
                && bytes[offset + 3] == id.charAt(3);
    }

    /** RIFF 多字节字段一律 little endian。 */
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

    @Override
    public String toString() {
        return "VoiceAudioInfo[codec=" + codec + ", sampleRate=" + sampleRate
                + ", channels=" + channels + ", bitsPerSample=" + bitsPerSample
                + ", durationMillis=" + durationMillis + ", byteSize=" + byteSize
                + ", pcmOffset=" + pcmOffset + ", pcmLength=" + pcmLength + "]";
    }
}
