package com.huhutalk.client.render;

import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PlayerVideoCameraTest {
    @Test
    public void turnedHeadKeepsLensWithinReachForEitherHand() {
        for (float sideYaw : new float[]{90.0F, -90.0F}) {
            Vec3 handSide = Vec3.directionFromRotation(0.0F, sideYaw);
            Vec3 faceFromEyes = handSide.scale(0.05).add(0.0, -0.15, 0.0);
            for (float headYaw : new float[]{0.0F, sideYaw, -sideYaw}) {
                for (float pitch : new float[]{-55.0F, 0.0F, 55.0F}) {
                    Vec3 reach = PlayerVideoCamera.handheldReach(Vec3.directionFromRotation(pitch, headYaw),
                            handSide, 1.0);
                    assertEquals(0.84, reach.length(), 1.0E-6);
                    double lensFromEyes = faceFromEyes.add(reach).length();
                    assertTrue(lensFromEyes > 0.3 && lensFromEyes < 1.1);
                }
            }
        }
    }
}
