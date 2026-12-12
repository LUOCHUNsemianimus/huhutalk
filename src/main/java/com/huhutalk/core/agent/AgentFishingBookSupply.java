package com.huhutalk.core.agent;

import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.trading.MerchantOffer;

import java.util.Comparator;
import java.util.Map;

final class AgentFishingBookSupply {
    private static final String ANVIL = "minecraft:anvil";
    private static final String IRON_BLOCK = "minecraft:iron_block";
    private static final String IRON_INGOT = "minecraft:iron_ingot";

    private AgentFishingBookSupply() {}

    /** Returns true when the worker needs to stay ashore for a material or is ready to deliver. */
    static boolean advance(BackgroundContext ctx, Map<String, Integer> wanted) {
        var server = ctx.level().getServer();
        var maid = ctx.maid();
        var worker = maid.getUUID();
        var goal = ctx.goal().id();
        var inventory = maid.getAvailableBackpackInv();
        if (inventory == null) return true;
        var data = AgentGoalSavedData.get(server);
        if (!data.permitsFishingStock(ctx.goal().teamOrderPrefix(), worker)) return true;
        AgentFishingAnvil.combine(ctx, wanted);
        if (AgentGoalService.teamReturnReady(ctx.goal(), maid)) return true;
        if (AgentExactBookCargo.committed(maid, goal).stream().anyMatch(book -> AgentFishingAnvil.stored(book).equals(wanted))) {
            return true;
        }
        if (data.hasLegacyFishingRedemption(ctx.goal().teamOrderPrefix())) {
            GroupTeamDelegation.recordBookSupplyWait(server, goal, worker, "legacy_fishing_redemption_unattributed");
            return true;
        }
        if (!AgentFishingBookLoot.knownBookPath(server)) return false;
        var pool = AgentFishingBookLoot.selectionPool(ctx.level().registryAccess());
        for (var entry : wanted.entrySet()) {
            String enchantment = entry.getKey();
            int target = entry.getValue();
            if (pool.stream().anyMatch(row -> row.stream().anyMatch(level ->
                    level.getKey().equals(enchantment) && level.getValue() <= target))) continue;
            long missing = AgentFishingAnvil.missingUnits(
                    AgentExactBookCargo.committed(maid, goal), enchantment, target, wanted);
            if (missing <= 0) continue;
            for (int level = target; level > 0; level--) {
                var material = new AgentBookOrder.Material(enchantment, level, wanted);
                long units = AgentFishingAnvil.units(level);
                long needed = (missing - 1) / units + 1;
                if (needed > 64) continue;
                int count = AgentGoalService.teamMaterialCount(server, worker, goal, AgentBookOrder.ITEM, material);
                if (!GroupTeamDelegation.reserveStockedBookMaterial(server, goal, worker, material,
                        Math.min(64, count + (int) needed))) continue;
                var donor = GroupTeamDelegation.materialDonor(server, goal, worker);
                if (donor != null) approach(ctx, donor);
                return true;
            }
            purchaseOrWait(ctx, enchantment, target, wanted);
            return true;
        }
        if (!needsAnvil(ctx, wanted)) return false;
        obtainAnvil(ctx);
        return true;
    }

    static boolean needsAnvil(BackgroundContext ctx, Map<String, Integer> wanted) {
        var books = AgentExactBookCargo.materials(ctx.maid(), ctx.goal().id());
        return !books.isEmpty() && AgentFishingAnvil.reachableAnvil(ctx) == null
                && wanted.entrySet().stream().allMatch(entry ->
                        AgentFishingAnvil.missingUnits(books, entry.getKey(), entry.getValue(), wanted) == 0);
    }

    static boolean anvilMaterial(BackgroundContext ctx, String item) {
        if (!IRON_BLOCK.equals(item) && !IRON_INGOT.equals(item) || !AgentNativeFishing.applies(ctx.goal())) return false;
        var wanted = ctx.goal().contract().requirements().get(0).storedEnchantments();
        return !wanted.isEmpty() && needsAnvil(ctx, wanted);
    }

