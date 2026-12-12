package com.huhutalk.common.voice;

import org.junit.Test;

import com.huhutalk.common.voice.LipSyncController.MouthPose;
import com.huhutalk.common.voice.VoicePlaybackSession.State;

import java.util.EnumSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：口型平滑、滞回、最短保持、暂停与静音边界。 */
public class LipSyncControllerTest {

    @Test
    public void loudnessOrdersMouthPoses() {
        MouthPose quiet = new Driver().run(-60.0F, 1_000);
        MouthPose soft = new Driver().run(-35.0F, 1_000);
        MouthPose open = new Driver().run(-20.0F, 1_000);
        MouthPose wide = new Driver().run(-10.0F, 1_000);

        assertEquals(MouthPose.REST_CHILL, quiet);
        assertTrue(soft.ordinal() >= MouthPose.SOFT_SMILE2.ordinal());
        assertTrue(soft.ordinal() <= MouthPose.OPEN_SMILE1.ordinal());
        assertEquals(MouthPose.OPEN_SMILE1, open);
        assertEquals(MouthPose.WIDE_SURPRISE, wide);
        assertTrue(quiet.ordinal() <= soft.ordinal());
        assertTrue(soft.ordinal() <= open.ordinal());
        assertTrue(open.ordinal() <= wide.ordinal());
    }

    @Test
    public void silenceAndNonPlayingResetImmediately() {
        Driver driver = new Driver();
        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-10.0F, 500));

        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.PLAYING, PcmEnvelope.SILENCE_DBFS, driver.position, driver.now));
        assertEquals(MouthPose.REST_CHILL, driver.controller.pose());

        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-10.0F, 500));
        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.PAUSED, -10.0F, driver.position, driver.now));
        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.LOADING, -10.0F, driver.position, driver.now));
        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.FAILED, -10.0F, driver.position, driver.now));
    }

    @Test
    public void nonFiniteDbfsNeverEscapesAsMouthPose() {
        Driver driver = new Driver();
        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-10.0F, 500));

        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.PLAYING, Float.NaN, driver.position, driver.now));
        assertTrue(Float.isFinite(driver.controller.smoothedDbfs()));
        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.PLAYING, Float.POSITIVE_INFINITY, driver.position, driver.now));
        assertTrue(Float.isFinite(driver.controller.smoothedDbfs()));
        assertEquals(MouthPose.REST_CHILL, driver.controller.update(
                State.PLAYING, Float.NEGATIVE_INFINITY, driver.position, driver.now));
        assertTrue(Float.isFinite(driver.controller.smoothedDbfs()));
    }

    @Test
    public void hysteresisKeepsPoseUntilThreeDbBelowThreshold() {
        Driver driver = new Driver();
        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-10.0F, 1_000));

        // 从 WIDE(-14 门限) 降到 -15 仍在 3dB 滞回内，保持张嘴。
        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-15.0F, 300));
        // 跌破 -17 才允许降档。
        assertEquals(MouthPose.OPEN_SMILE1, driver.run(-20.0F, 500));
    }

    @Test
    public void minimumHoldPreventsImmediatePoseChange() {
        Driver driver = new Driver();
        assertEquals(MouthPose.REST_CHILL, driver.tick(-10.0F)); // 建立基准
        assertEquals(MouthPose.REST_CHILL, driver.tick(-10.0F)); // 仅 50ms，未满 80ms
        assertEquals(MouthPose.WIDE_SURPRISE, driver.tick(-10.0F)); // 100ms
    }

    @Test
    public void pausedPlaybackClockDoesNotAnimateOrSmooth() {
        Driver driver = new Driver();
        assertEquals(MouthPose.WIDE_SURPRISE, driver.run(-10.0F, 500));
        float settled = driver.controller.smoothedDbfs();

        MouthPose firstPaused = driver.pauseTick(-10.0F);
        float firstSmoothed = driver.controller.smoothedDbfs();
        MouthPose laterPaused = firstPaused;
        for (int i = 0; i < 20; i++) {
            laterPaused = driver.pauseTick(-10.0F);
        }

        assertEquals(MouthPose.WIDE_SURPRISE, firstPaused);
        assertEquals(firstPaused, laterPaused);
        assertEquals(firstSmoothed, driver.controller.smoothedDbfs(), 0.0F);
        assertEquals(settled, firstSmoothed, 0.20F);
    }

    @Test
    public void lowAmplitudeOnlyRotatesBetweenAdjacentSoftPoses() {
        Driver driver = new Driver();
        driver.run(-35.0F, 500);
        Set<MouthPose> seen = EnumSet.noneOf(MouthPose.class);
        for (int i = 0; i < 14; i++) {
            seen.add(driver.tick(-35.0F));
        }

        assertTrue(seen.contains(MouthPose.SOFT_SMILE2));
        assertTrue(seen.contains(MouthPose.OPEN_SMILE1));
        assertTrue(seen.size() == 2);
        assertTrue(!seen.contains(MouthPose.REST_CHILL));
        assertTrue(!seen.contains(MouthPose.WIDE_SURPRISE));
    }

    @Test
    public void loudInputNeverDropsToRestOrSoft() {
        Driver driver = new Driver();
        driver.run(-8.0F, 100);
        Set<MouthPose> seen = EnumSet.noneOf(MouthPose.class);
        for (int i = 0; i < 60; i++) {
            seen.add(driver.tick(-8.0F));
        }
        assertEquals(EnumSet.of(MouthPose.WIDE_SURPRISE), seen);
    }

    /** 显式时钟驱动：每次 tick 前进 50ms 与 50ms 播放位置。 */
    private static final class Driver {
        private final LipSyncController controller = new LipSyncController();
        private long position;
        private long now;

        private MouthPose tick(float dbfs) {
            MouthPose pose = controller.update(State.PLAYING, dbfs, position, now);
            position += 50L;
            now += 50L;
            return pose;
        }

        private MouthPose run(float dbfs, int millis) {
            MouthPose pose = tick(dbfs);
            for (int elapsed = 50; elapsed <= millis; elapsed += 50) {
                pose = tick(dbfs);
            }
            return pose;
        }

        /** 播放位置停在上一 tick 的帧，只推进墙钟。 */
        private MouthPose pauseTick(float dbfs) {
            MouthPose pose = controller.update(State.PLAYING, dbfs,
                    Math.max(0L, position - 50L), now);
            now += 50L;
            return pose;
        }
    }
}
