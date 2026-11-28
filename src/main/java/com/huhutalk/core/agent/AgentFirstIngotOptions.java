package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 首铁目标的当轮可执行动作清单。
 *
 * <p>把已经由前置推导、资源可触及判定、探挖守卫和放置选址确认过的少量事实，转成
 * {@link AgentBackgroundPlanner#parseDecision} 可直接解析的完整动作对象。模型只看这一小段
 * 就能复制一个合法选择，不必在互相冲突的长观察里自己拼参数。本类不执行任何动作，也不
 * 替代服务器复核：每个输出仍走既有动作入口的校验、消耗和回执。</p>
 *
 * <p>{@link #derive} 只做纯推导，便于离线测试；{@link #collect} 才读取真实背包燃料与
 * 已观测空炉坐标，并复用同一轮观察里已经算出的候选。不会为生成清单重扫世界，也不会
 * 输出未核实坐标、隐藏方块或“有镐就等于资源可采”的结论。</p>
 */
final class AgentFirstIngotOptions {

    /** 单轮最多展示的动作数；清单本身很短，compact 输出不需要另行裁剪。 */
    enum WoodStep {
        APPROACH_LOG("approach_known_log"), OBSERVE_LOG("observe_blocked_log"),
        SEARCH_LOGS("search_for_logs"), RETURN_TO_SURFACE("return_to_surface");

        private final String id;

        WoodStep(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }

        static WoodStep from(JsonObject option) {
            if (!option.has("wood_step")) return null;
            String id = option.get("wood_step").getAsString();
            for (WoodStep step : values()) {
                if (step.id.equals(id)) return step;
            }
            return null;
        }
    }

    static final int MAX_OPTIONS = 6;
    private static final int MAX_FUEL_SLOTS = AgentGoalObservation.MAX_BACKPACK_SLOTS;
    private static final int MAX_EMPTY_FURNACES = 2;
    private static final String RAW_IRON = "minecraft:raw_iron";
    private static final String CRAFTING_TABLE = "minecraft:crafting_table";
    private static final String FURNACE = "minecraft:furnace";

    private AgentFirstIngotOptions() {
    }

    /** 一个完整动作对象；{@code json} 已是可被现有 parser 解析的独立 JSON。 */
    record Option(String action, String json) {
    }

    /**
     * 当轮清单。{@code applicable=false} 表示当前目标不是已核验的单铁锭目标；
     * {@code applicable=true} 且 {@code options} 为空表示确实没有可直接执行的动作。
     */
    record Result(boolean applicable, String reason, List<Option> options, boolean truncated) {
        Result {
            options = options == null ? List.of() : List.copyOf(options);
        }

        String status() {
            if (!applicable) {
                return "unavailable";
            }
            return options.isEmpty() ? "empty" : "available";
        }

        String toJson() {
            StringBuilder json = new StringBuilder(768);
            json.append("{\"status\":\"").append(status())
                    .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason)).append('"');
            if (applicable) {
                json.append(",\"options\":[");
                for (int index = 0; index < options.size(); index++) {
                    if (index > 0) {
                        json.append(',');
                    }
                    json.append(options.get(index).json());
                }
                json.append("],\"truncated\":").append(truncated)
                        .append(",\"semantics\":\"recommended options; supported explicit intents may name independently known targets; ")
                        .append("the server verifies authorization and execution conditions, and never executes ")
                        .append("one on the model's behalf\"");
            }
            return json.append('}').toString();
        }
    }

    static Result preflight(Result result, AgentScoutRoutes routes, AgentResourceMemory.State memory) {
        if (!result.applicable()) return result;
        List<Option> direct = new ArrayList<>();
        List<Option> relays = new ArrayList<>();
        Set<BlockPos> targets = new HashSet<>();
        Set<BlockPos> directPositions = new HashSet<>();
        Set<BlockPos> relayPositions = new HashSet<>();
        boolean blockedWoodReturn = false;
        for (Option option : result.options()) {
            if (!"navigate".equals(option.action())) {
                direct.add(option);
                continue;
            }
            JsonObject object = JsonParser.parseString(option.json()).getAsJsonObject();
            BlockPos target = new BlockPos(object.get("x").getAsInt(), object.get("y").getAsInt(),
                    object.get("z").getAsInt());
            WoodStep wood = WoodStep.from(object);
            if (!targets.add(target)) continue;
            if (routes.reachable(target)) {
                direct.add(option);
                directPositions.add(target);
            } else if (wood == WoodStep.RETURN_TO_SURFACE) {
                blockedWoodReturn = true;
            } else {
                BlockPos relay = routes.relay(target, memory);
                if (relay != null && relayPositions.add(relay)) {
                    String why = "reachable relay toward the original destination; reobserve after arrival";
                    relays.add(wood == null ? scoutNavigate(relay, why) : woodNavigate(relay, wood, true, why));
                }
            }
        }
        relays.removeIf(option -> {
            JsonObject object = JsonParser.parseString(option.json()).getAsJsonObject();
            return directPositions.contains(new BlockPos(object.get("x").getAsInt(),
                    object.get("y").getAsInt(), object.get("z").getAsInt()));
        });
        direct.addAll(relays);
        boolean truncated = result.truncated() || direct.size() > MAX_OPTIONS;
        if (direct.size() > MAX_OPTIONS) direct = new ArrayList<>(direct.subList(0, MAX_OPTIONS));
        String emptyReason = blockedWoodReturn ? "wood_surface_route_unreachable" : "no_executable_action";
        return new Result(true, direct.isEmpty() ? emptyReason : truncated ? "option_limit" : "", direct, truncated);
    }

    static Result explore(Result result, BlockPos candidate) {
        if ("wood_surface_route_unreachable".equals(result.reason())) return result;
        return new Result(true, "", List.of(scoutNavigate(candidate,
                "this foothold passed the current native path check; reobserve after arrival")), result.truncated());
    }

    static Result withRecovery(Result result, BlockPos target) {
        if (target == null || !result.applicable()) return result;
        List<Option> options = new ArrayList<>(result.options());
        options.add(0, new Option("recover_navigation", "{\"action\":\"recover_navigation\",\"x\":" + target.getX()
                + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ() + "}"));
        boolean truncated = result.truncated() || options.size() > MAX_OPTIONS;
        if (options.size() > MAX_OPTIONS) options = new ArrayList<>(options.subList(0, MAX_OPTIONS));
        return new Result(true, truncated ? "option_limit" : "", options, truncated);
    }

    /** Recommend only an independently reachable observation stand for a retained blocked log. */
    static Option blockedLogRelay(BlockPos origin, AgentScoutObservation.Scan scout,
                                  AgentResourceMemory.State memory, List<AgentResourceMemory.Resource> blocked,
                                  AgentScoutRoutes routes) {
        for (var resource : blocked) {
            var candidates = new java.util.LinkedHashSet<BlockPos>();
            candidates.add(resource.stand());
            if (scout != null) {
                for (var approach : scout.approaches()) {
                    if (resource.position().equals(approach.resource())) candidates.add(approach.stand());
                }
                candidates.addAll(AgentScoutObservation.relayCandidates(scout, origin, resource.position(), memory, 4));
                scout.footholds().stream().map(AgentScoutObservation.Foothold::position)
                        .filter(pos -> pos != null && !pos.equals(origin)
                                && pos.distSqr(resource.position()) + 1.0D < origin.distSqr(resource.position()))
                        .sorted(Comparator.comparingDouble(pos -> pos.distSqr(resource.position())))
                        .forEach(candidates::add);
            }
            for (BlockPos stand : candidates) {
                if (stand == null || stand.equals(origin) || memory.isFailed(stand, origin)) continue;
                BlockPos destination = stand;
                if (origin.distSqr(stand) > AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE) {
                    destination = null;
                    if (scout != null) for (BlockPos relay : AgentScoutObservation.relayCandidates(scout, origin, stand, memory, 4)) {
                        if (routes.reachable(relay)) { destination = relay; break; }
                    }
                }
                if (destination != null && routes.reachable(destination)) {
                    return observeBlockedLog(destination, resource.position());
                }
            }
        }
        return null;
    }

    private static Option observeBlockedLog(BlockPos stand, BlockPos target) {
        return woodNavigate(stand, WoodStep.OBSERVE_LOG, true,
                "after arrival reobserve the known log at " + target.getX() + "," + target.getY()
                        + "," + target.getZ() + " and use reach_interact gather_log when confirmed");
    }

    // Only call with the output of this observation's preflight.
    static Option preflightBlockedLogRelay(BlockPos origin, AgentResourceMemory.State memory,
                                           List<AgentResourceMemory.Resource> blocked, Result preflight) {
        for (var resource : blocked) {
            for (Option option : preflight.options()) {
                if (!"navigate".equals(option.action())) continue;
                JsonObject object = JsonParser.parseString(option.json()).getAsJsonObject();
                BlockPos stand = new BlockPos(object.get("x").getAsInt(), object.get("y").getAsInt(), object.get("z").getAsInt());
                if (!stand.equals(origin) && !memory.isFailed(stand, origin)
                        && stand.distSqr(resource.position()) + 1.0D < origin.distSqr(resource.position())) {
                    return observeBlockedLog(stand, resource.position());
                }
            }
        }
        return null;
    }

    static Result withBlockedLogRelay(Result result, Option relay) {
        if (relay == null) return result;
        List<Option> options = new ArrayList<>(result.options());
        JsonObject destination = JsonParser.parseString(relay.json()).getAsJsonObject();
        options.removeIf(option -> {
            if (!"navigate".equals(option.action())) return false;
            JsonObject candidate = JsonParser.parseString(option.json()).getAsJsonObject();
            return candidate.get("x").equals(destination.get("x"))
                    && candidate.get("y").equals(destination.get("y"))
                    && candidate.get("z").equals(destination.get("z"));
        });
        // Keep immediately executable actions first, while reserving space for the observation route.
        int index = 0;
        while (index < options.size() && !"navigate".equals(options.get(index).action())) index++;
        options.add(index, relay);
        boolean truncated = result.truncated() || options.size() > MAX_OPTIONS;
        if (options.size() > MAX_OPTIONS) options = new ArrayList<>(options.subList(0, MAX_OPTIONS));
        return new Result(true, truncated ? "option_limit" : "", options, truncated);
    }

    /**
     * 读取当前真实背包燃料与已观测空炉，复用同一轮资源扫描得到当前阶段真正可触及的
     * 原木/石头/铁矿。所有世界读取都是已加载、可见且既有动作会复核的样本。
     */
    static Result collect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                          AgentFirstIngotPrerequisites.Result prerequisites,
                          AgentOreObservation.ResourceScan scan,
                          AgentProspectAction.Offer prospect,
                          AgentScoutObservation.Scan scout,
                          AgentCraftAction.PlaceScan placeScan,
                          AgentResourceMemory.State memory,
                          BlockPos tableStand) {
        if (prerequisites == null || !prerequisites.applicable()) {
            return new Result(false, "not_first_ingot_goal", List.of(), false);
        }
        if (level == null || maid == null || scan == null) {
            return new Result(false, "facts_unavailable", List.of(), false);
        }
        return derive(prerequisites, prospect, scout, placeScan,
                verifiedFuels(maid),
                emptyFurnaces(level, maid, prerequisites, scan),
                AgentGoalService.reachableResourceTarget(maid, goal, AgentResourceAction.Kind.LOG, scan),
                AgentGoalService.reachableResourceTarget(maid, goal, AgentResourceAction.Kind.STONE, scan),
                AgentGoalService.reachableResourceTarget(maid, goal, AgentResourceAction.Kind.IRON_ORE, scan),
                prospect == null ? null : prospect.returnStand(),
                maid.blockPosition(), memory, tableStand, woodReturnStand(level, maid, goal));
    }

    private static BlockPos woodReturnStand(ServerLevel level, EntityMaid maid, AgentGoal goal) {
        AgentProspectStair.State stair = goal.prospectStair();
        BlockPos feet = maid.blockPosition();
        if (goal.caveRoute() != null || stair == null || !stair.started()
                || !goal.id().equals(stair.goalId()) || feet.getY() >= stair.entrance().getY()
                || !AgentNavigation.isChunkLoaded(level, stair.entrance())
                || !level.canSeeSky(stair.entrance())) return null;
        return stair.previousStand(feet);
    }

    record ResourceInputs(AgentScoutObservation.Scan scout, AgentResourceMemory.State memory) {}

    static ResourceInputs filterProtectedResources(AgentScoutObservation.Scan scout,
                                                   AgentResourceMemory.State memory,
                                                   java.util.function.Predicate<BlockPos> protectedPosition) {
        AgentScoutObservation.Scan filteredScout = scout == null ? null : new AgentScoutObservation.Scan(
                scout.columnsSampled(), scout.unloadedColumns(), scout.target(),
                scout.approaches().stream().filter(a -> !protectedPosition.test(a.resource())).toList(),
                scout.candidates(), scout.footholds(), scout.caveStands());
        AgentResourceMemory.State filteredMemory = memory == null ? null : memory.withResources(
                memory.resources().stream().filter(r -> !protectedPosition.test(r.position())).toList());
        return new ResourceInputs(filteredScout, filteredMemory);
    }

    /** 兼容既有调用：没有阶梯返回点时与旧清单完全一致。 */
    static Result derive(AgentFirstIngotPrerequisites.Result prerequisites,
                         AgentProspectAction.Offer prospect,
                         AgentScoutObservation.Scan scout,
                         AgentCraftAction.PlaceScan placeScan,
                         List<String> fuels,
                         List<BlockPos> emptyFurnaces,
                         BlockPos reachableLog,
                         BlockPos reachableStone,
                         BlockPos reachableIron) {
        return derive(prerequisites, prospect, scout, placeScan, fuels, emptyFurnaces,
                reachableLog, reachableStone, reachableIron, null, null, null, null);
    }

    static Result derive(AgentFirstIngotPrerequisites.Result prerequisites,
                         AgentProspectAction.Offer prospect,
                         AgentScoutObservation.Scan scout,
                         AgentCraftAction.PlaceScan placeScan,
                         List<String> fuels,
                         List<BlockPos> emptyFurnaces,
                         BlockPos reachableLog,
                         BlockPos reachableStone,
                         BlockPos reachableIron,
                         BlockPos stairReturnStand) {
        return derive(prerequisites, prospect, scout, placeScan, fuels, emptyFurnaces,
                reachableLog, reachableStone, reachableIron, stairReturnStand, null, null, null);
    }

    static Result derive(AgentFirstIngotPrerequisites.Result prerequisites,
                         AgentProspectAction.Offer prospect,
                         AgentScoutObservation.Scan scout,
                         AgentCraftAction.PlaceScan placeScan,
                         List<String> fuels,
                         List<BlockPos> emptyFurnaces,
                         BlockPos reachableLog,
                         BlockPos reachableStone,
                         BlockPos reachableIron,
                         BlockPos stairReturnStand,
                         BlockPos maidPos,
                         AgentResourceMemory.State memory,
                         BlockPos tableStand) {
        return derive(prerequisites, prospect, scout, placeScan, fuels, emptyFurnaces, reachableLog,
                reachableStone, reachableIron, stairReturnStand, maidPos, memory, tableStand, null);
    }

    static Result derive(AgentFirstIngotPrerequisites.Result prerequisites, AgentProspectAction.Offer prospect,
                         AgentScoutObservation.Scan scout, AgentCraftAction.PlaceScan placeScan, List<String> fuels,
                         List<BlockPos> emptyFurnaces, BlockPos reachableLog, BlockPos reachableStone,
                         BlockPos reachableIron, BlockPos stairReturnStand, BlockPos maidPos,
                         AgentResourceMemory.State memory, BlockPos tableStand, BlockPos woodReturnStand) {
        if (prerequisites == null || !prerequisites.applicable()) {
            return new Result(false, "not_first_ingot_goal", List.of(), false);
        }
        if (!prerequisites.contractVerified() || prerequisites.remaining() <= 0) {
            return new Result(false, "goal_complete", List.of(), false);
        }
        AgentFirstIngotPrerequisites.Inventory inventory = prerequisites.inventory();
        boolean hasStonePickaxe = prerequisites.hasStoneCapablePickaxe();
        boolean hasIronPickaxe = prerequisites.hasIronPickaxe();
        boolean hasRawIron = prerequisites.hasRawIron();
        boolean furnaceUsable = prerequisites.furnaceUsable();
        List<Option> options = new ArrayList<>();

        String fuel = firstFuel(fuels);
        if (hasRawIron && furnaceUsable && fuel != null
                && emptyFurnaces != null && !emptyFurnaces.isEmpty()) {
            options.add(smelt(emptyFurnaces.get(0), RAW_IRON, fuel,
                    "an observed empty furnace in reach, backpack raw iron and real fuel all match"));
        } else if (hasRawIron && fuel != null && memory != null && maidPos != null) {
            for (AgentResourceMemory.Resource station : memory.matching("station")) {
                BlockPos target = station.position();
                if ("minecraft:furnace".equals(station.id())
                        && !memory.isFailed(target, maidPos)) {
                    options.add(new Option("reach_interact", action("reach_interact", positionFields(target)
                            + ",\"interaction\":\"smelt\",\"item\":\"" + RAW_IRON
                            + "\",\"fuel\":\"" + AgentGoalJson.escape(fuel) + "\"",
                            "approach this known furnace and check its real slots before starting smelting")));
                    break;
                }
            }
        }

        boolean woodNeeded = prerequisites.woodChain().needsWood();
        boolean stoneNeeded = stoneStillNeeded(prerequisites, hasIronPickaxe);
        if (woodNeeded && reachableLog != null) {
            options.add(gather("log",
                    "a visible log is within real reach and the current wood chain still needs it"));
        }
        if (!hasRawIron && hasIronPickaxe && reachableIron != null) {
            // 石镐已能挖铁时，伸手可及的露铁优先于继续囤圆石。
            options.add(gather("iron_ore",
                    "a visible iron ore block is within real reach and a stone-or-better pickaxe is available"));
        }
        boolean seekStone = hasStonePickaxe && stoneNeeded && reachableStone == null;
        Option rememberedStone = seekStone
                ? rememberedResourceOption("stone", "gather_stone", maidPos, memory) : null;
        if (hasStonePickaxe && stoneNeeded && reachableStone != null) {
            options.add(reachInteract("gather_stone", reachableStone, null,
                    "this known stone is within reach now; recheck it and approach if the view changes"));
        } else if (rememberedStone != null) {
            options.add(rememberedStone);
        }

        boolean prospectAvailable = prospect != null && prospect.available()
                && !prospect.candidates().isEmpty();
        if (prospectAvailable && mainHandPickaxe(inventory) == null) {
            String pickaxe = backpackPickaxe(inventory, hasIronPickaxe);
            if (pickaxe != null) {
                options.add(equip(pickaxe,
                        "this pickaxe is in the backpack; prospecting requires it in the main hand"));
            }
        }

        for (AgentFirstIngotPrerequisites.Step step : prerequisites.steps()) {
            if ("craft".equals(step.action()) && step.ready() && step.recipe() != null) {
                options.add(craft(step.recipe(),
                        "the recipe materials, workstation and grid state are confirmed in this observation"));
            }
        }

        // 材料已齐但唯一缺的是那张已见/已放下的工作台：一次提交目标台和真实配方，
        // 由服务端分段走到交互站位并复核指定方块，而不是让模型先走一段再重新规划。
        AgentFirstIngotPrerequisites.TableMemory tableMemory = prerequisites.tableMemory();
        if (!prerequisites.tableUsable() && tableMemory.existsForPlanning()
                && tableMemory.position() != null) {
            for (AgentFirstIngotPrerequisites.Step step : prerequisites.steps()) {
                if ("craft".equals(step.action()) && step.needsTable() && !step.ready()
                        && step.recipe() != null && materialsAvailable(step)) {
                    options.add(reachInteract("craft", tableMemory.position(), step.recipe(),
                            "the recipe materials are in the backpack; the remembered crafting table "
                                    + "is the exact target and the server will walk there in bounded "
                                    + "segments and revalidate it before crafting once"));
                }
            }
        }

        List<BlockPos> placeCells = placeScan == null ? List.of() : placeScan.candidates();
        int cellIndex = 0;
        for (AgentFirstIngotPrerequisites.Step step : prerequisites.steps()) {
            if (!"place".equals(step.action())
                    || (!CRAFTING_TABLE.equals(step.item()) && !FURNACE.equals(step.item()))) {
                continue;
            }
            if (cellIndex >= placeCells.size()) {
                break;
            }
            options.add(place(step.item(), placeCells.get(cellIndex++),
                    "the workstation item is in the backpack and this cell passed the same place checks as execution"));
        }

        // Retain a known target through occlusion. Execution chooses an interaction
        // stand and rechecks the target using the maid's current sight and reach.
        boolean seekLog = woodNeeded && reachableLog == null;
        boolean seekIron = hasIronPickaxe && !hasRawIron && reachableIron == null;
        AgentResourceMemory.State otherLogs = memory;
        if (memory != null && reachableLog != null) {
            otherLogs = memory.withResources(memory.resources().stream()
                    .filter(r -> !"log".equals(r.kind()) || !reachableLog.equals(r.position())).toList());
        }
        Option rememberedLog = woodNeeded && woodReturnStand == null
                ? rememberedResourceOption("log", "gather_log", maidPos, otherLogs) : null;
        if (rememberedLog != null) options.add(rememberedLog);
        if (seekIron) {
            Option rememberedIron = rememberedResourceOption("iron", "mine", maidPos, memory);
            if (rememberedIron != null) options.add(rememberedIron);
        }

        boolean logApproachOffered = false;
        if (scout != null) {
            for (AgentScoutObservation.Approach approach : scout.approaches()) {
                boolean needed = switch (approach.kind()) {
                    case "log" -> seekLog;
                    case "stone" -> seekStone && rememberedStone == null
                            && (memory == null || !memory.stoneApproachFailed(approach.resource(), maidPos));
                    case "iron" -> seekIron;
                    default -> false;
                };
                if (needed && (memory == null || !memory.isFailed(approach.stand(), maidPos))) {
                    logApproachOffered = "log".equals(approach.kind());
                    String why = "approach the visible needed resource; the server checks the route";
                    options.add(logApproachOffered
                            ? woodNavigate(approach.stand(), WoodStep.APPROACH_LOG, false, why)
                            : navigate(approach.stand(), why));
                    break;
                }
            }
            if (seekStone || seekIron) {
                for (BlockPos stand : scout.caveStands()) {
                    if (!stand.equals(maidPos) && (memory == null || !memory.isFailed(stand, maidPos))) {
                        options.add(scoutNavigate(stand, "walk toward a visible natural descending passage; the server checks the route"));
                        break;
                    }
                }
            }
        }

        if (seekLog && rememberedLog == null && !logApproachOffered) {
            if (woodReturnStand != null) {
                options.add(woodNavigate(woodReturnStand, WoodStep.RETURN_TO_SURFACE, false,
                        "take the preceding verified stair step toward the surface before looking for logs"));
            } else if (scout != null && scout.target() == AgentScoutObservation.ResourceTarget.LOG) {
                appendFallback(options, scout, maidPos, memory, options.isEmpty() ? 2 : 1, WoodStep.SEARCH_LOGS,
                        "search for needed logs from this foothold; there is no confirmed log target yet");
            }
        }

        if (prospectAvailable && mainHandPickaxe(inventory) != null) {
            options.add(prospect(prospect.candidates().get(0).target(),
                    "this exact safe opening is currently offered by the server guard and budget"));
            int steps = Math.min(20, Math.min(prospect.remaining(),
                    prospect.stair() == null ? AgentProspectStair.MAX_LANDINGS : prospect.stair().remainingSlots()));
            if (steps > 0) options.add(new Option("prospect_stairs",
                    "{\"action\":\"prospect_stairs\",\"steps\":" + steps + "}"));
        }

        // 女仆离开了唯一阶梯时，先回到固定入口或最新已开台阶；不能从当前位置另开新坑。
        // 超出普通单步范围时只用段内真实落脚中继，逐步回到可用距离。
        if (stairReturnStand != null && !prospectAvailable) {
            BlockPos step = navigationPoint(stairReturnStand, stairReturnStand, maidPos, scout,
                    memory);
            if (step != null) {
                options.add(navigate(step,
                        "follow an offered step or relay on the existing staircase; the server still checks the route"));
            }
        }

        if (options.isEmpty()) {
            appendFallback(options, scout, maidPos, memory, 2, null, "explore for needed materials; the server checks the route");
        }

        boolean truncated = options.size() > MAX_OPTIONS;
        if (truncated) {
            options = new ArrayList<>(options.subList(0, MAX_OPTIONS));
        }
        String reason = options.isEmpty() ? "no_executable_action"
                : truncated ? "option_limit" : "";
        return new Result(true, reason, options, truncated);
    }

    /** 复用本轮已加载的探索站位，路径在选项预检时复核。 */
    private static void appendFallback(List<Option> options, AgentScoutObservation.Scan scout,
                                       BlockPos maidPos, AgentResourceMemory.State memory,
                                       int limit, WoodStep wood, String reason) {
        if (scout == null) return;
        int added = 0;
        for (BlockPos candidate : scout.candidates()) {
            if (added >= limit) return;
            if (memory == null || !memory.isFailed(candidate, maidPos)) {
                options.add(wood == null ? scoutNavigate(candidate, reason) : woodNavigate(candidate, wood, true, reason));
                added++;
            }
        }
    }

    private static Option rememberedResourceOption(String kind, String interaction,
                                                   BlockPos maidPos, AgentResourceMemory.State memory) {
        if (memory == null || maidPos == null) {
            return null;
        }
        for (AgentResourceMemory.Resource resource : memory.matching(kind)) {
            boolean failed = "stone".equals(kind) ? memory.stoneApproachFailed(resource.position(), maidPos)
                    : memory.isFailed(resource.position(), maidPos) || memory.isFailed(resource.stand(), maidPos);
            if (!failed) {
                return reachInteract(interaction, resource.position(), null,
                        "a previously seen exposed " + kind + " block is the exact target; "
                                + "approach and recheck sight, reach, block and tool before one real break");
            }
        }
        return null;
    }

    /** 配方所需的每一项原料都已真实存在；table 缺失由上面的已知台交互补齐。 */
    private static boolean materialsAvailable(AgentFirstIngotPrerequisites.Step step) {
        if (step == null || step.needs().isEmpty()) {
            return false;
        }
        for (AgentFirstIngotPrerequisites.Need need : step.needs()) {
            if (need.missing() > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 普通导航目标解析：范围内优先真实可站的靠台/靠资源位置；超出范围只从当轮已复核的
     * 落脚点里选一个明显更接近目标的段内中继。失败过的同点不会再次被优先给出。
     */
    private static BlockPos navigationPoint(BlockPos desired, BlockPos stand, BlockPos maidPos,
                                            AgentScoutObservation.Scan scout,
                                            AgentResourceMemory.State memory) {
        if (desired == null || stand == null || maidPos == null) {
            return null;
        }
        if (memory != null && memory.isFailed(stand, maidPos)) {
            return null;
        }
        double navSqr = AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE;
        if (maidPos.distSqr(stand) <= navSqr) {
            if (!stand.equals(desired) && maidPos.distSqr(stand) <= 2.25D) {
                // 记录的站位就在脚下时再导航一次没有意义；不要退化成直接走向方块本身。
                return null;
            }
            return stand;
        }
        if (scout == null) {
            return null;
        }
        for (BlockPos relay : AgentScoutObservation.relayCandidates(scout, maidPos, stand,
                memory, 4)) {
            if (memory == null || !memory.isFailed(relay, maidPos)) {
                return relay;
            }
        }
        return null;
    }

    /** 石镐和熔炉是独立准备事项；制作后按真实库存重新计算另一项的缺口。 */
    private static boolean stoneStillNeeded(AgentFirstIngotPrerequisites.Result prerequisites,
                                            boolean hasIronCapablePickaxe) {
        boolean pickaxeShown = false;
        for (AgentFirstIngotPrerequisites.Step step : prerequisites.steps()) {
            boolean pickaxe = AgentFirstIngotPrerequisites.STONE_PICKAXE_RECIPE.equals(step.recipe());
            pickaxeShown |= pickaxe;
            if ((pickaxe || AgentFirstIngotPrerequisites.FURNACE_RECIPE.equals(step.recipe()))
                    && step.needs().stream().anyMatch(need -> need.missing() > 0 && isStoneMaterial(need.item()))) {
                return true;
            }
        }
        return !hasIronCapablePickaxe && !pickaxeShown && stoneMaterials(prerequisites.inventory()) < 3;
    }

    private static boolean isStoneMaterial(String item) {
        return switch (item) {
            case "minecraft:cobblestone", "minecraft:cobbled_deepslate",
                    "minecraft:stone", "minecraft:deepslate", "minecraft:blackstone" -> true;
            default -> false;
        };
    }

    private static int stoneMaterials(AgentFirstIngotPrerequisites.Inventory inventory) {
        if (inventory == null) {
            return 0;
        }
        int total = 0;
        for (String item : List.of("minecraft:cobblestone", "minecraft:stone",
                "minecraft:deepslate", "minecraft:cobbled_deepslate")) {
            total += inventory.backpackCount(item) + inventory.mainHandCount(item);
        }
        return total;
    }

    /** 背包中真实可作为熔炉燃料的物品 ID；煤炭/木炭优先，其余按稳定字典序。 */
    private static List<String> verifiedFuels(EntityMaid maid) {
        IItemHandler handler = AgentCraftAction.backpack(maid);
        if (handler == null) {
            return List.of();
        }
        Set<String> ids = new TreeSet<>();
        int slots = Math.min(handler.getSlots(), MAX_FUEL_SLOTS);
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && AbstractFurnaceBlockEntity.isFuel(stack)) {
                ids.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            }
        }
        List<String> ordered = new ArrayList<>(ids);
        ordered.sort(Comparator
                .comparingInt(AgentFirstIngotOptions::fuelRank)
                .thenComparing(Comparator.<String>naturalOrder()));
        return List.copyOf(ordered);
    }

    private static int fuelRank(String id) {
        if ("minecraft:coal".equals(id)) {
            return 0;
        }
        if ("minecraft:charcoal".equals(id)) {
            return 1;
        }
        return 2;
    }

    /**
     * 只读取当前已加载、可见、触及内且三个槽位全空的真实熔炉坐标；不做第二次世界扫描，
     * 复用前置已确认的“存在空炉”事实，只为补出执行所需的确切坐标。
     */
    private static List<BlockPos> emptyFurnaces(ServerLevel level, EntityMaid maid,
                                                AgentFirstIngotPrerequisites.Result prerequisites,
                                                AgentOreObservation.ResourceScan scan) {
        if (!prerequisites.furnaceProbe().emptyReady()) {
            return List.of();
        }
        List<BlockPos> positions = new ArrayList<>();
        double reachSqr = AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH;
        for (AgentOreObservation.ResourceSample sample : scan.resources()) {
            if (positions.size() >= MAX_EMPTY_FURNACES) {
                break;
            }
            if (!"station".equals(sample.kind()) || !"minecraft:furnace".equals(sample.id())
                    || maid.getEyePosition().distanceToSqr(sample.position().getCenter()) > reachSqr
                    || !level.hasChunkAt(sample.position())
                    || !(level.getBlockEntity(sample.position())
                    instanceof AbstractFurnaceBlockEntity furnace)) {
                continue;
            }
            boolean empty = furnace.getItem(AgentFurnaceAction.INPUT_SLOT).isEmpty()
                    && furnace.getItem(AgentFurnaceAction.FUEL_SLOT).isEmpty()
                    && furnace.getItem(AgentFurnaceAction.OUTPUT_SLOT).isEmpty();
            if (empty) {
                positions.add(sample.position().immutable());
            }
        }
        return List.copyOf(positions);
    }

    private static String firstFuel(List<String> fuels) {
        if (fuels == null) {
            return null;
        }
        for (String fuel : fuels) {
            if (fuel != null && !fuel.isBlank()) {
                return fuel;
            }
        }
        return null;
    }

    private static String mainHandPickaxe(AgentFirstIngotPrerequisites.Inventory inventory) {
        if (inventory == null) {
            return null;
        }
        for (String item : inventory.mainHand().keySet()) {
            if (inventory.mainHandCount(item) > 0 && isPickaxe(item)) {
                return item;
            }
        }
        return null;
    }

    /**
     * 背包里最合适的镐；进入铁矿阶段后只接受石及以上，避免把木镐当作可挖铁的工具。
     * 返回空表示背包没有可满足当前阶段的镐。
     */
    private static String backpackPickaxe(AgentFirstIngotPrerequisites.Inventory inventory,
                                          boolean ironPhase) {
        if (inventory == null) {
            return null;
        }
        String best = null;
        int bestRank = 0;
        for (String item : inventory.backpack().keySet()) {
            if (inventory.backpackCount(item) <= 0 || !isPickaxe(item)) {
                continue;
            }
            int rank = pickaxeRank(item);
            if (rank < (ironPhase ? 4 : 1)) {
                continue;
            }
            if (rank > bestRank) {
                bestRank = rank;
                best = item;
            }
        }
        return best;
    }

    private static boolean isPickaxe(String item) {
        return item != null && item.endsWith("_pickaxe");
    }

    private static int pickaxeRank(String item) {
        if (item == null) {
            return 0;
        }
        if (item.startsWith("minecraft:netherite_")) {
            return 6;
        }
        if (item.startsWith("minecraft:diamond_")) {
            return 5;
        }
        if (item.startsWith("minecraft:iron_")) {
            return 4;
        }
        if (item.startsWith("minecraft:golden_")) {
            return 3;
        }
        if (item.startsWith("minecraft:stone_")) {
            return 2;
        }
        if (item.startsWith("minecraft:wooden_")) {
            return 1;
        }
        return 0;
    }

    private static Option equip(String item, String why) {
        return new Option("equip", action("equip", "\"item\":\"" + AgentGoalJson.escape(item) + "\"", why));
    }

    private static Option gather(String resource, String why) {
        return new Option("gather",
                action("gather", "\"resource\":\"" + AgentGoalJson.escape(resource) + "\"", why));
    }

    private static Option craft(String recipe, String why) {
        return new Option("craft",
                action("craft", "\"recipe\":\"" + AgentGoalJson.escape(recipe) + "\"", why));
    }

    private static Option place(String item, BlockPos pos, String why) {
        return new Option("place", action("place",
                "\"item\":\"" + AgentGoalJson.escape(item) + "\"," + positionFields(pos), why));
    }

    private static Option smelt(BlockPos pos, String item, String fuel, String why) {
        return new Option("smelt", action("smelt",
                positionFields(pos) + ",\"item\":\"" + AgentGoalJson.escape(item)
                        + "\",\"fuel\":\"" + AgentGoalJson.escape(fuel) + "\"", why));
    }

    private static Option prospect(BlockPos pos, String why) {
        return new Option("prospect", action("prospect", positionFields(pos), why));
    }

    private static Option navigate(BlockPos pos, String why) {
        return new Option("navigate", action("navigate", positionFields(pos), why));
    }

    private static Option scoutNavigate(BlockPos pos, String why) {
        return new Option("navigate", action("navigate", positionFields(pos) + ",\"scout_purpose\":true", why));
    }

    private static Option woodNavigate(BlockPos pos, WoodStep step, boolean scout, String why) {
        String fields = positionFields(pos) + ",\"wood_step\":\"" + step.id() + "\"";
        if (scout) fields += ",\"scout_purpose\":true";
        return new Option("navigate", action("navigate", fields, why));
    }

    private static Option reachInteract(String interaction, BlockPos pos, String recipe,
                                        String why) {
        String fields = "\"interaction\":\"" + AgentGoalJson.escape(interaction) + "\","
                + positionFields(pos);
        if (recipe != null && !recipe.isBlank()) {
            fields += ",\"recipe\":\"" + AgentGoalJson.escape(recipe) + "\"";
        }
        return new Option("reach_interact", action("reach_interact", fields, why));
    }

    private static String positionFields(BlockPos pos) {
        return "\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ();
    }

    private static String action(String action, String fields, String why) {
        return "{\"action\":\"" + AgentGoalJson.escape(action) + "\","
                + fields + ",\"why\":\"" + AgentGoalJson.escape(why) + "\"}";
    }
}
