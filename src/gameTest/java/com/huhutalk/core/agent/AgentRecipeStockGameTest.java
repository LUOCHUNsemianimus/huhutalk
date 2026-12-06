package com.huhutalk.core.agent;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.ItemStackHandler;

import java.util.Map;
import java.util.Set;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentRecipeStockGameTest {
    @GameTest(template = "workflow_empty")
    public static void preserveInputsAcrossReversibleRecipes(GameTestHelper helper) {
        String ingot = "minecraft:iron_ingot";
        String nugget = "minecraft:iron_nugget";
        String bucket = "minecraft:bucket";
        var bag = new ItemStackHandler(2);
        bag.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, 2));
        bag.setStackInSlot(1, new ItemStack(Items.IRON_NUGGET, 9));
        var stock = Map.of(ingot, 2, nugget, 9);
        var consolidate = change(helper, bag, "iron_ingot_from_nuggets");
        helper.assertTrue(consolidate.equals(Map.of(ingot, 1, nugget, -9))
                && AgentAcquisition.keepsStock(item -> stock.getOrDefault(item, 0), Set.of(bucket, ingot),
                        Map.of(ingot, 2), consolidate), "Stocked nuggets must advance the bucket inputs");
        var split = change(helper, bag, "iron_nugget");
        helper.assertTrue(split.equals(Map.of(ingot, -1, nugget, 9))
                && !AgentAcquisition.keepsStock(item -> stock.getOrDefault(item, 0), Set.of(bucket, ingot, nugget),
                        Map.of(ingot, 2), split), "Recursive nugget production must preserve the reserved ingots");
        bag.setStackInSlot(0, new ItemStack(Items.IRON_INGOT, 3));
        helper.assertTrue(change(helper, bag, "bucket").equals(Map.of(ingot, -3, bucket, 1)),
                "Three real ingots must match the complete bucket recipe");

        bag.setStackInSlot(0, new ItemStack(Items.WHEAT, 9));
        bag.setStackInSlot(1, ItemStack.EMPTY);
        var bale = change(helper, bag, "hay_block");
        helper.assertTrue(bale.equals(Map.of("minecraft:wheat", -9, "minecraft:hay_block", 1))
                && !AgentAcquisition.keepsStock(item -> 9, Set.of("minecraft:wheat", "minecraft:hay_block"),
                        Map.of(), bale), "Crop acquisition must preserve wheat across the hay recipe");
        helper.succeed();
    }

    private static Map<String, Integer> change(GameTestHelper helper, ItemStackHandler inventory, String id) {
        var level = helper.getLevel();
        var recipe = level.getRecipeManager().byKey(ResourceLocation.withDefaultNamespace(id)).orElseThrow().value();
        if (!(recipe instanceof CraftingRecipe craft)) throw new IllegalStateException(id);
        return AgentCraftAction.stockChange(level, inventory, craft);
    }
}
