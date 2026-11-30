package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.slf4j.Logger;

/** Reconciles a pending ledger write with the operation marker saved together with the player inventory. */
public final class PlayerItemInventoryTransfer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String MARKER = "huhutalkItemTransfer";
    private static final int MAX_STACKS = 10;
    private static final int MAIN_SLOTS = 36;

    public static final class InventoryFull extends IllegalStateException {}
    public record SendResult(PlayerItemMessage message, boolean created) {}

    private record Pending(UUID mark, UUID peer, UUID subject, List<PlayerItemMessage.Stack> outgoing) {
        boolean send() { return !outgoing.isEmpty(); }
    }

    private PlayerItemInventoryTransfer() {}

    public static SendResult send(ServerPlayer actor, UUID peer, UUID request, List<Integer> slots) throws IOException {
        recover(actor);
        var store = store(actor);
        var existing = store.itemByRequest(actor.getUUID(), peer, request);
        if (existing != null) return new SendResult(existing, false);
        ItemStack[] next = snapshot(actor);
        var outgoing = planDebit(actor, slots, next);
        return new SendResult(transact(actor, new Pending(UUID.randomUUID(), peer, request, outgoing), next), true);
    }

    public static List<PlayerItemMessage.Stack> planDebit(ServerPlayer actor, List<Integer> slots, ItemStack[] next) {
        if (slots.isEmpty() || slots.size() > MAX_STACKS || new HashSet<>(slots).size() != slots.size()) {
            throw new IllegalArgumentException("Invalid item slots");
        }
        var outgoing = new ArrayList<PlayerItemMessage.Stack>();
        var ops = actor.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        for (int slot : slots) {
            if (slot < 0 || slot >= MAIN_SLOTS || next[slot].isEmpty()) throw new IllegalArgumentException("Unavailable item slot");
            ItemStack stack = next[slot];
            String nbt = ItemStack.SINGLE_ITEM_CODEC.encodeStart(ops, stack).result()
                    .orElseThrow(() -> new IllegalArgumentException("Item can't be saved")).toString();
            String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (itemId.length() > com.huhutalk.network.S2CPlayerItemTransferPacket.MAX_ID) {
                throw new IllegalArgumentException("Item ID exceeds transfer limit");
            }
            outgoing.add(new PlayerItemMessage.Stack(itemId, stack.getCount(), nbt));
            next[slot] = ItemStack.EMPTY;
        }
        return List.copyOf(outgoing);
    }

    public static PlayerItemMessage claim(ServerPlayer actor, UUID peer, UUID messageId) throws IOException {
        recover(actor);
        var item = store(actor).itemMessage(actor.getUUID(), peer, messageId);
        if (!item.recipient().equals(actor.getUUID())) throw new SecurityException("Only recipient can claim");
        if (!item.pending()) return item;
        ItemStack[] next = snapshot(actor);
        for (ItemStack stack : decode(actor.registryAccess(), item.stacks())) {
            if (!planInsertion(next, stack, (slot, incoming) -> incoming.getMaxStackSize())) throw new InventoryFull();
        }
        return transact(actor, new Pending(UUID.randomUUID(), peer, messageId, List.of()), next);
    }

    public static List<ItemStack> decode(net.minecraft.core.HolderLookup.Provider registries,
                                         List<PlayerItemMessage.Stack> stacks) throws IOException {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        var items = new ArrayList<ItemStack>();
        for (var data : stacks) {
            ItemStack stack = ItemStack.SINGLE_ITEM_CODEC.parse(ops, parseStackTag(data.stackNbt()))
                    .result().orElseThrow(() -> new IOException("Invalid stored item"));
            if (stack.isEmpty() || !BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(data.itemId())) {
                throw new IOException("Stored item ID mismatch");
            }
            items.add(stack.copyWithCount(data.count()));
        }
        return items;
    }

    /** Plans an all-or-nothing delivery on copies. The caller discards the plan when any stack does not fit. */
    public static boolean planInsertion(ItemStack[] next, ItemStack stack,
                                        java.util.function.ToIntBiFunction<Integer, ItemStack> capacity) {
        int count = stack.getCount();
        for (int slot = 0; slot < next.length && count > 0; slot++) {
            ItemStack held = next[slot];
            if (held.isEmpty() || !ItemStack.isSameItemSameComponents(held, stack)) continue;
            int added = Math.min(count, Math.max(0, capacity.applyAsInt(slot, stack) - held.getCount()));
            held.grow(added);
            count -= added;
        }
        for (int slot = 0; slot < next.length && count > 0; slot++) {
            if (!next[slot].isEmpty()) continue;
            int added = Math.min(count, capacity.applyAsInt(slot, stack));
            if (added <= 0) continue;
            next[slot] = stack.copyWithCount(added);
            count -= added;
        }
        return count == 0;
    }

    public static ItemStack[] snapshot(ServerPlayer actor) {
        ItemStack[] items = new ItemStack[MAIN_SLOTS];
        for (int i = 0; i < items.length; i++) items[i] = actor.getInventory().getItem(i).copy();
        return items;
    }

    private static PlayerItemMessage transact(ServerPlayer actor, Pending pending, ItemStack[] next) throws IOException {
        writeJournal(actor, pending);
        actor.getPersistentData().putUUID(MARKER, pending.mark());
        apply(actor, next);
        requireSaved(actor, pending.mark());
        return finish(actor, pending);
    }

    public static void apply(ServerPlayer actor, ItemStack[] next) {
        for (int i = 0; i < next.length; i++) {
            if (!ItemStack.matches(actor.getInventory().getItem(i), next[i])) actor.getInventory().setItem(i, next[i]);
        }
        actor.getInventory().setChanged();
        actor.inventoryMenu.broadcastChanges();
        actor.containerMenu.broadcastChanges();
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer actor)) return;
        try {
            recover(actor);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("Failed to reconcile player item transfer for {}", actor.getUUID(), failure);
        }
    }

    private static void recover(ServerPlayer actor) throws IOException {
        Path path = journal(actor);
        if (!Files.exists(path)) return;
        Pending pending = readJournal(path);
        var data = actor.getPersistentData();
        if (data.hasUUID(MARKER) && data.getUUID(MARKER).equals(pending.mark())) {
            requireSaved(actor, pending.mark());
            finish(actor, pending);
        } else {
            Files.delete(path);
        }
    }

    private static PlayerItemMessage finish(ServerPlayer actor, Pending pending) throws IOException {
        var store = store(actor);
        var message = pending.send()
                ? store.sendItem(actor.getUUID(), pending.peer(), pending.subject(), pending.outgoing())
                : store.claimItem(actor.getUUID(), pending.peer(), pending.subject(), pending.subject());
        Files.deleteIfExists(journal(actor));
        return message;
    }

    private static void requireSaved(ServerPlayer actor, UUID mark) throws IOException {
        java.util.function.Predicate<CompoundTag> receipt =
                data -> data.hasUUID(MARKER) && data.getUUID(MARKER).equals(mark);
        if (!InventorySaveReceipt.playerHasSaved(actor, receipt)) InventorySaveReceipt.savePlayer(actor, receipt);
    }

    private static PlayerTextMessageStore store(ServerPlayer actor) {
        return new PlayerTextMessageStore(actor.getServer().getWorldPath(LevelResource.ROOT));
    }

    private static Path journal(ServerPlayer actor) {
        return actor.getServer().getWorldPath(LevelResource.ROOT).resolve("huhutalk_player_item_pending")
                .resolve(actor.getUUID() + ".nbt");
    }

    private static void writeJournal(ServerPlayer actor, Pending pending) throws IOException {
        Path path = journal(actor);
        var tag = new CompoundTag();
        tag.putUUID("mark", pending.mark());
        tag.putUUID("peer", pending.peer());
        tag.putUUID("subject", pending.subject());
        var list = new ListTag();
        for (var stack : pending.outgoing()) {
            var data = new CompoundTag();
            data.putString("id", stack.itemId());
            data.putInt("count", stack.count());
            data.put("nbt", parseStackTag(stack.stackNbt()));
            list.add(data);
        }
        tag.put("outgoing", list);
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), ".item-", ".tmp");
        try {
            NbtIo.writeCompressed(tag, temp);
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Pending readJournal(Path path) throws IOException {
        CompoundTag tag = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        var list = tag.getList("outgoing", Tag.TAG_COMPOUND);
        var outgoing = new ArrayList<PlayerItemMessage.Stack>();
        for (int i = 0; i < list.size(); i++) {
            var stack = list.getCompound(i);
            String nbt = stack.contains("nbt", Tag.TAG_COMPOUND) ? stack.getCompound("nbt").toString() : stack.getString("nbt");
            outgoing.add(new PlayerItemMessage.Stack(stack.getString("id"), stack.getInt("count"), nbt));
        }
        return new Pending(tag.getUUID("mark"), tag.getUUID("peer"), tag.getUUID("subject"), List.copyOf(outgoing));
    }

    private static CompoundTag parseStackTag(String nbt) throws IOException {
        try {
            return TagParser.parseTag(nbt);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException invalid) {
            throw new IOException("Invalid stored item", invalid);
        }
    }
}
