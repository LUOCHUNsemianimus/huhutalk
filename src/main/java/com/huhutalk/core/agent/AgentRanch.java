package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;
import net.neoforged.neoforge.common.CommonHooks;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** Native work receipts and the permission-scoped destinations used by group workers. */
public final class AgentRanch {
    public static final String FEED_PROOF = "huhutalk_ranch_feed";
    private static final long FEED_LOVE_TICKS = 600;

    private AgentRanch() {}

    public record Lead(BlockPos position, ResourceLocation species, long tick) {}

    public static int feedStock(EntityMaid maid, Item item) {
        var inventory = maid.getAvailableInv(false);
        int count = 0;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    public static void fed(ServerLevel level, EntityMaid maid, Animal animal, Item food, int consumed) {
        UUID owner = maid.getOwnerUUID();
        if (owner == null || !maid.isTame() || maid.level() != level || animal.level() != level
                || consumed <= 0 || !animal.isAlive() || !animal.isInLove()) return;
        var id = UUID.randomUUID();
        AgentRanchWork.get(level).record(new AgentRanchWork.Fact(id, owner, maid.getUUID(),
                level.dimension().location(), animal.blockPosition(), level.getGameTime(), AgentRanchWork.Kind.FEED,
                BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()), AgentAnimalAction.products(level, animal),
                List.of(animal.getUUID()), BuiltInRegistries.ITEM.getKey(food) + " consumed=" + consumed));
        animal.getPersistentData().putUUID(FEED_PROOF, id);
    }

    public record Parents(UUID owner, UUID worker, UUID first, UUID second, UUID firstFeed, UUID secondFeed) {}

    public static Parents parents(ServerLevel level, Animal first, Animal second) {
        if (!first.getPersistentData().hasUUID(FEED_PROOF) || !second.getPersistentData().hasUUID(FEED_PROOF)) return null;
        var data = AgentRanchWork.get(level);
        var a = feedingProof(data, level, first);
        var b = feedingProof(data, level, second);
        if (a == null || b == null || !a.owner().equals(b.owner()) || !a.worker().equals(b.worker())) return null;
        return new Parents(a.owner(), a.worker(), first.getUUID(), second.getUUID(), a.id(), b.id());
    }

    private static AgentRanchWork.Fact feedingProof(AgentRanchWork data, ServerLevel level, Animal animal) {
        var marker = animal.getPersistentData();
        if (!animal.isInLove() || animal.level() != level || !marker.hasUUID(FEED_PROOF)) return null;
        var fact = data.lookup(marker.getUUID(FEED_PROOF));
        if (fact == null || fact.kind() != AgentRanchWork.Kind.FEED
                || !fact.entities().equals(List.of(animal.getUUID()))
                || !fact.dimension().equals(level.dimension().location())
                || level.getGameTime() - fact.tick() > FEED_LOVE_TICKS) return null;
        return fact;
    }

    public static void bred(ServerLevel level, Parents parents, Entity entity) {
        if (parents == null || !(entity instanceof Animal child) || !child.isBaby() || !child.isAlive()
                || child.level() != level || level.getEntity(child.getUUID()) != child) return;
        AgentRanchWork.get(level).record(new AgentRanchWork.Fact(UUID.randomUUID(), parents.owner(), parents.worker(),
                level.dimension().location(), child.blockPosition(), level.getGameTime(), AgentRanchWork.Kind.BREED,
                BuiltInRegistries.ENTITY_TYPE.getKey(child.getType()), AgentAnimalAction.products(level, child),
                List.of(parents.first(), parents.second(), child.getUUID()),
                "parent_feed=" + parents.firstFeed() + "," + parents.secondFeed()));
    }

    public static Lead nearest(ServerPlayer owner, Entity worker, String product) {
        return nearest(owner, worker, product, lead -> true);
    }

    public static Lead nearestFeeding(ServerPlayer owner, Entity worker, String product) {
        return nearest(owner, worker, product, lead -> true, true);
    }

    static Lead nearest(ServerPlayer owner, Entity worker, String product, Predicate<Lead> usable) {
        return nearest(owner, worker, product, usable, false);
    }

    private static Lead nearest(ServerPlayer owner, Entity worker, String product, Predicate<Lead> usable, boolean feedingOnly) {
        if (!(worker instanceof EntityMaid maid) || !maid.isOwnedBy(owner) || !maid.isAlive()
                || owner.level() != worker.level() || owner.isSpectator()) return null;
        var level = owner.serverLevel();
        return AgentRanchWork.get(level).known(owner.getUUID(), worker.getUUID(), level.dimension().location(), product)
                .stream().filter(fact -> (!feedingOnly || fact.kind() == AgentRanchWork.Kind.FEED)
                        && permitted(level, owner, maid, fact.position()))
                .map(fact -> new Lead(fact.position(), fact.species(), fact.tick()))
                .filter(usable)
                .min(Comparator.<Lead>comparingDouble(lead -> lead.position().distSqr(worker.blockPosition()))
                        .thenComparing(Comparator.comparingLong(Lead::tick).reversed())).orElse(null);
    }

