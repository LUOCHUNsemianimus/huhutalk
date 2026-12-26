package com.huhutalk.common.voice;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerCallVideoCodecTest {
    @Test public void directRgbMatchesConvertedFramesIncludingQualityRetries() throws Exception {
        var rgb = new BufferedImage(320, 480, BufferedImage.TYPE_INT_RGB);
        var argb = new BufferedImage(320, 480, BufferedImage.TYPE_INT_ARGB);
        var random = new Random(1216);
        for (int y = 0; y < rgb.getHeight(); y++) for (int x = 0; x < rgb.getWidth(); x++) {
            int color = random.nextInt();
            rgb.setRGB(x, y, color);
            argb.setRGB(x, y, color);
        }
        assertArrayEquals(PlayerCallVideoCodec.encode(argb), PlayerCallVideoCodec.encode(rgb));
        assertArrayEquals(PlayerCallVideoCodec.encode(argb.getSubimage(5, 7, 37, 53)),
                PlayerCallVideoCodec.encode(rgb.getSubimage(5, 7, 37, 53)));
    }

    @Test public void roundTripsBothOrientationsWithinFrameLimit() throws Exception {
        for (int[] size : new int[][] {{320, 480}, {480, 320}}) {
            BufferedImage image = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
            Random random = new Random(42);
            for (int y = 0; y < size[1]; y++) for (int x = 0; x < size[0]; x++) image.setRGB(x, y, random.nextInt());
            byte[] encoded = PlayerCallVideoCodec.encode(image);
            assertTrue(encoded.length <= PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES);
            BufferedImage decoded = PlayerCallVideoCodec.decode(encoded);
            assertEquals(size[0], decoded.getWidth());
            assertEquals(size[1], decoded.getHeight());
            decoded.flush(); image.flush();
        }
    }

    @Test public void rejectsNonJpegAndMalformedData() throws Exception {
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", png);
        assertThrows(IOException.class, () -> PlayerCallVideoCodec.decode(png.toByteArray()));
        assertThrows(IOException.class, () -> PlayerCallVideoCodec.decode(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xd9}));
        byte[] valid = PlayerCallVideoCodec.encode(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB));
        assertThrows(IOException.class, () -> PlayerCallVideoCodec.decode(Arrays.copyOf(valid, valid.length - 2)));
        assertThrows(IOException.class, () -> PlayerCallVideoCodec.decode(new byte[PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES + 1]));
    }

    @Test public void rejectsDimensionsBeforeDecode() throws Exception {
        for (int[] size : new int[][] {{481, 1}, {1, 481}, {480, 480}}) {
            BufferedImage image = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_RGB);
            assertThrows(IOException.class, () -> PlayerCallVideoCodec.encode(image));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(image, "jpeg", bytes));
            assertThrows(IOException.class, () -> PlayerCallVideoCodec.decode(bytes.toByteArray()));
            image.flush();
        }
    }
}
