package com.huhutalk.core.voice;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * MP3（MPEG Layer III）帧边界与真实时长测试。
 *
 * <p>全部使用人工构造的合法 MPEG 帧，不复制任何真实云样本到仓库；真实
 * 74971 / 50971 字节样本只由上游只读验证。</p>
 */
public class VoiceMp3InfoTest {

    private static final int MPEG1_BITRATES[] =
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int MPEG2_BITRATES[] =
            {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[][] SAMPLE_RATES = {
            {44100, 48000, 32000},
            {22050, 24000, 16000},
            {11025, 12000, 8000}
    };

    @Test
    public void parsesMpeg1Layer3ExactDuration() {
        byte[] audio = frames(100, 3, 0, 9, 3);
        VoiceMp3Info info = VoiceMp3Info.parse(audio);

        assertEquals(44100, info.sampleRate());
        assertEquals(1, info.channels());
        assertEquals(100, info.frameCount());
        // 100 * 1152 / 44100 = 2.612244... s
        assertEquals(2612L, info.durationMillis());
        assertEquals(audio.length, info.byteSize());
    }

    @Test
    public void parsesMpeg2AndMpeg25Layer3Exactly() {
        byte[] mpeg2 = frames(106, 2, 1, 8, 3);
        VoiceMp3Info info2 = VoiceMp3Info.parse(mpeg2);
        assertEquals(24000, info2.sampleRate());
        assertEquals(106, info2.frameCount());
        // 106 * 576 / 24000 = 2.544 s
        assertEquals(2544L, info2.durationMillis());

        byte[] mpeg25 = frames(10, 0, 2, 8, 3);
        VoiceMp3Info info25 = VoiceMp3Info.parse(mpeg25);
        assertEquals(8000, info25.sampleRate());
        assertEquals(10, info25.frameCount());
        // 10 * 576 / 8000 = 0.72 s
        assertEquals(720L, info25.durationMillis());
    }

    @Test
    public void skipsId3v2AndAcceptsId3v1TrailingTag() {
        byte[] id3v2 = id3v2Tag(17);
        byte[] body = frames(4, 3, 0, 9, 3);
        byte[] id3v1 = new byte[128];
        id3v1[0] = 'T';
        id3v1[1] = 'A';
        id3v1[2] = 'G';
        byte[] audio = concat(id3v2, body, id3v1);

        VoiceMp3Info info = VoiceMp3Info.parse(audio);
        assertEquals(4, info.frameCount());
        assertEquals(4L * 1152L * 1000L / 44100L, info.durationMillis());
    }

    @Test
    public void rejectsEmptyInvalidAndTruncatedAudio() {
        assertCode(VoiceException.Code.AUDIO_EMPTY, new byte[0]);
        assertCode(VoiceException.Code.AUDIO_INVALID, new byte[]{1, 2, 3, 4, 5});
        assertCode(VoiceException.Code.AUDIO_INVALID, new byte[]{(byte) 0xFF, (byte) 0xFB, 0, 0});

        byte[] full = frames(1, 3, 0, 9, 3);
        assertCode(VoiceException.Code.AUDIO_INVALID, Arrays.copyOf(full, full.length - 1));

        byte[] layerTwo = frames(1, 3, 0, 9, 3);
        layerTwo[1] = (byte) 0xFD; // layer bits = 10 (Layer II)
        assertCode(VoiceException.Code.AUDIO_INVALID, layerTwo);

        byte[] reservedVersion = frames(1, 3, 0, 9, 3);
        reservedVersion[1] = (byte) ((reservedVersion[1] & 0xE7) | 0x08); // version bits 01
        assertCode(VoiceException.Code.AUDIO_INVALID, reservedVersion);

        byte[] freeBitrate = frames(1, 3, 0, 9, 3);
        freeBitrate[2] = (byte) (freeBitrate[2] & 0x0F);
        assertCode(VoiceException.Code.AUDIO_INVALID, freeBitrate);

        byte[] reservedRate = frames(1, 3, 0, 9, 3);
        reservedRate[2] = (byte) ((reservedRate[2] & 0xF3) | 0x0C);
        assertCode(VoiceException.Code.AUDIO_INVALID, reservedRate);
    }

    @Test
    public void rejectsAudioLongerThan120Seconds() {
        // 8 kHz、576 samples/frame：约 13.89 帧/秒，1668 帧 = 120.096 秒。
        byte[] tooLong = frames(1668, 0, 2, 8, 3);
        assertCode(VoiceException.Code.AUDIO_INVALID, tooLong);
    }

    @Test
    public void rejectsAudioLargerThanTwoMebibytes() {
        byte[] tooLarge = new byte[VoiceMp3Info.MAX_AUDIO_BYTES + 1];
        tooLarge[0] = (byte) 0xFF;
        tooLarge[1] = (byte) 0xFB;
        assertCode(VoiceException.Code.AUDIO_TOO_LARGE, tooLarge);
    }

    @Test
    public void rejectsSampleRateOrChannelChangeMidStream() {
        byte[] first = frames(1, 3, 0, 9, 3);
        byte[] second = frames(1, 3, 1, 9, 3); // 48 kHz
        assertCode(VoiceException.Code.AUDIO_INVALID, concat(first, second));

        byte[] stereo = frames(1, 3, 0, 9, 0);
        assertCode(VoiceException.Code.AUDIO_INVALID, concat(first, stereo));
    }

    @Test
    public void rejectsTrailingGarbage() {
        byte[] audio = concat(frames(1, 3, 0, 9, 3), new byte[]{9, 9, 9, 9, 9});
        assertCode(VoiceException.Code.AUDIO_INVALID, audio);
    }

    @Test
    public void rejectsTruncatedId3v2Tag() {
        byte[] tag = id3v2Tag(20);
        byte[] truncated = Arrays.copyOf(tag, tag.length - 1);
        assertCode(VoiceException.Code.AUDIO_INVALID, truncated);
    }

    private static void assertCode(VoiceException.Code expected, byte[] audio) {
        VoiceException exception = assertThrows(VoiceException.class,
                () -> VoiceMp3Info.parse(audio));
        assertEquals(expected, exception.code());
    }

    private static byte[] id3v2Tag(int payloadLength) {
        byte[] tag = new byte[10 + payloadLength];
        tag[0] = 'I';
        tag[1] = 'D';
        tag[2] = '3';
        tag[3] = 4;
        tag[4] = 0;
        tag[5] = 0;
        tag[6] = (byte) ((payloadLength >> 21) & 0x7F);
        tag[7] = (byte) ((payloadLength >> 14) & 0x7F);
        tag[8] = (byte) ((payloadLength >> 7) & 0x7F);
        tag[9] = (byte) (payloadLength & 0x7F);
        return tag;
    }

    private static byte[] frames(int count, int versionBits, int sampleRateIndex,
                                 int bitrateIndex, int channelMode) {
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
        frame[3] = (byte) (channelMode << 6);
        byte[] audio = new byte[length * count];
        for (int i = 0; i < count; i++) {
            System.arraycopy(frame, 0, audio, i * length, length);
        }
        return audio;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }
}
