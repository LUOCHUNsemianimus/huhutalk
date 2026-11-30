package com.huhutalk.core.transfer;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.chat.InventorySaveReceipt;
import com.huhutalk.core.transfer.IronReturnTransferLedger.Entry;
import com.huhutalk.core.transfer.IronReturnTransferLedger.Key;
import com.huhutalk.core.transfer.IronReturnTransferLedger.Stage;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

final class IronReturnAttachments {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String RECEIPTS = "huhutalk_iron_return_receipts";

    private IronReturnAttachments() {}

    static MaidTransferService.IronReturnResult send(ServerPlayer owner, EntityMaid maid, String stableId,
                                                     String goal, IItemHandler bag, boolean eligible,
                                                     ArchiveTurnContext turn) {
        Key key = new Key(goal, maid.getUUID(), owner.getUUID());
        var data = MaidTransferData.get(owner.server);
        var ledger = data.ironReturns();
        try {
            Entry existing = ledger.get(key.id());
            if (existing != null) {
                if (!existing.stableId().equals(stableId)) return MaidTransferService.IronReturnResult.UNAVAILABLE;
                return replay(owner, maid, ledger, existing, turn);
            }
            if (!eligible || bag == null || maid.isPassenger()
                    || !(maid.level() instanceof ServerLevel level) || level.noSave) {
                return MaidTransferService.IronReturnResult.UNAVAILABLE;
            }
            if (!data.hasIronReturnSpace(stableId)) return MaidTransferService.IronReturnResult.FULL;
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                var stack = bag.getStackInSlot(slot);
                if (!defaultIngot(stack)) continue;
                var simulated = bag.extractItem(slot, 1, true);
                if (!defaultIngot(simulated) || simulated.getCount() != 1) continue;
                Tag savedStack = simulated.save(maid.registryAccess());
                if (!(savedStack instanceof CompoundTag snapshot)) {
                    throw new IOException("Iron attachment item did not serialize to a compound");
                }
                var intent = new Entry(key, stableId, snapshot, Stage.PREPARED);
                ledger.record(intent);
                ItemStack taken = bag.extractItem(slot, 1, false);
                if (!defaultIngot(taken) || taken.getCount() != 1) {
                    throw new IOException("Maid backpack extraction was not confirmed");
                }
                mark(maid.getPersistentData(), intent.id());
                queue(owner, maid, ledger, intent, turn);
                return MaidTransferService.IronReturnResult.QUEUED;
            }
            return MaidTransferService.IronReturnResult.UNAVAILABLE;
        } catch (IOException | CompletionException failure) {
            report(owner, key.id(), failure);
            return MaidTransferService.IronReturnResult.UNCONFIRMED;
        }
    }

    static String handoff(EntityMaid maid, String goal, UUID owner) {
        if (!(maid.level() instanceof ServerLevel level)) return null;
        var key = new Key(goal, maid.getUUID(), owner);
        boolean debit = marked(maid.getPersistentData(), key.id());
        try {
            var entry = MaidTransferData.get(level.getServer()).ironReturns().get(key.id());
            if (entry != null) {
                return switch (entry.stage()) {
                    case PREPARED -> debit ? "phone_attachment_unconfirmed" : null;
                    case QUEUED -> "phone_attachment";
                    case CLAIMING -> "phone_attachment_claim_unconfirmed";
                    case CLAIMED -> "phone_attachment_claimed";
                };
            }
        } catch (IOException failure) {
            LOGGER.debug("Could not inspect iron return receipt {}", key.id(), failure);
        }
        return debit ? "phone_attachment_unconfirmed" : null;
    }

    static void restoreInbox(ServerPlayer owner) {
        var ledger = MaidTransferData.get(owner.server).ironReturns();
        try {
            for (var entry : ledger.forOwner(owner.getUUID())) {
                var maid = MaidTransferService.findOwnedAliveMaid(owner.server, entry.stableId(), owner);
                if (entry.stage() == Stage.PREPARED && (maid == null || !maid.getUUID().equals(entry.key().maid()))) {
                    continue;
                }
                try {
                    if (replay(owner, maid, ledger, entry, null) == MaidTransferService.IronReturnResult.UNCONFIRMED) {
                        report(owner, entry.id(), null);
                    }
                } catch (IOException | CompletionException failure) {
                    report(owner, entry.id(), failure);
                }
            }
        } catch (IOException failure) {
            report(owner, "inbox", failure);
        }
    }

    static void recoverDebit(ServerPlayer owner, EntityMaid maid, String goal) {
        var key = new Key(goal, maid.getUUID(), owner.getUUID());
        if (!marked(maid.getPersistentData(), key.id())) return;
        var ledger = MaidTransferData.get(owner.server).ironReturns();
        try {
            var entry = ledger.get(key.id());
            if (entry != null && entry.stage() == Stage.PREPARED && ledger.startSourceRecovery(key.id())) {
                queue(owner, maid, ledger, entry, null);
            }
        } catch (IOException | CompletionException failure) {
            report(owner, key.id(), failure);
        }
    }

    private static MaidTransferService.IronReturnResult replay(ServerPlayer owner, EntityMaid maid,
                                                               IronReturnTransferLedger ledger, Entry entry,
                                                               ArchiveTurnContext turn) throws IOException {
        return switch (entry.stage()) {
            case PREPARED -> {
                if (maid == null || !marked(maid.getPersistentData(), entry.id())) {
                    yield MaidTransferService.IronReturnResult.UNCONFIRMED;
                }
                queue(owner, maid, ledger, entry, turn);
                yield MaidTransferService.IronReturnResult.QUEUED;
            }
            case QUEUED -> {
                MaidTransferService.pushAttachmentBubble(owner, entry.stableId(), entry.id(),
                        List.of(item(owner, entry)));
                yield MaidTransferService.IronReturnResult.QUEUED;
            }
            case CLAIMING -> {
                if (!marked(owner.getPersistentData(), entry.id())) {
                    yield MaidTransferService.IronReturnResult.UNCONFIRMED;
                }
                finishClaim(owner, ledger, entry, item(owner, entry));
                net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(owner,
                        new com.huhutalk.network.S2CMaidItemClaimResultPacket(entry.stableId(), entry.id(), 0));
                yield MaidTransferService.IronReturnResult.CLAIMED;
            }
            case CLAIMED -> MaidTransferService.IronReturnResult.CLAIMED;
        };
    }

    private static void queue(ServerPlayer owner, EntityMaid maid, IronReturnTransferLedger ledger,
                              Entry intent, ArchiveTurnContext turn) throws IOException {
        ItemStack stack = item(owner, intent);
        requireMaidSave(maid, intent.id());
        ledger.record(intent.advance(Stage.QUEUED));
        var queued = List.of(stack);
        TransferArchiveRecorder.recordQueued(owner, intent.stableId(), turn, intent.id(), queued);
        MaidTransferService.pushAttachmentBubble(owner, intent.stableId(), intent.id(), queued);
    }

    static MaidTransferService.ClaimResult claim(ServerPlayer owner, String stableId, String id) {
        var ledger = MaidTransferData.get(owner.server).ironReturns();
        try {
            Entry entry = ledger.get(id);
            if (entry == null || !entry.key().owner().equals(owner.getUUID()) || !entry.stableId().equals(stableId)) {
                return new MaidTransferService.ClaimResult(0, 0, false, false);
            }
            if (entry.stage() == Stage.CLAIMED) return new MaidTransferService.ClaimResult(0, 0, true, false);
            ItemStack item = item(owner, entry);
            if (entry.stage() == Stage.CLAIMING && marked(owner.getPersistentData(), id)) {
                finishClaim(owner, ledger, entry, item);
                return new MaidTransferService.ClaimResult(0, 0, true, false);
            }
            if (entry.stage() != Stage.QUEUED) {
                report(owner, id, null);
                return new MaidTransferService.ClaimResult(0, 1, false, false);
            }
            IItemHandler inventory = owner.getCapability(Capabilities.ItemHandler.ENTITY);
            if (inventory == null || !ItemHandlerHelper.insertItemStacked(inventory, item.copy(), true).isEmpty()) {
                owner.displayClientMessage(Component.translatable("message.huhutalk.iron_return.inventory_full"), true);
                return new MaidTransferService.ClaimResult(0, 1, false, false);
            }
            var claiming = entry.advance(Stage.CLAIMING);
            ledger.record(claiming);
            if (!ItemHandlerHelper.insertItemStacked(inventory, item.copy(), false).isEmpty()) {
                throw new IOException("Player inventory insertion was not confirmed");
            }
            mark(owner.getPersistentData(), id);
            owner.getInventory().setChanged();
            owner.containerMenu.broadcastChanges();
            finishClaim(owner, ledger, claiming, item);
            return new MaidTransferService.ClaimResult(1, 0, true, false);
        } catch (IOException | CompletionException failure) {
            report(owner, id, failure);
            return new MaidTransferService.ClaimResult(0, 1, false, false);
        }
    }

    private static void finishClaim(ServerPlayer owner, IronReturnTransferLedger ledger, Entry entry,
                                    ItemStack item) throws IOException {
        requirePlayerSave(owner, entry.id());
        ledger.record(entry.advance(Stage.CLAIMED));
        TransferArchiveRecorder.recordClaimed(owner, entry.stableId(), entry.id(), List.of(item), true);
    }

    private static boolean defaultIngot(ItemStack stack) {
        return ItemStack.isSameItemSameComponents(stack, Items.IRON_INGOT.getDefaultInstance());
    }

    private static ItemStack item(ServerPlayer owner, Entry entry) throws IOException {
        var stack = ItemStack.parse(owner.registryAccess(), entry.stack())
                .orElseThrow(() -> new IOException("Invalid iron return attachment item"));
        if (!defaultIngot(stack) || stack.getCount() != 1) throw new IOException("Invalid iron return attachment count or type");
        return stack;
    }

    private static void mark(CompoundTag persistent, String id) {
        var receipts = persistent.getCompound(RECEIPTS);
        receipts.putBoolean(id, true);
        persistent.put(RECEIPTS, receipts);
    }

    private static boolean marked(CompoundTag persistent, String id) {
        return persistent.getCompound(RECEIPTS).getBoolean(id);
    }

    private static void requireMaidSave(EntityMaid maid, String id) throws IOException {
        InventorySaveReceipt.saveEntity(maid, data -> marked(data, id));
    }

    private static void requirePlayerSave(ServerPlayer player, String id) throws IOException {
        InventorySaveReceipt.savePlayer(player, data -> marked(data, id));
    }

    private static void report(ServerPlayer owner, String id, Exception failure) {
        LOGGER.warn("Iron return attachment {} has an unconfirmed transfer step for {}", id, owner.getUUID(), failure);
        owner.displayClientMessage(Component.translatable("message.huhutalk.iron_return.unconfirmed"), true);
    }
}
