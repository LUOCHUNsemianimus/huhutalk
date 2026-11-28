package com.huhutalk.core.agent;

import org.junit.Test;

import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 首铁前置的纯推导边界：材料缺口来自同一背包事实与配方需求，工作队分成背包/放置/未知，
 * 熔炉区分空炉/槽非空/仅可见，木镐和木棍只在真实缺料时出现，compact 快照仍保留
 * 尚未满足的配方 ID、真实圆石缺口与未知数量。
 */
public class AgentFirstIngotPrerequisitesTest {

    @Test
    public void cavePolicyUsesActualProgressAndRouteState() {
        assertTrue(AgentFirstIngotPrerequisites.shouldStartCave(true, false, false, false, false, false, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, true, false, false, false, false, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, false, true, false, false, false, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, false, false, true, false, false, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, false, false, false, true, false, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, false, false, false, false, true, true));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(true, false, false, false, false, false, false));
        assertFalse(AgentFirstIngotPrerequisites.shouldStartCave(false, false, false, false, false, false, true));
        assertFalse(AgentFirstIngotPrerequisites.caveControlsPlanning(true, AgentCaveRoute.Phase.RETURN_UNVERIFIED));
        assertTrue(AgentFirstIngotPrerequisites.caveControlsPlanning(true, AgentCaveRoute.Phase.EXPLORING));
        assertTrue(AgentFirstIngotPrerequisites.caveControlsPlanning(true, AgentCaveRoute.Phase.RETURNING));
        assertFalse(AgentFirstIngotPrerequisites.caveControlsPlanning(true, AgentCaveRoute.Phase.REPLANNING));
        assertFalse(AgentFirstIngotPrerequisites.caveControlsPlanning(true, null));
        assertTrue(AgentFirstIngotPrerequisites.needsLanding(true, false, false));
        assertFalse(AgentFirstIngotPrerequisites.needsLanding(true, false, true));
        assertFalse(AgentFirstIngotPrerequisites.needsLanding(false, false, false));
    }

    @Test
    public void exhaustedTableRetainsKnowledgeButRestartsWoodChain() {
        BlockPos position = new BlockPos(30, 64, 30);
        var memory = new AgentFirstIngotPrerequisites.TableMemory(true, true, false, false,
                position, true);
        assertEquals("remembered_not_visible", memory.state());
        assertEquals(position, memory.position());
        assertFalse(memory.existsForPlanning());
        var inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:cobblestone", 10, "minecraft:stick", 2,
                        "minecraft:oak_planks", 3), Map.of(), 36, 36, false);
        var recipes = woodRecipes(3, 0);
        assertTrue(AgentFirstIngotPrerequisites.woodPlan(inventory, false, false, false,
                false, memory.existsForPlanning(), recipes).needsWood());
        var enough = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false);
        var steps = AgentFirstIngotPrerequisites.deriveSteps(enough, false, false, NO_FURNACE,
                true, false, false, false, woodRecipes(4, 0), memory, false);
        assertTrue(steps.stream().anyMatch(step -> "craft".equals(step.action())
                && AgentFirstIngotPrerequisites.TABLE_RECIPE.equals(step.recipe()) && step.ready()));
        assertFalse(steps.stream().anyMatch(step -> "navigate".equals(step.action())
                && "minecraft:crafting_table".equals(step.item())));
    }

    @Test
    public void tableFailureRequiresExactTerminalReachAndGoal() {
        BlockPos table = new BlockPos(30, 64, 30);
        assertTrue(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "all_stands_failed", table, table));
        assertTrue(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "no_interaction_stand", table, table));
        assertFalse(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "navigation_failed", table, table));
        assertFalse(AgentResourceMemory.UnreachableTable.shouldRecord(true, true, true,
                "all_stands_failed", table.offset(1, 0, 0), table));
        assertFalse(AgentResourceMemory.UnreachableTable.shouldRecord(true, false, true,
                "all_stands_failed", table, table));
        var failure = new AgentResourceMemory.UnreachableTable("goal", "world", table);
        assertTrue(failure.matches("goal", "world", table));
        assertFalse(failure.matches("other", "world", table));
        assertFalse(failure.matches("goal", "other", table));
    }

    private static final AgentFirstIngotPrerequisites.FurnaceProbe NO_FURNACE =
            new AgentFirstIngotPrerequisites.FurnaceProbe(0, 0, 0, 0, false);

    private static AgentFirstIngotPrerequisites.Recipe furnaceRecipe(
            AgentFirstIngotPrerequisites.Inventory inventory) {
        return new AgentFirstIngotPrerequisites.Recipe(
                AgentFirstIngotPrerequisites.FURNACE_RECIPE,
                "minecraft:furnace", 1, true, true, false, false,
                List.of(new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 8,
                        inventory.backpackCount("minecraft:cobblestone"))));
    }

    private static AgentFirstIngotPrerequisites.Recipe recipe(
            String recipe, String result, int count, boolean needsTable, boolean ready,
            List<AgentFirstIngotPrerequisites.Need> needs) {
        return new AgentFirstIngotPrerequisites.Recipe(recipe, result, count, needsTable,
                true, ready, false, needs);
    }

    private static AgentFirstIngotPrerequisites.Recipe stickRecipe(int planks) {
        return recipe(AgentFirstIngotPrerequisites.STICK_RECIPE, "minecraft:stick", 4,
                false, planks >= 2, List.of(new AgentFirstIngotPrerequisites.Need(
                        "minecraft:oak_planks", 2, planks)));
    }

    private static AgentFirstIngotPrerequisites.Recipe woodenPickaxeRecipe(int planks, int sticks) {
        return recipe(AgentFirstIngotPrerequisites.WOODEN_PICKAXE_RECIPE,
                "minecraft:wooden_pickaxe", 1, true, false,
                List.of(new AgentFirstIngotPrerequisites.Need("minecraft:oak_planks", 3, planks),
                        new AgentFirstIngotPrerequisites.Need("minecraft:stick", 2, sticks)));
    }

    private static AgentFirstIngotPrerequisites.Recipe tableRecipe(int planks) {
        return recipe(AgentFirstIngotPrerequisites.TABLE_RECIPE,
                "minecraft:crafting_table", 1, false, planks >= 4,
                List.of(new AgentFirstIngotPrerequisites.Need(
                        "minecraft:oak_planks", 4, planks)));
    }

    private static AgentFirstIngotPrerequisites.Recipe plankRecipe(int logs) {
        return recipe("minecraft:oak_planks", "minecraft:oak_planks", 4, false, logs >= 1,
                List.of(new AgentFirstIngotPrerequisites.Need("minecraft:oak_log", 1, logs)));
    }

    private static List<AgentFirstIngotPrerequisites.Recipe> woodRecipes(int planks, int logs) {
        return List.of(tableRecipe(planks), stickRecipe(planks),
                woodenPickaxeRecipe(planks, 0), plankRecipe(logs));
    }

    @Test
    public void round43RememberedDistantTableKeepsProspectingWoodBudgetConsistent() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:cobblestone", 1, "minecraft:oak_planks", 3,
                        "minecraft:stick", 2, "minecraft:oak_log", 1), Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.TableMemory memory =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, false, false,
                        new BlockPos(30, 64, 30));
        List<AgentFirstIngotPrerequisites.Recipe> recipes = List.of(
                tableRecipe(3), stickRecipe(3), plankRecipe(1),
                recipe(AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE,
                        "minecraft:stone_pickaxe", 1, true, false,
                        List.of(new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 3, 1),
                                new AgentFirstIngotPrerequisites.Need("minecraft:stick", 2, 2))));
        AgentFirstIngotPrerequisites.WoodPlan remembered = AgentFirstIngotPrerequisites.woodPlan(
                inventory, false, true, false, false, memory.existsForPlanning(), recipes);
        AgentFirstIngotPrerequisites.WoodPlan noMemory = AgentFirstIngotPrerequisites.woodPlan(
                inventory, false, true, false, false, false, recipes);

        assertFalse(remembered.needsWood());
        assertTrue(noMemory.needsWood());
        assertEquals(null, AgentProspectAction.ineligibleReason(true, true, false, 1, true,
                false, false, remembered.needsWood(), 1, false, 64));
        assertEquals(null, AgentProspectAction.ineligibleReason(
                true, true, false, 1, true, false, false, noMemory.needsWood(), 1, false, 64));
        List<AgentFirstIngotPrerequisites.Step> steps = AgentFirstIngotPrerequisites.deriveSteps(
                inventory, false, false, NO_FURNACE, true, false, false, false, recipes,
                memory, false);
        assertTrue(steps.stream().anyMatch(step -> "navigate".equals(step.action())));
        assertTrue(steps.stream().noneMatch(step -> step.needsTable() && step.ready()));
    }

    @Test
    public void rememberedLoadedTableDoesNotConsumeThePickaxeWoodBudget() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Recipe> recipes = woodRecipes(4, 0);
        AgentFirstIngotPrerequisites.TableMemory remembered =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, true, true,
                        new BlockPos(10, 64, 10));

        AgentFirstIngotPrerequisites.WoodPlan plan = AgentFirstIngotPrerequisites.woodPlan(
                inventory, false, false, false, false, remembered.existsForPlanning(), recipes);

        assertEquals("已确认可用的工作台不应再占用 4 块木板", 5, plan.planksRequired());
        assertEquals("木镐 3 + 木棍 2 只缺 1 块木板", 1, plan.planksMissing());
        assertEquals("净缺口应只折算 1 根原木", 1, plan.logsNeeded());
        assertTrue(plan.needsWood());

        List<AgentFirstIngotPrerequisites.Step> steps = AgentFirstIngotPrerequisites.deriveSteps(
                inventory, false, false, NO_FURNACE, false, false, false, false, recipes,
                remembered, false);
        assertTrue("已记住的工作台不能被重做成第二台", steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.TABLE_RECIPE.equals(step.recipe())));
        AgentFirstIngotPrerequisites.Step navigate = steps.stream()
                .filter(step -> "navigate".equals(step.action()))
                .findFirst().orElseThrow();
        assertEquals(new BlockPos(10, 64, 10), navigate.target());
        assertTrue("木棍仍缺料时应优先列出真实木棍配方", steps.stream().anyMatch(step ->
                AgentFirstIngotPrerequisites.STICK_RECIPE.equals(step.recipe())));
    }

    @Test
    public void rememberedTableConfirmedGoneAllowsRecrafting() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Recipe> recipes = woodRecipes(4, 0);
        AgentFirstIngotPrerequisites.TableMemory gone =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, true, false,
                        new BlockPos(10, 64, 10));

        AgentFirstIngotPrerequisites.WoodPlan plan = AgentFirstIngotPrerequisites.woodPlan(
                inventory, false, false, false, false, gone.existsForPlanning(), recipes);
        assertEquals("原台被有效观测确认消失后重新计入做台木板", 9, plan.planksRequired());
        assertEquals(5, plan.planksMissing());
        assertEquals(2, plan.logsNeeded());

        List<AgentFirstIngotPrerequisites.Step> steps = AgentFirstIngotPrerequisites.deriveSteps(
                inventory, false, false, NO_FURNACE, false, false, false, false, recipes,
                gone, false);
        assertTrue("确认消失后应允许重做工作台", steps.stream().anyMatch(step ->
                AgentFirstIngotPrerequisites.TABLE_RECIPE.equals(step.recipe())));
        assertTrue(steps.stream().noneMatch(step -> "navigate".equals(step.action())));
    }

    @Test
    public void unloadedRememberedTableIsNotTreatedAsGone() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Recipe> recipes = woodRecipes(4, 0);
        AgentFirstIngotPrerequisites.TableMemory notLoaded =
                new AgentFirstIngotPrerequisites.TableMemory(true, false, false, false,
                        new BlockPos(-7, 70, 3));

        assertEquals("remembered_not_loaded", notLoaded.state());
        assertTrue("未加载不能推断消失", notLoaded.existsForPlanning());
        assertEquals(5, AgentFirstIngotPrerequisites.woodPlan(inventory, false, false, false,
                false, notLoaded.existsForPlanning(), recipes).planksRequired());

        List<AgentFirstIngotPrerequisites.Step> steps = AgentFirstIngotPrerequisites.deriveSteps(
                inventory, false, false, NO_FURNACE, false, false, false, false, recipes,
                notLoaded, false);
        assertTrue("未加载时应先回到记录坐标核验", steps.stream().anyMatch(step ->
                "navigate".equals(step.action())
                        && new BlockPos(-7, 70, 3).equals(step.target())));
        assertTrue(steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.TABLE_RECIPE.equals(step.recipe())));
    }

    @Test
    public void loadedButUnseenRememberedTableDoesNotLeakHiddenBlockState() {
        AgentFirstIngotPrerequisites.TableMemory hidden =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, false, false,
                        new BlockPos(3, 66, -2));

        assertEquals("没有有效视线时不能宣称原台已消失", "remembered_not_visible", hidden.state());
        assertTrue("不可见时保守视为仍可能存在", hidden.existsForPlanning());
        assertTrue(AgentFirstIngotPrerequisites.woodPlan(
                new AgentFirstIngotPrerequisites.Inventory(
                        Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false),
                false, false, false, false, hidden.existsForPlanning(), woodRecipes(4, 0))
                .planksRequired() == 5);
    }

    @Test
    public void jsonCarriesRememberedTablePositionAndWoodNetGap() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4), Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Recipe> recipes = woodRecipes(4, 0);
        AgentFirstIngotPrerequisites.TableMemory remembered =
                new AgentFirstIngotPrerequisites.TableMemory(true, true, true, true,
                        new BlockPos(10, 64, 10));
        AgentFirstIngotPrerequisites.WoodPlan plan = AgentFirstIngotPrerequisites.woodPlan(
                inventory, false, false, false, false, true, recipes);
        AgentFirstIngotPrerequisites.Result result = new AgentFirstIngotPrerequisites.Result(
                true, "", "goal-wood", "帮我收集1个铁锭", true, 1, inventory,
                new AgentFirstIngotPrerequisites.Station(0, 1, false),
                new AgentFirstIngotPrerequisites.Station(0, 0, true), NO_FURNACE,
                true, false, false, false, false, false, List.of(), List.of(), false,
                plan, remembered);

        String json = result.toJson(true);
        assertTrue(json.contains("\"remembered_crafting_table\":{\"state\":\"remembered_placed\""));
        assertTrue(json.contains("\"position\":{\"x\":10,\"y\":64,\"z\":10}"));
        assertTrue(json.contains("\"wood_chain\":{\"active\":true"));
        assertTrue(json.contains("\"next\":\"resolve_missing_logs\""));
        assertTrue(json.contains("\"missing\":{\"planks\":1,\"sticks\":2,\"logs\":1}"));
    }

    @Test
    public void knownFurnaceAvoidsReplacementUntilConfirmedGone() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:raw_iron", 1, "minecraft:coal", 1), Map.of(), 36, 36, false);
        var recipes = List.of(furnaceRecipe(inventory));
        var known = AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                true, true, true, true, recipes, AgentFirstIngotPrerequisites.TableMemory.NONE, false, true);
        assertTrue(known.stream().noneMatch(step -> AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe())
                || "place".equals(step.action()) && "minecraft:furnace".equals(step.item())
                || "smelt".equals(step.action())));
        var gone = AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                true, true, true, true, recipes, AgentFirstIngotPrerequisites.TableMemory.NONE, false, false);
        assertTrue(gone.stream().anyMatch(step -> AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe())));
    }

    @Test
    public void furnaceMaterialsAreReportedBeforeTheMaidHasAStonePickaxeOrIron() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:cobblestone", 1), Map.of(), 36, 36, false);
        var steps = AgentFirstIngotPrerequisites.deriveSteps(inventory, false, false, NO_FURNACE,
                true, false, false, false, List.of(furnaceRecipe(inventory)));
        var furnace = steps.stream().filter(step ->
                AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe())).findFirst().orElseThrow();
        assertEquals(8, furnace.needs().getFirst().required());
        assertEquals(7, furnace.needs().getFirst().missing());
        assertFalse(furnace.ready());
    }

    @Test
    public void furnaceStepReportsSevenCobblestoneShortWhenOnePresent() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:cobblestone", 1, "minecraft:raw_iron", 2,
                        "minecraft:coal", 1),
                Map.of("minecraft:stone_pickaxe", 1), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        true, true, true, true, List.of(furnaceRecipe(inventory)));

        AgentFirstIngotPrerequisites.Step furnace = steps.stream()
                .filter(step -> AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe()))
                .findFirst().orElseThrow();
        assertFalse("1 个圆石不足以制作 8 圆石熔炉", furnace.ready());
        assertEquals(7, furnace.needs().get(0).missing());
        assertEquals(8, furnace.needs().get(0).required());
        assertEquals(1, furnace.needs().get(0).available());
    }

    @Test
    public void stickStepIsListedWithExactRecipeWhenPlanksAreCraftable() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4),
                Map.of("minecraft:wooden_axe", 1), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        false, false, false, false,
                        List.of(stickRecipe(4), woodenPickaxeRecipe(4, 0)));

        AgentFirstIngotPrerequisites.Step stick = steps.stream()
                .filter(step -> AgentFirstIngotPrerequisites.STICK_RECIPE.equals(step.recipe()))
                .findFirst().orElseThrow();
        assertTrue("4 块木板应能真实制作木棍", stick.ready());
        assertEquals("minecraft:stick", stick.recipe());
        assertEquals("craft", stick.action());
        assertEquals(4, stick.count());
    }

    @Test
    public void woodenPickaxeIsTheFirstToolBeforeStonePickaxe() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:oak_planks", 4),
                Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        false, false, false, false, List.of(
                                stickRecipe(4), woodenPickaxeRecipe(4, 0),
                                recipe(AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE,
                                        "minecraft:stone_pickaxe", 1, true, false,
                                        List.of(new AgentFirstIngotPrerequisites.Need(
                                                        "minecraft:cobblestone", 3, 0),
                                                new AgentFirstIngotPrerequisites.Need(
                                                        "minecraft:stick", 2, 0)))));

        AgentFirstIngotPrerequisites.Step wooden = steps.stream()
                .filter(step -> AgentFirstIngotPrerequisites.WOODEN_PICKAXE_RECIPE
                        .equals(step.recipe()))
                .findFirst().orElseThrow();
        assertEquals("craft", wooden.action());
        assertTrue("木镐需要工作台条件", wooden.needsTable());
        assertTrue("尚缺木棍时必须同时列出真实木棍配方", steps.stream()
                .anyMatch(step -> AgentFirstIngotPrerequisites.STICK_RECIPE.equals(step.recipe())));
        assertTrue(steps.stream().noneMatch(step -> AgentFirstIngotPrerequisites
                .STONE_PICKAXE_RECIPE.equals(step.recipe())
                && step.ready()));
    }

    @Test
    public void rawIronSuppressesStickAndPickaxePrerequisites() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:raw_iron", 1, "minecraft:coal", 1, "minecraft:oak_planks", 4),
                Map.of(), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        false, false, true, true, List.of(stickRecipe(4),
                                woodenPickaxeRecipe(4, 0),
                                recipe(AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE,
                                        "minecraft:stone_pickaxe", 1, true, false,
                                        List.of(new AgentFirstIngotPrerequisites.Need(
                                                "minecraft:cobblestone", 3, 0)))));

        assertTrue("已有粗铁时不再推木棍", steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.STICK_RECIPE.equals(step.recipe())));
        assertTrue("已有粗铁时不再推木镐/石镐", steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.WOODEN_PICKAXE_RECIPE.equals(step.recipe())
                        || AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE
                        .equals(step.recipe())));
    }

    @Test
    public void emptyFurnaceSuppressesCraftAndMarksSmeltReady() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:raw_iron", 1, "minecraft:coal", 2),
                Map.of("minecraft:stone_pickaxe", 1), 36, 36, false);
        AgentFirstIngotPrerequisites.FurnaceProbe empty =
                new AgentFirstIngotPrerequisites.FurnaceProbe(1, 0, 1, 0, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, true, empty,
                        true, true, true, true, List.of(furnaceRecipe(inventory)));

        assertTrue("真实空炉可用时不再推做炉", steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe())));
        assertTrue("空炉+背包粗铁+燃料才是熔炼就绪", steps.stream().anyMatch(step ->
                "smelt".equals(step.action()) && step.ready()));
    }

    @Test
    public void nonEmptyFurnaceIsNotSmeltReadyAndIsNotReplacedByCrafting() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:raw_iron", 1, "minecraft:coal", 2),
                Map.of(), 36, 36, false);
        AgentFirstIngotPrerequisites.FurnaceProbe nonEmpty =
                new AgentFirstIngotPrerequisites.FurnaceProbe(1, 0, 0, 1, false);
        assertEquals("non_empty", nonEmpty.state());

        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, nonEmpty,
                        true, true, true, true, List.of(furnaceRecipe(inventory)));
        assertTrue("槽非空不能显示熔炼就绪", steps.stream().noneMatch(step ->
                "smelt".equals(step.action())));
        assertTrue("已有可见炉时不再推做炉", steps.stream().noneMatch(step ->
                AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe())));
        assertEquals("visible_out_of_reach",
                new AgentFirstIngotPrerequisites.FurnaceProbe(1, 1, 0, 0, false).state());
    }

    @Test
    public void workstationStatesDistinguishBackpackPlacedAndUnknown() {
        assertEquals("in_backpack", new AgentFirstIngotPrerequisites.Station(1, 0, false).state());
        assertEquals("observed_placed",
                new AgentFirstIngotPrerequisites.Station(0, 1, false).state());
        assertEquals("unknown", new AgentFirstIngotPrerequisites.Station(0, 0, true).state());
        assertEquals("none_observed",
                new AgentFirstIngotPrerequisites.Station(0, 0, false).state());
    }

    @Test
    public void jsonKeepsBackpackMainHandAndMissingCounts() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:cobblestone", 1),
                Map.of("minecraft:wooden_pickaxe", 1), 36, 36, false);
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        true, true, true, true, List.of(furnaceRecipe(inventory)));
        AgentFirstIngotPrerequisites.Result result = new AgentFirstIngotPrerequisites.Result(
                true, "", "goal-c3", "帮我收集1个铁锭", true, 1, inventory,
                new AgentFirstIngotPrerequisites.Station(0, 1, false),
                new AgentFirstIngotPrerequisites.Station(0, 0, true),
                new AgentFirstIngotPrerequisites.FurnaceProbe(0, 0, 0, 0, true),
                true, false, true, true, true, true, steps, List.of(), false);

        String json = result.toJson(true);
        assertTrue(json.contains("\"status\":\"applicable\""));
        assertTrue(json.contains("\"backpack\":{\"minecraft:cobblestone\":1}"));
        assertTrue(json.contains("\"main_hand\":{\"minecraft:wooden_pickaxe\":1}"));
        assertTrue(json.contains("\"crafting_table\":{\"in_backpack\":0,"
                + "\"observed_placed_blocks\":1,\"state\":\"observed_placed\"}"));
        assertTrue(json.contains("\"furnace\":{\"in_backpack\":0,"
                + "\"observed_placed_blocks\":0,\"state\":\"unknown\"}"));
        assertTrue(json.contains("\"furnace_states\":{\"state\":\"unknown\""));
        assertTrue(json.contains("\"missing\":7"));
        assertTrue(json.contains("\"recipe\":\"minecraft:furnace\""));
        assertTrue("最新大回执不应原样重复进前置 JSON", !json.contains("last_resource_action"));
    }

    @Test
    public void unknownMaterialCountsAreMarkedInsteadOfPretendingZero() {
        AgentFirstIngotPrerequisites.Inventory inventory = new AgentFirstIngotPrerequisites.Inventory(
                Map.of("minecraft:raw_iron", 1), Map.of(), 64, 80, true);
        AgentFirstIngotPrerequisites.Recipe unknown = new AgentFirstIngotPrerequisites.Recipe(
                AgentFirstIngotPrerequisites.FURNACE_RECIPE, "minecraft:furnace", 1, true,
                false, false, true,
                List.of(new AgentFirstIngotPrerequisites.Need("minecraft:cobblestone", 8, 0)));
        List<AgentFirstIngotPrerequisites.Step> steps =
                AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                        false, false, false, false, List.of(unknown));
        AgentFirstIngotPrerequisites.Result result = new AgentFirstIngotPrerequisites.Result(
                true, "", "goal-c3", "帮我收集1个铁锭", true, 1, inventory,
                new AgentFirstIngotPrerequisites.Station(0, 0, true),
                new AgentFirstIngotPrerequisites.Station(0, 0, true), NO_FURNACE,
                false, false, false, false, false, false, steps, List.of(), true);

        assertTrue(result.toJson(true).contains("\"count_unknown\":true"));
    }
    @Test
    public void knownUnusableFurnaceSuppressesReplacementWithoutClaimingVisibility() {
        var inventory = new AgentFirstIngotPrerequisites.Inventory(Map.of("minecraft:cobblestone", 1), Map.of(), 36, 36, false);
        var steps = AgentFirstIngotPrerequisites.deriveSteps(inventory, true, false, NO_FURNACE,
                true, true, true, true, List.of(furnaceRecipe(inventory)));
        var result = new AgentFirstIngotPrerequisites.Result(true, "", "goal", "iron", true, 1,
                inventory, new AgentFirstIngotPrerequisites.Station(0, 1, false),
                new AgentFirstIngotPrerequisites.Station(0, 0, false), NO_FURNACE,
                true, false, true, true, true, true, steps, List.of(), false);
        var memory = AgentResourceMemory.State.empty("goal", "overworld").observeResources(List.of(
                new AgentResourceMemory.Resource("station", "minecraft:furnace",
                        new net.minecraft.core.BlockPos(50, 64, 0), net.minecraft.core.BlockPos.ZERO, 1)), 1);
        var updated = AgentFirstIngotPrerequisites.withMemory(result, memory);
        assertTrue(updated.furnace().known());
        assertEquals(0, updated.furnace().observedPlaced());
        assertFalse(updated.furnaceUsable());
        assertTrue(updated.steps().stream().noneMatch(step -> "minecraft:furnace".equals(step.item())));
        assertTrue(updated.toJson(true).contains("\"known_furnace\":true"));
    }

}
