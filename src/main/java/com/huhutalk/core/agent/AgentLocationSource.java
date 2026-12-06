package com.huhutalk.core.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.TriState;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;

import java.util.HashSet;

/** Physical sources supported by the shared location search and reach action. */
record AgentLocationSource(String item, Kind kind, Block block) {
    enum Kind { CROP, WOOD, TERRAIN, BERRIES }

    static AgentLocationSource forItem(String item) {
        if (item == null || item.isBlank()) return null;
        var id = ResourceLocation.tryParse(item);
        if (id == null) return null;
        if (AgentCropAction.seedFor(item) != null || "minecraft:wheat_seeds".equals(item)
                || "minecraft:hay_block".equals(item)) return new AgentLocationSource(item, Kind.CROP, null);
        return switch (item) {
            case "minecraft:clay_ball" -> new AgentLocationSource(item, Kind.TERRAIN, Blocks.CLAY);
            case "minecraft:sand" -> new AgentLocationSource(item, Kind.TERRAIN, Blocks.SAND);
            case "minecraft:red_sand" -> new AgentLocationSource(item, Kind.TERRAIN, Blocks.RED_SAND);
            case "minecraft:sweet_berries" -> new AgentLocationSource(item, Kind.BERRIES, Blocks.SWEET_BERRY_BUSH);
            default -> BuiltInRegistries.ITEM.get(id) instanceof BlockItem entry
                    && entry.getBlock().defaultBlockState().is(BlockTags.LOGS)
                    ? new AgentLocationSource(item, Kind.WOOD, entry.getBlock()) : null;
        };
    }

    static AgentLocationSource forSearch(String item) {
        var exact = forItem(item);
        if (exact == null || exact.kind() != Kind.WOOD) return exact;
        var id = ResourceLocation.parse(item);
        if (!id.getNamespace().equals("minecraft")) return exact;
        String path = id.getPath();
        if (path.endsWith("_wood") || path.endsWith("_hyphae") || path.equals("stripped_bamboo_block")) return null;
        if (!path.startsWith("stripped_")) return exact;
        var natural = forItem("minecraft:" + path.substring("stripped_".length()));
        var stripped = natural == null ? null : AxeItem.getAxeStrippingState(natural.block().defaultBlockState());
        return stripped != null && stripped.is(exact.block()) ? new AgentLocationSource(item, Kind.WOOD, natural.block()) : null;
    }

    String observedItem() {
        return kind == Kind.WOOD ? BuiltInRegistries.ITEM.getKey(block.asItem()).toString() : item;
    }

    boolean strips() { return kind == Kind.WOOD && !item.equals(observedItem()); }

    static String vanillaCraftInput(String item) {
        if ("minecraft:clay".equals(item)) return "minecraft:clay_ball";
        var id = ResourceLocation.parse(item);
        if (!id.getNamespace().equals("minecraft")) return null;
        String path = id.getPath();
        String input;
        if (path.endsWith("_wood")) {
            input = path.substring(0, path.length() - "_wood".length()) + "_log";
        } else if (path.endsWith("_hyphae")) {
            input = path.substring(0, path.length() - "_hyphae".length()) + "_stem";
        } else if (path.endsWith("_planks")) {
            String family = path.substring(0, path.length() - "_planks".length());
            input = switch (family) {
                case "crimson", "warped" -> family + "_stem";
                case "bamboo" -> "bamboo_block";
                default -> family + "_log";
            };
        } else {
            return null;
        }
        return forSearch("minecraft:" + input) == null ? null : "minecraft:" + input;
    }

    static String axeInBag(EntityMaid maid) {
        var bag = AgentCraftAction.backpack(maid);
        for (int slot = 0; bag != null && slot < bag.getSlots(); slot++) {
            ItemStack stack = bag.getStackInSlot(slot);
            if (stack.is(net.minecraft.tags.ItemTags.AXES)) return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        }
        return null;
    }

