package com.huhutalk.client.render;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class PhonePlayerPoseTest {
    @Test
    public void gripFollowsPhysicalArmForBothDominantHands() {
        for (HumanoidArm mainArm : HumanoidArm.values()) {
            assertEquals(mainArm, PhonePlayerPose.physicalArm(mainArm, InteractionHand.MAIN_HAND));
            assertEquals(mainArm.getOpposite(), PhonePlayerPose.physicalArm(mainArm, InteractionHand.OFF_HAND));
        }
    }

    @Test
    public void onlyRearCameraWithFreeOtherHandUsesBothArms() {
        for (int code = 0; code <= 4; code++) {
            assertEquals(code == 1 || code == 3, PhonePlayerPose.twoHands(code, false));
            assertFalse(PhonePlayerPose.twoHands(code, true));
        }
    }
}
