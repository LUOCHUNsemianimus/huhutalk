package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.huhutalk.core.social.GroupTeamDelegation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.item.ItemEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/** Single-animal interaction. Navigation and action ownership stay with ReachInteract. */
public final class AgentAnimalAction {
    private static final ResourceLocation BUCKET = ResourceLocation.withDefaultNamespace("bucket");
    private static final double OBSERVATION_RANGE = 12;
    private static final double MILK_REACH = 2;
    private static final String MILK = "minecraft:milk_bucket";
    private static final Map<ServerLevel, LootProducts> LOOT = new WeakHashMap<>();

    private record LootProducts(Object registries, Map<ResourceKey<LootTable>, Set<String>> items,
                                Set<String> animalProducts, Set<String> hostileProducts) {}

    private AgentAnimalAction() {
    }

    static boolean isMilkGoal(AgentGoalProgress.Contract contract) {
        return contract.isVerified() && contract.requirements().size() == 1
                && "minecraft:milk_bucket".equals(contract.requirements().getFirst().itemId())
                && contract.requirements().getFirst().count() == 1;
    }

    static boolean permitsMilk(EntityMaid maid, AgentGoal goal) {
        return AgentGoalService.isTeamGoal(goal)
                ? remaining(maid, goal, "minecraft:milk_bucket") > 0 : isMilkGoal(goal.contract());
    }

    static int remaining(EntityMaid maid, AgentGoal goal, String item) {
        int finalNeed = finalRemaining(maid, goal, item);
        if (finalNeed > 0 || !(maid.level() instanceof ServerLevel level)) return finalNeed;
        return AgentHuntDemand.remaining(level, maid, goal, item);
    }

    private static int finalRemaining(EntityMaid maid, AgentGoal goal, String item) {
        int quantity = goal.contract().requirements().stream().filter(req -> item.equals(req.itemId()))
                .mapToInt(AgentGoalProgress.Requirement::count).sum();
        if (quantity == 0) return 0;
        int delivered = goal.deliveries().stream().filter(row -> item.equals(row.itemId()))
                .mapToInt(AgentGoalProgress.Delivery::count).sum();
        int baseline = goal.baseline().counts().getOrDefault(item, 0);
        if (maid.level() instanceof ServerLevel level && AgentGoalService.isTeamGoal(goal)
                && com.huhutalk.core.social.GroupTeamDelegation.isSupplyWorker(
                        level.getServer(), goal.id(), maid.getUUID())) baseline = 0;
        return Math.max(0, quantity - delivered - Math.max(0, AgentGoalDelivery.count(maid, item) - baseline));
    }

    static boolean hasBucket(EntityMaid maid) {
        return hasItem(maid, BUCKET);
    }

    static boolean hasItem(EntityMaid maid, ResourceLocation item) {
        var inventory = maid.getAvailableBackpackInv();
        return inventory != null && AgentResourceAction.findItemSlot(inventory, item) >= 0;
    }

    static Cow firstSeenCow(ServerLevel level, EntityMaid maid) {
        return level.getEntitiesOfClass(Cow.class, maid.getBoundingBox().inflate(OBSERVATION_RANGE),
                        cow -> milkable(level, maid, cow)).stream()
                .min(Comparator.<Cow>comparingDouble(maid::distanceToSqr).thenComparingInt(Cow::getId))
                .orElse(null);
    }

    static Cow seenCow(ServerLevel level, EntityMaid maid, UUID id) {
        return id != null && level.getEntity(id) instanceof Cow cow && milkable(level, maid, cow) ? cow : null;
    }

    public static boolean isAnimalProduct(ServerLevel level, String item) {
        return MILK.equals(item) || lootIndex(level).animalProducts().contains(item);
    }

    public static boolean isHostileProduct(ServerLevel level, String item) {
        return lootIndex(level).hostileProducts().contains(item);
    }

