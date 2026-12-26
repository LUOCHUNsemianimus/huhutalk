package com.huhutalk.common.voice;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Memory-only JPEG codec for player call frames. */
public final class PlayerCallVideoCodec {
    public static final int MAX_DIMENSION = 480;
    public static final int MAX_PIXELS = 320 * 480;
    private PlayerCallVideoCodec() { }

    private static void checkDimensions(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION
                || (long) width * height > MAX_PIXELS) throw new IOException("Invalid video dimensions");
    }

    /** Encodes a bounded RGB frame, reducing JPEG quality if necessary. */
    public static byte[] encode(BufferedImage image) throws IOException {
        if (image == null) throw new IllegalArgumentException("image is null");
        checkDimensions(image.getWidth(), image.getHeight());
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("JPEG");
        if (!writers.hasNext()) throw new IOException("JPEG writer unavailable");
        ImageWriter writer = writers.next();
        // Both capture workers own their RGB image until encode returns.
        BufferedImage rgb = image;
        try {
            if (image.getType() != BufferedImage.TYPE_INT_RGB || image.getClass() != BufferedImage.class
                    || image.getRaster().getParent() != null) {
                rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                int[] row = new int[image.getWidth()];
                for (int y = 0; y < image.getHeight(); y++) {
                    image.getRGB(0, y, row.length, 1, row, 0, row.length);
                    rgb.setRGB(0, y, row.length, 1, row, 0, row.length);
                }
            }
            for (int quality = 90; quality >= 0; quality -= 10) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (MemoryCacheImageOutputStream output = new MemoryCacheImageOutputStream(bytes)) {
                    writer.setOutput(output);
                    ImageWriteParam param = writer.getDefaultWriteParam();
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(quality / 100f);
                    writer.write(null, new IIOImage(rgb, null, null), param);
                    output.flush();
                }
                if (bytes.size() <= PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES) return bytes.toByteArray();
                writer.reset();
            }
            throw new IOException("JPEG frame exceeds byte limit");
        } finally {
            writer.dispose();
            if (rgb != image) rgb.flush();
        }
    }

    /** Rejects non-JPEG, oversized, malformed and out-of-bounds frames before returning an image. */
    public static BufferedImage decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 4 || bytes.length > PlayerCallMediaFrame.MAX_VIDEO_FRAME_BYTES
                || (bytes[0] & 255) != 0xff || (bytes[1] & 255) != 0xd8
                || (bytes[bytes.length - 2] & 255) != 0xff || (bytes[bytes.length - 1] & 255) != 0xd9)
            throw new IOException("Invalid JPEG frame");
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("JPEG");
        if (!readers.hasNext()) throw new IOException("JPEG reader unavailable");
        ImageReader reader = readers.next();
        boolean[] warning = {false};
        reader.addIIOReadWarningListener((source, message) -> warning[0] = true);
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            checkDimensions(reader.getWidth(0), reader.getHeight(0));
            BufferedImage image = reader.read(0);
            if (image == null || warning[0]) {
                if (image != null) image.flush();
                throw new IOException("Malformed JPEG frame");
            }
            return image;
        } finally {
            reader.dispose();
        }
    }
}
