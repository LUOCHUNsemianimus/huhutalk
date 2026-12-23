package com.huhutalk.core.social;

import com.google.gson.Gson;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/** Full JSON snapshots. Callers serialize and commit under the same ownership as their live maps. */
final class SocialSnapshotFile {
    private SocialSnapshotFile() {}

    @FunctionalInterface
    interface Writer {
        void write(OutputStream out) throws IOException;
    }

    static void replace(Path file, String prefix, Writer writer) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), prefix, ".tmp");
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var out = new BufferedOutputStream(Channels.newOutputStream(channel), 64 * 1024)) {
                writer.write(out);
                out.flush();
                channel.force(true);
            }
            // Never fall back to an in-place update. No fallible cleanup after publication.
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Keys are strings or UUIDs. Replace immutable values or invalidate before mutating in place. */
    static final class Entries<K, V> {
        private static final int MAX_BYTES = 4 * 1024 * 1024;
        private record Encoded<V>(V source, byte[] json) {}
        private final Map<K, Encoded<V>> cache = new HashMap<>();
        private final Gson gson;
        private int bytes;

        Entries(Gson gson) {
            this.gson = gson;
        }

        void invalidate(K key) {
            var old = cache.remove(key);
            if (old != null) bytes -= old.json().length;
        }

        byte[] encode(K key, V value) {
            var old = cache.get(key);
            if (old != null && old.source() == value) return old.json();
            if (old != null) invalidate(key);
            byte[] json = (gson.toJson(key.toString()) + ":" + gson.toJson(value)).getBytes(StandardCharsets.UTF_8);
            if (json.length <= MAX_BYTES - bytes) {
                cache.put(key, new Encoded<>(value, json));
                bytes += json.length;
            }
            return json;
        }

        void write(OutputStream out, Map<K, V> values) throws IOException {
            out.write('{');
            boolean first = true;
            for (var entry : values.entrySet()) {
                if (!first) out.write(',');
                first = false;
                out.write(encode(entry.getKey(), entry.getValue()));
            }
            out.write('}');
        }
    }
}