    static List<net.minecraft.world.entity.EntityType<?>> encounterSpecies(ServerLevel level, String item) {
        if (MILK.equals(item)) return List.of(net.minecraft.world.entity.EntityType.COW);
        if ("minecraft:bone".equals(item)) return List.of(net.minecraft.world.entity.EntityType.SKELETON);
        if (AgentLocationSource.zombieCrop(item)) return List.of(net.minecraft.world.entity.EntityType.ZOMBIE);
        return BuiltInRegistries.ENTITY_TYPE.stream()
                .filter(type -> BuiltInRegistries.ENTITY_TYPE.getKey(type).getNamespace().equals("minecraft"))
                .filter(type -> type.getCategory() == MobCategory.CREATURE || type.getCategory() == MobCategory.MONSTER)
                .filter(type -> lootProducts(level, type.getDefaultLootTable()).contains(item))
                .sorted(Comparator.comparing(BuiltInRegistries.ENTITY_TYPE::getKey))
                .toList();
    }

    static Set<String> products(ServerLevel level, Animal animal) {
        var loot = lootProducts(level, animal.getLootTable());
        lootIndex(level).animalProducts().addAll(loot);
        if (!(animal instanceof Cow)) return loot;
        var result = new HashSet<>(loot);
        result.add(MILK);
        return Set.copyOf(result);
    }

    private static Set<String> lootProducts(ServerLevel level, ResourceKey<LootTable> key) {
        return lootIndex(level).items().computeIfAbsent(key, table -> AgentSurfaceObservation.lootProducts(level, table));
    }

    private static LootProducts lootIndex(ServerLevel level) {
        var registries = level.getServer().reloadableRegistries();
        var cache = LOOT.get(level);
        if (cache == null || cache.registries() != registries) {
            var tables = new HashMap<ResourceKey<LootTable>, Set<String>>();
            var products = new HashSet<String>();
            BuiltInRegistries.ENTITY_TYPE.stream()
                    .filter(type -> type.getCategory() == net.minecraft.world.entity.MobCategory.CREATURE)
                    .map(type -> tables.computeIfAbsent(type.getDefaultLootTable(),
                            table -> AgentSurfaceObservation.lootProducts(level, table)))
                    .forEach(products::addAll);
            var hostileProducts = new HashSet<String>();
            BuiltInRegistries.ENTITY_TYPE.stream().filter(type -> type.getCategory() == MobCategory.MONSTER)
                    .map(type -> tables.computeIfAbsent(type.getDefaultLootTable(),
                            table -> AgentSurfaceObservation.lootProducts(level, table)))
                    .forEach(hostileProducts::addAll);
            cache = new LootProducts(registries, tables, products, hostileProducts);
            LOOT.put(level, cache);
        }
        return cache;
    }

    static String targetRejection(ServerLevel level, EntityMaid maid, AgentGoal goal, Animal animal, String item) {
        if (!products(level, animal).contains(item)) return "product_mismatch";
        String rejected = animalRejection(level, maid, goal, animal);
        if (rejected != null) return rejected;
        if (MILK.equals(item)) return permitsMilk(maid, goal) && animal instanceof Cow ? null : "milk_not_required";
        if (remaining(maid, goal, item) <= 0) return "material_not_required";
        if (animal instanceof Cow && AgentGoalSavedData.get(level.getServer()).teamMilkAnimal(goal) == null
                && AgentGoalService.teamMilkPending(level.getServer(), goal)) return "milk_pending";
        return permitsHunt(maid, goal, animal) ? null : "hunt_not_permitted";
    }

