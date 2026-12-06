package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.util.Map;
import java.util.List;
import java.util.TreeMap;

/** Uses a worker's own native fishing orbs and a reachable survival anvil. */
final class AgentFishingAnvil {
    private static final String EXPERIENCE = "huhutalk_fishing_experience";

    private AgentFishingAnvil() {}

    static Map<String, Integer> stored(ItemStack stack) {
        if (!stack.is(Items.ENCHANTED_BOOK)) return Map.of();
        var stored = stack.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
        var levels = new TreeMap<String, Integer>();
        for (var entry : stored.entrySet()) {
            var key = entry.getKey().unwrapKey().orElse(null);
            if (key == null) return Map.of();
            levels.put(key.location().toString(), entry.getIntValue());
        }
        return levels;
    }

    static boolean isMaterial(Map<String, Integer> levels, Map<String, Integer> wanted) {
        return !levels.isEmpty() && levels.entrySet().stream()
                .allMatch(entry -> entry.getValue() <= wanted.getOrDefault(entry.getKey(), 0));
    }

    static long units(int level) {
        return level <= 0 ? 0 : 1L << Math.min(level - 1, 60);
    }

    static long missingUnits(List<ItemStack> books, String enchantment, int target,
                             Map<String, Integer> wanted) {
        long missing = units(target);
        for (var book : books) {
            var levels = stored(book);
            if (!isMaterial(levels, wanted)) continue;
            long contribution = units(levels.getOrDefault(enchantment, 0));
            if (contribution >= (missing - 1) / book.getCount() + 1) return 0;
            missing -= contribution * book.getCount();
        }
        return missing;
    }

    static boolean receiveOrb(EntityMaid maid, String order, ExperienceOrb orb) {
        return maid.distanceToSqr(orb) <= 1 && receiveTradeOrb(maid, order, orb);
    }

    static boolean receiveTradeOrb(EntityMaid maid, String order, ExperienceOrb orb) {
        if (!(maid.level() instanceof net.minecraft.server.level.ServerLevel level)
                || orb.level() != level || !orb.isAlive()) return false;
        var worker = AgentToolUse.proxy(level, maid);
        loadExperience(maid, order, worker);
        int previous = worker.totalExperience;
        orb.playerTouch(worker);
        if (!orb.isRemoved() || worker.totalExperience <= previous) return false;
        saveExperience(maid, order, worker);
        return true;
    }

    private static void loadExperience(EntityMaid maid, String order, FakePlayer worker) {
        var data = maid.getPersistentData().getCompound(EXPERIENCE);
        if (!order.equals(data.getString("order"))) return;
        worker.experienceLevel = data.getInt("level");
        worker.experienceProgress = data.getFloat("progress");
        worker.totalExperience = data.getInt("total");
    }

    private static void saveExperience(EntityMaid maid, String order, FakePlayer worker) {
        var data = new CompoundTag();
        data.putString("order", order);
        data.putInt("level", worker.experienceLevel);
        data.putFloat("progress", worker.experienceProgress);
        data.putInt("total", worker.totalExperience);
        maid.getPersistentData().put(EXPERIENCE, data);
    }

    private record Merge(int left, int right, int cost, int levelsGained, ItemStack result) {}

