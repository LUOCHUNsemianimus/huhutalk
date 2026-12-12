package com.huhutalk.core.agent;

import com.google.gson.JsonObject;
import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.ItemHandlerHelper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Pays for an existing offer using the worker's backpack and the native result slot. */
final class AgentFishingTrade {
    private AgentFishingTrade() {}

    static boolean available(BackgroundContext ctx, Villager villager) {
        return villager.isAlive() && !villager.isBaby() && !villager.isSleeping() && !villager.isTrading()
                && AgentFishingSite.permitted(ctx, villager.blockPosition()) && ctx.maid().hasLineOfSight(villager);
    }

    static boolean canPay(BackgroundContext ctx, MerchantOffer offer) {
        var bag = ctx.maid().getAvailableBackpackInv();
        return bag != null && payment(bag, offer) != null;
    }

    private record Payment(ItemStack first, ItemStack second, Map<Integer, Integer> slots) {}

    private static Payment payment(IItemHandlerModifiable bag, MerchantOffer offer) {
        var slots = new LinkedHashMap<Integer, Integer>();
        var firstPrice = offer.getCostA();
        var secondPrice = offer.getCostB();
        var first = cost(bag, item -> offer.satisfiedBy(item.copyWithCount(firstPrice.getCount()), secondPrice),
                firstPrice.getCount(), slots);
        if (first.isEmpty()) return null;
        var second = secondPrice.isEmpty() ? ItemStack.EMPTY
                : cost(bag, item -> offer.satisfiedBy(first, item.copyWithCount(secondPrice.getCount())),
                        secondPrice.getCount(), slots);
        return !secondPrice.isEmpty() && second.isEmpty() ? null : new Payment(first, second, slots);
    }

    private static ItemStack cost(IItemHandlerModifiable bag, Predicate<ItemStack> price, int quantity,
                                  Map<Integer, Integer> slots) {
        for (int first = 0; first < bag.getSlots(); first++) {
            var prototype = bag.getStackInSlot(first);
            if (prototype.isEmpty() || !price.test(prototype)) continue;
            int missing = quantity;
            var added = new LinkedHashMap<Integer, Integer>();
            for (int slot = first; slot < bag.getSlots() && missing > 0; slot++) {
                if (!ItemStack.isSameItemSameTags(prototype, bag.getStackInSlot(slot))) continue;
                int reserved = slots.getOrDefault(slot, 0);
                int extracted = bag.extractItem(slot, missing + reserved, true).getCount();
                int count = Math.max(0, extracted - reserved);
                if (count > 0) added.put(slot, count);
                missing -= count;
            }
            if (missing != 0) continue;
            added.forEach((slot, count) -> slots.merge(slot, count, Integer::sum));
            return prototype.copyWithCount(quantity);
        }
        return ItemStack.EMPTY;
    }

