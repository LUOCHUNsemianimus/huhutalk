package com.huhutalk.client;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.function.BiPredicate;

final class MaidAvatarLayout {
    private static final int PADDING = 2;

    private MaidAvatarLayout() {
    }

    static float captureScale(int size, float height) {
        return size * 0.65F / height;
    }

    static float footRow(int size, float height, float scale) {
        return (size + height * scale) / 2.0F;
    }

    static void applyCaptureTransform(PoseStack pose, int size, float height) {
        float scale = captureScale(size, height);
        pose.translate(size / 2.0, footRow(size, height, scale), 50.0);
        // Match the inventory screen: reflect depth in the position matrix only.
        pose.mulPoseMatrix(new Matrix4f().scaling(scale, scale, -scale));
        pose.mulPose(new Quaternionf().rotateZ((float) Math.PI));
    }

    static Square portrait(int size, BiPredicate<Integer, Integer> visible) {
        int left = size;
        int right = -1;
        int top = size;
        int bottom = -1;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (visible.test(x, y)) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = y;
                }
            }
        }

        if (right < left) {
            return null;
        }
        int upperHeight = (int) Math.ceil((bottom - top + 1) * 0.55);
        int side = Math.min(size, Math.max(right - left + 1, upperHeight) + 2 * PADDING);
        int x = Math.max(0, Math.min(size - side, (left + right + 1 - side) / 2));
        int y = Math.max(0, Math.min(size - side, top - PADDING));
        return new Square(x, y, side);
    }

    record Square(int x, int y, int side) {
    }
}
