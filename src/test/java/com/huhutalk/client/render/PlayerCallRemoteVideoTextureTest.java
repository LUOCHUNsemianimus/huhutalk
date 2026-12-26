package com.huhutalk.client.render;

import com.huhutalk.common.voice.PlayerCallVideoCodec;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PlayerCallRemoteVideoTextureTest {
    private static void check(BufferedImage image) {
        try (var pixels = new NativeImage(image.getWidth(), image.getHeight(), false)) {
            PlayerCallRemoteVideoTexture.copyPixels(image, pixels);
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int expected = 0xff000000 | (Integer.reverseBytes(image.getRGB(x, y)) >>> 8);
                assertEquals(expected, pixels.getPixelRGBA(x, y));
            }
        }
    }

    @Test public void matchesOriginalPixelsForDecodedFramesAndFallbackLayouts() throws Exception {
        var random = new Random(1216);
        for (int type : new int[]{BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_INT_ARGB,
                BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_INT_RGB}) {
            var image = new BufferedImage(53, 31, type);
            for (int y = 0; y < 31; y++) for (int x = 0; x < 53; x++) image.setRGB(x, y, random.nextInt());
            check(image);
            check(image.getSubimage(3, 5, 29, 19));
            check(PlayerCallVideoCodec.decode(PlayerCallVideoCodec.encode(image)));
        }
    }
}