    static boolean buy(BackgroundContext ctx, Villager villager, int index, MerchantOffer offer,
                       AgentBookOrder.Material material) {
        var maid = ctx.maid();
        var level = ctx.level();
        var bag = maid.getAvailableBackpackInv();
        var proxy = AgentToolUse.proxy(level, maid);
        if (bag == null || !available(ctx, villager) || maid.distanceToSqr(villager) > 9
                || !AgentToolUse.proxyPermitted(level, proxy, ctx.goal(), villager.blockPosition())
                || MinecraftForge.EVENT_BUS.post(new PlayerInteractEvent.EntityInteract(proxy, InteractionHand.MAIN_HAND,
                        villager))
                || !AgentToolUse.bound(level, maid, ctx.goal()) || !available(ctx, villager)) return false;
        var offers = villager.getOffers();
        if (index < 0 || index >= offers.size() || offers.get(index) != offer || offer.isOutOfStock()
                || !material.matches(offer.getResult()) || offer.getResult().getCount() != 1) return false;
        var payment = payment(bag, offer);
        if (payment == null || offers.getRecipeFor(payment.first(), payment.second(), index) != offer
                || !ItemHandlerHelper.insertItemStacked(bag, offer.getResult().copy(), true).isEmpty()) return false;

        int usesBefore = offer.getUses();
        int xpBefore = villager.getVillagerXp();
        int stockBefore = AgentGoalDelivery.count(bag, material::matches);
        int firstBefore = AgentGoalDelivery.count(bag, stack -> ItemStack.isSameItemSameTags(stack, payment.first()));
        int secondBefore = AgentGoalDelivery.count(bag, stack -> ItemStack.isSameItemSameTags(stack, payment.second()));
        var originals = new LinkedHashMap<Integer, ItemStack>();
        var orbs = new ArrayList<ExperienceOrb>();
        Consumer<EntityJoinLevelEvent> capture = event -> {
            if (!event.isCanceled() && event.getLevel() == level && event.getEntity() instanceof ExperienceOrb orb
                    && orb.distanceToSqr(villager.getX(), villager.getY() + 0.5, villager.getZ()) < 0.001) orbs.add(orb);
        };
        var menu = new MerchantMenu(0, proxy.getInventory(), villager);
        boolean paid = false;
        villager.setTradingPlayer(proxy);
        try {
            menu.setSelectionHint(index);
            menu.getSlot(0).set(payment.first().copy());
            menu.getSlot(1).set(payment.second().copy());
            var output = menu.getSlot(2);
            if (!menu.stillValid(proxy) || !ItemStack.matches(output.getItem(), offer.getResult())) return false;
            AgentExactBookCargo.capture(maid, ctx.goal().id());
            for (var entry : payment.slots().entrySet()) {
                var before = bag.getStackInSlot(entry.getKey()).copy();
                originals.put(entry.getKey(), before);
                var removed = bag.extractItem(entry.getKey(), entry.getValue(), false);
                if (!ItemStack.matches(removed, before.copyWithCount(entry.getValue()))) return false;
            }
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityJoinLevelEvent.class, capture);
            ItemStack bought;
            try {
                bought = output.safeTake(1, 1, proxy);
                paid = offer.getUses() > usesBefore;
            } finally {
                MinecraftForge.EVENT_BUS.unregister(capture);
            }
            if (!paid || bought.isEmpty()) return false;
            int count = bought.getCount();
            var leftover = ItemHandlerHelper.insertItemStacked(bag, bought, false);
            if (!leftover.isEmpty()) maid.spawnAtLocation(leftover);
            int inserted = count - leftover.getCount();
            if (inserted > 0) {
                AgentExactBookCargo.received(maid, ctx.goal().id(), offer.getResult().copyWithCount(inserted));
                AgentGoalSavedData.get(level.getServer()).holdFishingStock(ctx.goal().teamOrderPrefix(), maid.getUUID());
            }
        } finally {
            if (!paid) originals.forEach(bag::setStackInSlot);
            menu.getSlot(0).set(ItemStack.EMPTY);
            menu.getSlot(1).set(ItemStack.EMPTY);
            menu.removed(proxy);
        }

        int workerXp = 0;
        for (var orb : orbs) {
            if (level.getEntity(orb.getUUID()) == orb
                    && AgentFishingAnvil.receiveTradeOrb(maid, ctx.goal().teamOrderPrefix(), orb)) workerXp += orb.getValue();
        }
        var receipt = new JsonObject();
        receipt.addProperty("villager", villager.getUUID().toString());
        receipt.addProperty("offer", index);
        receipt.addProperty("item", offer.getResult().save(new CompoundTag()).toString());
        receipt.addProperty("payment_a", payment.first().save(new CompoundTag()).toString());
        receipt.addProperty("payment_b", (payment.second().isEmpty() ? new CompoundTag() : payment.second().save(new CompoundTag())).toString());
        receipt.addProperty("payment_a_before", firstBefore);
        receipt.addProperty("payment_a_after",
                AgentGoalDelivery.count(bag, stack -> ItemStack.isSameItemSameTags(stack, payment.first())));
        receipt.addProperty("payment_b_before", secondBefore);
        receipt.addProperty("payment_b_after",
                AgentGoalDelivery.count(bag, stack -> ItemStack.isSameItemSameTags(stack, payment.second())));
        receipt.addProperty("uses_before", usesBefore);
        receipt.addProperty("uses_after", offer.getUses());
        receipt.addProperty("remaining_uses", offer.getMaxUses() - offer.getUses());
        receipt.addProperty("villager_xp_gain", villager.getVillagerXp() - xpBefore);
        receipt.addProperty("worker_xp_gain", workerXp);
        receipt.addProperty("backpack_before", stockBefore);
        receipt.addProperty("backpack_after", AgentGoalDelivery.count(bag, material::matches));
        AgentNativeFishing.audit(maid, ctx.goal().id(), "fishing_trade", receipt.toString());
        return true;
    }
}
