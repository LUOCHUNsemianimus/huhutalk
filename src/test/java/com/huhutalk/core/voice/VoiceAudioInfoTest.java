package com.huhutalk.core.voice;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 统一音频识别与严格 PCM WAV 边界测试；所有样本都在测试内构造，不引用真实录音。
 */
public class VoiceAudioInfoTest {

    @Test
    public void parsesValidPcmWav() {
        byte[] pcm = new byte[32_000]; // 1 秒
        VoiceAudioInfo info = VoiceAudioInfo.parse(wav(pcm));

        assertEquals(VoiceAudioInfo.CODEC_WAV, info.codec());
        assertEquals(VoiceAudioInfo.MIME_WAV, info.mimeType());
        assertEquals(16_000, info.sampleRate());
        assertEquals(1, info.channels());
        assertEquals(16, info.bitsPerSample());
        assertEquals(1_000L, info.durationMillis());
        assertEquals(44, info.pcmOffset());
        assertEquals(pcm.length, info.pcmLength());
        assertTrue(VoiceAudioInfo.looksLikeWav(wav(pcm)));
        assertTrue(info.toString().contains("codec=wav"));
    }

    @Test
    public void acceptsBoundedUnknownChunkAndPadding() {
        byte[] junk = new byte[]{1, 2, 3}; // 奇数载荷带 1 字节 padding
        byte[] wav = riff(
                chunk("JUNK", junk),
                fmtChunk(1, 1, 16_000, 16),
                chunk("LIST", new byte[]{9, 8}),
                dataChunk(new byte[32_000], 32_000));
        VoiceAudioInfo info = VoiceAudioInfo.parseWav(wav);
        assertEquals(1_000L, info.durationMillis());
        assertEquals(32_000, info.pcmLength());
    }

    @Test
    public void rejectsWrongRiffSizeAndTruncation() {
        byte[] valid = wav(new byte[32_000]);
        byte[] wrongRiff = valid.clone();
        writeInt(wrongRiff, 4, wrongRiff.length - 9);
        assertCode(VoiceException.Code.AUDIO_INVALID, wrongRiff);

        assertCode(VoiceException.Code.AUDIO_INVALID,
                Arrays.copyOf(valid, valid.length - 1));

        byte[] notWave = valid.clone();
        notWave[8] = 'A';
        assertCode(VoiceException.Code.AUDIO_INVALID, notWave);
    }

