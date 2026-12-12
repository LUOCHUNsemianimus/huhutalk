package com.huhutalk.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

final class MaidVideoPhoneRig {
    private static final float SCALE = 1.35F;
    private static final float LENS_Y = 0.095F;
    private static final float LENS_Z = 0.019F;

    private MaidVideoPhoneRig() {}

    static Vector3f lens(Matrix4f phone, boolean rear) {
        return phone.transformPosition(new Vector3f(0, LENS_Y, rear ? -LENS_Z : LENS_Z));
    }

    static boolean align(PoseStack stack, Matrix4f head) {
        Matrix4f wrist = stack.last().pose();
        Vector3f origin = wrist.getTranslation(new Vector3f()).add(0, 0.045F, 0);
        Vector3f face = head.transformPosition(new Vector3f(0, 0.125F, -3.55F / 16));
        Vector3f forward = new Vector3f(face).sub(origin).sub(0, 0.125F, 0).normalize();
        Vector3f center = new Vector3f();
        Vector3f right = new Vector3f();
        Vector3f up = new Vector3f();
        for (int iteration = 0; iteration < 3; iteration++) {
            center.set(origin).fma(-0.065F, forward);
            right.set(forward.z, 0, -forward.x).normalize();
            forward.cross(right, up).normalize();
            if (iteration < 2) {
                Vector3f optical = new Vector3f(center).fma(SCALE * LENS_Y, up).fma(SCALE * LENS_Z, forward);
                forward.set(face).sub(optical).normalize();
            }
        }
        Matrix4f orientation = new Matrix4f();
        orientation.setColumn(0, new org.joml.Vector4f(right, 0));
        orientation.setColumn(1, new org.joml.Vector4f(up, 0));
        orientation.setColumn(2, new org.joml.Vector4f(forward, 0));
        Quaternionf rotation = wrist.getUnnormalizedRotation(new Quaternionf()).invert()
                .mul(orientation.getNormalizedRotation(new Quaternionf()));
        Vector3f local = new Matrix4f(wrist).invert().transformPosition(center);
        if (!local.isFinite() || !forward.isFinite() || !up.isFinite()) return false;
        stack.translate(local.x, local.y, local.z);
        stack.mulPose(rotation);
        stack.scale(SCALE, SCALE, SCALE);
        return true;
    }
}
