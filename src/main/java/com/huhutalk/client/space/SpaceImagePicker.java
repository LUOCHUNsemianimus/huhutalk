package com.huhutalk.client.space;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

public final class SpaceImagePicker {
    private static final int MAX_INPUT_BYTES = 10 * 1024 * 1024;
    private static final int MAX_INPUT_SIDE = 4096;
    private static final int MAX_INPUT_PIXELS = 4_194_304;
    private static final int OUTPUT_SIDE = 480;

    private SpaceImagePicker() {}

    public static byte[] choose(String title) throws IOException {
        return choose(title, SpaceImagePicker::choosePath);
    }

    /** Reads and normalizes the selected file. A null path means the selection was cancelled. */
    public static byte[] choose(String title, Function<String, Path> selectPath) throws IOException {
        Path selected = selectPath.apply(title);
        return selected == null ? null : read(selected);
    }

    private static Path choosePath(String title) {
        String selected;
        try (var stack = MemoryStack.stackPush()) {
            var patterns = stack.pointers(stack.UTF8("*.png"), stack.UTF8("*.jpg"), stack.UTF8("*.jpeg"));
            selected = TinyFileDialogs.tinyfd_openFileDialog(title, "", patterns, "PNG / JPEG", false);
        }
        return selected == null ? null : Path.of(selected);
    }

    static byte[] read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) throw new IOException("Selected image is not a regular file");
        byte[] input;
        try (var stream = Files.newInputStream(file)) {
            input = stream.readNBytes(MAX_INPUT_BYTES + 1);
        }
        if (input.length > MAX_INPUT_BYTES) throw new IOException("Selected image exceeds the byte limit");
        return normalize(input);
    }

    private static byte[] normalize(byte[] input) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("Selected image has an unknown format");
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!format.equalsIgnoreCase("png") && !format.equalsIgnoreCase("jpeg")) {
                    throw new IOException("Selected image is not PNG or JPEG");
                }
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_INPUT_SIDE || height > MAX_INPUT_SIDE
                        || (long) width * height > MAX_INPUT_PIXELS) {
                    throw new IOException("Selected image exceeds the dimension limit");
                }
                double scale = Math.min(1.0, OUTPUT_SIDE / (double) Math.max(width, height));
                var output = new BufferedImage(Math.max(1, (int) Math.round(width * scale)),
                        Math.max(1, (int) Math.round(height * scale)), BufferedImage.TYPE_INT_ARGB);
                var graphics = output.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(reader.read(0), 0, 0, output.getWidth(), output.getHeight(), null);
                } finally {
                    graphics.dispose();
                }
                var bytes = new ByteArrayOutputStream();
                if (!ImageIO.write(output, "png", bytes) || bytes.size() > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
                    throw new IOException("Could not encode the selected image within the space upload limit");
                }
                return bytes.toByteArray();
            } finally {
                reader.dispose();
            }
        }
    }
}
