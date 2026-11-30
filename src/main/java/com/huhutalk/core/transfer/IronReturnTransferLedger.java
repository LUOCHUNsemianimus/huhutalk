package com.huhutalk.core.transfer;

import com.huhutalk.phone.ItemTransfer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The return attachment inbox and its receipts share one atomic checkpoint. Server thread only. */
final class IronReturnTransferLedger {
    enum Stage { PREPARED, QUEUED, CLAIMING, CLAIMED }

    record Key(String goal, UUID maid, UUID owner) {
        String id() {
            return ItemTransfer.IRON_RETURN_ID_PREFIX
                    + UUID.nameUUIDFromBytes((maid + "/" + owner + "/" + goal).getBytes(StandardCharsets.UTF_8));
        }
    }

    record Entry(Key key, String stableId, CompoundTag stack, Stage stage) {
        String id() { return key.id(); }

        Entry advance(Stage next) {
            return new Entry(key, stableId, stack, next);
        }
    }

    private final Path file;
    private Map<String, Entry> entries;
    private final HashSet<String> attemptedSourceRecovery = new HashSet<>();

    IronReturnTransferLedger(Path file) {
        this.file = file;
    }

    boolean startSourceRecovery(String id) {
        return attemptedSourceRecovery.add(id);
    }

    Entry get(String id) throws IOException {
        return entries().get(id);
    }

    List<Entry> forOwner(UUID owner) throws IOException {
        return entries().values().stream().filter(entry -> entry.key().owner().equals(owner)
                && entry.stage() != Stage.CLAIMED).toList();
    }

    int reserved(String stableId) throws IOException {
        int count = 0;
        for (Entry entry : entries().values()) {
            if (entry.stableId().equals(stableId) && entry.stage() != Stage.CLAIMED) count++;
        }
        return count;
    }

    void record(Entry entry) throws IOException {
        var next = new LinkedHashMap<>(entries());
        Entry previous = next.get(entry.id());
        if (previous == null ? entry.stage() != Stage.PREPARED
                : entry.stage().ordinal() != previous.stage().ordinal() + 1
                    || !entry.key().equals(previous.key()) || !entry.stableId().equals(previous.stableId())
                    || !entry.stack().equals(previous.stack())) {
            throw new IOException("Invalid iron return attachment transition: " + entry.id());
        }
        next.put(entry.id(), entry);
        var root = new CompoundTag();
        for (Entry value : next.values()) {
            var tag = new CompoundTag();
            tag.putString("goal", value.key().goal());
            tag.putUUID("maid", value.key().maid());
            tag.putUUID("owner", value.key().owner());
            tag.putString("stable_id", value.stableId());
            tag.put("stack", value.stack());
            tag.putString("stage", value.stage().name());
            root.put(value.id(), tag);
        }
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".iron-return-", ".tmp");
        try {
            NbtIo.writeCompressed(root, temporary);
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        entries = next;
    }

    private Map<String, Entry> entries() throws IOException {
        if (entries != null) return entries;
        var loaded = new LinkedHashMap<String, Entry>();
        // An inaccessible file must fail closed just like a corrupt file.
        if (!Files.notExists(file)) {
            CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            for (String id : root.getAllKeys()) {
                CompoundTag tag = root.getCompound(id);
                try {
                    var key = new Key(tag.getString("goal"), tag.getUUID("maid"), tag.getUUID("owner"));
                    if (!id.equals(key.id()) || key.goal().isBlank() || tag.getString("stable_id").isBlank()
                            || !tag.contains("stack", Tag.TAG_COMPOUND)) {
                        throw new IOException("Invalid iron return attachment: " + id);
                    }
                    loaded.put(id, new Entry(key, tag.getString("stable_id"), tag.getCompound("stack"),
                            Stage.valueOf(tag.getString("stage"))));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid iron return attachment: " + id, invalid);
                }
            }
        }
        entries = loaded;
        return entries;
    }
}
