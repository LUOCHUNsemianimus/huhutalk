package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.huhutalk.core.social.MaidAgreementStore.Binding;
import com.huhutalk.mixin.MaidAgreementLootTableAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import java.util.UUID;

public final class MaidAgreementBinding {
    public static final String INSTANCE_TAG = "huhutalk_agreement_instance";
    private static final String STAMP = "huhutalk_agreement_binding";
    private static final String GRANTS = "huhutalk_agreement_grants";

    private MaidAgreementBinding() {}

    public interface LockState {
        boolean huhutalk$isUnlocked();
    }

    public record Reading(int count, int capacity) {}

    public static void attest(UseOnContext context) {
        if (!(context.getLevel() instanceof ServerLevel level)) return;
        var nbt = context.getItemInHand().getOrCreateTag();
        nbt.remove(STAMP);
        var pos = context.getClickedPos();
        if (!(context.getPlayer() instanceof ServerPlayer owner) || !authorized(owner, level, pos)
                || !owner.canReach(pos, 0)) return;
        var container = eligible(level, pos);
        if (container == null) return;
        var data = container.getPersistentData();
        if (!data.hasUUID(INSTANCE_TAG)) {
            data.putUUID(INSTANCE_TAG, UUID.randomUUID());
            data.remove(GRANTS);
            container.setChanged();
        }
        String key = owner.getStringUUID();
        var grants = data.getCompound(GRANTS);
        if (!grants.hasUUID(key)) {
            if (grants.getAllKeys().size() >= 16) return;
            grants.putUUID(key, UUID.randomUUID());
            data.put(GRANTS, grants);
            container.setChanged();
        }
        var stamp = new CompoundTag();
        stamp.putUUID("owner", owner.getUUID());
        stamp.putUUID("instance", data.getUUID(INSTANCE_TAG));
        stamp.putUUID("grant", grants.getUUID(key));
        stamp.putString("dimension", level.dimension().location().toString());
        stamp.putLong("pos", pos.asLong());
        nbt.put(STAMP, stamp);
    }

    private static boolean authorized(ServerPlayer owner, ServerLevel level, BlockPos pos) {
        return owner.level() == level && !owner.isSpectator()
                && level.getServer().getPlayerList().getPlayer(owner.getUUID()) == owner
                && level.mayInteract(owner, pos);
    }

    static Binding current(ServerPlayer owner, EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level) || !maid.isOwnedBy(owner)) return null;
        var baubles = maid.getMaidBauble();
        Binding unique = null;
        for (int slot = 0; slot < baubles.getSlots(); slot++) {
            var stack = baubles.getStackInSlot(slot);
            if (!(stack.getItem() instanceof ItemWirelessIO) || !ItemWirelessIO.isMaidToChest(stack)) continue;
            var pos = ItemWirelessIO.getBindingPos(stack);
            if (pos == null) continue;
            var stamp = stack.getTagElement(STAMP);
            if (stamp == null || !stamp.hasUUID("owner") || !stamp.hasUUID("instance") || !stamp.hasUUID("grant")
                    || !owner.getUUID().equals(stamp.getUUID("owner")) || stamp.getLong("pos") != pos.asLong()
                    || !level.dimension().location().toString().equals(stamp.getString("dimension"))
                    || pos.distSqr(maid.blockPosition()) > 32 * 32 || !authorized(owner, level, pos)) return null;
            var container = eligible(level, pos);
            if (container == null) return null;
            var data = container.getPersistentData();
            var grants = data.getCompound(GRANTS);
            String ownerKey = owner.getStringUUID();
            if (!data.hasUUID(INSTANCE_TAG) || !data.getUUID(INSTANCE_TAG).equals(stamp.getUUID("instance"))
                    || !grants.hasUUID(ownerKey) || !grants.getUUID(ownerKey).equals(stamp.getUUID("grant"))) return null;
            var binding = new Binding(stamp.getString("dimension"), pos.asLong(), stamp.getUUID("instance"));
            if (unique != null && !unique.equals(binding)) return null;
            unique = binding;
        }
        return unique;
    }

    static Reading read(ServerPlayer owner, EntityMaid maid, Binding binding, Item item) {
        if (binding == null || !binding.equals(current(owner, maid))
                || !(maid.level() instanceof ServerLevel level)) return null;
        var container = eligible(level, BlockPos.of(binding.position()));
        if (container == null || !(container instanceof MaidAgreementLootTableAccessor loot)
                || loot.huhutalk$lootTable() != null) return null;
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return new Reading(count, container.getContainerSize() * Math.min(item.getMaxStackSize(), container.getMaxStackSize()));
    }

    private static RandomizableContainerBlockEntity eligible(ServerLevel level, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return null;
        if (!(chunk.getBlockEntity(pos) instanceof RandomizableContainerBlockEntity container)
                || container.isRemoved() || !(container instanceof LockState lock) || !lock.huhutalk$isUnlocked()) return null;
        var state = container.getBlockState();
        if (container instanceof BarrelBlockEntity && state.is(Blocks.BARREL)) return container;
        if (container instanceof ChestBlockEntity && (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST))
                && state.getValue(ChestBlock.TYPE) == ChestType.SINGLE && !ChestBlock.isChestBlockedAt(level, pos)) {
            return container;
        }
        return null;
    }
}
