package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.IItemHandler;

import java.util.List;

/**
 * 原版首块铁锭所需的三种资源动作：原木、原版石头/圆石、铁矿。
 *
 * <p>采集与装备都复用既有可信后台执行器的身份/边界/距离/已加载区块判断；本类只在真正
 * 改变世界或背包之前复核资源类型、主手工具、可见通道与背包真实物品。破坏仍是 TLM 自带
 * {@code canDestroyBlock} 保护的 {@link EntityMaid#destroyBlock(BlockPos, boolean)}
 * 单次调用，掉落与拾取沿用旧铁矿路径：真实 {@link Block#getDrops}、一次工具耐久、
 * 真实 {@link ItemEntity} 与 {@link EntityMaid#pickupItem} 的同物品数量对照。</p>
 *
 * <p>原木只接受斧，石头与铁矿只接受镐；每种工具仍用原版 {@code isCorrectToolForDrops}
 * 判断等级，因此木镐可以取得圆石但不能取得铁矿。装备只从女仆普通背包换取一份真实物品，
 * 不读取玩家、隙间箱或创造物品栏，也不复制物品。</p>
 */
final class AgentResourceAction {

    /** 与旧铁矿路径一致的最大触及距离（格）。 */
    static final double MAX_REACH = 4.0D;

    private AgentResourceAction() {
    }

    /** 只支持首块铁锭所需的资源类型，不提供任意方块采集。 */
    enum Kind {
        LOG("log"),
        STONE("stone"),
        IRON_ORE("iron_ore");

        private final String id;

        Kind(String id) {
            this.id = id;
        }

        String id() {
            return id;
        }

        static Kind fromId(String id) {
            for (Kind kind : values()) {
                if (kind.id.equals(id)) {
                    return kind;
                }
            }
            return null;
        }
    }

    /** 一次动作的结构化结果；{@code json} 是对模型/工具展示的稳定 JSON。 */
    record Outcome(boolean ok, String reason, String json) {

        static Outcome fail(String reason, String goalId) {
            return new Outcome(false, reason, AgentGoalJson.error(reason, goalId));
        }

        static Outcome success(String json) {
            return new Outcome(true, "", json);
        }
    }

    /**
     * 单块破坏的完整真实回执。采集与探挖共用同一份破坏/掉落/拾取/耐久代码，
     * 调用方只决定哪一格可以尝试，不能另写一套到账路径。
     */
    record Break(Outcome outcome, int provenItems, int gainedItems, int damageBefore,
                 int damageAfter, boolean toolBroke, String blockBefore, String blockAfter) {
    }

    /** 旧挖铁入口的兼容包装：仍只接受铁矿，输出字段与语义保持原样。 */
    static String execute(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        return mineResource(level, maid, goal, target, Kind.IRON_ORE).json();
    }

    /** 到达后交互入口使用的指定铁矿采集；仍走唯一的破坏/掉落/拾取/耐久实现。 */
    static Outcome mineIron(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        return mineResource(level, maid, goal, target, Kind.IRON_ORE);
    }

    static Outcome mineIron(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target, int limit) {
        return mineResource(level, maid, goal, target, Kind.IRON_ORE, limit);
    }

