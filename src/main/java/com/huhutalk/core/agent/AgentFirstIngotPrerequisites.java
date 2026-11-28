package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 首铁目标的当前生产前置。
 *
 * <p>只在目标契约已核验、唯一需求恰为 1 个 {@code minecraft:iron_ingot} 时推导。
 * 物资数量分成女仆普通背包与主手；工作站分成背包里的方块物品、附近已观测的放置方块
 * 与未知三态。熔炉另外区分可见但不在范围、真实空炉和槽非空。材料需求和可做判断都来自
 * 服务端当前配方管理器、与 {@link AgentCraftAction} 相同的实际 plan/matches 语义以及
 * 同一份背包事实；实际消耗、放置和产出仍由既有动作入口复核。</p>
 *
 * <p>本类的纯推导部分不访问世界，便于离线测试；{@link #collect} 才读取真实背包、
 * 配方和既有有界观察。输出保持有界，并在观察被截断时提供更小的 compact JSON。</p>
 */
final class AgentFirstIngotPrerequisites {

    static boolean shouldStartCave(boolean firstIron, boolean hasRoute, boolean hasRawIron,
                                   boolean rawIronClaimed, boolean busy, boolean complete, boolean hasTool) {
        return firstIron && !hasRoute && !hasRawIron && !rawIronClaimed && !busy && !complete && hasTool;
    }

    static boolean caveControlsPlanning(boolean firstIron, AgentCaveRoute.Phase phase) {
        return firstIron && phase != null && phase != AgentCaveRoute.Phase.REPLANNING
                && phase != AgentCaveRoute.Phase.RETURN_UNVERIFIED;
    }

    static boolean needsLanding(boolean firstIron, boolean onGround, boolean inWater) {
        return firstIron && !onGround && !inWater;
    }

    static final String TARGET_ITEM = "minecraft:iron_ingot";
    static final String FURNACE_RECIPE = "minecraft:furnace";
    static final String WOODEN_PICKAXE_RECIPE = "minecraft:wooden_pickaxe";
    static final String STONE_PICKAXE_RECIPE = "minecraft:stone_pickaxe";
    static final String STICK_RECIPE = "minecraft:stick";
    static final String TABLE_RECIPE = "minecraft:crafting_table";

    private static final int MAX_MATERIAL_TYPES = 16;
    private static final int MAX_RECIPE_NEEDS = 8;
    private static final int MAX_STEPS = 6;
    private static final int MAX_COMPACT_STEPS = 4;
    private static final int MAX_UNKNOWN = 8;
    private static final String COBBLESTONE = "minecraft:cobblestone";
    private static final List<String> PLANK_RECIPES = List.of(
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
            "minecraft:jungle_planks", "minecraft:acacia_planks", "minecraft:dark_oak_planks",
            "minecraft:mangrove_planks", "minecraft:cherry_planks", "minecraft:bamboo_planks",
            "minecraft:crimson_planks", "minecraft:warped_planks");

    private AgentFirstIngotPrerequisites() {
    }

    /** 背包与主手分开计数；两侧不会合并成不可区分的“拥有”。 */
    record Inventory(Map<String, Integer> backpack, Map<String, Integer> mainHand,
                     int backpackSlotsRead, int backpackSlotsTotal, boolean truncated) {
        Inventory {
            backpack = backpack == null ? Map.of() : Map.copyOf(backpack);
            mainHand = mainHand == null ? Map.of() : Map.copyOf(mainHand);
        }

        int backpackCount(String item) {
            return bagCount(backpack, item);
        }

        int mainHandCount(String item) {
            return bagCount(mainHand, item);
        }

        private static int bagCount(Map<String, Integer> counts, String item) {
            return item == null ? 0 : Math.max(0, counts.getOrDefault(item, 0));
        }
    }

    /** 工作站三态：背包物品、已观测放置方块、未知；未知不能当作零。 */
    record Station(int inBackpack, int observedPlaced, boolean unknown, boolean known) {
        Station(int inBackpack, int observedPlaced, boolean unknown) {
            this(inBackpack, observedPlaced, unknown, false);
        }
        String state() {
            if (inBackpack > 0) {
                return "in_backpack";
            }
            if (observedPlaced > 0) {
                return "observed_placed";
            }
            return unknown ? "unknown" : "none_observed";
        }
    }

    /**
     * 熔炉工作站的更细状态：可见但不在触及范围、真实空炉、槽非空。只有真实空炉
     * 才可能让熔炼就绪；未知不能当作空炉或零。
     */
    record FurnaceProbe(int visible, int outOfReach, int emptyInReach, int nonEmptyInReach,
                        boolean unknown) {
        String state() {
            if (emptyInReach > 0) {
                return "empty_in_reach";
            }
            if (nonEmptyInReach > 0) {
                return "non_empty";
            }
            if (outOfReach > 0) {
                return "visible_out_of_reach";
            }
            return unknown ? "unknown" : "none_observed";
        }

        boolean emptyReady() {
            return emptyInReach > 0;
        }
    }

    /**
     * 当前目标最近一次真实成功放置的工作台坐标。{@code loaded=false} 表示该位置所在
     * 区块当前未加载，不能据此认为工作台消失；{@code observed=false} 表示区块虽已加载，
     * 但女仆当前没有有效视线，仍不能读取/泄露该处方块状态。只有已加载且已看到
     * {@code isTable=false} 才是有效观测确认原台已不存在，此时允许重新制作。
     */
    record TableMemory(boolean known, boolean loaded, boolean observed, boolean isTable,
                       BlockPos position, boolean unreachable) {
        TableMemory(boolean known, boolean loaded, boolean observed, boolean isTable,
                    BlockPos position) {
            this(known, loaded, observed, isTable, position, false);
        }
        static final TableMemory NONE = new TableMemory(false, false, false, false, null);

        String state() {
            if (!known) {
                return "none_remembered";
            }
            if (!loaded) {
                return "remembered_not_loaded";
            }
            if (!observed) {
                return "remembered_not_visible";
            }
            return isTable ? "remembered_placed" : "remembered_gone";
        }

        /** 未加载或不可见时保守视为仍可能存在；已加载且有效观测不是工作台才算消失。 */
        boolean existsForPlanning() {
            return !unreachable && known && (!loaded || !observed || isTable);
        }
    }

    /**
     * 木料链的当前净缺口：用真实配方结果数量、当前背包/主手数量与工作台事实计算，
     * 不把“已经存在的木板”重复算成还需要从原木制取的量。{@code active=false} 表示
     * 当前阶段不再需要木料。
     */
    record WoodPlan(boolean active, String target, int planksRequired, int planksAvailable,
                    int planksMissing, int sticksRequired, int sticksAvailable, int sticksMissing,
                    int logsNeeded, int logsAvailable, int logsMissing, boolean reachableLog) {
        static final WoodPlan NONE = new WoodPlan(false, "", 0, 0, 0, 0, 0, 0, 0, 0, 0, false);

        boolean needsWood() {
            return active && (planksMissing > 0 || sticksMissing > 0 || logsMissing > 0);
        }

        /** 下一项最相关的木料动作，供模型优先选择。 */
        String next() {
            if (!active) {
                return "none";
            }
            if (sticksMissing <= 0 && planksMissing <= 0 && logsMissing <= 0) {
                return "craft_pickaxe";
            }
            if (logsMissing > 0) {
                return reachableLog ? "gather_log" : "resolve_missing_logs";
            }
            if (sticksMissing > 0 && planksMissing <= 0) {
                return "craft_sticks";
            }
            return "craft_planks";
        }
    }

    /** 一个配方原料需求；available 只统计真实合成会消耗的背包。 */
    record Need(String item, int required, int available) {
        int missing() {
            return Math.max(0, required - available);
        }
    }

    /**
     * 当前配方事实；tableReady 是本次观察时已确认可用的工作台，ready 与
     * {@link AgentCraftAction#canCraft} 使用同一 plan/matches 判断。countUnknown
     * 表示背包被截断或原料无法明确时，缺口数量只是下界。
     */
    record Recipe(String recipe, String result, int resultCount, boolean needsTable,
                  boolean tableReady, boolean ready, boolean countUnknown, List<Need> needs) {
        Recipe {
            needs = needs == null ? List.of() : List.copyOf(needs);
        }

        int missing(String item) {
            int total = 0;
            for (Need need : needs) {
                if (need.item().equals(item)) {
                    total += need.missing();
                }
            }
            return total;
        }
    }

    /** 一项可执行前置；craft 步骤带真实配方 ID，place/gather/smelt/navigate 带动作目标。 */
    record Step(String action, String recipe, String item, int count, boolean needsTable,
                boolean tableReady, boolean ready, boolean countUnknown, List<Need> needs,
                String note, BlockPos target) {
        Step {
            needs = needs == null ? List.of() : List.copyOf(needs);
        }

        Step(String action, String recipe, String item, int count, boolean needsTable,
             boolean tableReady, boolean ready, boolean countUnknown, List<Need> needs,
             String note) {
            this(action, recipe, item, count, needsTable, tableReady, ready, countUnknown, needs,
                    note, null);
        }
    }

    record Result(boolean applicable, String reason, String goalId, String requestText,
                  boolean contractVerified, int remaining, Inventory inventory,
                  Station craftingTable, Station furnace, FurnaceProbe furnaceProbe,
                  boolean tableUsable, boolean furnaceUsable, boolean hasStoneCapablePickaxe,
                  boolean hasIronPickaxe, boolean hasFuel, boolean hasRawIron,
                  List<Step> steps, List<String> unknown, boolean truncated,
                  WoodPlan woodChain, TableMemory tableMemory) {
        Result {
            steps = steps == null ? List.of() : List.copyOf(steps);
            unknown = unknown == null ? List.of() : List.copyOf(unknown);
            woodChain = woodChain == null ? WoodPlan.NONE : woodChain;
            tableMemory = tableMemory == null ? TableMemory.NONE : tableMemory;
        }

        Result(boolean applicable, String reason, String goalId, String requestText,
               boolean contractVerified, int remaining, Inventory inventory,
               Station craftingTable, Station furnace, FurnaceProbe furnaceProbe,
               boolean tableUsable, boolean furnaceUsable, boolean hasStoneCapablePickaxe,
               boolean hasIronPickaxe, boolean hasFuel, boolean hasRawIron,
               List<Step> steps, List<String> unknown, boolean truncated) {
            this(applicable, reason, goalId, requestText, contractVerified, remaining, inventory,
                    craftingTable, furnace, furnaceProbe, tableUsable, furnaceUsable,
                    hasStoneCapablePickaxe, hasIronPickaxe, hasFuel, hasRawIron, steps, unknown,
                    truncated, WoodPlan.NONE, TableMemory.NONE);
        }

        String toJson(boolean compact) {
            StringBuilder json = new StringBuilder(compact ? 640 : 1792);
            json.append("{\"status\":\"").append(applicable ? "applicable" : "not_applicable")
                    .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason)).append('"');
            if (!applicable) {
                appendUnknown(json);
                return json.append('}').toString();
            }
            json.append(",\"goal\":{\"id\":\"").append(AgentGoalJson.escape(goalId))
                    .append("\",\"request\":\"").append(AgentGoalJson.escape(requestText))
                    .append("\",\"target_item\":\"").append(TARGET_ITEM)
                    .append("\",\"remaining\":").append(remaining)
                    .append(",\"contract\":\"").append(contractVerified ? "verified" : "unverified")
                    .append("\"}");
            json.append(",\"scope\":\"maid available backpack plus main hand; player, gap storage, ")
                    .append("world containers and creative items are excluded\"");
            appendInventory(json, compact);
            appendStations(json);
            appendChecklist(json);
            appendSteps(json, compact);
            appendMissingSummary(json);
            appendWoodChain(json);
            json.append(",\"flags\":{\"table_usable\":").append(tableUsable)
                    .append(",\"furnace_usable\":").append(furnaceUsable)
                    .append(",\"has_stone_capable_pickaxe\":").append(hasStoneCapablePickaxe)
                    .append(",\"has_iron_capable_pickaxe\":").append(hasIronPickaxe)
                    .append(",\"has_raw_iron\":").append(hasRawIron)
                    .append(",\"has_fuel\":").append(hasFuel).append('}');
            appendUnknown(json);
            if (!compact) {
                json.append(",\"semantics\":\"derived from the current server recipe manager, the ")
                        .append("same plan/matches and workstation gate as the crafting action, and ")
                        .append("the same backpack/main-hand snapshot; ingredient availability is ")
                        .append("limited to the real backpack used by crafting; every listed action ")
                        .append("still passes the existing server validation and consumption checks\"");
            }
            return json.append('}').toString();
        }

        private void appendInventory(StringBuilder json, boolean compact) {
            int limit = compact ? 6 : MAX_MATERIAL_TYPES;
            Set<String> priority = compact ? missingItems() : Set.of();
            json.append(",\"inventory\":{\"backpack\":");
            appendCounts(json, inventory.backpack(), limit, priority);
            json.append(",\"main_hand\":");
            appendCounts(json, inventory.mainHand(), compact ? 3 : MAX_MATERIAL_TYPES, priority);
            if (!compact) {
                json.append(",\"backpack_slots_read\":").append(inventory.backpackSlotsRead())
                        .append(",\"backpack_slots_total\":").append(inventory.backpackSlotsTotal())
                        .append(",\"truncated\":").append(inventory.truncated());
            }
            json.append('}');
        }

        private void appendStations(StringBuilder json) {
            json.append(",\"workstations\":{\"crafting_table\":");
            appendStation(json, craftingTable);
            json.append(",\"remembered_crafting_table\":");
            appendTableMemory(json, tableMemory);
            json.append(",\"furnace\":");
            appendStation(json, furnace);
            json.append(",\"known_furnace\":").append(furnace.known());
            json.append("},\"furnace_states\":{\"state\":\"").append(furnaceProbe.state())
                    .append("\",\"visible\":").append(furnaceProbe.visible())
                    .append(",\"visible_out_of_reach\":").append(furnaceProbe.outOfReach())
                    .append(",\"empty_in_reach\":").append(furnaceProbe.emptyInReach())
                    .append(",\"non_empty_in_reach\":").append(furnaceProbe.nonEmptyInReach())
                    .append(",\"unknown\":").append(furnaceProbe.unknown()).append('}');
        }

        private void appendChecklist(StringBuilder json) {
            json.append(",\"checklist\":{\"crafting_table\":")
                    .append(tableUsable || craftingTable.inBackpack() > 0 || craftingTable.observedPlaced() > 0 ? 1 : 0)
                    .append(",\"stone_or_better_pickaxe\":").append(hasIronPickaxe ? 1 : 0)
                    .append(",\"furnace\":")
                    .append(furnaceUsable || furnace.inBackpack() > 0 || furnace.observedPlaced() > 0 || furnace.known() ? 1 : 0)
                    .append(",\"raw_iron\":").append(hasRawIron ? 1 : 0)
                    .append(",\"fuel_present\":").append(hasFuel)
                    .append(",\"target_each\":1}");
        }

        private void appendSteps(StringBuilder json, boolean compact) {
            List<Step> shown = compact ? compactSteps() : steps;
            json.append(",\"steps\":[");
            int limit = Math.min(shown.size(), compact ? MAX_COMPACT_STEPS : MAX_STEPS);
            for (int index = 0; index < limit; index++) {
                if (index > 0) {
                    json.append(',');
                }
                Step step = shown.get(index);
                json.append("{\"action\":\"").append(AgentGoalJson.escape(step.action()))
                        .append("\",\"recipe\":");
                if (step.recipe() == null) {
                    json.append("null");
                } else {
                    json.append('"').append(AgentGoalJson.escape(step.recipe())).append('"');
                }
                json.append(",\"item\":\"").append(AgentGoalJson.escape(step.item()))
                        .append("\",\"count\":").append(step.count())
                        .append(",\"needs_table\":").append(step.needsTable())
                        .append(",\"table_ready\":").append(step.tableReady())
                        .append(",\"ready\":").append(step.ready())
                        .append(",\"count_unknown\":").append(step.countUnknown())
                        .append(",\"missing\":[");
                boolean firstMissing = true;
                for (Need need : step.needs()) {
                    int missing = need.missing();
                    if (missing <= 0) {
                        continue;
                    }
                    if (!firstMissing) {
                        json.append(',');
                    }
                    firstMissing = false;
                    json.append("{\"item\":\"").append(AgentGoalJson.escape(need.item()))
                            .append("\",\"required\":").append(need.required())
                            .append(",\"available\":").append(need.available())
                            .append(",\"missing\":").append(missing).append('}');
                }
                json.append(']');
                if (step.target() != null) {
                    json.append(",\"target\":{\"x\":").append(step.target().getX())
                            .append(",\"y\":").append(step.target().getY())
                            .append(",\"z\":").append(step.target().getZ()).append('}');
                }
                if (!compact && step.note() != null && !step.note().isBlank()) {
                    json.append(",\"note\":\"").append(AgentGoalJson.escape(step.note())).append('"');
                }
                json.append('}');
            }
            json.append(']');
        }

        /** compact 仍优先保留当前可执行步骤和真实圆石缺口，避免被长列表截掉。 */
        private List<Step> compactSteps() {
            if (steps.size() <= 3) {
                return steps;
            }
            List<Step> selected = new ArrayList<>(steps.subList(0, 3));
            for (Step step : steps) {
                if (hasMissing(step, COBBLESTONE)) {
                    if (!selected.contains(step)) {
                        selected.add(step);
                    }
                    break;
                }
            }
            return selected;
        }

        private Set<String> missingItems() {
            Set<String> missing = new TreeSet<>();
            for (Step step : steps) {
                for (Need need : step.needs()) {
                    if (need.missing() > 0) {
                        missing.add(need.item());
                    }
                }
            }
            return missing;
        }

        private void appendMissingSummary(StringBuilder json) {
            Map<String, Integer> missingByItem = new TreeMap<>();
            for (Step step : steps) {
                for (Need need : step.needs()) {
                    if (need.missing() > 0) {
                        missingByItem.merge(need.item(), need.missing(), Math::max);
                    }
                }
            }
            json.append(",\"missing_total\":[");
            boolean first = true;
            for (Map.Entry<String, Integer> entry : missingByItem.entrySet()) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append("{\"item\":\"").append(AgentGoalJson.escape(entry.getKey()))
                        .append("\",\"missing\":").append(entry.getValue()).append('}');
            }
            json.append(']');
        }

        /**
         * 木料链总缺口。数字来自当前真实配方结果数量与背包计数；{@code next} 是模型
         * 下一步最相关的木料动作，缺原木且当前不可触及时指向真实资源候选而不是等待。
         */
        private void appendWoodChain(StringBuilder json) {
            WoodPlan plan = woodChain;
            json.append(",\"wood_chain\":{\"active\":").append(plan.active())
                    .append(",\"target\":\"").append(AgentGoalJson.escape(plan.target()))
                    .append("\",\"next\":\"").append(plan.next())
                    .append("\",\"reachable_log\":").append(plan.reachableLog())
                    .append(",\"required\":{\"planks\":").append(plan.planksRequired())
                    .append(",\"sticks\":").append(plan.sticksRequired())
                    .append(",\"logs_for_missing_planks\":").append(plan.logsNeeded())
                    .append("},\"available\":{\"planks\":").append(plan.planksAvailable())
                    .append(",\"sticks\":").append(plan.sticksAvailable())
                    .append(",\"logs\":").append(plan.logsAvailable())
                    .append("},\"missing\":{\"planks\":").append(plan.planksMissing())
                    .append(",\"sticks\":").append(plan.sticksMissing())
                    .append(",\"logs\":").append(plan.logsMissing()).append("}}");
        }

        private void appendUnknown(StringBuilder json) {
            json.append(",\"unknown\":[");
            int limit = Math.min(unknown.size(), MAX_UNKNOWN);
            for (int index = 0; index < limit; index++) {
                if (index > 0) {
                    json.append(',');
                }
                json.append('"').append(AgentGoalJson.escape(unknown.get(index))).append('"');
            }
            json.append("],\"truncated\":").append(truncated);
        }
    }

    private static boolean hasMissing(Step step, String item) {
        for (Need need : step.needs()) {
            if (need.item().equals(item) && need.missing() > 0) {
                return true;
            }
        }
        return false;
    }

    private static void appendCounts(StringBuilder json, Map<String, Integer> counts, int limit,
                                     Set<String> priority) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.removeIf(entry -> entry.getValue() == null || entry.getValue() <= 0);
        entries.sort((left, right) -> {
            boolean leftPriority = priority.contains(left.getKey());
            boolean rightPriority = priority.contains(right.getKey());
            if (leftPriority != rightPriority) {
                return leftPriority ? -1 : 1;
            }
            int byCount = Integer.compare(right.getValue(), left.getValue());
            return byCount != 0 ? byCount : left.getKey().compareTo(right.getKey());
        });
        json.append('{');
        int shown = Math.min(entries.size(), limit);
        for (int index = 0; index < shown; index++) {
            if (index > 0) {
                json.append(',');
            }
            Map.Entry<String, Integer> entry = entries.get(index);
            json.append('"').append(AgentGoalJson.escape(entry.getKey()))
                    .append("\":").append(entry.getValue());
        }
        json.append('}');
    }

    private static void appendStation(StringBuilder json, Station station) {
        json.append("{\"in_backpack\":").append(station.inBackpack())
                .append(",\"observed_placed_blocks\":").append(station.observedPlaced())
                .append(",\"state\":\"").append(station.state()).append("\"}");
    }

    /**
     * 最近一次真实成功放置的工作台记忆。未加载不等同于消失，位置与三态一起输出，
     * 让模型回到附近重新核验而不是直接消耗木板再造一台。
     */
    static void appendTableMemory(StringBuilder json, TableMemory memory) {
        json.append("{\"state\":\"").append(memory.state())
                .append("\",\"known\":").append(memory.known())
                .append(",\"loaded\":").append(memory.loaded())
                .append(",\"observed\":").append(memory.observed())
                .append(",\"is_table\":").append(memory.isTable())
                .append(",\"unreachable_for_planning\":").append(memory.unreachable())
                .append(",\"position\":");
        if (memory.position() == null) {
            json.append("null");
        } else {
            json.append("{\"x\":").append(memory.position().getX())
                    .append(",\"y\":").append(memory.position().getY())
                    .append(",\"z\":").append(memory.position().getZ()).append('}');
        }
        json.append('}');
    }

    /** 目标是否适用：已核验且唯一需求恰为 1 个铁锭。 */
    static boolean appliesTo(AgentGoal goal) {
        return goal != null && singleIronIngot(goal.contract()) != null;
    }

    /**
     * 读取真实背包、已观测工作站和当前配方，形成首铁前置。只对已核验且唯一需求恰为
     * 1 个铁锭的目标生效；其它目标返回明确的 not_applicable，不猜测生产链。
     */
    static Result collect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                          AgentGoalProgress.Report report, AgentOreObservation.ResourceScan scan) {
        return collect(level, maid, goal, report, scan, null);
    }

    /**
     * 读取真实背包、已观测工作站、当前配方以及当前目标最近一次成功放置的工作台记忆，
     * 形成首铁前置。记忆只用于避免把“暂时离开视野”当成“工作台不存在”；真正消失仍以
     * 当前已加载方块状态为准。
     */
    static Result collect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                          AgentGoalProgress.Report report, AgentOreObservation.ResourceScan scan,
                          BlockPos rememberedTable) {
        if (goal == null) {
            return notApplicable("no_active_goal", null, null);
        }
        AgentGoalProgress.Contract contract = goal.contract();
        AgentGoalProgress.Requirement single = singleIronIngot(contract);
        boolean applicable = single != null;
        int remaining = applicable ? 1 : 0;
        boolean reportVerified = report != null && report.verified();
        if (report != null) {
            for (AgentGoalProgress.ItemProgress item : report.items()) {
                if (TARGET_ITEM.equals(item.itemId())) {
                    remaining = item.remaining();
                }
            }
        }
        if (!applicable) {
            return notApplicable("contract_not_single_verified_iron_ingot", goal.id(),
                    goal.requestText());
        }

        List<String> unknown = new ArrayList<>();
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            Inventory empty = new Inventory(Map.of(), mainHandCounts(maid), 0, 0, true);
            unknown.add("backpack_unavailable");
            Station table = new Station(0, 0, true);
            Station furnace = new Station(0, 0, true);
            FurnaceProbe probe = new FurnaceProbe(0, 0, 0, 0, true);
            return new Result(true, "", goal.id(), goal.requestText(), contract.isVerified(),
                    remaining, empty, table, furnace, probe, false, false, false, false, false,
                    false, List.of(), unknown, true);
        }

        int totalSlots = handler.getSlots();
        int slotsRead = Math.min(totalSlots, AgentGoalObservation.MAX_BACKPACK_SLOTS);
        boolean slotsTruncated = totalSlots > slotsRead;
        if (slotsTruncated) {
            unknown.add("backpack.more_slots");
        }
        Map<String, Integer> backpack = new TreeMap<>();
        for (int slot = 0; slot < slotsRead; slot++) {
            addCount(backpack, handler.getStackInSlot(slot));
        }
        Inventory inventory = new Inventory(backpack, mainHandCounts(maid), slotsRead,
                totalSlots, slotsTruncated);

        boolean tableUsable = AgentCraftAction.hasCraftingTable(level, maid);
        TableMemory tableMemory = tableMemory(level, maid, rememberedTable, unknown);
        if (AgentGoalService.tableUnreachableForPlanning(maid, goal, tableMemory)) {
            tableMemory = new TableMemory(tableMemory.known(), tableMemory.loaded(),
                    tableMemory.observed(), tableMemory.isTable(), tableMemory.position(), true);
        }
        int observedTables = 0;
        int observedFurnaces = 0;
        boolean scanPartial = scan == null || scan.partial();
        FurnaceProbe probe = probeFurnaces(level, maid, scan, unknown, scanPartial);
        if (scan != null) {
            for (AgentOreObservation.ResourceSample sample : scan.resources()) {
                if (!"station".equals(sample.kind())) {
                    continue;
                }
                if ("minecraft:crafting_table".equals(sample.id())) {
                    observedTables++;
                } else if ("minecraft:furnace".equals(sample.id())) {
                    observedFurnaces++;
                }
            }
        }
        if (scanPartial) {
            unknown.add("workstations.partial_scan");
        }
        boolean tableUnknown = observedTables == 0
                && inventory.backpackCount("minecraft:crafting_table") == 0 && scanPartial
                && !tableMemory.known();
        boolean furnaceUnknown = observedFurnaces == 0
                && inventory.backpackCount("minecraft:furnace") == 0 && scanPartial
                && probe.emptyInReach() == 0 && probe.nonEmptyInReach() == 0
                && probe.outOfReach() == 0;
        Station table = new Station(inventory.backpackCount("minecraft:crafting_table"),
                observedTables, tableUnknown);
        Station furnace = new Station(inventory.backpackCount("minecraft:furnace"),
                observedFurnaces, furnaceUnknown);

        boolean hasStoneCapablePickaxe = hasToolFor(handler, maid, Blocks.STONE);
        boolean hasIronPickaxe = hasToolFor(handler, maid, Blocks.IRON_ORE);
        boolean hasFuel = hasFuel(handler);
        // 真实熔炼只从普通背包取料；主手粗铁单独展示，但不冒充已就绪的熔炼输入。
        boolean hasRawIron = inventory.backpackCount("minecraft:raw_iron") > 0;

        List<Recipe> recipes = new ArrayList<>(6);
        addRecipe(recipes, level, tableUsable, handler, slotsTruncated, TABLE_RECIPE);
        addRecipe(recipes, level, tableUsable, handler, slotsTruncated, STICK_RECIPE);
        addRecipe(recipes, level, tableUsable, handler, slotsTruncated, WOODEN_PICKAXE_RECIPE);
        addRecipe(recipes, level, tableUsable, handler, slotsTruncated, STONE_PICKAXE_RECIPE);
        addPlankRecipe(recipes, level, tableUsable, handler, slotsTruncated);
        addRecipe(recipes, level, tableUsable, handler, slotsTruncated, FURNACE_RECIPE);
        if (!hasCoreRecipes(recipes)) {
            unknown.add("recipes.missing_first_ingot_recipe");
        }
        if (!reportVerified) {
            unknown.add("progress.unverified");
        }

        boolean furnaceUsable = probe.emptyReady();
        WoodPlan woodChain = woodPlan(inventory, tableUsable, hasStoneCapablePickaxe,
                hasIronPickaxe, hasRawIron, tableMemory.existsForPlanning(), recipes);
        boolean reachableLog = hasReachableLog(maid, scan);
        woodChain = withReachableLog(woodChain, reachableLog);
        List<Step> steps = deriveSteps(inventory, tableUsable, furnaceUsable, probe,
                hasStoneCapablePickaxe, hasIronPickaxe, hasFuel, hasRawIron, recipes,
                tableMemory, reachableLog, false);
        return new Result(true, "", goal.id(), goal.requestText(), contract.isVerified(),
                Math.max(0, remaining), inventory, table, furnace, probe, tableUsable,
                furnaceUsable, hasStoneCapablePickaxe, hasIronPickaxe, hasFuel, hasRawIron,
                steps, unknown, slotsTruncated || scanPartial, woodChain, tableMemory);
    }

    /** Apply the observation boundary's verified memory without collecting world data again. */
    static Result withMemory(Result result, AgentResourceMemory.State memory) {
        boolean known = memory != null && memory.matching("station").stream()
                .anyMatch(resource -> "minecraft:furnace".equals(resource.id()));
        Station furnace = result.furnace();
        Station updated = new Station(furnace.inBackpack(), furnace.observedPlaced(), furnace.unknown(), known);
        List<Step> steps = known ? result.steps().stream().filter(step ->
                !("minecraft:furnace".equals(step.item())
                        && ("craft".equals(step.action()) || "place".equals(step.action())))).toList()
                : result.steps();
        return new Result(result.applicable(), result.reason(), result.goalId(), result.requestText(),
                result.contractVerified(), result.remaining(), result.inventory(), result.craftingTable(),
                updated, result.furnaceProbe(), result.tableUsable(), result.furnaceUsable(),
                result.hasStoneCapablePickaxe(), result.hasIronPickaxe(), result.hasFuel(), result.hasRawIron(),
                steps, result.unknown(), result.truncated(), result.woodChain(), result.tableMemory());
    }

    /**
     * 用当前世界读数构造工作台记忆；未加载不等同于消失，已加载但当前没有有效视线也
     * 不读取隐蔽方块状态。只有站在可见处看到实际方块后才确认还在或已消失。
     */
    private static TableMemory tableMemory(ServerLevel level, EntityMaid maid, BlockPos remembered,
                                           List<String> unknown) {
        if (remembered == null) {
            return TableMemory.NONE;
        }
        boolean loaded = level.isInWorldBounds(remembered) && level.hasChunkAt(remembered);
        if (!loaded) {
            unknown.add("workstations.remembered_table_not_loaded");
            return new TableMemory(true, false, false, false, remembered.immutable());
        }
        boolean visible = maid != null
                && AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), remembered);
        if (!visible) {
            unknown.add("workstations.remembered_table_not_visible");
            return new TableMemory(true, true, false, false, remembered.immutable());
        }
        boolean isTable = level.getBlockState(remembered).is(Blocks.CRAFTING_TABLE);
        return new TableMemory(true, true, true, isTable, remembered.immutable());
    }

    /** 当前是否有一根已加载、可见且在真实触及距离内的原木。 */
    private static boolean hasReachableLog(EntityMaid maid, AgentOreObservation.ResourceScan scan) {
        if (maid == null || scan == null) {
            return false;
        }
        double reachSqr = AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH;
        Vec3 eye = maid.getEyePosition();
        for (AgentOreObservation.ResourceSample sample : scan.resources()) {
            if ("log".equals(sample.kind())
                    && eye.distanceToSqr(Vec3.atCenterOf(sample.position())) <= reachSqr) {
                return true;
            }
        }
        return false;
    }

    private static WoodPlan withReachableLog(WoodPlan plan, boolean reachableLog) {
        if (plan == null || plan.reachableLog() == reachableLog) {
            return plan;
        }
        return new WoodPlan(plan.active(), plan.target(), plan.planksRequired(),
                plan.planksAvailable(), plan.planksMissing(), plan.sticksRequired(),
                plan.sticksAvailable(), plan.sticksMissing(), plan.logsNeeded(),
                plan.logsAvailable(), plan.logsMissing(), reachableLog);
    }

    /**
     * 只读取已加载、可见且已在触及范围内的熔炉方块实体槽：区分空炉、槽非空和仅可见。
     */
    private static FurnaceProbe probeFurnaces(ServerLevel level, EntityMaid maid,
                                               AgentOreObservation.ResourceScan scan,
                                               List<String> unknown, boolean scanPartial) {
        int visible = 0;
        int outOfReach = 0;
        int empty = 0;
        int nonEmpty = 0;
        if (scan != null) {
            double reach = AgentResourceAction.MAX_REACH;
            for (AgentOreObservation.ResourceSample sample : scan.resources()) {
                if (!"station".equals(sample.kind())
                        || !"minecraft:furnace".equals(sample.id())) {
                    continue;
                }
                visible++;
                if (maid.getEyePosition().distanceToSqr(sample.position().getCenter())
                        > reach * reach) {
                    outOfReach++;
                    continue;
                }
                if (!level.hasChunkAt(sample.position())) {
                    unknown.add("furnace.state_unavailable");
                    continue;
                }
                if (!(level.getBlockEntity(sample.position())
                        instanceof AbstractFurnaceBlockEntity furnace)) {
                    unknown.add("furnace.state_unavailable");
                    continue;
                }
                boolean slotsEmpty = furnace.getItem(AgentFurnaceAction.INPUT_SLOT).isEmpty()
                        && furnace.getItem(AgentFurnaceAction.FUEL_SLOT).isEmpty()
                        && furnace.getItem(AgentFurnaceAction.OUTPUT_SLOT).isEmpty();
                if (slotsEmpty) {
                    empty++;
                } else {
                    nonEmpty++;
                }
            }
        }
        boolean visibilityUnknown = visible == 0 && scanPartial;
        return new FurnaceProbe(visible, outOfReach, empty, nonEmpty, visibilityUnknown);
    }

    /**
     * 纯推导：只根据背包/主手计数、工作站事实和已解析配方给出未满足前置。
     *
     * <p>没有可用的挖石镐时先补木镐链；木棍只在木镐/石镐实际缺它时推荐。背包已有
     * 粗铁时不再推荐木棍或镐。熔炉只在确有粗铁或已有可挖铁镐时进入当前链，且真实
     * 空炉、背包粗铁和燃料同时满足才标记熔炼就绪。</p>
     */
    static List<Step> deriveSteps(Inventory inventory, boolean tableUsable,
                                  boolean furnaceUsable, FurnaceProbe furnaceProbe,
                                  boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                                  boolean hasFuel, boolean hasRawIron, List<Recipe> recipes) {
        return deriveSteps(inventory, tableUsable, furnaceUsable, furnaceProbe,
                hasStoneCapablePickaxe, hasIronPickaxe, hasFuel, hasRawIron, recipes,
                TableMemory.NONE, false);
    }

    /**
     * 带工作台记忆与真实可达原木事实的推导。已记录的台未加载时先建议回到记录坐标
     * 核验，不消耗木板重做；只有当前已加载观测确认那里已经不是工作台才允许重建。
     */
    static List<Step> deriveSteps(Inventory inventory, boolean tableUsable,
                                  boolean furnaceUsable, FurnaceProbe furnaceProbe,
                                  boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                                  boolean hasFuel, boolean hasRawIron, List<Recipe> recipes,
                                  TableMemory tableMemory, boolean reachableLog) {
        return deriveSteps(inventory, tableUsable, furnaceUsable, furnaceProbe, hasStoneCapablePickaxe,
                hasIronPickaxe, hasFuel, hasRawIron, recipes, tableMemory, reachableLog, false);
    }

    static List<Step> deriveSteps(Inventory inventory, boolean tableUsable,
                                  boolean furnaceUsable, FurnaceProbe furnaceProbe,
                                  boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                                  boolean hasFuel, boolean hasRawIron, List<Recipe> recipes,
                                  TableMemory tableMemory, boolean reachableLog, boolean knownFurnace) {
        Map<String, Recipe> byId = new LinkedHashMap<>();
        if (recipes != null) {
            for (Recipe recipe : recipes) {
                if (recipe != null) {
                    byId.put(recipe.recipe(), recipe);
                }
            }
        }
        Recipe tableRecipe = byId.get(TABLE_RECIPE);
        Recipe stickRecipe = byId.get(STICK_RECIPE);
        Recipe woodenPickaxe = byId.get(WOODEN_PICKAXE_RECIPE);
        Recipe stonePickaxe = byId.get(STONE_PICKAXE_RECIPE);
        Recipe furnaceRecipe = byId.get(FURNACE_RECIPE);
        Recipe plankRecipe = firstPlankRecipe(recipes);
        TableMemory memory = tableMemory == null ? TableMemory.NONE : tableMemory;

        int tableItems = inventory == null ? 0 : inventory.backpackCount("minecraft:crafting_table");
        int furnaceItems = inventory == null ? 0 : inventory.backpackCount("minecraft:furnace");
        int backpackRawIron = inventory == null ? 0
                : inventory.backpackCount("minecraft:raw_iron");
        int anyRawIron = inventory == null ? 0
                : inventory.backpackCount("minecraft:raw_iron")
                + inventory.mainHandCount("minecraft:raw_iron");
        FurnaceProbe probe = furnaceProbe == null
                ? new FurnaceProbe(0, 0, 0, 0, true) : furnaceProbe;
        WoodPlan plan = withReachableLog(woodPlan(inventory, tableUsable,
                hasStoneCapablePickaxe, hasIronPickaxe, hasRawIron,
                memory.existsForPlanning(), recipes), reachableLog);

        List<Step> steps = new ArrayList<>();
        if (!tableUsable) {
            if (tableItems > 0) {
                steps.add(new Step("place", null, "minecraft:crafting_table", 1,
                        false, false, true, false, List.of(),
                        "a real crafting table item is in the backpack; place it before 3x3 recipes"));
            } else if (memory.existsForPlanning() && memory.position() != null) {
                String note = memory.isTable() && memory.observed()
                        ? "the remembered crafting table is still visible at this position; return to "
                        + "it instead of spending planks on another table"
                        : "the last placed crafting table is not confirmed from here (unloaded or "
                        + "out of sight), so it is not confirmed gone; return to this position to "
                        + "verify before crafting another";
                steps.add(new Step("navigate", null, "minecraft:crafting_table", 1,
                        false, false, true, false, List.of(), note, memory.position()));
            } else if (tableRecipe != null) {
                steps.add(craftStep(tableRecipe,
                        "crafting table is required before pickaxe or furnace"));
            }
        }

        // 有粗铁时不再补镐/木棍；否则先补能挖石头的镐，再补能挖铁的镐。
        if (anyRawIron <= 0 && !hasIronPickaxe) {
            Recipe neededPickaxe = !hasStoneCapablePickaxe ? woodenPickaxe : stonePickaxe;
            if (plan.active() && plan.logsMissing() > 0 && reachableLog) {
                steps.add(new Step("gather", null, "minecraft:log", plan.logsMissing(),
                        false, true, true, false, List.of(),
                        "a visible log is within reach; the current wood chain still needs "
                        + plan.planksMissing() + " planks and " + plan.sticksMissing()
                        + " sticks, so gather before spending planks on a workstation", null));
            }
            if (plan.active() && plan.planksMissing() > 0 && plankRecipe != null
                    && plankRecipe.ready()) {
                steps.add(craftStep(plankRecipe,
                        "the current wood chain still needs " + plan.planksMissing()
                        + " planks; crafting all planks into a table would leave the pickaxe short"));
            }
            if (plan.active() && plan.sticksMissing() > 0 && stickRecipe != null
                    && stickRecipe.ready()) {
                steps.add(craftStep(stickRecipe,
                        "sticks are actually missing for the next pickaxe; this recipe shapes in the 2x2 grid"));
            }
            if (neededPickaxe != null) {
                String note = neededPickaxe.recipe().equals(WOODEN_PICKAXE_RECIPE)
                        ? "a wooden pickaxe is the first tool that can mine stone; 3x3 recipe needs the table"
                        : "a stone pickaxe is required to mine iron ore; 3x3 recipe needs the table";
                steps.add(craftStep(neededPickaxe, note));
            }
        }

        boolean furnaceObserved = probe.visible() > 0 || knownFurnace;
        if (!furnaceUsable) {
            if (!furnaceObserved && furnaceItems > 0) {
                steps.add(new Step("place", null, "minecraft:furnace", 1,
                        false, false, true, false, List.of(),
                        "a real furnace item is in the backpack; place it before smelting"));
            } else if (!furnaceObserved && furnaceRecipe != null) {
                steps.add(craftStep(furnaceRecipe,
                        "a furnace is required to turn raw iron into an iron ingot"));
            }
        }
        if (furnaceUsable && backpackRawIron > 0 && hasFuel) {
            steps.add(new Step("smelt", null, "minecraft:raw_iron", 1, false, true, true,
                    false, List.of(), "an actually empty furnace in reach, backpack raw iron and "
                    + "fuel are confirmed; the action still validates the empty slots and recipe"));
        } else if (backpackRawIron <= 0 && hasIronPickaxe) {
            steps.add(new Step("gather", null, "minecraft:iron_ore", 1, false, true, true,
                    false, List.of(), "a suitable pickaxe is available; gather a visible iron ore block"));
        }
        // 可实际制作的步骤优先展示；稳定排序保留同一优先级内的生产链顺序。
        steps.sort((left, right) -> Boolean.compare(right.ready(), left.ready()));
        if (steps.size() > MAX_STEPS) {
            steps = new ArrayList<>(steps.subList(0, MAX_STEPS));
        }
        return List.copyOf(steps);
    }

    /**
     * 用真实配方结果数量与当前背包计数计算木料链净缺口。共享中间品只按未满足的
     * 木棍/木镐再次折算，不会把已有木板重复算成原木需求；工作台只有在确实需要新做
     * 且没有可核验记忆时才占用 4 块木板。
     */
    static WoodPlan woodPlan(Inventory inventory, boolean tableUsable,
                             boolean hasStoneCapablePickaxe, boolean hasIronPickaxe,
                             boolean hasRawIron, boolean tableRemembered, List<Recipe> recipes) {
        Map<String, Recipe> byId = new LinkedHashMap<>();
        if (recipes != null) {
            for (Recipe recipe : recipes) {
                if (recipe != null) {
                    byId.put(recipe.recipe(), recipe);
                }
            }
        }
        int anyRawIron = inventory == null ? 0
                : inventory.backpackCount("minecraft:raw_iron")
                + inventory.mainHandCount("minecraft:raw_iron");
        boolean needPickaxe = anyRawIron <= 0 && !hasIronPickaxe;
        Recipe pickaxe = !needPickaxe ? null
                : hasStoneCapablePickaxe ? byId.get(STONE_PICKAXE_RECIPE)
                : byId.get(WOODEN_PICKAXE_RECIPE);
        if (pickaxe == null) {
            return WoodPlan.NONE;
        }

        int planksAvailable = planksCount(inventory);
        int sticksAvailable = inventory == null ? 0 : inventory.backpackCount("minecraft:stick");
        int logsAvailable = logsCount(inventory);
        int sticksRequired = requiredFor(pickaxe, true);
        int sticksMissing = Math.max(0, sticksRequired - sticksAvailable);

        Recipe stickRecipe = byId.get(STICK_RECIPE);
        int stickResult = stickRecipe == null ? 4 : Math.max(1, stickRecipe.resultCount());
        int stickCrafts = ceilDiv(sticksMissing, stickResult);
        int stickPlanks = stickRecipe == null ? 0 : requiredFor(stickRecipe, false) * stickCrafts;
        int pickaxePlanks = requiredFor(pickaxe, false);
        int tableItems = inventory == null ? 0 : inventory.backpackCount("minecraft:crafting_table");
        boolean tableNeedsCraft = !tableUsable && tableItems <= 0 && !tableRemembered;
        int tablePlanks = tableNeedsCraft ? requiredFor(byId.get(TABLE_RECIPE), false) : 0;

        int planksRequired = pickaxePlanks + stickPlanks + tablePlanks;
        int planksMissing = Math.max(0, planksRequired - planksAvailable);
        Recipe plankRecipe = firstPlankRecipe(recipes);
        int plankResult = plankRecipe == null ? 4 : Math.max(1, plankRecipe.resultCount());
        int logsNeeded = ceilDiv(planksMissing, plankResult);
        int logsMissing = Math.max(0, logsNeeded - logsAvailable);
        return new WoodPlan(true, pickaxe.result(), planksRequired, planksAvailable, planksMissing,
                sticksRequired, sticksAvailable, sticksMissing, logsNeeded, logsAvailable,
                logsMissing, false);
    }

    private static int ceilDiv(int value, int divisor) {
        return value <= 0 ? 0 : (value + divisor - 1) / divisor;
    }

    /** 配方里对应木板（任意树种）或木棍的真实需求数量。 */
    private static int requiredFor(Recipe recipe, boolean sticks) {
        if (recipe == null) {
            return 0;
        }
        int total = 0;
        for (Need need : recipe.needs()) {
            if (sticks ? "minecraft:stick".equals(need.item()) : isPlanks(need.item())) {
                total += need.required();
            }
        }
        return total;
    }

    private static int planksCount(Inventory inventory) {
        if (inventory == null) {
            return 0;
        }
        int total = 0;
        for (Map.Entry<String, Integer> entry : inventory.backpack().entrySet()) {
            if (isPlanks(entry.getKey())) {
                total += Math.max(0, entry.getValue());
            }
        }
        return total;
    }

    private static int logsCount(Inventory inventory) {
        if (inventory == null) {
            return 0;
        }
        int total = 0;
        for (Map.Entry<String, Integer> entry : inventory.backpack().entrySet()) {
            if (isLog(entry.getKey())) {
                total += Math.max(0, entry.getValue());
            }
        }
        return total;
    }

    private static boolean isPlanks(String item) {
        return item != null && item.endsWith("_planks");
    }

    private static boolean isLog(String item) {
        return item != null && (item.endsWith("_log") || item.endsWith("_wood")
                || item.endsWith("_stem") || item.endsWith("_hyphae"));
    }

    private static Recipe firstPlankRecipe(List<Recipe> recipes) {
        if (recipes == null) {
            return null;
        }
        for (Recipe recipe : recipes) {
            if (recipe != null && PLANK_RECIPES.contains(recipe.recipe())) {
                return recipe;
            }
        }
        return null;
    }

    private static Step craftStep(Recipe recipe, String note) {
        return new Step("craft", recipe.recipe(), recipe.result(), recipe.resultCount(),
                recipe.needsTable(), recipe.tableReady(), recipe.ready(), recipe.countUnknown(),
                recipe.needs(), note);
    }

    private static AgentGoalProgress.Requirement singleIronIngot(AgentGoalProgress.Contract contract) {
        if (contract == null || !contract.isVerified() || contract.requirements().size() != 1) {
            return null;
        }
        AgentGoalProgress.Requirement requirement = contract.requirements().get(0);
        return TARGET_ITEM.equals(requirement.itemId()) && requirement.count() == 1
                ? requirement : null;
    }

    private static Result notApplicable(String reason, String goalId, String requestText) {
        return new Result(false, reason, goalId == null ? "" : goalId,
                requestText == null ? "" : requestText, false, 0,
                new Inventory(Map.of(), Map.of(), 0, 0, false),
                new Station(0, 0, true), new Station(0, 0, true),
                new FurnaceProbe(0, 0, 0, 0, true), false, false,
                false, false, false, false, List.of(), List.of(), false);
    }

    private static Map<String, Integer> mainHandCounts(EntityMaid maid) {
        Map<String, Integer> counts = new TreeMap<>();
        if (maid != null) {
            addCount(counts, maid.getMainHandItem());
        }
        return counts;
    }

    private static void addCount(Map<String, Integer> counts, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        counts.merge(id, stack.getCount(), AgentFirstIngotPrerequisites::addCapped);
    }

    private static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    private static boolean hasToolFor(IItemHandler handler, EntityMaid maid,
                                      net.minecraft.world.level.block.Block block) {
        if (maid != null && isCorrectToolFor(maid.getMainHandItem(), block)) {
            return true;
        }
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            if (isCorrectToolFor(handler.getStackInSlot(slot), block)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCorrectToolFor(ItemStack stack,
                                            net.minecraft.world.level.block.Block block) {
        return stack != null && !stack.isEmpty()
                && stack.isCorrectToolForDrops(block.defaultBlockState());
    }

    private static boolean hasFuel(IItemHandler handler) {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && AbstractFurnaceBlockEntity.isFuel(stack)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCoreRecipes(List<Recipe> recipes) {
        boolean table = false;
        boolean stick = false;
        boolean wooden = false;
        boolean stone = false;
        boolean furnace = false;
        for (Recipe recipe : recipes) {
            if (TABLE_RECIPE.equals(recipe.recipe())) {
                table = true;
            } else if (STICK_RECIPE.equals(recipe.recipe())) {
                stick = true;
            } else if (WOODEN_PICKAXE_RECIPE.equals(recipe.recipe())) {
                wooden = true;
            } else if (STONE_PICKAXE_RECIPE.equals(recipe.recipe())) {
                stone = true;
            } else if (FURNACE_RECIPE.equals(recipe.recipe())) {
                furnace = true;
            }
        }
        return table && stick && wooden && stone && furnace;
    }

    private static void addRecipe(List<Recipe> recipes, ServerLevel level, boolean tableUsable,
                                  IItemHandler handler, boolean slotsTruncated, String id) {
        Recipe recipe = recipe(level, tableUsable, handler, slotsTruncated, id);
        if (recipe != null) {
            recipes.add(recipe);
        }
    }

    /**
     * 选一个与当前实际原料匹配的木板配方：优先已经真实可制作的，其次至少原料有库存的。
     * 这样缺木板时前置能给出可执行配方，而不是凭固定木板类型猜测。
     */
    private static void addPlankRecipe(List<Recipe> recipes, ServerLevel level, boolean tableUsable,
                                       IItemHandler handler, boolean slotsTruncated) {
        Recipe fallback = null;
        for (String path : PLANK_RECIPES) {
            Recipe candidate = recipe(level, tableUsable, handler, slotsTruncated, path);
            if (candidate == null) {
                continue;
            }
            if (candidate.ready()) {
                recipes.add(candidate);
                return;
            }
            if (fallback == null) {
                for (Need need : candidate.needs()) {
                    if (need.available() > 0) {
                        fallback = candidate;
                        break;
                    }
                }
            }
        }
        if (fallback != null) {
            recipes.add(fallback);
        }
    }

    /**
     * 从服务端当前配方数据读取一个首铁配方，并按真实背包事实解析原料需求。ready 与
     * {@link AgentCraftAction#canCraft} 共用实际 plan/matches 和工作台门槛。
     */
    private static Recipe recipe(ServerLevel level, boolean tableUsable, IItemHandler handler,
                                 boolean slotsTruncated, String recipePath) {
        ResourceLocation id = ResourceLocation.tryParse(recipePath);
        if (id == null) {
            return null;
        }
        RecipeHolder<?> holder = level.getRecipeManager().byKey(id).orElse(null);
        if (holder == null || !(holder.value() instanceof CraftingRecipe recipe)) {
            return null;
        }
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result.isEmpty()) {
            return null;
        }
        int slotsToRead = Math.min(handler.getSlots(), AgentGoalObservation.MAX_BACKPACK_SLOTS);
        Map<String, int[]> merged = new LinkedHashMap<>();
        boolean ambiguous = false;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient == null || ingredient.isEmpty()) {
                continue;
            }
            String representative = null;
            int available = 0;
            for (int slot = 0; slot < slotsToRead; slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty() || !ingredient.test(stack)) {
                    continue;
                }
                if (representative == null) {
                    representative = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                }
                available += stack.getCount();
            }
            if (representative == null) {
                ItemStack[] candidates = ingredient.getItems();
                if (candidates.length == 0) {
                    ambiguous = true;
                    continue;
                }
                representative = BuiltInRegistries.ITEM.getKey(candidates[0].getItem()).toString();
            }
            int[] entry = merged.get(representative);
            if (entry == null) {
                merged.put(representative, new int[]{1, available});
            } else {
                entry[0]++;
                entry[1] = Math.min(entry[1], available);
            }
        }
        List<Need> needs = new ArrayList<>(Math.min(merged.size(), MAX_RECIPE_NEEDS));
        for (Map.Entry<String, int[]> entry : merged.entrySet()) {
            if (needs.size() >= MAX_RECIPE_NEEDS) {
                break;
            }
            needs.add(new Need(entry.getKey(), entry.getValue()[0], entry.getValue()[1]));
        }
        boolean missing = needs.stream().anyMatch(need -> need.missing() > 0);
        boolean countUnknown = ambiguous || (slotsTruncated && missing);
        boolean ready = AgentCraftAction.canCraft(level, handler, recipe, tableUsable);
        String resultId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
        return new Recipe(recipePath, resultId, result.getCount(),
                AgentCraftAction.needsTable(recipe), tableUsable, ready, countUnknown, needs);
    }
}
