package com.huhutalk.client;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.core.archive.ArchiveAssetStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public final class CustomStickerLibrary {
    private static final Pattern FILE = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png");
    private final Path directory;

    public CustomStickerLibrary(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    public List<String> list() throws IOException {
        checkDirectory();
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var paths = Files.list(directory)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString())
                    .filter(name -> FILE.matcher(name).matches())
                    .sorted().toList();
        }
    }

    public String add(byte[] png) throws IOException {
        if (png == null) return null;
        validate(png);
        checkDirectory();
        Files.createDirectories(directory);
        checkDirectory();
        String name = UUID.randomUUID() + ".png";
        Path temporary = Files.createTempFile(directory, "import-", ".tmp");
        try {
            Files.write(temporary, png);
            Files.move(temporary, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return name;
    }

    public byte[] read(String name) throws IOException {
        Path path = entry(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Sticker is not a regular file");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] png = stream.readNBytes(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1);
            validate(png);
            return png;
        }
    }

    public void delete(String name) throws IOException {
        Path path = entry(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Sticker is not a regular file");
        Files.delete(path);
    }

    private Path entry(String name) throws IOException {
        if (!FILE.matcher(name).matches()) throw new IOException("Invalid sticker filename");
        checkDirectory();
        return directory.resolve(name);
    }

    private void checkDirectory() throws IOException {
        if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(directory.getParent())) {
            throw new IOException("Sticker directory cannot be a symbolic link");
        }
    }

    private static void validate(byte[] png) {
        PlayerImageMessageProtocol.requireSize(png.length);
        ArchiveAssetStore.validatePngBytes(png);
    }
}