    static void established(AgentGoalService.BackgroundContext ctx, Lead lead, String product,
                            AgentRanchCensus.Result census) {
        AgentRanchWork.get(ctx.level()).record(new AgentRanchWork.Fact(UUID.randomUUID(), ctx.owner().getUUID(),
                ctx.maid().getUUID(), ctx.level().dimension().location(), lead.position(), ctx.now(),
                AgentRanchWork.Kind.FIELD, lead.species(), java.util.Set.of(product),
                reserve(ctx.level(), lead, census), "closed_visible"));
    }

    static boolean permitted(ServerLevel level, ServerPlayer owner, EntityMaid worker, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos)
                && worker.isWithinRestriction(pos) && level.mayInteract(owner, pos);
    }

    static AgentRanchCensus.Result census(AgentGoalService.BackgroundContext ctx, Lead lead, String product) {
        var result = AgentRanchCensus.observe(ctx.level(), ctx.owner(), ctx.maid(), lead.position(), lead.species(),
                ctx.maid()::isWithinRestriction);
        if (result.complete()) reserve(ctx.level(), lead, result);
        var ids = result.seen().stream().map(Animal::getUUID).sorted().toList();
        AgentRanchWork.get(ctx.level()).record(new AgentRanchWork.Fact(UUID.randomUUID(), ctx.owner().getUUID(),
                ctx.maid().getUUID(), ctx.level().dimension().location(), lead.position(), ctx.level().getGameTime(),
                AgentRanchWork.Kind.CENSUS, lead.species(), java.util.Set.of(product), ids,
                (result.complete() ? "complete count=" + ids.size() : "partial count=unknown") + " " + result.reason()
                        + " observer=" + ctx.maid().blockPosition().asLong()));
        return result;
    }

    enum Production { STOCK, HUNT, BREED, UNAVAILABLE }

    record Timing(int stock, int deficit, int huntable, long huntTicks, long breedTicks,
                  long deliveryTicks, long remainingTicks) {
        Production choose() {
            if (deficit <= 0) return Production.STOCK;
            long workBudget = Math.max(0, remainingTicks - deliveryTicks);
            if (huntable >= deficit && huntTicks <= workBudget && huntTicks <= breedTicks) return Production.HUNT;
            if (breedTicks <= workBudget) return Production.BREED;
            return huntable > 0 && huntTicks <= workBudget ? Production.HUNT : Production.UNAVAILABLE;
        }
    }

    static boolean breedingAdult(Animal animal) {
        return animal.isAlive() && !animal.isBaby() && !animal.isLeashed() && !animal.hasCustomName()
                && (!(animal instanceof OwnableEntity owned) || owned.getOwnerUUID() == null);
    }

    static List<UUID> reserve(ServerLevel level, Lead lead, AgentRanchCensus.Result census) {
        if (!level.getServer().isSameThread() || !census.complete()) return List.of();
        var adults = census.seen().stream().filter(AgentRanch::breedingAdult)
                .map(Animal::getUUID).sorted().toList();
        return AgentRanchWork.get(level).reserveParents(level.dimension().location(), lead.species(),
                lead.position(), census.interior(), adults);
    }

    static boolean permitsStrike(ServerLevel level, ServerPlayer owner, EntityMaid maid, Animal target) {
        if (!level.getServer().isSameThread() || owner == null) return false;
        var species = BuiltInRegistries.ENTITY_TYPE.getKey(target.getType());
        var work = AgentRanchWork.get(level);
        for (var anchor : work.penAnchors(level.dimension().location(), species, target.blockPosition())) {
            var census = AgentRanchCensus.observe(level, owner, maid, anchor, species, maid::isWithinRestriction);
            if (target.isInLove() || !census.complete()
                    || reserve(level, new Lead(anchor, species, level.getGameTime()), census).size() < 2) return false;
        }
        return !work.protectedParent(target.getUUID())
                && !work.constructionParent(target.getUUID(), level.getGameTime());
    }

    static int foodSlot(EntityMaid maid, Animal animal) {
        var bag = maid.getAvailableBackpackInv();
        for (int slot = 0; bag != null && slot < bag.getSlots(); slot++) {
            var stack = bag.extractItem(slot, 1, true);
            if (!stack.isEmpty() && animal.isFood(stack)) return slot;
        }
        return -1;
    }

    static boolean hasPairFood(EntityMaid maid, List<Animal> animals) {
        var bag = maid.getAvailableBackpackInv();
        var held = maid.getMainHandItem();
        int servings = animals.size() == 2 && animals.stream().allMatch(animal -> animal.isFood(held))
                ? held.getCount() : 0;
        if (servings >= 2) return true;
        for (int slot = 0; bag != null && slot < bag.getSlots(); slot++) {
            var stack = bag.extractItem(slot, 2, true);
            if (!stack.isEmpty() && animals.stream().filter(animal -> animal.isFood(stack)).limit(2).count() == 2) {
                servings += stack.getCount();
                if (servings >= 2) return true;
            }
        }
        return false;
    }

    static AgentResourceAction.Outcome feed(AgentGoalService.BackgroundContext ctx, Lead lead, Animal animal) {
        var level = ctx.level();
        var maid = ctx.maid();
        var goal = ctx.goal();
        var proxy = AgentToolUse.proxy(level, maid);
        var hand = InteractionHand.MAIN_HAND;
        int slot = foodSlot(maid, animal);
        var held = maid.getMainHandItem();
        var bag = maid.getAvailableBackpackInv();
        if (bag == null || (slot < 0 && !animal.isFood(held)) || !feedAllowed(ctx, lead, animal)
                || !AgentToolUse.proxyPermitted(level, proxy, goal, animal.blockPosition())) {
            return AgentResourceAction.Outcome.fail("ranch_feed_precondition", goal.id());
        }
        var food = slot < 0 ? held.copyWithCount(1) : bag.extractItem(slot, 1, true);
        proxy.setItemInHand(hand, food.copy());
        try {
            if (CommonHooks.onInteractEntity(proxy, animal, hand) != null || !feedAllowed(ctx, lead, animal)
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, animal.blockPosition())
                    || !ItemStack.matches(food, proxy.getItemInHand(hand))
                    || (slot < 0 ? maid.getMainHandItem() != held || held.isEmpty()
                            || !ItemStack.matches(food, held.copyWithCount(1))
                            : !ItemStack.matches(food, bag.extractItem(slot, 1, true)))) {
                return AgentResourceAction.Outcome.fail("ranch_feed_precondition_changed", goal.id());
            }
            var charged = slot < 0 ? held.split(1) : bag.extractItem(slot, 1, false);
            try {
                animal.interact(proxy, hand);
            } finally {
                if (!proxy.getItemInHand(hand).isEmpty()) {
                    if (slot < 0 && maid.getMainHandItem() == held) {
                        held.grow(charged.getCount());
                    } else {
                        var remainder = slot >= 0 ? bag.insertItem(slot, charged, false)
                                : net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(bag, charged, false);
                        if (!remainder.isEmpty()) maid.spawnAtLocation(remainder);
                    }
                }
            }
            if (!animal.isInLove() || !proxy.getItemInHand(hand).isEmpty()) {
                return AgentResourceAction.Outcome.fail("ranch_feed_unconfirmed", goal.id());
            }
            if (slot < 0 && held.isEmpty() && maid.getMainHandItem() == held) maid.setItemInHand(hand, ItemStack.EMPTY);
            fed(level, maid, animal, food.getItem(), charged.getCount());
            maid.swing(hand);
            return AgentResourceAction.Outcome.success("{\"consumed\":1,\"parent\":\"" + animal.getUUID() + "\"}");
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
        }
    }

    private static boolean feedAllowed(AgentGoalService.BackgroundContext ctx, Lead lead, Animal animal) {
        var level = ctx.level();
        var maid = ctx.maid();
        if (!level.getServer().isSameThread() || !AgentToolUse.bound(level, maid, ctx.goal())
                || !AgentGoalService.isTeamGoal(ctx.goal()) || !ctx.owner().mayBuild()
                || level.getEntity(animal.getUUID()) != animal || !breedingAdult(animal) || animal.getAge() != 0
                || !animal.canFallInLove() || animal.isInLove() || !AgentAnimalAction.inReach(maid, animal)
                || !maid.hasLineOfSight(animal)) return false;
        var census = AgentRanchCensus.observe(level, ctx.owner(), maid, lead.position(), lead.species(),
                maid::isWithinRestriction);
        if (!census.complete() || !census.seen().contains(animal)) return false;
        var work = AgentRanchWork.get(level);
        var pair = reserve(level, lead, census);
        var ready = census.seen().stream().filter(parent -> pair.contains(parent.getUUID()))
                .filter(parent -> parent.getAge() == 0).toList();
        return ready.size() == 2 && pair.contains(animal.getUUID()) && ready.stream().filter(Animal::isInLove).allMatch(parent -> {
            var receipt = feedingProof(work, level, parent);
            return receipt != null && receipt.owner().equals(ctx.owner().getUUID()) && receipt.worker().equals(maid.getUUID());
        });
    }
}
