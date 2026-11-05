package com.huhutalk.common.voice;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 纯 JUnit：16-bit PCM 20ms RMS dBFS 包络。 */
public class PcmEnvelopeTest {

    private static final int RATE = 16_000;

    @Test
    public void silentPcmIsSilenceInEveryWindow() {
        PcmEnvelope envelope = PcmEnvelope.fromPcm(new byte[RATE * 2], RATE, 1, false);
        for (int i = 0; i < envelope.windowCount(); i++) {
            assertEquals(PcmEnvelope.SILENCE_DBFS, envelope.dbfsAtWindow(i), 0.0F);
        }
        assertEquals(PcmEnvelope.SILENCE_DBFS, envelope.dbfsAtMillis(123L), 0.0F);
    }

    @Test
    public void louderSineHasHigherDbfsMonotonically() {
        PcmEnvelope weak = PcmEnvelope.fromPcm(mono(440.0d, 0.05d, 200, false),
                RATE, 1, false);
        PcmEnvelope strong = PcmEnvelope.fromPcm(mono(440.0d, 0.50d, 200, false),
                RATE, 1, false);

        for (int i = 0; i < weak.windowCount(); i++) {
            float weakDb = weak.dbfsAtWindow(i);
            float strongDb = strong.dbfsAtWindow(i);
            assertEquals(true, Float.isFinite(weakDb));
            assertEquals(true, Float.isFinite(strongDb));
            assertEquals(true, strongDb > weakDb + 10.0F);
            assertEquals(true, weakDb <= 0.0F);
        }
    }

    @Test
    public void stereoCombinesBothChannels() {
        PcmEnvelope both = PcmEnvelope.fromPcm(stereo(440.0d, 0.5d, 0.5d, 200, false),
                RATE, 2, false);
        PcmEnvelope oneSide = PcmEnvelope.fromPcm(stereo(440.0d, 0.5d, 0.0d, 200, false),
                RATE, 2, false);

        // 一个声道静音时总均方只保留一半，理论下降 3.01 dB。
        float lhs = oneSide.dbfsAtWindow(5);
        float rhs = both.dbfsAtWindow(5);
        assertEquals(3.01F, rhs - lhs, 0.15F);
    }

    @Test
    public void littleAndBigEndianProduceSameEnvelope() {
        byte[] little = mono(523.25d, 0.4d, 200, false);
        byte[] big = mono(523.25d, 0.4d, 200, true);
        PcmEnvelope le = PcmEnvelope.fromPcm(little, RATE, 1, false);
        PcmEnvelope be = PcmEnvelope.fromPcm(big, RATE, 1, true);

        assertEquals(le.windowCount(), be.windowCount());
        assertEquals(true, be.bigEndian());
        for (int i = 0; i < le.windowCount(); i++) {
            assertEquals(le.dbfsAtWindow(i), be.dbfsAtWindow(i), 0.0001F);
        }
    }

    @Test
    public void payloadOffsetDoesNotIncludePrefixBytes() {
        byte[] pcm = mono(300.0d, 0.3d, 100, false);
        byte[] padded = new byte[pcm.length + 7];
        Arrays.fill(padded, (byte) 0x55);
        System.arraycopy(pcm, 0, padded, 5, pcm.length);

        PcmEnvelope direct = PcmEnvelope.fromPcm(pcm, RATE, 1, false);
        PcmEnvelope offset = PcmEnvelope.fromPcm(padded, 5, pcm.length, RATE, 1, false);
        for (int i = 0; i < direct.windowCount(); i++) {
            assertEquals(direct.dbfsAtWindow(i), offset.dbfsAtWindow(i), 0.0F);
        }
    }

    @Test
    public void envelopeDoesNotRetainMutableInput() {
        byte[] pcm = mono(440.0d, 0.6d, 100, false);
        PcmEnvelope envelope = PcmEnvelope.fromPcm(pcm, RATE, 1, false);
        float before = envelope.dbfsAtWindow(2);

        Arrays.fill(pcm, (byte) 0);

        assertEquals(before, envelope.dbfsAtWindow(2), 0.0F);
    }

    @Test
    public void positionOutsideAudioIsClampedNotThrown() {
        PcmEnvelope envelope = PcmEnvelope.fromPcm(mono(440.0d, 0.3d, 100, false),
                RATE, 1, false);
        int last = envelope.windowCount() - 1;

        assertEquals(envelope.dbfsAtWindow(0), envelope.dbfsAtMillis(-1L), 0.0F);
        assertEquals(envelope.dbfsAtWindow(0), envelope.dbfsAtMillis(0L), 0.0F);
        assertEquals(envelope.dbfsAtWindow(last),
                envelope.dbfsAtMillis(Long.MAX_VALUE), 0.0F);
        assertEquals(envelope.dbfsAtWindow(last),
                envelope.dbfsAtMillis(envelope.durationMillis()), 0.0F);
    }

    @Test
    public void windowCountMatchesTwentyMillisecondCeiling() {
        PcmEnvelope envelope = PcmEnvelope.fromPcm(
                new byte[RATE * 2 * 3 / 2], RATE, 1, false); // 1.5s
        assertEquals(75, envelope.windowCount());
        assertEquals(320, envelope.framesPerWindow());
        assertEquals(1500L, envelope.durationMillis());
    }

    @Test
    public void rejectsEmptyNullAndInvalidFormats() {
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(null, RATE, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[0], RATE, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], 7_999, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], 48_001, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], RATE, 0, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], RATE, 3, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[3], RATE, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], 1, 31, RATE, 1, false));
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(new byte[32], -1, 32, RATE, 1, false));
    }

    @Test
    public void rejectsAudioLongerThanOneHundredTwentySeconds() {
        byte[] tooLong = new byte[RATE * 2 * 121];
        assertThrows(IllegalArgumentException.class,
                () -> PcmEnvelope.fromPcm(tooLong, RATE, 1, false));
    }

    private static byte[] mono(double frequency, double amplitude, int millis,
                               boolean bigEndian) {
        int frames = Math.round(RATE * millis / 1000.0F);
        byte[] pcm = new byte[frames * 2];
        for (int frame = 0; frame < frames; frame++) {
            double phase = 2.0d * Math.PI * frequency * frame / RATE;
            short sample = (short) Math.round(amplitude * 32767.0d * Math.sin(phase));
            writeSample(pcm, frame * 2, sample, bigEndian);
        }
        return pcm;
    }

    private static byte[] stereo(double frequency, double leftAmplitude,
                                 double rightAmplitude, int millis, boolean bigEndian) {
        int frames = Math.round(RATE * millis / 1000.0F);
        byte[] pcm = new byte[frames * 4];
        for (int frame = 0; frame < frames; frame++) {
            double phase = 2.0d * Math.PI * frequency * frame / RATE;
            short left = (short) Math.round(leftAmplitude * 32767.0d * Math.sin(phase));
            short right = (short) Math.round(rightAmplitude * 32767.0d * Math.sin(phase));
            writeSample(pcm, frame * 4, left, bigEndian);
            writeSample(pcm, frame * 4 + 2, right, bigEndian);
        }
        return pcm;
    }

    private static void writeSample(byte[] target, int offset, short sample,
                                    boolean bigEndian) {
        int unsigned = sample & 0xFFFF;
        if (bigEndian) {
            target[offset] = (byte) (unsigned >>> 8);
            target[offset + 1] = (byte) unsigned;
        } else {
            target[offset] = (byte) unsigned;
            target[offset + 1] = (byte) (unsigned >>> 8);
        }
    }
}
