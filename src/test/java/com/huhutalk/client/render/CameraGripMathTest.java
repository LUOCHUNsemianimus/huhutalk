package com.huhutalk.client.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CameraGripMathTest {
    private static final float EPSILON = 1.0E-5F;

    @Test
    public void rollFollowsGrip() {
        assertEquals(0.0F, CameraGripMath.bodyRoll(0.0F), EPSILON);
        assertEquals(45.0F, CameraGripMath.bodyRoll(0.5F), EPSILON);
        assertEquals(90.0F, CameraGripMath.bodyRoll(1.0F), EPSILON);
    }

    @Test
    public void palmEndpointsAndPressFollowTheGrip() {
        for (boolean right : new boolean[] {false, true}) {
            var portrait = CameraGripMath.palmPose(right, 0.0F, 0.0F);
            var pressedPortrait = CameraGripMath.palmPose(right, 0.0F, 1.0F);
            assertEquals(0.004F, pressedPortrait.anchor().y - portrait.anchor().y, EPSILON);
            Vector3f portraitNormal = portrait.rotation().transform(new Vector3f(0, 0, 1));
            assertEquals(-0.707107F, portraitNormal.y, EPSILON);

            var landscape = CameraGripMath.palmPose(right, 1.0F, 1.0F);
            assertEquals(0.04F, landscape.anchor().x, EPSILON);
            assertEquals(-0.158F, landscape.anchor().y, EPSILON);
            assertEquals(right ? 0.544F : -0.354F, landscape.anchor().z, EPSILON);
            Vector3f landscapeNormal = landscape.rotation().transform(new Vector3f(0, 0, 1));
            assertEquals(-1.0F, landscapeNormal.x, EPSILON);

            var middle = CameraGripMath.palmPose(right, 0.5F, 1.0F);
            assertTrue(middle.anchor().isFinite());
            assertTrue(middle.rotation().isFinite());
            assertEquals(1.0F, middle.rotation().lengthSquared(), EPSILON);
            assertEquals((pressedPortrait.anchor().y + landscape.anchor().y) / 2.0F,
                    middle.anchor().y, EPSILON);
        }
    }

    @Test
    public void retreatFitsInsetOnAllFourSides() {
        Vector4f direction = new Vector4f(0, 0, 0, 1);
        assertEquals(0.0F, CameraGripMath.frameRetreat(new Matrix4f(), direction), EPSILON);
        for (Vector3f edge : new Vector3f[] {new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0),
                new Vector3f(0, 1, 0), new Vector3f(0, -1, 0)}) {
            Matrix4f outside = new Matrix4f().translation(edge).scale(0.3F).translate(-0.5F, -0.5F, -0.5F);
            float retreat = CameraGripMath.frameRetreat(outside, direction);
            assertTrue(retreat > 0.0F);
            assertEquals(0.0F, CameraGripMath.frameRetreat(outside.m33(1.0F + retreat), direction), EPSILON);
        }
        Vector4f zeroDirection = new Vector4f(0, 0, 0, 0);
        assertEquals(0.0F, CameraGripMath.frameRetreat(new Matrix4f().m33(0.0F), zeroDirection), EPSILON);
        assertEquals(0.0F, CameraGripMath.frameRetreat(new Matrix4f().m33(Float.NaN), direction), EPSILON);
    }
}
