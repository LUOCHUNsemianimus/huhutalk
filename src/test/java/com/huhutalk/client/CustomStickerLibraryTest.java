package com.huhutalk.client;

import com.huhutalk.client.space.SpaceImagePicker;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

public class CustomStickerLibraryTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void importsAndDeletesOnlyTheSelectedLocalCopyAcrossReopens() throws IOException {
        Path root = folder.getRoot().toPath();
        Path original = root.resolve("original.jpg");
        ImageIO.write(new BufferedImage(600, 300, BufferedImage.TYPE_INT_RGB), "jpeg", original.toFile());
        byte[] originalBytes = Files.readAllBytes(original);
        byte[] png = SpaceImagePicker.choose("Import", title -> original);

        Path directory = root.resolve("custom_stickers");
        var library = new CustomStickerLibrary(directory);
        String imported = library.add(png);
        String other = library.add(png);
        var reopened = new CustomStickerLibrary(directory);
        assertArrayEquals(png, reopened.read(imported));

        Path history = Files.createDirectory(root.resolve("chat_images")).resolve(imported);
        Files.write(history, reopened.read(imported));
        reopened.delete(imported);

        var afterDelete = new CustomStickerLibrary(directory);
        assertEquals(List.of(other), afterDelete.list());
        assertThrows(IOException.class, () -> afterDelete.read(imported));
        assertThrows(IOException.class, () -> afterDelete.delete("../chat_images/" + imported));
        assertArrayEquals(png, Files.readAllBytes(history));
        assertArrayEquals(originalBytes, Files.readAllBytes(original));
    }

    @Test
    public void cancelAndInvalidImageLeaveTheLibraryEmpty() throws IOException {
        Path root = folder.getRoot().toPath();
        Path directory = root.resolve("custom_stickers");
        var library = new CustomStickerLibrary(directory);
        assertNull(library.add(SpaceImagePicker.choose("Import", title -> null)));
        Path invalid = Files.writeString(root.resolve("invalid.png"), "not an image");
        assertThrows(IOException.class, () -> SpaceImagePicker.choose("Import", title -> invalid));
        assertFalse(Files.exists(directory));
        assertTrue(library.list().isEmpty());
    }
}
