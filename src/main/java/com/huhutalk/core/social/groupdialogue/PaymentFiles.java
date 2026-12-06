package com.huhutalk.core.social.groupdialogue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Restricted files for a single lifetime-locked server store. */
final class PaymentFiles {
    private static final Set<PosixFilePermission> FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private final Path directory;
    private final UserPrincipal principal;
    private final boolean posix;

    PaymentFiles(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        Path parent = this.directory.getParent();
        if (parent == null || !parent.toRealPath().equals(parent)) throw new IOException("Unsafe storage parent");
        principal = parent.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
        posix = Files.getFileStore(parent).supportsFileAttributeView(PosixFileAttributeView.class);
        if (Files.notExists(this.directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(this.directory, permissions(true));
            if (!posix) {
                Files.getFileAttributeView(this.directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                        .setAcl(ownerAcl());
            }
        }
        verify(this.directory, true);
    }

    private FileAttribute<?> permissions(boolean dir) {
        if (posix) return PosixFilePermissions.asFileAttribute(dir ? DIRECTORY : FILE);
        return new FileAttribute<List<AclEntry>>() {
            @Override public String name() { return "acl:acl"; }
            @Override public List<AclEntry> value() {
                return ownerAcl();
            }
        };
    }

    private List<AclEntry> ownerAcl() {
        return List.of(AclEntry.newBuilder().setPrincipal(principal).setType(AclEntryType.ALLOW)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build());
    }

    private void verify(Path path, boolean dir) throws IOException {
        var noLinks = LinkOption.NOFOLLOW_LINKS;
        if (!(dir ? Files.isDirectory(path, noLinks) : Files.isRegularFile(path, noLinks))
                || !path.toRealPath().equals(path) || !Files.getOwner(path, noLinks).equals(principal)) {
            throw new IOException("Unsafe payment storage");
        }
        if (posix) {
            if (!Files.getPosixFilePermissions(path, noLinks).equals(dir ? DIRECTORY : FILE)) {
                throw new IOException("Unsafe payment permissions");
            }
        } else {
            var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, noLinks);
            if (acl == null || acl.getAcl().stream().anyMatch(entry ->
                    entry.type() == AclEntryType.ALLOW && !entry.principal().equals(principal))) {
                throw new IOException("Unsafe payment ACL");
            }
        }
    }

    FileChannel lockChannel() throws IOException {
        Path path = directory.resolve("store.lock");
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            try (var created = FileChannel.open(path,
                    Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), permissions(false))) {
                created.force(true);
            }
        }
        verify(path, false);
        return FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    byte[] read(String name) throws IOException {
        Path path = directory.resolve(name);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        verify(path, false);
        return Files.readAllBytes(path);
    }

    void write(String name, byte[] bytes) throws IOException {
        Path target = directory.resolve(name);
        Path temporary = Files.createTempFile(directory, "payment-", ".tmp", permissions(false));
        try {
            verify(temporary, false);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (posix) {
                try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) {
                    parent.force(true);
                }
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