    AgentResourceAction.Outcome harvest(AgentGoalService.BackgroundContext ctx, BlockPos target, BlockState state) {
        var level = ctx.level();
        var maid = ctx.maid();
        var goal = ctx.goal();
        if (!matches(state) || !AgentToolUse.bound(level, maid, goal) || !ctx.owner().mayBuild()
                || !level.isInWorldBounds(target) || !level.getWorldBorder().isWithinBounds(target)
                || !level.mayInteract(ctx.owner(), target) || !maid.isWithinRestriction(target)
                || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || !level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)
                || target.equals(maid.blockPosition().below())
                || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)
                || AgentToolUse.hit(level, maid, target, null) == null) {
            return AgentResourceAction.Outcome.fail("location_harvest_denied", goal.id());
        }
        if (strips()) {
            return AgentToolUse.use(level, maid, goal, target, InteractionHand.MAIN_HAND, null, null, item);
        }
        return kind == Kind.BERRIES ? pickBerries(level, maid, goal, target, state)
                : AgentResourceAction.breakRegisteredBlock(level, maid, goal, target, state);
    }

    boolean matches(BlockState state) {
        return switch (kind) {
            case CROP -> AgentCropAction.mature(state) && item.equals(AgentCropAction.harvestProduct(state));
            case WOOD, TERRAIN -> state.is(block);
            case BERRIES -> state.is(block) && state.getValue(SweetBerryBushBlock.AGE) == 3;
        };
    }

    boolean harvestAction() {
        return kind == Kind.TERRAIN || kind == Kind.BERRIES;
    }

    static boolean foodCargo(AgentGoalProgress.Contract contract) {
        return contract.isVerified() && isFood(contract.requirements().getFirst().itemId());
    }

    static boolean isFood(String itemId) {
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(itemId));
        return item.components().has(net.minecraft.core.component.DataComponents.FOOD);
    }

    static boolean zombieCrop(String item) {
        return "minecraft:carrot".equals(item) || "minecraft:potato".equals(item);
    }

    static AgentResourceAction.Outcome pickBerries(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                                   BlockPos target, BlockState state) {
        var proxy = AgentToolUse.proxy(level, maid);
        var hit = AgentToolUse.hit(level, maid, target, null);
        if (hit == null || !AgentToolUse.proxyPermitted(level, proxy, goal, target)) {
            return AgentResourceAction.Outcome.fail("berry_interaction_denied", goal.id());
        }
        var event = CommonHooks.onRightClickBlock(proxy, InteractionHand.MAIN_HAND, target, hit);
        if (event.isCanceled() || event.getUseBlock() == TriState.FALSE
                || !AgentToolUse.bound(level, maid, goal) || !level.getBlockState(target).equals(state)) {
            return AgentResourceAction.Outcome.fail("berry_interaction_denied", goal.id());
        }

        var area = new AABB(target).inflate(1);
        var previous = new HashSet<>(level.getEntitiesOfClass(ItemEntity.class, area));
        var result = state.useWithoutItem(level, proxy, hit);
        if (!result.consumesAction() || level.getBlockState(target).equals(state)) {
            return AgentResourceAction.Outcome.fail("berry_harvest_unconfirmed", goal.id());
        }

        maid.swing(InteractionHand.MAIN_HAND);
        var entities = new JsonArray();
        int total = 0;
        for (var drop : level.getEntitiesOfClass(ItemEntity.class, area,
                entity -> !previous.contains(entity) && entity.getItem().is(Items.SWEET_BERRIES))) {
            int before = AgentGoalDelivery.count(maid, "minecraft:sweet_berries");
            int initial = drop.getItem().getCount();
            drop.setNoPickUpDelay();
            boolean picked = maid.pickupItem(drop, false);
            int left = drop.isRemoved() ? 0 : drop.getItem().getCount();
            int gain = AgentGoalDelivery.count(maid, "minecraft:sweet_berries") - before;
            int proven = picked && gain == initial - left && gain > 0 ? gain : 0;
            var row = new JsonObject();
            row.addProperty("uuid", drop.getUUID().toString());
            row.addProperty("item", "minecraft:sweet_berries");
            row.addProperty("proven", proven);
            entities.add(row);
            total += proven;
        }
        var pickup = new JsonObject();
        pickup.add("entities", entities);
        pickup.addProperty("proven_items", total);
        var receipt = new JsonObject();
        receipt.addProperty("ok", true);
        receipt.add("pickup", pickup);
        return AgentResourceAction.Outcome.success(receipt.toString());
    }
}