    private static String animalRejection(ServerLevel level, EntityMaid maid, AgentGoal goal, Mob animal) {
        var pos = animal.blockPosition();
        if (animal.level() != level || !animal.isAlive() || animal.isRemoved()) return "not_live_in_dimension";
        if (animal instanceof Animal && com.huhutalk.core.social.GroupTeamDelegation.claimsAnimal(
                level.getServer(), animal.getUUID())) return "live_order_claim";
        if (animal.isBaby()) return "juvenile";
        if (animal instanceof OwnableEntity owned && owned.getOwnerUUID() != null
                || animal.isLeashed() || animal.hasCustomName()) return "protected_animal";
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        if (owner == null || owner.serverLevel() != level || !owner.mayBuild() || !level.mayInteract(owner, pos)
                || !level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)
                || !level.hasChunkAt(pos) || !maid.isWithinRestriction(pos)) return "permission_or_restriction";
        return null;
    }

    private static boolean visible(ServerLevel level, EntityMaid maid, Mob animal) {
        var position = animal.blockPosition();
        return animal.isAlive()
                && level.isInWorldBounds(position) && level.getWorldBorder().isWithinBounds(position)
                && level.hasChunkAt(position) && maid.isWithinRestriction(position)
                && maid.distanceToSqr(animal) <= OBSERVATION_RANGE * OBSERVATION_RANGE
                && maid.hasLineOfSight(animal);
    }

    private static boolean milkable(ServerLevel level, EntityMaid maid, Cow cow) {
        return !cow.isBaby() && visible(level, maid, cow);
    }

    private static List<String> huntProducts(Mob animal) {
        if (!(animal.level() instanceof ServerLevel level)) return List.of();
        return lootProducts(level, animal.getLootTable()).stream().sorted().toList();
    }

    static List<Animal> huntTargets(ServerLevel level, EntityMaid maid, AgentGoal goal, String item) {
        return level.getEntitiesOfClass(Animal.class, maid.getBoundingBox().inflate(OBSERVATION_RANGE),
                        animal -> visible(level, maid, animal) && permitsHunt(maid, goal, animal, item)).stream()
                .sorted(Comparator.comparingDouble(maid::distanceToSqr)).toList();
    }

    static List<Mob> hostileTargets(ServerLevel level, EntityMaid maid, AgentGoal goal, String item) {
        return level.getEntitiesOfClass(Mob.class, maid.getBoundingBox().inflate(OBSERVATION_RANGE),
                        mob -> mob instanceof Enemy && visible(level, maid, mob) && permitsHunt(maid, goal, mob, item))
                .stream().sorted(Comparator.<Mob>comparingDouble(maid::distanceToSqr).thenComparingInt(Mob::getId))
                .toList();
    }

    static Mob seenHuntTarget(ServerLevel level, EntityMaid maid, UUID id) {
        return id != null && level.getEntity(id) instanceof Mob mob && (mob instanceof Animal || mob instanceof Enemy)
                && visible(level, maid, mob) && !huntProducts(mob).isEmpty() ? mob : null;
    }

    static boolean permitsHunt(EntityMaid maid, AgentGoal goal, Animal animal) {
        return permitsHunt(maid, goal, animal, null);
    }

    static boolean permitsHunt(EntityMaid maid, AgentGoal goal, Mob animal, String item) {
        if (!(animal instanceof Animal || animal instanceof Enemy)
                || !AgentGoalService.isTeamGoal(goal) || !(animal.level() instanceof ServerLevel level)
                || animalRejection(level, maid, goal, animal) != null
                || AgentNativeHunt.claimedByOther(maid, animal)
                || huntProducts(animal).stream().noneMatch(product -> item == null
                        ? finalRemaining(maid, goal, product) > 0 || AgentHuntDemand.remaining(level, maid, goal, product) > 0
                        : item.equals(product) && remaining(maid, goal, product) > 0)) return false;
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        if (animal instanceof Enemy && !AgentNativeHunt.permitsHostileHunt(maid, goal.id(), item)) return false;
        if (AgentLocationSource.zombieCrop(item)
                && (!level.isNight() || animal.getType() != net.minecraft.world.entity.EntityType.ZOMBIE)) return false;
        if (animal instanceof Animal livestock && !AgentRanch.permitsStrike(level, owner, maid, livestock)) return false;
        if (AgentGoalService.requiresHuntedFertilizer(goal) && "minecraft:bone".equals(item)
                && (animal.getType() != net.minecraft.world.entity.EntityType.SKELETON
                    || AgentGoalService.fertilizerStage(level, goal) != AgentHuntDemand.AXE_CRAFTED
                    || !maid.getMainHandItem().is(Items.WOODEN_AXE))) return false;
        if (!(animal instanceof Cow)) return true;
        UUID dairy = AgentGoalSavedData.get(level.getServer()).teamMilkAnimal(goal);
        return dairy == null ? !AgentGoalService.teamMilkPending(level.getServer(), goal) : !dairy.equals(animal.getUUID());
    }

    public static boolean hasNativeHuntingWeapon(Entity worker) {
        return worker instanceof EntityMaid maid && AgentNativeHunt.select(maid) != null;
    }

    static AgentResourceAction.Outcome hunt(ServerLevel level, EntityMaid maid, AgentGoal goal, Mob animal, String targetItem) {
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        var target = animal.blockPosition();
        if (!AgentToolUse.bound(level, maid, goal)
                || (targetItem == null ? huntProducts(animal).stream().noneMatch(item -> finalRemaining(maid, goal, item) > 0)
                        : !huntProducts(animal).contains(targetItem))
                || !permitsHunt(maid, goal, animal, targetItem)
                || !visible(level, maid, animal) || !inReach(maid, animal)
                || owner == null || !owner.mayBuild() || !level.mayInteract(owner, target)) {
            return AgentResourceAction.Outcome.fail("hunt_not_permitted", goal.id());
        }
        var proxy = AgentToolUse.proxy(level, maid);
        if (!AgentToolUse.proxyPermitted(level, proxy, goal, target)) {
            return AgentResourceAction.Outcome.fail("proxy_permission_denied", goal.id());
        }
        var weapon = maid.getMainHandItem();
        // Axes use the ordinary single-target attack, without the sword's sweeping damage.
        if (!weapon.is(ItemTags.AXES)) return AgentResourceAction.Outcome.fail("equip_axe_for_hunt", goal.id());
        var drops = new ArrayList<ItemEntity>();
        boolean[] compensated = {false};
        Consumer<LivingDropsEvent> capture = event -> {
            if (event.getEntity() == animal && event.getSource().getEntity() == proxy) {
                if (!compensated[0] && AgentLocationSource.zombieCrop(targetItem) && level.isNight()
                        && animal.getType() == net.minecraft.world.entity.EntityType.ZOMBIE && !animal.isAlive()
                        && AgentFriendlyEncounter.enabled(level)
                        && level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOMOBLOOT)
                        && level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING)
                        && GroupTeamDelegation.permits(level.getServer(), goal.id(), maid.getUUID())
                        && remaining(maid, goal, targetItem) > 0
                        && event.getDrops().stream().noneMatch(drop -> targetItem.equals(
                            BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).toString()))) {
                    var crop = BuiltInRegistries.ITEM.get(ResourceLocation.parse(targetItem));
                    var drop = new ItemEntity(level, animal.getX(), animal.getY(), animal.getZ(), new ItemStack(crop));
                    drop.setDefaultPickUpDelay();
                    event.getDrops().add(drop);
                    compensated[0] = true;
                }
                drops.addAll(event.getDrops());
            }
        };
        float before = animal.getHealth();
        String weaponId = BuiltInRegistries.ITEM.getKey(weapon.getItem()).toString();
        int damageBefore = weapon.getDamageValue();
        var hand = InteractionHand.MAIN_HAND;
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, LivingDropsEvent.class, capture);
        try {
            if (animal instanceof Animal livestock && !AgentRanch.permitsStrike(level, owner, maid, livestock)) {
                return AgentResourceAction.Outcome.fail("ranch_parent_reserve", goal.id());
            }
            AgentToolUse.attackWithMainHand(proxy, animal, weapon);
        } finally {
            NeoForge.EVENT_BUS.unregister(capture);
        }
        boolean broke = weapon.isEmpty();
        if (broke && maid.getMainHandItem() == weapon) maid.setItemInHand(hand, ItemStack.EMPTY);
        if (animal.getHealth() >= before) return AgentResourceAction.Outcome.fail("native_attack_unconfirmed", goal.id());
        maid.swing(hand);

        var pickup = pickUpHuntDrops(level, maid, goal, animal, targetItem, drops);
        int provenTotal = pickup.get("proven_items").getAsInt();
        boolean killed = !animal.isAlive();
        var receipt = new JsonObject();
        receipt.addProperty("ok", !killed || provenTotal > 0);
        receipt.addProperty("status", killed ? "hunted" : "struck");
        receipt.addProperty("entity_uuid", animal.getUUID().toString());
        receipt.addProperty("entity_type", BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).toString());
        if (compensated[0]) receipt.addProperty("friendly_crop_drop", targetItem);
        receipt.addProperty("worker_uuid", maid.getUUID().toString());
        receipt.addProperty("distance", maid.distanceTo(animal));
        receipt.addProperty("health_before", before);
        receipt.addProperty("health_after", animal.getHealth());
        receipt.addProperty("item", weaponId);
        receipt.addProperty("damage_before", damageBefore);
        receipt.addProperty("damage_after", broke ? -1 : weapon.getDamageValue());
        receipt.addProperty("broke", broke);
        receipt.addProperty("killed", killed);
        receipt.add("pickup", pickup);
        return killed && provenTotal == 0
                ? new AgentResourceAction.Outcome(false, "hunt_pickup_unconfirmed", receipt.toString())
                : AgentResourceAction.Outcome.success(receipt.toString());
    }

    static JsonObject pickUpHuntDrops(ServerLevel level, EntityMaid maid, AgentGoal goal, Mob animal,
                                      String targetItem, List<ItemEntity> drops) {
        var entities = new JsonArray();
        var allocated = new HashMap<String, Integer>();
        int provenTotal = 0;
        for (var drop : drops) {
            if (drop.isRemoved() || level.getEntity(drop.getUUID()) != drop) continue;
            String item = BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).toString();
            int needed = targetItem == null ? finalRemaining(maid, goal, item)
                    : targetItem.equals(item) ? remaining(maid, goal, item) : 0;
            int budget = allocated.getOrDefault(item, Math.max(0, needed));
            needed = Math.min(needed, budget);
            int initial = drop.getItem().getCount();
            if (needed <= 0) continue;
            if (initial > needed) {
                var excess = new ItemEntity(level, drop.getX(), drop.getY(), drop.getZ(),
                        drop.getItem().copyWithCount(initial - needed));
                excess.setDefaultPickUpDelay();
                if (!level.addFreshEntity(excess)) continue;
                drop.setItem(drop.getItem().copyWithCount(needed));
                initial = needed;
            }
            allocated.put(item, budget - initial);
            AgentHuntPickup.track(level, maid, drop, goal, animal.getUUID(), item, initial);
            int stockBefore = AgentGoalDelivery.count(maid, item);
            drop.setNoPickUpDelay();
            boolean picked = maid.pickupItem(drop, false);
            int left = drop.isRemoved() ? 0 : drop.getItem().getCount();
            int gain = AgentGoalDelivery.count(maid, item) - stockBefore;
            int proven = picked && gain == initial - left && gain > 0 ? gain : 0;
            provenTotal += proven;
            var row = new JsonObject();
            row.addProperty("uuid", drop.getUUID().toString());
            row.addProperty("item", item);
            row.addProperty("initial", initial);
            row.addProperty("remaining", left);
            row.addProperty("inventory_gain", gain);
            row.addProperty("proven", proven);
            entities.add(row);
        }
        var pickup = new JsonObject();
        pickup.addProperty("proven_items", provenTotal);
        pickup.add("entities", entities);
        return pickup;
    }

    static void appendObserved(StringBuilder json, ServerLevel level, EntityMaid maid) {
        var animals = new com.google.gson.JsonArray();
        level.getEntitiesOfClass(Animal.class, maid.getBoundingBox().inflate(OBSERVATION_RANGE),
                        animal -> visible(level, maid, animal)).stream()
                .sorted(Comparator.<Animal>comparingDouble(maid::distanceToSqr).thenComparingInt(Animal::getId))
                .limit(12).forEach(animal -> {
                    var row = new com.google.gson.JsonObject();
                    row.addProperty("entity_uuid", animal.getUUID().toString());
                    row.addProperty("type", net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                            .getKey(animal.getType()).toString());
                    row.addProperty("x", animal.getBlockX());
                    row.addProperty("y", animal.getBlockY());
                    row.addProperty("z", animal.getBlockZ());
                    row.addProperty("adult", !animal.isBaby());
                    if (animal instanceof Cow cow && milkable(level, maid, cow)) {
                        row.addProperty("interaction", "milk");
                        row.addProperty("requires", BUCKET.toString());
                    }
                    var products = new JsonArray();
                    huntProducts(animal).forEach(products::add);
                    if (!products.isEmpty()) row.add("hunt_products", products);
                    animals.add(row);
                });
        json.append(",\"observed_animals\":").append(animals);
    }

    static boolean inReach(EntityMaid maid, Mob cow) {
        return maid.distanceToSqr(cow) <= MILK_REACH * MILK_REACH;
    }

    static boolean standInReach(BlockPos stand, Vec3 cowPosition) {
        return Vec3.atBottomCenterOf(stand).distanceToSqr(cowPosition) <= MILK_REACH * MILK_REACH;
    }

    static AgentResourceAction.Outcome milk(ServerLevel level, EntityMaid maid, AgentGoal goal, Cow cow) {
        if (!AgentToolUse.bound(level, maid, goal) || !permitsMilk(maid, goal) || !milkable(level, maid, cow)
                || !inReach(maid, cow) || animalRejection(level, maid, goal, cow) != null) {
            return AgentResourceAction.Outcome.fail("entity_not_reachable", goal.id());
        }
        var inventory = maid.getAvailableBackpackInv();
        int slot = inventory == null ? -1 : AgentResourceAction.findItemSlot(inventory, BUCKET);
        if (slot < 0) {
            return AgentResourceAction.Outcome.fail("empty_bucket_required", goal.id());
        }
        var hand = InteractionHand.MAIN_HAND;
        var proxy = AgentToolUse.proxy(level, maid);
        ItemStack input = inventory.extractItem(slot, 1, true);
        if (!input.is(Items.BUCKET) || input.getCount() != 1
                || !AgentToolUse.proxyPermitted(level, proxy, goal, cow.blockPosition())) {
            return AgentResourceAction.Outcome.fail("proxy_permission_denied", goal.id());
        }
        proxy.setItemInHand(hand, input.copy());
        int bucketsBefore = AgentGoalDelivery.count(maid, "minecraft:bucket");
        int milkBefore = AgentGoalDelivery.count(maid, "minecraft:milk_bucket");
        try {
            if (CommonHooks.onInteractEntity(proxy, cow, hand) != null) {
                return AgentResourceAction.Outcome.fail("proxy_interaction_denied", goal.id());
            }
            if (!AgentToolUse.bound(level, maid, goal) || !milkable(level, maid, cow) || !inReach(maid, cow)
                    || animalRejection(level, maid, goal, cow) != null
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, cow.blockPosition())
                    || !ItemStack.matches(input, proxy.getItemInHand(hand))
                    || !ItemStack.matches(input, inventory.extractItem(slot, 1, true))) {
                return AgentResourceAction.Outcome.fail("precondition_changed", goal.id());
            }
            ItemStack taken = inventory.extractItem(slot, 1, false);
            boolean committed = false;
            try {
                if (!ItemStack.matches(input, taken) || !cow.interact(proxy, hand).consumesAction()) {
                    return AgentResourceAction.Outcome.fail("native_interaction_failed", goal.id());
                }
                ItemStack result = proxy.getItemInHand(hand);
                if (!result.is(Items.MILK_BUCKET) || result.getCount() != 1) {
                    return AgentResourceAction.Outcome.fail("native_result_unconfirmed", goal.id());
                }
                if (!ItemHandlerHelper.insertItemStacked(inventory, result.copy(), false).isEmpty()) {
                    return AgentResourceAction.Outcome.fail("backpack_full", goal.id());
                }
                committed = true;
                if (AgentGoalDelivery.count(maid, "minecraft:milk_bucket") != milkBefore + 1) {
                    return AgentResourceAction.Outcome.fail("inventory_not_confirmed", goal.id());
                }
            } finally {
                if (!committed && !taken.isEmpty()) inventory.insertItem(slot, taken, false);
            }
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
        }
        maid.swing(hand);
        AgentGoalSavedData.get(level.getServer()).recordTeamMilkAnimal(goal, cow.getUUID());
        return AgentResourceAction.Outcome.success("{\"ok\":true,\"status\":\"milked\",\"entity_uuid\":\""
                + cow.getUUID() + "\",\"worker_uuid\":\"" + maid.getUUID() + "\",\"distance\":" + maid.distanceTo(cow)
                + ",\"animal_alive\":" + cow.isAlive() + ",\"empty_buckets_used\":1,\"milk_buckets_added\":1"
                + ",\"empty_buckets_before\":" + bucketsBefore
                + ",\"empty_buckets_after\":" + AgentGoalDelivery.count(maid, "minecraft:bucket")
                + ",\"milk_buckets_before\":" + milkBefore
                + ",\"milk_buckets_after\":" + AgentGoalDelivery.count(maid, "minecraft:milk_bucket") + "}");
    }
}