    static void combine(BackgroundContext ctx, Map<String, Integer> wanted) {
        var maid = ctx.maid();
        var inventory = maid.getAvailableBackpackInv();
        var anvil = reachableAnvil(ctx);
        if (inventory == null || anvil == null) return;
        String order = ctx.goal().teamOrderPrefix();
        var worker = AgentToolUse.proxy(ctx.level(), maid);
        loadExperience(maid, order, worker);
        if (worker.experienceLevel <= 0 || worker.hasInfiniteMaterials()) return;

        var access = ContainerLevelAccess.create(ctx.level(), anvil);
        while (ctx.level().getBlockState(anvil).is(BlockTags.ANVIL)) {
            var menu = new AnvilMenu(0, worker.getInventory(), access);
            var resultSlot = menu.getSlot(menu.getResultSlot());
            var materials = AgentExactBookCargo.materialSlots(maid, ctx.goal().id());
            Merge best = null;
            for (int left = 0; left < inventory.getSlots(); left++) {
                var base = inventory.getStackInSlot(left);
                var baseLevels = stored(base);
                if (base.getCount() != 1 || !isMaterial(baseLevels, wanted) || baseLevels.equals(wanted)
                        || !materials.containsKey(left)) continue;
                for (int right = 0; right < inventory.getSlots(); right++) {
                    if (left == right) continue;
                    var addition = inventory.getStackInSlot(right);
                    var additionLevels = stored(addition);
                    if (addition.getCount() != 1 || !isMaterial(additionLevels, wanted)
                            || additionLevels.equals(wanted)
                            || !materials.containsKey(right)) continue;
                    menu.getSlot(0).set(ItemStack.EMPTY);
                    menu.getSlot(1).set(addition.copy());
                    menu.getSlot(0).set(base.copy());
                    var output = resultSlot.getItem();
                    var levels = stored(output);
                    if (output.getCount() != 1 || !isMaterial(levels, wanted) || levels.equals(baseLevels)
                            || levels.equals(additionLevels) || !resultSlot.mayPickup(worker)
                            || menu.getCost() >= 40 || !inventory.isItemValid(left, output)) continue;
                    int upgrades = levels.entrySet().stream().mapToInt(entry -> Math.max(0, entry.getValue()
                            - Math.max(baseLevels.getOrDefault(entry.getKey(), entry.getValue()),
                            additionLevels.getOrDefault(entry.getKey(), entry.getValue())))).sum();
                    // Promote equal-level books before raising prior-work costs by joining unrelated enchantments.
                    if (upgrades == 0 && levels.entrySet().stream()
                            .anyMatch(entry -> !entry.getValue().equals(wanted.get(entry.getKey())))) continue;
                    var candidate = new Merge(left, right, menu.getCost(), upgrades, output.copy());
                    if (levels.equals(wanted) || best == null || !stored(best.result()).equals(wanted)
                            && (candidate.levelsGained() > best.levelsGained()
                            || candidate.levelsGained() == best.levelsGained() && candidate.cost() < best.cost())) {
                        best = candidate;
                    }
                }
            }
            if (best == null || !AgentFishingSite.permitted(ctx, anvil)) return;
            var left = inventory.getStackInSlot(best.left()).copy();
            var right = inventory.getStackInSlot(best.right()).copy();
            menu.getSlot(0).set(ItemStack.EMPTY);
            menu.getSlot(1).set(right.copy());
            menu.getSlot(0).set(left.copy());
            if (!menu.stillValid(worker) || !ItemStack.matches(resultSlot.getItem(), best.result())
                    || menu.getCost() != best.cost()) return;
            int before = worker.experienceLevel;
            int booksBefore = AgentGoalDelivery.count(maid, AgentBookOrder.ITEM);
            var result = resultSlot.safeTake(1, 1, worker);
            if (result.isEmpty()) return;
            inventory.setStackInSlot(best.left(), result);
            inventory.setStackInSlot(best.right(), menu.getSlot(1).getItem());
            AgentExactBookCargo.debited(maid, ctx.goal().id(), left);
            AgentExactBookCargo.debited(maid, ctx.goal().id(), right);
            AgentExactBookCargo.received(maid, ctx.goal().id(), result);
            if (stored(result).equals(wanted)) AgentGoalSavedData.get(ctx.level().getServer()).redeemFishingPity(order);
            saveExperience(maid, order, worker);

            var receipt = new JsonObject();
            receipt.addProperty("anvil", anvil.toShortString());
            receipt.addProperty("left", left.save(ctx.level().registryAccess()).toString());
            receipt.addProperty("right", right.save(ctx.level().registryAccess()).toString());
            receipt.addProperty("result", result.save(ctx.level().registryAccess()).toString());
            receipt.addProperty("levels_before", before);
            receipt.addProperty("levels_after", worker.experienceLevel);
            receipt.addProperty("level_cost", best.cost());
            receipt.addProperty("books_before", booksBefore);
            receipt.addProperty("books_after", AgentGoalDelivery.count(maid, AgentBookOrder.ITEM));
            receipt.addProperty("exact", stored(result).equals(wanted));
            AgentNativeFishing.audit(maid, ctx.goal().id(), "fishing_anvil", receipt.toString());
            if (stored(result).equals(wanted)) return;
        }
    }

    static BlockPos reachableAnvil(BackgroundContext ctx) {
        var maid = ctx.maid();
        var center = maid.blockPosition();
        for (var position : BlockPos.withinManhattan(center, 3, 2, 3)) {
            if (maid.distanceToSqr(Vec3.atCenterOf(position)) > 9
                    || !ctx.level().getBlockState(position).is(BlockTags.ANVIL)
                    || !AgentFishingSite.permitted(ctx, position)) continue;
            var hit = ctx.level().clip(new ClipContext(maid.getEyePosition(), Vec3.atCenterOf(position),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, maid));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(position)) {
                return position.immutable();
            }
        }
        return null;
    }
}
