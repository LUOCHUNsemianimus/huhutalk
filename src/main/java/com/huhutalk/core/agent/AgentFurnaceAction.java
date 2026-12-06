package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一次真实熔炉烧炼的服务端任务。
 *
 * <p>开始前只接受完全空的普通熔炉，并从女仆普通背包真实取出一份矿物与一份燃料放进
 * 原版 0/1 槽。批量任务一次装入多份输入和所需燃料。之后完全依赖服务端 tick 的原版熔炼。
 * 完成时只把炉内真实输出槽物品移入女仆背包，按同物品数量净增证明本次回收；满包时把
 * 余量留在炉内。任务被取消或目标失效时只丢弃跟踪，不修改炉内物品，因此不会重复发放。</p>
 */
final class AgentFurnaceAction {

    /** 单次烧炼的最大等待游戏刻（120 秒），超时只报告，不修改炉内物品。 */
    static final long MAX_WAIT_TICKS = 20L * 120L;
    static final int INPUT_SLOT = 0;
    static final int FUEL_SLOT = 1;
    static final int OUTPUT_SLOT = 2;

    private AgentFurnaceAction() {
    }

    record Outcome(boolean ok, String reason, String json) {

        static Outcome fail(String reason, String goalId) {
            return new Outcome(false, reason, AgentGoalJson.error(reason, goalId));
        }
    }

    record Start(boolean ok, String reason, String json, Job job) {

        static Start fail(String reason, String goalId) {
            return new Start(false, reason, AgentGoalJson.error(reason, goalId), null);
        }
    }

    record TickResult(boolean done, String status, String reason, String json) {
    }

    /** 跟踪当初接手的方块实体与投入槽，替换同坐标熔炉不能沿用旧任务。 */
    record Job(String goalId, UUID maidId, String actionId, ResourceKey<Level> dimension,
               BlockPos pos, String inputId, String fuelId, String expectedId,
               int expectedCount, int inputCount, long startGameTime, int cookingTicks,
               WeakReference<AbstractFurnaceBlockEntity> furnaceIdentity, ItemStack submittedInput) {
    }

    /**
     * 校验并开始一次烧炼。任何槽位非空、方块不是熔炉、输入没有原版烧炼配方或背包缺料
     * 都在修改世界/背包前返回。
     */
    static Start start(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                       String itemId, String fuelId) {
        return start(level, maid, goal, target, itemId, fuelId, 1, 1, null);
    }

    static Start startBatch(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                            String itemId, int inputCount, ItemStack fuel, int fuelCount) {
        return start(level, maid, goal, target, itemId, BuiltInRegistries.ITEM.getKey(fuel.getItem()).toString(),
                inputCount, fuelCount, fuel);
    }

