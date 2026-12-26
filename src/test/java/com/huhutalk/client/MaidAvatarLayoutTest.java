package com.huhutalk.client;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Vector3f;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class MaidAvatarLayoutTest {
    @Test
    public void centersFullHeightWithFeetOnLaterReadbackRows() {
        for (float height : new float[] {0.8F, 1.5F, 2.4F}) {
            PoseStack pose = new PoseStack();
            MaidAvatarLayout.applyCaptureTransform(pose, 96, height);
            Vector3f feetPosition = pose.last().pose().transformPosition(new Vector3f());
            Vector3f headPosition = pose.last().pose().transformPosition(new Vector3f(0, height, 0));
            float feet = feetPosition.y;
            float head = headPosition.y;
            assertTrue(head > 0);
            assertTrue(feet < 96);
            assertEquals(48.0F, (head + feet) / 2.0F, 0.001F);
            assertEquals(62.4F, feet - head, 0.001F);
            assertEquals(48.0F, feetPosition.x, 0.001F);
            assertEquals(48.0F, headPosition.x, 0.001F);
            Vector3f offset = pose.last().pose().transformPosition(new Vector3f(1, 0, 1));
            float expectedScale = 62.4F / height;
            assertEquals(48.0F - expectedScale, offset.x, 0.001F);
            assertEquals(50.0F - expectedScale, offset.z, 0.001F);
        }
    }

    @Test
    public void rotatesNormalsWithoutReflectingDepthOrChangingLength() {
        PoseStack pose = new PoseStack();
        MaidAvatarLayout.applyCaptureTransform(pose, 96, 1.5F);
        Vector3f normal = pose.last().normal().transform(new Vector3f(0.36F, 0.48F, 0.8F));
        assertEquals(-0.36F, normal.x, 0.001F);
        assertEquals(-0.48F, normal.y, 0.001F);
        assertEquals(0.8F, normal.z, 0.001F);
        assertEquals(1.0F, normal.length(), 0.001F);
    }

    @Test
    public void cropsSquareAroundHeadAndUpperBodyOfOffsetSilhouette() {
        var crop = MaidAvatarLayout.portrait(96,
                (x, y) -> x >= 53 && x <= 72 && y >= 18 && y <= 77);
        assertEquals(new MaidAvatarLayout.Square(44, 16, 37), crop);
        assertTrue(crop.y() + crop.side() > 48);
        assertTrue(crop.y() + crop.side() < 77);
    }

    @Test
    public void keepsWideSilhouetteWithinCanvasAndRejectsEmptyCapture() {
        assertEquals(new MaidAvatarLayout.Square(0, 0, 96),
                MaidAvatarLayout.portrait(96, (x, y) -> y == 1));
        assertNull(MaidAvatarLayout.portrait(96, (x, y) -> false));
    }
}
