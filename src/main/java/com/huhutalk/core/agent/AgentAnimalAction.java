package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/** Single-animal interaction. Navigation and action ownership stay with ReachInteract. */
final class AgentAnimalAction {
    private static final ResourceLocation BUCKET = ResourceLocation.withDefaultNamespace("bucket");
    private static final double OBSERVATION_RANGE = 12;
    private static final double MILK_REACH = 2;

    private AgentAnimalAction() {
    }

    static boolean isMilkGoal(AgentGoalProgress.Contract contract) {
        return contract.isVerified() && contract.requirements().size() == 1
                && "minecraft:milk_bucket".equals(contract.requirements().getFirst().itemId())
                && contract.requirements().getFirst().count() == 1;
    }

    static boolean hasBucket(EntityMaid maid) {
        var inventory = maid.getAvailableBackpackInv();
        return inventory != null && AgentResourceAction.findItemSlot(inventory, BUCKET) >= 0;
    }

    static Cow firstSeenCow(ServerLevel level, EntityMaid maid) {
        return level.getEntitiesOfClass(Cow.class, maid.getBoundingBox().inflate(OBSERVATION_RANGE),
                        cow -> visible(level, maid, cow)).stream()
                .min(Comparator.<Cow>comparingDouble(maid::distanceToSqr).thenComparingInt(Cow::getId))
                .orElse(null);
    }

    static Cow seenCow(ServerLevel level, EntityMaid maid, UUID id) {
        return id != null && level.getEntity(id) instanceof Cow cow && visible(level, maid, cow) ? cow : null;
    }

    private static boolean visible(ServerLevel level, EntityMaid maid, Cow cow) {
        var position = cow.blockPosition();
        return cow.getType() == EntityType.COW && cow.isAlive() && !cow.isBaby()
                && level.isInWorldBounds(position) && level.getWorldBorder().isWithinBounds(position)
                && level.hasChunkAt(position) && maid.isWithinRestriction(position)
                && maid.distanceToSqr(cow) <= OBSERVATION_RANGE * OBSERVATION_RANGE
                && maid.hasLineOfSight(cow);
    }

    static boolean inReach(EntityMaid maid, Cow cow) {
        return maid.distanceToSqr(cow) <= MILK_REACH * MILK_REACH;
    }

    static boolean standInReach(BlockPos stand, Vec3 cowPosition) {
        return Vec3.atBottomCenterOf(stand).distanceToSqr(cowPosition) <= MILK_REACH * MILK_REACH;
    }

    static AgentResourceAction.Outcome milk(EntityMaid maid, AgentGoal goal, Cow cow) {
        var inventory = maid.getAvailableBackpackInv();
        int slot = inventory == null ? -1 : AgentResourceAction.findItemSlot(inventory, BUCKET);
        if (slot < 0) {
            return AgentResourceAction.Outcome.fail("empty_bucket_required", goal.id());
        }
        ItemStack taken = inventory.extractItem(slot, 1, false);
        if (taken.isEmpty()) {
            return AgentResourceAction.Outcome.fail("empty_bucket_required", goal.id());
        }
        ItemStack remaining = ItemHandlerHelper.insertItemStacked(inventory, new ItemStack(Items.MILK_BUCKET), false);
        if (!remaining.isEmpty()) {
            inventory.insertItem(slot, taken, false);
            return AgentResourceAction.Outcome.fail("backpack_full", goal.id());
        }
        maid.swing(InteractionHand.MAIN_HAND);
        maid.playSound(SoundEvents.COW_MILK, 1, 1);
        return AgentResourceAction.Outcome.success("{\"ok\":true,\"status\":\"milked\",\"entity_uuid\":\""
                + cow.getUUID() + "\",\"empty_buckets_used\":1,\"milk_buckets_added\":1}");
    }
}