    private static Start start(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                               String itemId, String fuelId, int inputCount, int fuelCount, ItemStack batchFuel) {
        if (itemId == null || itemId.isBlank()) {
            return Start.fail("smelt_item_required", goal.id());
        }
        if (fuelId == null || fuelId.isBlank()) {
            return Start.fail("smelt_fuel_required", goal.id());
        }
        ResourceLocation wanted = ResourceLocation.tryParse(itemId.trim());
        ResourceLocation wantedFuel = ResourceLocation.tryParse(fuelId.trim());
        if (wanted == null || wantedFuel == null) {
            return Start.fail("invalid_item_id", goal.id());
        }
        if (!AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), target)) {
            return Start.fail("target_not_visible", goal.id());
        }
        BlockState state = level.getBlockState(target);
        if (!state.is(Blocks.FURNACE)) {
            return Start.fail("not_a_furnace", goal.id());
        }
        if (!(level.getBlockEntity(target) instanceof AbstractFurnaceBlockEntity furnace)) {
            return Start.fail("not_a_furnace", goal.id());
        }
        for (int slot = INPUT_SLOT; slot <= OUTPUT_SLOT; slot++) {
            if (!furnace.getItem(slot).isEmpty()) {
                return Start.fail("furnace_not_empty", goal.id());
            }
        }
        IItemHandler handler = AgentCraftAction.backpack(maid);
        if (handler == null) {
            return Start.fail("backpack_unavailable", goal.id());
        }
        int inputSlot = AgentResourceAction.findItemSlot(handler, wanted);
        if (inputSlot < 0) {
            return Start.fail("item_not_in_backpack", goal.id());
        }
        int fuelSlot = AgentResourceAction.findItemSlot(handler, wantedFuel);
        if (fuelSlot < 0) {
            return Start.fail("fuel_not_in_backpack", goal.id());
        }
        ItemStack fuelCandidate = batchFuel == null ? handler.extractItem(fuelSlot, 1, true) : batchFuel;
        if (fuelCandidate.isEmpty() || !AbstractFurnaceBlockEntity.isFuel(fuelCandidate)
                || fuelCount < 1 || fuelCount > fuelCandidate.getMaxStackSize()) {
            return Start.fail("invalid_fuel", goal.id());
        }
        ItemStack inputCandidate = handler.extractItem(inputSlot, 1, true);
        if (inputCandidate.isEmpty() || inputCount < 1 || inputCount > inputCandidate.getMaxStackSize()
                || (batchFuel == null && inputSlot == fuelSlot && handler.getStackInSlot(inputSlot).getCount() < 2)) {
            return Start.fail("insufficient_smelting_materials", goal.id());
        }
        var withdrawals = new ArrayList<Withdrawal>();
        if (!planWithdrawal(handler, withdrawals, inputSlot, inputCandidate, inputCount)
                || !planWithdrawal(handler, withdrawals, batchFuel == null ? fuelSlot : 0, fuelCandidate, fuelCount)) {
            return Start.fail("insufficient_smelting_materials", goal.id());
        }
        SingleRecipeInput single = new SingleRecipeInput(inputCandidate);
        java.util.Optional<RecipeHolder<SmeltingRecipe>> holder =
                level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, single, level);
        if (holder.isEmpty()) {
            return Start.fail("no_smelting_recipe", goal.id());
        }
        SmeltingRecipe recipe = holder.get().value();
        ItemStack expected = recipe.assemble(single, level.registryAccess());
        if (expected.isEmpty()) {
            return Start.fail("no_smelting_result", goal.id());
        }

        if (!withdraw(handler, withdrawals)) {
            return Start.fail("inventory_changed", goal.id());
        }

        furnace.setItem(INPUT_SLOT, inputCandidate.copyWithCount(inputCount));
        furnace.setItem(FUEL_SLOT, fuelCandidate.copyWithCount(fuelCount));
        furnace.setChanged();

        String actionId = UUID.randomUUID().toString();
        String expectedId = BuiltInRegistries.ITEM.getKey(expected.getItem()).toString();
        Job job = new Job(goal.id(), maid.getUUID(), actionId, goal.dimension(), target.immutable(),
                wanted.toString(), wantedFuel.toString(), expectedId, expected.getCount(), inputCount,
                level.getGameTime(), recipe.getCookingTime(), new WeakReference<>(furnace),
                furnace.getItem(INPUT_SLOT));
        StringBuilder json = new StringBuilder(640);
        json.append("{\"ok\":true,\"status\":\"smelting_started\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(goal.id()))
                .append("\",\"action_id\":\"").append(AgentGoalJson.escape(actionId))
                .append("\",\"furnace\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ())
                .append("},\"input\":\"").append(AgentGoalJson.escape(wanted.toString()))
                .append("\",\"fuel\":\"").append(AgentGoalJson.escape(wantedFuel.toString()))
                .append("\",\"input_count\":").append(inputCount)
                .append(",\"fuel_count\":").append(fuelCount)
                .append(",\"expected\":{\"id\":\"").append(AgentGoalJson.escape(expectedId))
                .append("\",\"count\":").append(expected.getCount())
                .append("},\"semantics\":\"real inputs and fuel were placed in ")
                .append("the empty vanilla furnace; no result exists yet\"}");
        return new Start(true, "", json.toString(), job);
    }

    private record Withdrawal(int slot, ItemStack stack) {}

    private static boolean planWithdrawal(IItemHandler handler, List<Withdrawal> plan, int firstSlot,
                                          ItemStack item, int count) {
        for (int slot = firstSlot; slot < handler.getSlots() && count > 0; slot++) {
            ItemStack available = handler.extractItem(slot, item.getMaxStackSize(), true);
            if (!ItemStack.isSameItemSameComponents(available, item)) continue;
            int reserved = 0;
            for (var withdrawal : plan) {
                if (withdrawal.slot() == slot) reserved += withdrawal.stack().getCount();
            }
            int amount = Math.min(count, available.getCount() - reserved);
            if (amount <= 0) continue;
            plan.add(new Withdrawal(slot, available.copyWithCount(amount)));
            count -= amount;
        }
        return count == 0;
    }

    private static boolean withdraw(IItemHandler handler, List<Withdrawal> plan) {
        var taken = new ArrayList<Withdrawal>();
        for (var withdrawal : plan) {
            ItemStack expected = withdrawal.stack();
            ItemStack actual = handler.extractItem(withdrawal.slot(), expected.getCount(), false);
            if (!actual.isEmpty()) taken.add(new Withdrawal(withdrawal.slot(), actual));
            if (!ItemStack.matches(expected, actual)) {
                for (var restore : taken.reversed()) handler.insertItem(restore.slot(), restore.stack(), false);
                return false;
            }
        }
        return true;
    }

    /**
     * 服务端 tick 推进。输出槽出现真实预期产物时才尝试回收；任务本身不制造物品。
     */
    static TickResult tick(ServerLevel level, EntityMaid maid, Job job, long now) {
        return tick(level, maid, job, now, 0);
    }

    /** Collect one recipe output, even if several finished while pickup was paused. */
    static TickResult tick(ServerLevel level, EntityMaid maid, Job job, long now, int collected) {
        long elapsed = Math.max(0L, now - job.startGameTime());
        if (elapsed > MAX_WAIT_TICKS) {
            return new TickResult(true, "blocked", "smelt_timeout",
                    errorJson(job, "smelt_timeout", elapsed));
        }
        if (!level.hasChunkAt(job.pos())) {
            return new TickResult(false, "running", "furnace_unloaded", null);
        }
        BlockState state = level.getBlockState(job.pos());
        if (!state.is(Blocks.FURNACE)) {
            return new TickResult(true, "blocked", "furnace_lost",
                    errorJson(job, "furnace_lost", elapsed));
        }
        BlockEntity blockEntity = level.getBlockEntity(job.pos());
        if (!(blockEntity instanceof AbstractFurnaceBlockEntity furnace)
                || furnace != job.furnaceIdentity().get()) {
            return new TickResult(true, "blocked", "furnace_lost",
                    errorJson(job, "furnace_lost", elapsed));
        }
        ItemStack input = furnace.getItem(INPUT_SLOT);
        ItemStack output = furnace.getItem(OUTPUT_SLOT);
        int ready = output.getCount() / job.expectedCount();
        if ((!input.isEmpty() && input != job.submittedInput())
                || input.getCount() + ready != job.inputCount() - collected) {
            String reason = output.isEmpty() ? "furnace_input_changed" : "unexpected_furnace_output";
            return new TickResult(true, "blocked", reason, errorJson(job, reason, elapsed));
        }
        if (output.isEmpty()) {
            return new TickResult(false, "running", "smelting", null);
        }
        if (output.getCount() % job.expectedCount() != 0 || ready == 0
                || elapsed < (long) (collected + ready) * job.cookingTicks()
                || !output.is(BuiltInRegistries.ITEM.get(ResourceLocation.tryParse(job.expectedId())))) {
            return new TickResult(true, "blocked", "unexpected_furnace_output",
                    errorJson(job, "unexpected_furnace_output", elapsed));
        }
        if (maid.getEyePosition().distanceToSqr(job.pos().getCenter())
                > AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                || !AgentOreObservation.isVisibleTarget(level, maid.getEyePosition(), job.pos())) {
            return new TickResult(true, "blocked", "furnace_out_of_reach",
                    errorJson(job, "furnace_out_of_reach", elapsed));
        }
        IItemHandler handler = AgentCraftAction.backpack(maid);
        if (handler == null) {
            return new TickResult(true, "blocked", "backpack_unavailable",
                    errorJson(job, "backpack_unavailable", elapsed));
        }
        Item outputItem = output.getItem();
        int before = countItem(handler, outputItem);
        ItemStack proposed = output.copyWithCount(job.expectedCount());
        ItemStack remainder = ItemHandlerHelper.insertItemStacked(handler, proposed, false);
        int inserted = job.expectedCount() - remainder.getCount();
        int left = output.getCount() - inserted;
        furnace.setItem(OUTPUT_SLOT, left == 0 ? ItemStack.EMPTY : output.copyWithCount(left));
        furnace.setChanged();
        int after = countItem(handler, outputItem);
        int gained = Math.max(0, after - before);
        int proven = inserted > 0 && inserted == gained ? inserted : 0;
        String pickupStatus = remainder.isEmpty() && proven == job.expectedCount() ? "collected"
                : proven > 0 ? "partial" : "output_remaining";

        StringBuilder json = new StringBuilder(768);
        json.append("{\"ok\":true,\"status\":\"smelted\",\"goal_id\":\"")
                .append(AgentGoalJson.escape(job.goalId()))
                .append("\",\"action_id\":\"").append(AgentGoalJson.escape(job.actionId()))
                .append("\",\"furnace\":{\"x\":").append(job.pos().getX())
                .append(",\"y\":").append(job.pos().getY())
                .append(",\"z\":").append(job.pos().getZ())
                .append("},\"item\":\"").append(AgentGoalJson.escape(job.expectedId()))
                .append("\",\"elapsed_ticks\":").append(elapsed)
                .append(",\"pickup\":{\"status\":\"").append(pickupStatus)
                .append("\",\"output_before\":").append(output.getCount())
                .append(",\"inserted\":").append(inserted)
                .append(",\"inventory_gain\":").append(gained)
                .append(",\"proven_items\":").append(proven)
                .append(",\"remaining_in_furnace\":").append(left)
                .append("},\"semantics\":\"this receipt only proves the real vanilla furnace output ")
                .append("from this one input; proven items require the same inventory to gain the ")
                .append("same item in this tick\"}");
        return new TickResult(true, "smelted", pickupStatus, json.toString());
    }

    /** 当前任务的可核验炉内事实；未加载时明确标注而不触发加载。 */
    static String describe(ServerLevel level, Job job, long now) {
        if (job == null) {
            return null;
        }
        StringBuilder json = new StringBuilder(384);
        json.append("{\"action_id\":\"").append(AgentGoalJson.escape(job.actionId()))
                .append("\",\"furnace\":{\"x\":").append(job.pos().getX())
                .append(",\"y\":").append(job.pos().getY())
                .append(",\"z\":").append(job.pos().getZ())
                .append("},\"elapsed_ticks\":").append(Math.max(0L, now - job.startGameTime()));
        if (!level.hasChunkAt(job.pos())) {
            return json.append(",\"status\":\"unloaded\"}").toString();
        }
        BlockState state = level.getBlockState(job.pos());
        if (!state.is(Blocks.FURNACE)) {
            return json.append(",\"status\":\"furnace_lost\"}").toString();
        }
        if (!(level.getBlockEntity(job.pos()) instanceof AbstractFurnaceBlockEntity furnace)
                || furnace != job.furnaceIdentity().get()) {
            return json.append(",\"status\":\"furnace_lost\"}").toString();
        }
        json.append(",\"status\":\"")
                .append(state.getValue(FurnaceBlock.LIT) ? "lit" : "idle").append('"')
                .append(",\"input\":");
        appendStack(json, furnace.getItem(INPUT_SLOT));
        json.append(",\"fuel\":");
        appendStack(json, furnace.getItem(FUEL_SLOT));
        json.append(",\"output\":");
        appendStack(json, furnace.getItem(OUTPUT_SLOT));
        return json.append('}').toString();
    }

    private static void appendStack(StringBuilder json, ItemStack stack) {
        if (stack.isEmpty()) {
            json.append("null");
            return;
        }
        json.append("{\"id\":\"").append(AgentGoalJson.escape(
                        BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()))
                .append("\",\"count\":").append(stack.getCount()).append('}');
    }

    private static String errorJson(Job job, String reason, long elapsed) {
        return "{\"ok\":false,\"status\":\"blocked\",\"reason\":\""
                + AgentGoalJson.escape(reason) + "\",\"goal_id\":\""
                + AgentGoalJson.escape(job.goalId()) + "\",\"action_id\":\""
                + AgentGoalJson.escape(job.actionId()) + "\",\"furnace\":{\"x\":"
                + job.pos().getX() + ",\"y\":" + job.pos().getY() + ",\"z\":"
                + job.pos().getZ() + "},\"elapsed_ticks\":" + elapsed + "}";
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
}
