package com.huhutalk.core.transfer;

import com.huhutalk.phone.ItemTransfer;
import com.huhutalk.core.agent.AgentBookOrder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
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

    record Key(String goal, UUID maid, UUID owner, UUID order, String item,
               Map<String, Integer> storedEnchantments) {
        Key {
            storedEnchantments = AgentBookOrder.validatedLevels(item, storedEnchantments);
            if (order == null && !storedEnchantments.isEmpty()) throw new IllegalArgumentException("Invalid attachment constraint");
        }

        Key(String goal, UUID maid, UUID owner, UUID order, String item) {
            this(goal, maid, owner, order, item, Map.of());
        }

        Key(String goal, UUID maid, UUID owner) {
            this(goal, maid, owner, null, null);
        }

        String id() {
            String identity = maid + "/" + owner + "/" + goal;
            if (order != null) identity += "/" + order + "/" + item;
            if (!storedEnchantments.isEmpty()) identity += "/" + storedEnchantments;
            return ItemTransfer.IRON_RETURN_ID_PREFIX
                    + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        }
    }

    record Entry(Key key, String stableId, List<CompoundTag> stacks, int count, Stage stage) {
        Entry(Key key, String stableId, CompoundTag stack, Stage stage) {
            this(key, stableId, List.of(stack), 1, stage);
        }

        String id() { return key.id(); }

        CompoundTag stack() { return stacks.getFirst(); }

        Entry advance(Stage next) {
            return new Entry(key, stableId, stacks, count, next);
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

    List<Entry> forOrder(UUID order) throws IOException {
        return entries().values().stream().filter(entry -> order.equals(entry.key().order())).toList();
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
                    || !entry.stacks().equals(previous.stacks()) || entry.count() != previous.count()) {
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
            if (value.key().order() == null) {
                tag.put("stack", value.stack());
            } else {
                tag.putUUID("order", value.key().order());
                tag.putString("item", value.key().item());
                AgentBookOrder.saveLevels(tag, value.key().storedEnchantments());
                var stacks = new ListTag();
                stacks.addAll(value.stacks());
                tag.put("stacks", stacks);
                tag.putInt("count", value.count());
            }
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
                    UUID order = tag.contains("order") ? tag.getUUID("order") : null;
                    var key = new Key(tag.getString("goal"), tag.getUUID("maid"), tag.getUUID("owner"),
                            order, order == null ? null : tag.getString("item"), AgentBookOrder.loadLevels(tag));
                    var stacks = new java.util.ArrayList<CompoundTag>();
                    int count = 1;
                    if (order == null && tag.contains("stack", Tag.TAG_COMPOUND)) {
                        stacks.add(tag.getCompound("stack"));
                    } else if (order != null && key.goal().startsWith("team/" + order + "/")
                            && net.minecraft.resources.ResourceLocation.tryParse(key.item()) != null) {
                        var list = tag.getList("stacks", Tag.TAG_COMPOUND);
                        for (int i = 0; i < list.size(); i++) stacks.add(list.getCompound(i));
                        count = tag.getInt("count");
                    }
                    if (!id.equals(key.id()) || key.goal().isBlank() || tag.getString("stable_id").isBlank()
                            || stacks.isEmpty() || count <= 0) {
                        throw new IOException("Invalid iron return attachment: " + id);
                    }
                    loaded.put(id, new Entry(key, tag.getString("stable_id"), List.copyOf(stacks), count,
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
