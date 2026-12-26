package com.huhutalk.client.render;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

final class CameraGripMath {
    private static final float CLIP_INSET = 0.97F;
    static final float PALM_Y = 12.0F / 16.0F;

    private CameraGripMath() {}

    static float bodyRoll(float grip) {
        return 90.0F * grip;
    }

    static float palmX(boolean right) {
        // Midpoint of the standard and slim palm centers.
        return (right ? -5.75F : 5.75F) / 16.0F;
    }

    record PalmPose(Vector3f anchor, Quaternionf rotation) {}

    static PalmPose palmPose(boolean right, float grip, float press) {
        float side = right ? 1.0F : -1.0F;
        float x = right ? 0.55F : -0.36F;
        Quaternionf portrait = new Quaternionf().rotationY((float) Math.toRadians(92))
                .rotateX((float) Math.toRadians(45)).rotateZ((float) Math.toRadians(-41 * side));
        Vector3f anchor = portrait.transform(new Vector3f(palmX(right) + side * 0.3F, PALM_Y - 1.1F, 0.45F));
        anchor.y += 0.004F * press;

        Quaternionf landscape = new Quaternionf().rotationY((float) Math.toRadians(-90));
        Vector3f landscapeAnchor = landscape.transform(
                new Vector3f(x - side * 0.006F * press, -0.17F + 0.012F * press, -0.04F));
        landscape.rotateZ((float) Math.toRadians(side * 20));
        return new PalmPose(anchor.lerp(landscapeAnchor, grip), portrait.slerp(landscape, grip));
    }

    static float frameRetreat(Matrix4f modelToClip, Vector4f direction) {
        float retreat = 0.0F;
        Vector4f corner = new Vector4f();
        // Phone model bounds in baked-model units, including both depth faces.
        for (int i = 0; i < 8; i++) {
            corner.set(((i & 1) == 0 ? 6.6F : 9.4F) / 16.0F,
                    ((i & 2) == 0 ? 5.1F : 10.53F) / 16.0F,
                    ((i & 4) == 0 ? 7.57F : 8.25F) / 16.0F, 1.0F);
            modelToClip.transform(corner);
            retreat = Math.max(retreat, axisRetreat(corner.x, corner.w, direction.x, direction.w));
            retreat = Math.max(retreat, axisRetreat(corner.y, corner.w, direction.y, direction.w));
        }
        return retreat;
    }

    private static float axisRetreat(float coordinate, float w, float delta, float deltaW) {
        return Math.max(planeRetreat(coordinate, w, delta, deltaW),
                planeRetreat(-coordinate, w, -delta, deltaW));
    }

    private static float planeRetreat(float coordinate, float w, float delta, float deltaW) {
        float deficit = coordinate - CLIP_INSET * w;
        float gain = CLIP_INSET * deltaW - delta;
        if (!(deficit > 0.0F) || !(gain > 1.0E-6F) || !Float.isFinite(gain)) {
            return 0.0F;
        }
        float distance = deficit / gain;
        return Float.isFinite(distance) ? distance : 0.0F;
    }
}