    static Outcome mineDiamond(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        if (AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)) {
            return Outcome.fail("route_support_protected", goal.id());
        }
        if (!AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)) {
            return Outcome.fail("target_not_visible", goal.id());
        }
        BlockState state = level.getBlockState(target);
        if (!state.is(BlockTags.DIAMOND_ORES)) return Outcome.fail("target_not_diamond_ore", goal.id());
        return mineWithTool(level, maid, goal, target, state, Kind.STONE, "diamond_ore",
                "one loaded diamond-ore block was mined with a suitable pickaxe", 1);
    }

    static boolean isOre(BlockState state) {
        return state.is(net.minecraftforge.common.Tags.Blocks.ORES)
                && state.is(BlockTags.MINEABLE_WITH_PICKAXE);
    }

    static Outcome mineObservedOre(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                   BlockPos target, BlockState state) {
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        if (owner == null || !owner.mayBuild() || !level.mayInteract(owner, target)
                || !maid.isWithinRestriction(target)
                || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)) {
            return Outcome.fail("ore_protection_denied", goal.id());
        }
        if (!isOre(state) || !AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)) {
            return Outcome.fail("target_not_visible_ore", goal.id());
        }
        var items = AgentCraftAction.productionItems(level, goal);
        var inventory = maid.getAvailableBackpackInv();
        ItemStack tool = maid.getMainHandItem();
        int slot = -1;
        if (!AgentPickaxeReserve.ready(tool, 1, state)) {
            slot = AgentPickaxeReserve.find(inventory, 1, state);
            if (slot < 0) return Outcome.fail("requires_suitable_pickaxe", goal.id());
            tool = inventory.getStackInSlot(slot);
        }
        var drops = Block.getDrops(state, level, target, level.getBlockEntity(target), maid, tool);
        if (drops.stream().noneMatch(drop -> items.contains(BuiltInRegistries.ITEM.getKey(drop.getItem()).toString()))) {
            return Outcome.fail("ore_not_authorized_for_goal", goal.id());
        }
        if (slot >= 0) {
            var equipped = equipSlot(maid, goal, slot);
            if (!equipped.ok()) return equipped;
        }
        var mined = breakAndCollect(level, maid, goal, target, state, maid.getMainHandItem(), "mined",
                BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),
                "one observed authorized ore was mined with a suitable pickaxe", Integer.MAX_VALUE, drops);
        if (!mined.outcome().ok() || mined.provenItems() > 0) return mined.outcome();
        return new Outcome(false, "ore_pickup_unconfirmed", mined.outcome().json());
    }

    /** 后台 gather 入口：自动识别原木/石头/铁矿，再走同一套采集与掉落证明。 */
    static Outcome gather(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target) {
        return mineResource(level, maid, goal, target, null);
    }

    static Outcome harvestTrunkLog(ServerLevel level, EntityMaid maid, AgentGoal goal, AgentNaturalTrunk trunk,
                                   BlockState state, ItemStack tool) {
        BlockPos target = trunk.next();
        if (!trunk.canContinue(level) || level.getBlockState(target) != state
                || state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) {
            return Outcome.fail("confirmed_trunk_changed_or_wrong_tool", goal.id());
        }
        return breakAndCollect(level, maid, goal, target, state, tool, "mined", Kind.LOG.id(),
                "one confirmed natural log harvested using native drops and pickup").outcome();
    }

    /**
     * @param required 非空时只允许该资源（旧铁矿入口）；为空时只允许首铁白名单资源
     */
    private static Outcome mineResource(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                        BlockPos target, Kind required) {
        return mineResource(level, maid, goal, target, required, Integer.MAX_VALUE);
    }

    private static Outcome mineResource(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                        BlockPos target, Kind required, int pickupLimit) {
        if (AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)) {
            return Outcome.fail("route_support_protected", goal.id());
        }
        if (!AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), target)) {
            return Outcome.fail("target_not_visible", goal.id());
        }
        BlockState original = level.getBlockState(target);
        Kind kind = classify(original);
        if (required != null) {
            if (kind != required) {
                return Outcome.fail("target_not_iron_ore", goal.id());
            }
        } else if (kind == null) {
            return Outcome.fail("target_not_gatherable", goal.id());
        }

        return mineWithTool(level, maid, goal, target, original, kind, required == null ? kind.id() : null,
                semantics(kind), pickupLimit);
    }

    private static Outcome mineWithTool(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                                        BlockState original, Kind kind, String resource, String description, int pickupLimit) {
        if (kind != Kind.LOG && !original.is(BlockTags.MINEABLE_WITH_PICKAXE))
            return Outcome.fail("wrong_tool", goal.id());
        ItemStack tool = maid.getMainHandItem();
        int reserve = original.is(BlockTags.DIAMOND_ORES) ? 0 : 1;
        if (kind != Kind.LOG && !AgentPickaxeReserve.ready(tool, reserve, original)) {
            int slot = AgentPickaxeReserve.find(maid.getAvailableBackpackInv(), reserve, original);
            if (slot < 0) return Outcome.fail(AgentPickaxeReserve.hasSuitable(tool, maid.getAvailableBackpackInv(), original)
                    ? "tool_durability_low" : kind == Kind.IRON_ORE
                    ? "requires_stone_or_better_pickaxe" : "requires_pickaxe", goal.id());
            Outcome equipped = equipSlot(maid, goal, slot);
            if (!equipped.ok()) return equipped;
            tool = maid.getMainHandItem();
        }
        if (!toolAllowed(kind, tool, original)) {
            if (kind != Kind.LOG || !canBootstrapLog(level, maid, goal, target, original)) {
                return Outcome.fail("wrong_tool", goal.id());
            }
            return breakAndCollect(level, maid, goal, target, original, ItemStack.EMPTY, "mined", resource,
                    "one confirmed natural log harvested by hand", pickupLimit).outcome();
        }
        return breakAndCollect(level, maid, goal, target, original, tool, "mined", resource, description, pickupLimit).outcome();
    }

    /**
     * 唯一的单块真实破坏实现：真实 {@link EntityMaid#destroyBlock(BlockPos, boolean)}、
     * 真实 {@link Block#getDrops}、一次工具耐久、真实掉落实体与同物品数量对照拾取。
     * 调用方必须先完成目标类型、工具、可见性与探挖守卫；本方法不扩大允许范围。
     */
    static Outcome breakRegisteredBlock(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                        BlockPos target, BlockState state) {
        if (state.isAir() || state.getDestroySpeed(level, target) < 0) {
            return Outcome.fail("target_not_breakable", goal.id());
        }
        if (state.is(Blocks.GRASS) || state.is(Blocks.TALL_GRASS)) {
            // Double-plant loot checks the other half, which neighbour updates can remove during the break.
            var drops = state.is(Blocks.TALL_GRASS)
                    ? Block.getDrops(state, level, target, null, maid, ItemStack.EMPTY) : null;
            return breakAndCollect(level, maid, goal, target, state, ItemStack.EMPTY, "broken", null,
                    "grass broken by hand using native loot", Integer.MAX_VALUE, drops).outcome();
        }
        ItemStack tool = maid.getMainHandItem();
        if (state.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(state)) {
            var inventory = maid.getAvailableBackpackInv();
            String toolId = null;
            for (int slot = 0; inventory != null && slot < inventory.getSlots(); slot++) {
                ItemStack candidate = inventory.getStackInSlot(slot);
                if (!candidate.isEmpty() && candidate.isCorrectToolForDrops(state)) {
                    toolId = BuiltInRegistries.ITEM.getKey(candidate.getItem()).toString();
                    break;
                }
            }
            if (toolId == null) {
                return Outcome.fail("correct_tool_required", goal.id());
            }
            Outcome equipped = equip(maid, goal, toolId);
            if (!equipped.ok()) {
                return equipped;
            }
            tool = maid.getMainHandItem();
            if (!tool.isCorrectToolForDrops(state)) {
                return Outcome.fail("correct_tool_required", goal.id());
            }
        }
        return breakAndCollect(level, maid, goal, target, state, tool, "broken", null,
                "one authorized block was broken using the current tool and game drop rules").outcome();
    }

    static Break breakAndCollect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                 BlockPos target, BlockState original, ItemStack tool,
                                 String status, String resourceId, String semantics) {
        return breakAndCollect(level, maid, goal, target, original, tool, status, resourceId, semantics, Integer.MAX_VALUE);
    }

    private static Break breakAndCollect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                         BlockPos target, BlockState original, ItemStack tool,
                                         String status, String resourceId, String semantics, int pickupLimit) {
        return breakAndCollect(level, maid, goal, target, original, tool, status, resourceId,
                semantics, pickupLimit, null);
    }

    private static Break breakAndCollect(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                         BlockPos target, BlockState original, ItemStack tool,
                                         String status, String resourceId, String semantics, int pickupLimit,
                                         List<ItemStack> authorizedDrops) {
        String blockBefore = BuiltInRegistries.BLOCK.getKey(original.getBlock()).toString();
        String toolId = BuiltInRegistries.ITEM.getKey(tool.getItem()).toString();
        int damageBefore = tool.getDamageValue();
        int maxDamage = tool.getMaxDamage();
        boolean hadTool = !tool.isEmpty();
        var blockEntity = original.hasBlockEntity() ? level.getBlockEntity(target) : null;

        // false 表示由本动作自己处理掉落；该调用自身带有 canDestroyBlock 保护。
        boolean broken = maid.destroyBlock(target, false);
        if (!broken) {
            return new Break(Outcome.fail("destroy_not_permitted", goal.id()), 0, 0,
                    damageBefore, damageBefore, false, blockBefore, blockBefore);
        }

        List<ItemStack> drops = authorizedDrops == null
                ? Block.getDrops(original, level, target, blockEntity, maid, tool) : authorizedDrops;
        original.spawnAfterBreak(level, target, tool, true);
        if (hadTool) {
            tool.hurtAndBreak(1, maid, entity -> entity.broadcastBreakEvent(InteractionHand.MAIN_HAND));
        }
        boolean toolBroke = hadTool && tool.isEmpty();
        int damageAfter = toolBroke ? -1 : tool.getDamageValue();

        StringBuilder entities = new StringBuilder(256);
        IItemHandler inventory = maid.getAvailableInv(false);
        boolean dropRule = level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS);
        int spawned = 0;
        int droppedItems = 0;
        int remainingTotal = 0;
        int gainTotal = 0;
        int provenTotal = 0;

        for (ItemStack drop : drops) {
            if (drop.isEmpty()) {
                continue;
            }
            int initial = drop.getCount();
            droppedItems += initial;
            if (!dropRule) {
                continue;
            }
            Item item = drop.getItem();
            String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
            int permitted = Math.min(initial, pickupLimit);
            if (permitted < initial) {
                var excess = new ItemEntity(level, target.getX() + 0.5D, target.getY() + 0.5D,
                        target.getZ() + 0.5D, drop.copyWithCount(initial - permitted));
                excess.setDefaultPickUpDelay();
                if (level.addFreshEntity(excess)) remainingTotal += initial - permitted;
            }
            if (permitted == 0) continue;
            int inventoryBefore = countItem(inventory, item);
            ItemEntity entity = new ItemEntity(level, target.getX() + 0.5D, target.getY() + 0.5D,
                    target.getZ() + 0.5D, drop.copyWithCount(permitted));
            entity.setNoPickUpDelay();
            if (!level.addFreshEntity(entity)) {
                continue;
            }
            spawned++;
            int entityBefore = entity.getItem().getCount();
            boolean pickupCall = maid.pickupItem(entity, false);
            int entityAfter = entity.isRemoved() ? 0 : entity.getItem().getCount();
            int inventoryAfter = countItem(inventory, item);
            int moved = Math.max(0, entityBefore - entityAfter);
            int gained = Math.max(0, inventoryAfter - inventoryBefore);
            int proven = pickupCall && moved > 0 && moved == gained ? moved : 0;
            remainingTotal += entityAfter;
            gainTotal += gained;
            provenTotal += proven;
            pickupLimit -= proven;

            if (spawned > 1) {
                entities.append(',');
            }
            entities.append("{\"uuid\":\"").append(AgentGoalJson.escape(entity.getUUID().toString()))
                    .append("\",\"item\":\"").append(AgentGoalJson.escape(itemId))
                    .append("\",\"initial\":").append(entityBefore)
                    .append(",\"remaining\":").append(entityAfter)
                    .append(",\"moved\":").append(moved)
                    .append(",\"inventory_gain\":").append(gained)
                    .append(",\"proven\":").append(proven)
                    .append(",\"pickup_call\":").append(pickupCall)
                    .append('}');
        }

        String pickupStatus;
        String pickupReason;
        if (droppedItems == 0) {
            pickupStatus = "unproven";
            pickupReason = "no_drops";
        } else if (spawned == 0) {
            pickupStatus = "unproven";
            pickupReason = dropRule ? "drops_not_spawned" : "drops_disabled";
        } else if (remainingTotal == 0 && provenTotal == droppedItems) {
            pickupStatus = "complete";
            pickupReason = "collected";
        } else if (provenTotal > 0) {
            pickupStatus = "partial";
            pickupReason = remainingTotal > 0 ? "drop_remaining" : "inventory_not_confirmed";
        } else {
            pickupStatus = "unproven";
            pickupReason = remainingTotal > 0 ? "drop_remaining" : "inventory_not_confirmed";
        }

        BlockState after = level.getBlockState(target);
        String blockAfter = BuiltInRegistries.BLOCK.getKey(after.getBlock()).toString();

        StringBuilder json = new StringBuilder(768);
        json.append("{\"ok\":true,\"status\":\"").append(AgentGoalJson.escape(status))
                .append("\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"target\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"block_before\":\"").append(AgentGoalJson.escape(blockBefore))
                .append("\",\"block_after\":\"").append(AgentGoalJson.escape(blockAfter))
                .append("\",\"broken\":true");
        // 旧 mine 工具的铁矿输出不加新字段，保持既有 id/格式/状态不变。
        if (resourceId != null) {
            json.append(",\"resource\":\"").append(AgentGoalJson.escape(resourceId)).append('"');
        }
        json.append(",\"tool\":{\"item\":\"").append(AgentGoalJson.escape(toolId))
                .append("\",\"damage_before\":").append(damageBefore)
                .append(",\"damage_after\":").append(damageAfter)
                .append(",\"max_damage\":").append(maxDamage)
                .append(",\"broke\":").append(toolBroke).append('}')
                .append(",\"pickup\":{\"status\":\"").append(pickupStatus)
                .append("\",\"reason\":\"").append(pickupReason)
                .append("\",\"dropped_items\":").append(droppedItems)
                .append(",\"spawned_entities\":").append(spawned)
                .append(",\"remaining_items\":").append(remainingTotal)
                .append(",\"inventory_gain\":").append(gainTotal)
                .append(",\"proven_items\":").append(provenTotal)
                .append(",\"entities\":[").append(entities).append("]}")
                .append(",\"semantics\":\"").append(AgentGoalJson.escape(semantics))
                .append("\"}");
        return new Break(Outcome.success(json.toString()), provenTotal, gainTotal,
                damageBefore, damageAfter, toolBroke, blockBefore, blockAfter);
    }

    private static Kind classify(BlockState state) {
        if (state.is(BlockTags.IRON_ORES)) {
            return Kind.IRON_ORE;
        }
        if (state.is(BlockTags.LOGS)) {
            return Kind.LOG;
        }
        if (isVanillaStone(state)) {
            return Kind.STONE;
        }
        return null;
    }

    /** 只承认首铁白名单里的原版石料，不扩展到任意方块。 */
    private static boolean isVanillaStone(BlockState state) {
        return state.is(Blocks.STONE)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.DEEPSLATE)
                || state.is(Blocks.COBBLED_DEEPSLATE);
    }

    static boolean canBootstrapLog(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                                   BlockState state) {
        return AgentGoalService.isTeamGoal(goal) && !state.requiresCorrectToolForDrops()
                && compatibleBackpackTool(maid, Kind.LOG, state) == null
                && !AgentNaturalTrunk.findRooted(level, target).isEmpty();
    }

    static boolean toolAllowed(Kind kind, ItemStack tool, BlockState state) {
        if (tool.isEmpty()) {
            return false;
        }
        boolean rightType;
        if (kind == Kind.LOG) {
            rightType = tool.is(ItemTags.AXES) && state.is(BlockTags.MINEABLE_WITH_AXE);
        } else {
            rightType = tool.is(ItemTags.PICKAXES) && state.is(BlockTags.MINEABLE_WITH_PICKAXE);
        }
        if (!rightType) {
            return false;
        }
        return !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
    }

    static String compatibleBackpackTool(EntityMaid maid, Kind kind, BlockState state) {
        var inventory = maid.getAvailableBackpackInv();
        if (inventory == null) {
            return null;
        }
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            ItemStack tool = inventory.getStackInSlot(slot);
            if (toolAllowed(kind, tool, state)) {
                return BuiltInRegistries.ITEM.getKey(tool.getItem()).toString();
            }
        }
        return null;
    }

    private static String semantics(Kind kind) {
        return switch (kind) {
            case IRON_ORE -> "one loaded iron-ore block was destroyed with the current "
                    + "main-hand pickaxe; proven items require the same spawned drop entity to "
                    + "decrease and the maid inventory to gain the same item in this call";
            case LOG -> "one loaded log block was destroyed with the current main-hand axe; "
                    + "proven items require the same spawned drop entity to decrease and the maid "
                    + "inventory to gain the same item in this call";
            case STONE -> "one loaded vanilla stone block was destroyed with the current "
                    + "main-hand pickaxe; proven items require the same spawned drop entity to "
                    + "decrease and the maid inventory to gain the same item in this call";
        };
    }

    private static int countItem(IItemHandler handler, Item item) {
        int total = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty() && stack.getItem() == item) {
                total += stack.getCount();
            }
        }
        return total;
    }

    /**
     * 从女仆普通背包取一份真实匹配物品交换到主手，旧主手放回背包空位。
     * 任何一步不能完成时回滚，不复制物品、不吞旧主手，也不访问玩家/隙间容器。
     */
    static Outcome equip(EntityMaid maid, AgentGoal goal, String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Outcome.fail("item_id_required", goal.id());
        }
        ResourceLocation wanted = ResourceLocation.tryParse(itemId.trim());
        if (wanted == null) {
            return Outcome.fail("invalid_item_id", goal.id());
        }
        Object maybeHandler = maid.getAvailableBackpackInv();
        if (!(maybeHandler instanceof IItemHandler handler)) {
            return Outcome.fail("backpack_unavailable", goal.id());
        }
        int sourceSlot = findItemSlot(handler, wanted);
        if (sourceSlot >= 0 && handler.getStackInSlot(sourceSlot).is(ItemTags.PICKAXES)) {
            int best = -1;
            int bestRemaining = -1;
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack candidate = handler.extractItem(slot, 1, true);
                if (!candidate.isEmpty() && wanted.equals(BuiltInRegistries.ITEM.getKey(candidate.getItem()))
                        && AgentPickaxeReserve.remaining(candidate) > bestRemaining) {
                    best = slot;
                    bestRemaining = AgentPickaxeReserve.remaining(candidate);
                }
            }
            sourceSlot = best;
        }
        if (sourceSlot < 0) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }
        return equipSlot(maid, goal, sourceSlot);
    }

    static Outcome equipSlot(EntityMaid maid, AgentGoal goal, int sourceSlot) {
        var handler = maid.getAvailableBackpackInv();
        if (handler == null) return Outcome.fail("backpack_unavailable", goal.id());
        if (sourceSlot < 0 || sourceSlot >= handler.getSlots()) return Outcome.fail("item_not_in_backpack", goal.id());
        ItemStack simulated = handler.extractItem(sourceSlot, 1, true);
        if (simulated.isEmpty()) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }

        ItemStack mainBefore = maid.getMainHandItem().copy();
        ItemStack taken = handler.extractItem(sourceSlot, 1, false);
        if (taken.isEmpty()) {
            return Outcome.fail("item_not_in_backpack", goal.id());
        }

        int storeSlot = -1;
        if (!mainBefore.isEmpty()) {
            storeSlot = findInsertSlot(handler, mainBefore);
            if (storeSlot < 0) {
                // 旧主手没有可核实的位置时恢复原状，不能把它吞掉。
                handler.insertItem(sourceSlot, taken.copy(), false);
                return Outcome.fail("no_space_for_main_hand", goal.id());
            }
        }

        maid.setItemInHand(InteractionHand.MAIN_HAND, taken);
        ItemStack remainder = ItemStack.EMPTY;
        if (!mainBefore.isEmpty()) {
            remainder = handler.insertItem(storeSlot, mainBefore.copy(), false);
        }
        if (!remainder.isEmpty()) {
            // 理论上前置模拟已保证成功；仍保留回滚，避免静默丢失任何一方物品。
            maid.setItemInHand(InteractionHand.MAIN_HAND, mainBefore);
            handler.insertItem(sourceSlot, taken.copy(), false);
            return Outcome.fail("main_hand_restore_failed", goal.id());
        }

        String takenId = BuiltInRegistries.ITEM.getKey(taken.getItem()).toString();
        String beforeId = mainBefore.isEmpty() ? ""
                : BuiltInRegistries.ITEM.getKey(mainBefore.getItem()).toString();
        StringBuilder json = new StringBuilder(512);
        json.append("{\"ok\":true,\"status\":\"equipped\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"item\":\"").append(AgentGoalJson.escape(takenId))
                .append("\",\"count\":").append(taken.getCount())
                .append(",\"main_hand_before\":{\"id\":\"").append(AgentGoalJson.escape(beforeId))
                .append("\",\"count\":").append(mainBefore.getCount())
                .append("},\"main_hand_after\":{\"id\":\"").append(AgentGoalJson.escape(takenId))
                .append("\",\"count\":").append(taken.getCount())
                .append("},\"source\":{\"container\":\"maid_backpack\",\"slot\":").append(sourceSlot)
                .append("}");
        if (!mainBefore.isEmpty()) {
            json.append(",\"swapped\":{\"id\":\"").append(AgentGoalJson.escape(beforeId))
                    .append("\",\"count\":").append(mainBefore.getCount())
                    .append(",\"stored_slot\":").append(storeSlot).append('}');
        }
        json.append(",\"semantics\":\"one real matching item was moved from the maid backpack to ")
                .append("the main hand; a non-empty previous main hand was stored back into the ")
                .append("maid backpack in this call; no player or ender container was read\"}");
        return Outcome.success(json.toString());
    }

    static int findItemSlot(IItemHandler handler, ResourceLocation wanted) {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack stack = handler.getStackInSlot(slot);
            if (stack.isEmpty()) {
                continue;
            }
            if (BuiltInRegistries.ITEM.getKey(stack.getItem()).equals(wanted)) {
                return slot;
            }
        }
        return -1;
    }

    private static int findInsertSlot(IItemHandler handler, ItemStack stack) {
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            if (handler.insertItem(slot, stack, true).isEmpty()) {
                return slot;
            }
        }
        return -1;
    }
}
