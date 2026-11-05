package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 克隆样本格式/时长/完整帧边界测试；样本全部本地构造，不依赖客户端录音。
 */
public class VoiceCloneSampleTest {

    private static final int[] MPEG1_BITRATES =
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_BITRATES =
            {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[][] SAMPLE_RATES = {
            {44100, 48000, 32000},
            {22050, 24000, 16000},
            {11025, 12000, 8000}
    };

    @Test
    public void acceptsFiveSecondMonoWavAndBuildsDataUri() {
        byte[] wav = wav(16_000, 1, 16_000 * 5);
        VoiceCloneSample sample = VoiceCloneSample.parse(wav);
        assertEquals(VoiceCloneSample.CODEC_WAV, sample.codec());
        assertEquals(VoiceCloneSample.MIME_WAV, sample.mimeType());
        assertEquals(16_000, sample.sampleRate());
        assertEquals(1, sample.channels());
        assertEquals(16, sample.bitsPerSample());
        assertEquals(5_000L, sample.durationMillis());
        assertEquals(wav.length, sample.byteSize());
        assertTrue(sample.dataUri().startsWith("data:audio/wav;base64,"));
        assertArrayEquals(wav, Base64.getDecoder().decode(
                sample.dataUri().substring("data:audio/wav;base64,".length())));
    }

    @Test
    public void acceptsStereo48kAndSixtySecondBoundary() {
        VoiceCloneSample stereo = VoiceCloneSample.parse(wav(48_000, 2, 48_000 * 5));
        assertEquals(48_000, stereo.sampleRate());
        assertEquals(2, stereo.channels());
        assertEquals(5_000L, stereo.durationMillis());

        VoiceCloneSample maximum = VoiceCloneSample.parse(wav(16_000, 1, 16_000 * 60));
        assertEquals(60_000L, maximum.durationMillis());
    }

    @Test
    public void rejectsDurationAndSampleRateOutsideCloneSubset() {
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(16_000, 1, 16_000 * 5 - 1));
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(16_000, 1, 16_000 * 60 + 1_600));
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(8_000, 1, 8_000 * 5));
    }

    @Test
    public void rejectsWrongPcmParametersAndMalformedChunks() {
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wavWithBits(16_000, 1, 16_000 * 5, 24));
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wavWithBits(16_000, 1, 16_000 * 5, 8));

        byte[] valid = wav(16_000, 1, 16_000 * 5);
        byte[] truncated = java.util.Arrays.copyOf(valid, valid.length - 1);
        assertCode(VoiceException.Code.AUDIO_INVALID, truncated);

        byte[] wrongRiff = valid.clone();
        writeInt(wrongRiff, 4, wrongRiff.length - 9);
        assertCode(VoiceException.Code.AUDIO_INVALID, wrongRiff);

        byte[] incompleteFrame = wav(16_000, 1, 16_000 * 5);
        writeInt(incompleteFrame, 40, incompleteFrame.length - 45);
        assertCode(VoiceException.Code.AUDIO_INVALID, incompleteFrame);
    }

    @Test
    public void rejectsOversizedAndEmptySamples() {
        assertCode(VoiceException.Code.AUDIO_EMPTY, (byte[]) null);
        assertCode(VoiceException.Code.AUDIO_EMPTY, new byte[0]);
        assertCode(VoiceException.Code.AUDIO_TOO_LARGE,
                new byte[VoiceCloneSample.MAX_AUDIO_BYTES + 1]);
    }

    @Test
    public void acceptsFiveSecondMp3AndRejectsTooShortMp3() {
        byte[] fiveSeconds = mp3Frames(2, 1, 8, 209); // MPEG-2, 24 kHz, 64 kbps
        VoiceCloneSample sample = VoiceCloneSample.parse(fiveSeconds);
        assertEquals(VoiceCloneSample.CODEC_MP3, sample.codec());
        assertEquals(VoiceCloneSample.MIME_MP3, sample.mimeType());
        assertEquals(24_000, sample.sampleRate());
        assertEquals(2, sample.channels());
        assertTrue(sample.durationMillis() >= 5_000L);
        assertTrue(sample.dataUri().startsWith("data:audio/mpeg;base64,"));

        byte[] tooShort = mp3Frames(2, 1, 8, 167); // ~4.0 秒
        assertCode(VoiceException.Code.AUDIO_INVALID, tooShort);
    }

    private static void assertCode(VoiceException.Code expected, Runnable runnable) {
        VoiceException exception = assertThrows(VoiceException.class, runnable::run);
        assertEquals(expected, exception.code());
    }

    private static void assertCode(VoiceException.Code expected, byte[] audio) {
        VoiceException exception = assertThrows(VoiceException.class,
                () -> VoiceCloneSample.parse(audio));
        assertEquals(expected, exception.code());
    }

    private static byte[] wav(int sampleRate, int channels, int frames) {
        return wavWithBits(sampleRate, channels, frames, 16);
    }

    private static byte[] wavWithBits(int sampleRate, int channels, int frames, int bits) {
        int blockAlign = channels * bits / 8;
        byte[] data = new byte[frames * blockAlign];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeInt(out, 36 + data.length);
        out.writeBytes("WAVE".getBytes(StandardCharsets.US_ASCII));
        out.writeBytes("fmt ".getBytes(StandardCharsets.US_ASCII));
        writeInt(out, 16);
        writeShort(out, 1);
        writeShort(out, channels);
        writeInt(out, sampleRate);
        writeInt(out, sampleRate * blockAlign);
        writeShort(out, blockAlign);
        writeShort(out, bits);
        out.writeBytes("data".getBytes(StandardCharsets.US_ASCII));
        writeInt(out, data.length);
        out.writeBytes(data);
        return out.toByteArray();
    }

    /** 构造真正的 MPEG Layer III 连续帧，供 VoiceMp3Info 解析。 */
    private static byte[] mp3Frames(int versionBits, int sampleRateIndex,
                                    int bitrateIndex, int count) {
        boolean mpeg1 = versionBits == 3;
        int table = mpeg1 ? 0 : (versionBits == 2 ? 1 : 2);
        int bitrate = (mpeg1 ? MPEG1_BITRATES : MPEG2_BITRATES)[bitrateIndex];
        int sampleRate = SAMPLE_RATES[table][sampleRateIndex];
        int coefficient = mpeg1 ? 144 : 72;
        int length = coefficient * bitrate * 1000 / sampleRate;
        byte[] frame = new byte[length];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) (0xE0 | (versionBits << 3) | (1 << 1) | 1);
        frame[2] = (byte) ((bitrateIndex << 4) | (sampleRateIndex << 2));
        frame[3] = 0;
        byte[] audio = new byte[length * count];
        for (int i = 0; i < count; i++) {
            System.arraycopy(frame, 0, audio, i * length, length);
        }
        return audio;
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
        out.write((value >> 16) & 0xFF);
        out.write((value >> 24) & 0xFF);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }

    private static void writeInt(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value & 0xFF);
        bytes[offset + 1] = (byte) ((value >> 8) & 0xFF);
        bytes[offset + 2] = (byte) ((value >> 16) & 0xFF);
        bytes[offset + 3] = (byte) ((value >> 24) & 0xFF);
    }
}
