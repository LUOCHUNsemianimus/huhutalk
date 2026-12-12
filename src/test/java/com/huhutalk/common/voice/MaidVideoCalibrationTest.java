package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MaidVideoCalibrationTest {
    @Test
    public void calibratesBuiltInFullSizeModelsAndTheirExtraTextures() {
        assertTrue(MaidVideoCalibration.usesSharedWineFoxPose("geckolib:winefox"));
        assertTrue(MaidVideoCalibration.usesSharedWineFoxPose("geckolib:winefox_blue"));
        assertTrue(MaidVideoCalibration.usesSharedWineFoxPose(
                "geckolib:winefox_nine_tailed_0123456789abcdef0123456789abcdef"));
    }

    @Test
    public void excludesSmallModelsAndUnrelatedIds() {
        assertFalse(MaidVideoCalibration.usesSharedWineFoxPose("geckolib:winefox_little"));
        assertFalse(MaidVideoCalibration.usesSharedWineFoxPose(
                "geckolib:winefox_mini_0123456789abcdef0123456789abcdef"));
        assertFalse(MaidVideoCalibration.usesSharedWineFoxPose("custom:winefox"));
        assertFalse(MaidVideoCalibration.usesSharedWineFoxPose("geckolib:winefox_blue_custom"));
        assertFalse(MaidVideoCalibration.usesSharedWineFoxPose(null));
    }
}