    private static void obtainAnvil(BackgroundContext ctx) {
        var maid = ctx.maid();
        for (var position : BlockPos.withinManhattan(maid.blockPosition(), 12, 2, 12)) {
            if (ctx.level().getBlockState(position).is(BlockTags.ANVIL) && AgentFishingSite.permitted(ctx, position)
                    && approach(ctx, position)) return;
        }
        if (AgentGoalDelivery.count(maid, ANVIL) == 0) {
            var table = AgentCraftAction.nearbyCraftingTable(ctx.level(), maid, pos -> AgentFishingSite.permitted(ctx, pos));
            if (table != null) {
                for (int attempt = 0; attempt < 3 && AgentGoalDelivery.count(maid, IRON_BLOCK) < 3
                        && AgentGoalDelivery.count(maid, IRON_INGOT) >= 13; attempt++) {
                    var block = AgentCraftAction.craftAt(ctx.level(), maid, ctx.goal(), IRON_BLOCK, table);
                    if (!block.ok()) break;
                }
                var craft = AgentCraftAction.craftAt(ctx.level(), maid, ctx.goal(), ANVIL, table);
                if (craft.ok()) AgentNativeFishing.audit(maid, ctx.goal().id(), "fishing_anvil_crafted", craft.json());
                if (!craft.ok() && (reserveAnvilMaterial(ctx, IRON_BLOCK, 3)
                        || reserveAnvilMaterial(ctx, IRON_INGOT,
                                4 + 9 * Math.max(0, 3 - AgentGoalDelivery.count(maid, IRON_BLOCK))))) return;
            }
        }
        if (AgentGoalDelivery.count(maid, ANVIL) > 0) {
            for (var position : BlockPos.withinManhattan(maid.blockPosition(), 2, 0, 2)) {
                if (!ctx.level().getBlockState(position).isAir() || !AgentFishingSite.safeShore(ctx, position)) continue;
                var placed = AgentCraftAction.placeBasic(ctx.level(), maid, ctx.goal(), ANVIL, position);
                if (placed.ok()) {
                    AgentNativeFishing.audit(maid, ctx.goal().id(), "fishing_anvil_placed", placed.json());
                    return;
                }
            }
        }
        if (GroupTeamDelegation.recordBookSupplyWait(ctx.level().getServer(), ctx.goal().id(), maid.getUUID(), ANVIL)) {
            ctx.owner().sendSystemMessage(Component.translatable("huhutalk.agent.book.missing_anvil"));
        }
    }

    private static boolean reserveAnvilMaterial(BackgroundContext ctx, String item, int quantity) {
        var server = ctx.level().getServer();
        var goal = ctx.goal().id();
        var worker = ctx.maid().getUUID();
        if (!GroupTeamDelegation.reserveStockedMaterial(server, goal, worker, item, quantity)) return false;
        var donor = GroupTeamDelegation.materialDonor(server, goal, worker);
        if (donor != null) approach(ctx, donor);
        return true;
    }

    private record Purchase(Villager villager, int index, MerchantOffer offer, AgentBookOrder.Material material) {}

    private static void purchaseOrWait(BackgroundContext ctx, String enchantment, int target,
                                       Map<String, Integer> wanted) {
        var maid = ctx.maid();
        var villagers = ctx.level().getEntitiesOfClass(Villager.class, maid.getBoundingBox().inflate(24, 5, 24),
                villager -> AgentFishingTrade.available(ctx, villager));
        villagers.sort(Comparator.comparingDouble(maid::distanceToSqr));
        Purchase unavailablePayment = null;
        for (int level = target; level > 0; level--) {
            var material = new AgentBookOrder.Material(enchantment, level, wanted);
            for (var villager : villagers) {
                var offers = villager.getOffers();
                for (int index = 0; index < offers.size(); index++) {
                    var offer = offers.get(index);
                    if (offer.isOutOfStock() || !material.matches(offer.getResult())) continue;
                    var purchase = new Purchase(villager, index, offer, material);
                    if (!AgentFishingTrade.canPay(ctx, offer)) {
                        if (unavailablePayment == null) unavailablePayment = purchase;
                        continue;
                    }
                    if (maid.distanceToSqr(villager) > 9 ? approach(ctx, villager)
                            : AgentFishingTrade.buy(ctx, villager, purchase.index(), offer, purchase.material())) return;
                }
            }
        }
        var registry = ctx.level().registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        var holder = registry.getHolder(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ENCHANTMENT,
                new ResourceLocation(enchantment))).orElseThrow();
        var name = holder.value().getFullname(target);
        String reason = unavailablePayment == null ? "no_reachable_offer" : "payment_missing";
        var server = ctx.level().getServer();
        if (!GroupTeamDelegation.recordBookSupplyWait(server, ctx.goal().id(), maid.getUUID(),
                enchantment + " " + target + " " + reason)) return;
        if (unavailablePayment == null) {
            ctx.owner().sendSystemMessage(Component.translatable("huhutalk.agent.book.missing_trade", name));
        } else {
            var offer = unavailablePayment.offer();
            var price = offer.getCostA();
            var second = offer.getCostB();
            var priceText = Component.literal(Integer.toString(price.getCount())).append(" ").append(price.getHoverName());
            if (!second.isEmpty()) priceText.append(" + ").append(Integer.toString(second.getCount()))
                    .append(" ").append(second.getHoverName());
            ctx.owner().sendSystemMessage(Component.translatable("huhutalk.agent.book.missing_payment", name, priceText));
        }
    }

    private static boolean approach(BackgroundContext ctx, Entity target) {
        var maid = ctx.maid();
        if (maid.distanceToSqr(target) <= 9 && maid.hasLineOfSight(target)) return false;
        return approach(ctx, target.blockPosition());
    }

    private static boolean approach(BackgroundContext ctx, BlockPos targetPos) {
        var maid = ctx.maid();
        for (var stand : BlockPos.withinManhattan(targetPos, 2, 1, 2)) {
            if (stand.equals(targetPos) || stand.equals(maid.blockPosition())
                    || !AgentFishingSite.safeShore(ctx, stand)
                    || !AgentGroupMining.rendezvousStand(maid, stand)
                    || AgentGroupMining.rendezvousPath(maid, stand) == null) continue;
            var route = AgentGoalService.navigateTeamSurfaceSegment(ctx, stand.immutable(), false);
            if (route.ok() || "external_navigation".equals(route.reason())) return true;
        }
        return false;
    }
}
