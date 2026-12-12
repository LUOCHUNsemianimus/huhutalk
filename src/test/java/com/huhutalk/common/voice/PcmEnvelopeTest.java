package com.huhutalk.common.voice;

import org.junit.Test;
import com.huhutalk.common.voice.LipSyncController.MouthPose;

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

    @Test
    public void relativeMouthTracksSpeechAndIgnoresWholeClipGain() {
        int[] levels = {0, 1000, 2000, 4000, 8000, 8000, 6000, 4000, 2000, 0,
                1000, 1000, 8000, 1000, 1000};
        PcmEnvelope normal = envelopeForWindows(levels, 1);
        PcmEnvelope quieter = envelopeForWindows(levels, 2);
        for (int i = 0; i < levels.length; i++) {
            assertEquals(normal.mouthPoseAtMillis(i * 20L), quieter.mouthPoseAtMillis(i * 20L));
        }
        assertEquals(MouthPose.REST_CHILL, normal.mouthPoseAtMillis(0));
        assertEquals(MouthPose.WIDE_SURPRISE, normal.mouthPoseAtMillis(80));
        assertEquals(MouthPose.WIDE_SURPRISE, normal.mouthPoseAtMillis(100));
        assertEquals(MouthPose.OPEN_SMILE1, normal.mouthPoseAtMillis(140));
        assertEquals(MouthPose.REST_CHILL, normal.mouthPoseAtMillis(180));
        assertEquals(normal.mouthPoseAtMillis(220), normal.mouthPoseAtMillis(240));
        assertEquals(normal.mouthPoseAtMillis(220), normal.mouthPoseAtMillis(260));
        assertEquals(normal.mouthPoseAtMillis(0), normal.mouthPoseAtMillis(-1));
        assertEquals(normal.mouthPoseAtMillis(280), normal.mouthPoseAtMillis(Long.MAX_VALUE));
    }

    @Test
    public void trialModesUseSameSurpriseThresholdAndDifferentDirectionRules() {
        float[] levels = {-40, -40, -35, -35, -30, -30, -25, -25,
                -20, -20, -20, -20, -22, -25, -25, -30, -30, -35, -35, -40, -40, -100};
        MouthPose[] original = PcmEnvelope.calculateMouthPoses(levels, null);
        MouthPose[] a = PcmEnvelope.calculateMouthPoses(levels, "A");
        MouthPose[] b = PcmEnvelope.calculateMouthPoses(levels, "B");
        assertEquals(MouthPose.OPEN_SMILE1, original[6]);
        assertEquals(MouthPose.OPEN_SMILE1, a[6]);
        assertEquals(MouthPose.OPEN_SMILE1_INVERTED, a[13]);
        assertEquals(MouthPose.OPEN_SMILE1_INVERTED, b[6]);
        assertEquals(b[6], b[13]);
        assertEquals(MouthPose.SOFT_SMILE2, b[0]);
        assertEquals(MouthPose.OPEN_SMILE1, b[4]);
        assertEquals(MouthPose.WIDE_SURPRISE, b[8]);
        assertEquals(MouthPose.REST_CHILL, b[21]);
        for (int i = 0; i < levels.length; i++) {
            assertEquals(a[i] == MouthPose.WIDE_SURPRISE, b[i] == MouthPose.WIDE_SURPRISE);
        }
        assertEquals(Arrays.asList(original), Arrays.asList(PcmEnvelope.calculateMouthPoses(levels, "H")));
        assertEquals(Arrays.asList(original), Arrays.asList(PcmEnvelope.calculateMouthPoses(levels, "invalid")));
    }

    @Test
    public void sustainedSoundDoesNotCycleAndSilenceStaysClosed() {
        PcmEnvelope steady = envelopeForWindows(new int[] {4000, 4000, 4000, 4000, 4000}, 1);
        for (int i = 0; i < 5; i++) {
            assertEquals(MouthPose.WIDE_SURPRISE, steady.mouthPoseAtMillis(i * 20L));
        }
        PcmEnvelope silent = envelopeForWindows(new int[] {0, 0, 0}, 1);
        assertEquals(MouthPose.REST_CHILL, silent.mouthPoseAtMillis(20));
    }

    @Test
    public void isolatedVoicedPoseIsCleanedWithoutFillingSilence() {
        int[] levels = {1000, 1000, 8000, 8000, 1000, 1000, 0, 1000, 1000};
        PcmEnvelope envelope = envelopeForWindows(levels, 1);
        assertEquals(MouthPose.REST_CHILL, envelope.mouthPoseAtMillis(120));
        for (int i = 1; i < 8; i++) {
            MouthPose before = envelope.mouthPoseAtMillis((i - 1) * 20L);
            MouthPose current = envelope.mouthPoseAtMillis(i * 20L);
            MouthPose after = envelope.mouthPoseAtMillis((i + 1) * 20L);
            if (levels[i - 1] != 0 && levels[i] != 0 && levels[i + 1] != 0
                    && before != MouthPose.REST_CHILL && after == before) assertEquals(before, current);
        }
    }

    @Test
    public void equalRmsToneChangeReevaluatesMiddleAfterDebounceInStereo() {
        // Establish the upper middle pose, then enter its hysteresis region at -5.5 dB.
        // 200 and 1600 Hz both complete whole cycles per window and have equal RMS.
        int windows = 24, frames = RATE / 50;
        byte[] pcm = new byte[windows * frames * 4];
        for (int w = 0; w < windows; w++) {
            double amplitude = w < 4 ? 10000 : w < 8 ? 7000 : 5309;
            double frequency = w == 13 || w >= 17 ? 1600 : 200;
            for (int f = 0; f < frames; f++) {
                short sample = (short) Math.round(amplitude * Math.sin(2 * Math.PI * frequency * f / RATE));
                writeSample(pcm, (w * frames + f) * 4, sample, false);
                writeSample(pcm, (w * frames + f) * 4 + 2, (short) -sample, false);
            }
        }
        PcmEnvelope envelope = PcmEnvelope.fromPcm(pcm, RATE, 2, false);
        assertEquals(envelope.dbfsAtWindow(12), envelope.dbfsAtWindow(18), 0.01F);
        assertEquals(MouthPose.OPEN_SMILE1_INVERTED, envelope.mouthPoseAtMillis(12 * 20L));
        assertEquals(MouthPose.OPEN_SMILE1_INVERTED, envelope.mouthPoseAtMillis(14 * 20L));
        assertEquals(MouthPose.OPEN_SMILE1, envelope.mouthPoseAtMillis(19 * 20L));
        assertEquals(envelope.mouthPoseAtMillis(19 * 20L), envelope.mouthPoseAtMillis(23 * 20L));
    }

    private static PcmEnvelope envelopeForWindows(int[] levels, int divisor) {
        int frames = RATE / 50;
        byte[] pcm = new byte[levels.length * frames * 2];
        for (int window = 0; window < levels.length; window++) {
            for (int frame = 0; frame < frames; frame++) {
                writeSample(pcm, (window * frames + frame) * 2,
                        (short) (levels[window] / divisor), false);
            }
        }
        return PcmEnvelope.fromPcm(pcm, RATE, 1, false);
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