    @Test
    public void rejectsNonPcmOrNonMono16kParameters() {
        byte[] pcm = new byte[32_000];
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(pcm, 3, 1, 16_000, 16));       // IEEE float
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(pcm, 1, 2, 16_000, 16));       // stereo
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(pcm, 1, 1, 44_100, 16));       // wrong rate
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(pcm, 1, 1, 16_000, 8));        // 8-bit
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(pcm, 1, 1, 16_000, 24));       // 24-bit
    }

    @Test
    public void rejectsInconsistentByteRateAndBlockAlign() {
        byte[] wav = wav(new byte[32_000]);
        // canonical: fmt starts at 20, byteRate at 28, blockAlign at 32
        writeInt(wav, 28, 16_000); // byteRate 应为 32000
        assertCode(VoiceException.Code.AUDIO_INVALID, wav);

        byte[] wav2 = wav(new byte[32_000]);
        writeShort(wav2, 32, 4);   // blockAlign 应为 2
        assertCode(VoiceException.Code.AUDIO_INVALID, wav2);
    }

    @Test
    public void rejectsMissingDuplicateOrMisorderedChunks() {
        byte[] fmt = fmtChunk(1, 1, 16_000, 16);
        byte[] data = dataChunk(new byte[32], 32);

        assertCode(VoiceException.Code.AUDIO_INVALID, riff(fmt));                  // 无 data
        assertCode(VoiceException.Code.AUDIO_INVALID, riff(data));                 // 无 fmt
        assertCode(VoiceException.Code.AUDIO_INVALID, riff(fmt, fmt, data));       // 重复 fmt
        assertCode(VoiceException.Code.AUDIO_INVALID, riff(fmt, data, data));      // 重复 data
        assertCode(VoiceException.Code.AUDIO_INVALID, riff(data, fmt));            // data 在 fmt 前
        assertCode(VoiceException.Code.AUDIO_INVALID,
                riff(chunk("fmt ", new byte[20]), data));                          // fmt 尺寸非法
    }

    @Test
    public void rejectsIncompleteFramesAndDurationBounds() {
        assertCode(VoiceException.Code.AUDIO_INVALID,
                wav(new byte[]{1, 2, 3}));                                         // 非完整 16-bit frame
        assertCode(VoiceException.Code.AUDIO_INVALID, wav(new byte[0]));           // 零时长

        byte[] overLimit = new byte[640_002]; // 20.0006 秒
        assertCode(VoiceException.Code.AUDIO_INVALID, wav(overLimit));

        byte[] exactlyLimit = new byte[640_000]; // 20.000 秒（允许）
        assertEquals(20_000L, VoiceAudioInfo.parseWav(wav(exactlyLimit)).durationMillis());
    }

    @Test
    public void rejectsAudioLargerThanTwoMebibytes() {
        byte[] tooLarge = new byte[VoiceAudioInfo.MAX_AUDIO_BYTES + 1];
        tooLarge[0] = 'R';
        tooLarge[1] = 'I';
        tooLarge[2] = 'F';
        tooLarge[3] = 'F';
        tooLarge[8] = 'W';
        tooLarge[9] = 'A';
        tooLarge[10] = 'V';
        tooLarge[11] = 'E';
        assertCode(VoiceException.Code.AUDIO_TOO_LARGE, tooLarge);
        assertCode(VoiceException.Code.AUDIO_EMPTY, new byte[0]);
    }

    @Test
    public void rejectsFmtSizeSeventeenButKeepsMinimumVisibleDuration() {
        byte[] data = dataChunk(new byte[32], 32);
        assertCode(VoiceException.Code.AUDIO_INVALID,
                riff(chunk("fmt ", new byte[17]), data));

        // 1 个 16-bit frame = 0.0625ms，四舍五入会成 0；协议要求可见时长至少 1ms。
        VoiceAudioInfo tiny = VoiceAudioInfo.parseWav(wav(new byte[]{0, 0}));
        assertEquals(1L, tiny.durationMillis());
    }

    @Test
    public void parsesMp3ThroughSharedFormatInfo() {
        byte[] mp3 = mp3Frame();
        VoiceAudioInfo info = VoiceAudioInfo.parse(mp3);
        assertEquals(VoiceAudioInfo.CODEC_MP3, info.codec());
        assertEquals(VoiceAudioInfo.MIME_MP3, info.mimeType());
        assertEquals(44_100, info.sampleRate());
        assertEquals(1, info.channels());
        assertEquals(26L, info.durationMillis()); // 1152 / 44100
        assertEquals(-1, info.pcmOffset());
        assertEquals(0, info.pcmLength());
        assertFalse(VoiceAudioInfo.looksLikeWav(mp3));
    }

    private static void assertCode(VoiceException.Code expected, byte[] audio) {
        VoiceException exception = assertThrows(VoiceException.class,
                () -> VoiceAudioInfo.parse(audio));
        assertEquals(expected, exception.code());
    }

    private static byte[] wav(byte[] pcm) {
        return wav(pcm, 1, 1, 16_000, 16);
    }

    private static byte[] wav(byte[] pcm, int format, int channels, int sampleRate, int bits) {
        return riff(fmtChunk(format, channels, sampleRate, bits),
                dataChunk(pcm, pcm.length));
    }

    private static byte[] riff(byte[]... chunks) {
        int payloadLength = 4; // "WAVE"
        for (byte[] chunk : chunks) {
            payloadLength += chunk.length;
        }
        byte[] out = new byte[8 + payloadLength];
        ascii(out, 0, "RIFF");
        writeInt(out, 4, payloadLength);
        ascii(out, 8, "WAVE");
        int offset = 12;
        for (byte[] chunk : chunks) {
            System.arraycopy(chunk, 0, out, offset, chunk.length);
            offset += chunk.length;
        }
        return out;
    }

    private static byte[] fmtChunk(int format, int channels, int sampleRate, int bits) {
        byte[] payload = new byte[16];
        int blockAlign = channels * bits / 8;
        writeShort(payload, 0, format);
        writeShort(payload, 2, channels);
        writeInt(payload, 4, sampleRate);
        writeInt(payload, 8, sampleRate * blockAlign);
        writeShort(payload, 12, blockAlign);
        writeShort(payload, 14, bits);
        return chunk("fmt ", payload);
    }

    private static byte[] dataChunk(byte[] pcm, int declaredSize) {
        byte[] payload = new byte[declaredSize];
        System.arraycopy(pcm, 0, payload, 0,
                Math.min(pcm.length, Math.max(0, declaredSize)));
        return chunk("data", payload);
    }

    private static byte[] chunk(String id, byte[] payload) {
        int pad = payload.length & 1;
        byte[] out = new byte[8 + payload.length + pad];
        ascii(out, 0, id);
        writeInt(out, 4, payload.length);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] mp3Frame() {
        // MPEG-1 Layer III, 128 kbps, 44100 Hz, mono；1152 samples = 26 ms。
        int length = 144 * 128 * 1000 / 44_100;
        byte[] frame = new byte[length];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) (0xE0 | (3 << 3) | (1 << 1) | 1);
        frame[2] = (byte) ((9 << 4) | (0 << 2));
        frame[3] = (byte) (3 << 6);
        return frame;
    }

    private static void ascii(byte[] out, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, out, offset, bytes.length);
    }

    private static void writeShort(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
    }

    private static void writeInt(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
    }
}
