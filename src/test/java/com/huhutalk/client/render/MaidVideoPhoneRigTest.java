package com.huhutalk.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MaidVideoPhoneRigTest {
    @Test
    public void scaledWristKeepsAimAcrossRotationExtractionBoundary() {
        Matrix4f head = new Matrix4f().translation(0.012F, 0.108F - 2.0F / 16.0F,
                -0.517F + 3.55F / 16.0F);
        // At WineFox scale the old extractor jumps between these adjacent wrist samples.
        Matrix4f first = phonePose(head, 0.65F, 101.8);
        Matrix4f next = phonePose(head, 0.65F, 101.9);
        Matrix4f unit = phonePose(head, 1.0F, 101.8);

        Vector3f unitAim = aim(unit);
        assertEquals(-178.67036, Math.toDegrees(Math.atan2(-unitAim.x, unitAim.z)), 0.001);
        assertEquals(7.30326, -Math.toDegrees(Math.atan2(unitAim.y, Math.hypot(unitAim.x, unitAim.z))), 0.001);
        assertTrue("Scaled wrist must keep the unit-scale aim", aim(first).distance(unitAim) < 0.001F);
        assertTrue("Adjacent wrist poses must keep the aim continuous", aim(first).distance(aim(next)) < 0.001F);
        assertTrue("Adjacent wrist poses must keep the lens continuous", lens(first).distance(lens(next)) < 0.001F);
        assertPhoneScaleAndLens(unit, 1.35F);
        assertPhoneScaleAndLens(first, 0.65F * 1.35F);
        assertPhoneScaleAndLens(next, 0.65F * 1.35F);
    }

    private static Matrix4f phonePose(Matrix4f head, float scale, double wristYaw) {
        PoseStack stack = new PoseStack();
        stack.mulPose(new Quaternionf().rotationY((float) Math.toRadians(wristYaw)));
        stack.mulPose(new Quaternionf().rotationX((float) Math.toRadians(-75)));
        stack.scale(scale, scale, scale);
        MaidVideoPhoneRig.apply(stack, head);
        return new Matrix4f(stack.last().pose());
    }

    private static Vector3f aim(Matrix4f phone) {
        return phone.transformDirection(new Vector3f(0, 0, 1)).normalize();
    }

    private static Vector3f lens(Matrix4f phone) {
        return phone.transformPosition(new Vector3f(0, 0.095F, 0.019F));
    }

    private static void assertPhoneScaleAndLens(Matrix4f phone, float expectedScale) {
        Vector3f scale = phone.getScale(new Vector3f());
        assertEquals(expectedScale, scale.x, 0.00001F);
        assertEquals(expectedScale, scale.y, 0.00001F);
        assertEquals(expectedScale, scale.z, 0.00001F);
        assertEquals(expectedScale * Math.hypot(0.095F, 0.019F),
                lens(phone).distance(phone.getTranslation(new Vector3f())), 0.00001F);
    }
}
