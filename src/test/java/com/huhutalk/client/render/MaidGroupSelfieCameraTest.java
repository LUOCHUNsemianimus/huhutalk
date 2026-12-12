package com.huhutalk.client.render;

import com.huhutalk.integration.maid.client.MaidSelfieClientHooks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import static org.junit.Assert.*;

public class MaidGroupSelfieCameraTest {
    @Test
    public void fitsTwoOrThreePeopleAndRejectsClippedOrBehindSubjects() {
        Vec3 forward = new Vec3(0, 0, 1);
        for (double x : new double[]{-0.59, -0.20, 0.56}) {
            assertTrue(MaidGroupSelfieCamera.fitsFrame(
                    new AABB(x - 0.27, -0.9, 2.8, x + 0.27, 0.9, 3.4), Vec3.ZERO, forward, 10));
        }
        assertFalse(MaidGroupSelfieCamera.fitsFrame(
                new AABB(0.8, -0.9, 2.0, 1.4, 0.9, 2.6), Vec3.ZERO, forward, 0));
        assertFalse(MaidGroupSelfieCamera.fitsFrame(
                new AABB(-0.3, -0.9, -1, 0.3, 0.9, 0), Vec3.ZERO, forward, 0));
    }
    @Test
    public void excludesUnavailableActors() {
        assertTrue(MaidSelfieClientHooks.eligible(true, false, false, false, false, false));
        assertFalse(MaidSelfieClientHooks.eligible(false, false, false, false, false, false));
        assertFalse(MaidSelfieClientHooks.eligible(true, true, false, false, false, false));
        assertFalse(MaidSelfieClientHooks.eligible(true, false, true, false, false, false));
        assertFalse(MaidSelfieClientHooks.eligible(true, false, false, true, false, false));
        assertFalse(MaidSelfieClientHooks.eligible(true, false, false, false, true, false));
        assertFalse(MaidSelfieClientHooks.eligible(true, false, false, false, false, true));
    }
}
