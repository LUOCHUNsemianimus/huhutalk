package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.item.ItemWirelessIO;
import com.huhutalk.core.social.MaidAgreementStore.Binding;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.util.Objects;
import java.util.UUID;

/** Server-created attestation for an existing wireless IO use. No chunk tickets are issued. */
public final class MaidAgreementBinding {
    public static final String INSTANCE_TAG = "huhutalk_agreement_instance";
    private static final String ITEM_TAG = "huhutalk_agreement_binding";
    private static final int RADIUS = 32;

    private MaidAgreementBinding() {}

    public interface LockState {
        boolean huhutalk$isUnlocked();
    }

    public static void attest(UseOnContext context, ItemStack stack, BlockPos pos) {
        if (!(context.getLevel() instanceof ServerLevel level)) return;
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.remove(ITEM_TAG));
        if (!(context.getPlayer() instanceof ServerPlayer owner) || owner.isSpectator()
                || owner.getServer().getPlayerList().getPlayer(owner.getUUID()) != owner
                || owner.level() != level || context.getItemInHand() != stack || !pos.equals(context.getClickedPos())
                || !owner.canInteractWithBlock(pos, 0) || !level.mayInteract(owner, pos)) return;
        var container = container(level, pos);
        if (container == null) return;
        var data = container.getPersistentData();
        if (!data.hasUUID(INSTANCE_TAG)) {
            data.putUUID(INSTANCE_TAG, UUID.randomUUID());
            container.setChanged();
        }
        String ownerKey = owner.getUUID().toString();
        var grants = data.getCompound("huhutalk_agreement_grants");
        if (!grants.hasUUID(ownerKey)) {
            if (grants.getAllKeys().size() >= 16) return;
            grants.putUUID(ownerKey, UUID.randomUUID());
            data.put("huhutalk_agreement_grants", grants);
            container.setChanged();
        }
        CompoundTag stamp = new CompoundTag();
        stamp.putUUID("grant", grants.getUUID(ownerKey));
        stamp.putUUID("owner", owner.getUUID());
        stamp.putUUID("instance", data.getUUID(INSTANCE_TAG));
        stamp.putString("dimension", level.dimension().location().toString());
        stamp.putLong("pos", pos.asLong());
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.put(ITEM_TAG, stamp));
    }

    public static Binding current(ServerPlayer owner, EntityMaid maid) {
        if (!(maid.level() instanceof ServerLevel level) || owner.level() != level || owner.isSpectator()
                || !maid.isOwnedBy(owner)) return null;
        var baubles = maid.getMaidBauble();
        Binding result = null;
        for (int slot = 0; slot < baubles.getSlots(); slot++) {
            ItemStack stack = baubles.getStackInSlot(slot);
            if (!(stack.getItem() instanceof ItemWirelessIO) || !ItemWirelessIO.isMaidToChest(stack)) continue;
            BlockPos pos = ItemWirelessIO.getBindingPos(stack);
            if (pos == null) continue;
            var stamp = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().getCompound(ITEM_TAG);
            if (!stamp.hasUUID("owner") || !stamp.hasUUID("instance") || !owner.getUUID().equals(stamp.getUUID("owner"))
                    || !level.dimension().location().toString().equals(stamp.getString("dimension"))
                    || stamp.getLong("pos") != pos.asLong()
                    || pos.distSqr(maid.blockPosition()) > RADIUS * RADIUS
                    || !level.mayInteract(owner, pos)) return null;
            var container = container(level, pos);
            if (container == null) return null;
            var data = container.getPersistentData();
            if (!data.hasUUID(INSTANCE_TAG) || !data.getUUID(INSTANCE_TAG).equals(stamp.getUUID("instance"))) return null;
            var grants = data.getCompound("huhutalk_agreement_grants");
            String ownerKey = owner.getUUID().toString();
            if (!stamp.hasUUID("grant") || !grants.hasUUID(ownerKey)
                    || !grants.getUUID(ownerKey).equals(stamp.getUUID("grant"))) return null;
            var candidate = new Binding(stamp.getString("dimension"), pos.asLong(), stamp.getUUID("instance"));
            if (result != null && !result.equals(candidate)) return null;
            result = candidate;
        }
        return result;
    }

    public static Reading read(ServerPlayer owner, EntityMaid maid, Binding binding, Item item) {
        if (binding == null || !Objects.equals(current(owner, maid), binding)
                || !(maid.level() instanceof ServerLevel level)) return null;
        var container = container(level, BlockPos.of(binding.position()));
        if (container == null || container.getLootTable() != null) return null;
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            var stack = container.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return new Reading(count, container.getContainerSize() * Math.min(item.getDefaultMaxStackSize(),
                container.getMaxStackSize()));
    }

    public record Reading(int count, int capacity) {}

    private static RandomizableContainerBlockEntity container(ServerLevel level, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return null;
        var blockEntity = chunk.getBlockEntity(pos);
        if (!(blockEntity instanceof RandomizableContainerBlockEntity candidate)
                || !(candidate instanceof LockState lock) || !lock.huhutalk$isUnlocked()) return null;
        var state = candidate.getBlockState();
        if (candidate instanceof BarrelBlockEntity && state.is(Blocks.BARREL)) return candidate;
        if (candidate instanceof ChestBlockEntity && (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST))
                && state.getValue(ChestBlock.TYPE) == ChestType.SINGLE && !ChestBlock.isChestBlockedAt(level, pos)) {
            return candidate;
        }
        return null;
    }
}
