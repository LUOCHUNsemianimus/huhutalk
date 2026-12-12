package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 一次显式目标物资领取的服务端库存部分。
 *
 * <p>从女仆真实可用背包逐栈转入在线所有者背包。团队食物订单也可交付工作餐
 * 移到手上的同种食物。调用前由
 * {@link AgentGoalService} 在同一条服务端线程内完成所有者、维度、目标、stableId、
 * 手机、距离和进度预检。</p>
 */
public final class AgentGoalDelivery {

    /** 玩家与目标女仆的最大领取距离（格）；需要玩家实际靠近女仆才能领取。 */
    static final double MAX_CLAIM_DISTANCE_SQ = 8.0D * 8.0D;

    private AgentGoalDelivery() {
    }

    /**
     * 一次领取的库存结果；{@code ok()} 只表示至少有一件物品真实进入玩家背包。
     * {@code receipts} 中每一份都与实际插入数量严格对应，失败/部分失败不产生虚假收据。
     */
    public record Result(String reason, List<AgentGoalProgress.Delivery> receipts,
                         int totalCount, int itemTypes) {
        public Result {
            reason = reason == null ? "" : reason;
            receipts = receipts == null ? List.of() : List.copyOf(receipts);
        }

        public boolean ok() {
            return totalCount > 0;
        }

        static Result fail(String reason) {
            return new Result(reason, List.of(), 0, 0);
        }
    }

    /**
     * 按已对账进度从女仆可用背包转交物品。
     *
     * <p>可领取量由 {@link AgentGoalProgress.Report} 的 {@code confirmed - delivered}
     * 决定：它同时满足“不超过契约需要”“扣除起始库存后的未交付净增”两条边界。实际
     * 每栈再受玩家背包即时容量限制。先模拟插入再真实扣除，保证背包变化、组件和数量
     * 都以真实 ItemStack 为准；放不下的部分不会留下、掉落或复制。</p>
     */
    static Result claim(EntityMaid maid, ServerPlayer player, AgentGoal goal,
                        AgentGoalProgress.Report report) {
        return claim(maid, player, goal, report, false);
    }

    static Result claimTeamCargo(EntityMaid maid, ServerPlayer player, AgentGoal goal,
                                 AgentGoalProgress.Report report) {
        return claim(maid, player, goal, report, AgentLocationSource.foodCargo(goal.contract()));
    }

    private static Result claim(EntityMaid maid, ServerPlayer player, AgentGoal goal,
                                AgentGoalProgress.Report report, boolean includeHands) {
        if (maid == null || player == null || goal == null || report == null) {
            return Result.fail("invalid_claim");
        }
        if (!report.verified()) {
            return Result.fail(report.reason().isBlank() ? "progress_unverified" : report.reason());
        }
        var backpack = maid.getAvailableBackpackInv();
        if (backpack == null) {
            return Result.fail("backpack_unavailable");
        }
        var playerInventory = new PlayerMainInvWrapper(player.getInventory());

        Map<String, Integer> planned = new LinkedHashMap<>();
        for (AgentGoalProgress.ItemProgress item : report.items()) {
            int claimable = Math.max(0, item.confirmed() - item.delivered());
            if (claimable > 0) {
                planned.put(item.itemId(), claimable);
            }
        }
        if (planned.isEmpty()) {
            return Result.fail("no_claimable_items");
        }

        Map<String, Integer> claimedByItem = new LinkedHashMap<>();
        boolean sawCandidate = false;
        boolean blockedByCapacity = false;
        for (Map.Entry<String, Integer> entry : planned.entrySet()) {
            var requirement = goal.contract().requirements().stream()
                    .filter(candidate -> candidate.itemId().equals(entry.getKey())).findFirst().orElseThrow();
            Predicate<ItemStack> matches = requirement::matches;
            var moved = goal.isTeamOrder() && !requirement.storedEnchantments().isEmpty()
                    ? moveExactBooks(maid, playerInventory, null, goal.id(), requirement, entry.getValue())
                    : move(backpack, playerInventory, matches, entry.getValue());
            if (moved.count() > 0) claimedByItem.put(entry.getKey(), moved.count());
            sawCandidate |= moved.sawCandidate();
            blockedByCapacity |= moved.blockedByCapacity();
            if (includeHands && moved.count() < entry.getValue()) {
                var fromHands = move(maid.getHandsInvWrapper(), playerInventory, matches, entry.getValue() - moved.count());
                if (fromHands.count() > 0) claimedByItem.merge(entry.getKey(), fromHands.count(), Integer::sum);
                sawCandidate |= fromHands.sawCandidate();
                blockedByCapacity |= fromHands.blockedByCapacity();
            }
        }

        return completedOrFailed(goal, claimedByItem, blockedByCapacity, sawCandidate);
    }

    record Move(int count, boolean sawCandidate, boolean blockedByCapacity) {}

    static void observeTeamCargo(MinecraftServer server, AgentGoal goal, EntityMaid maid) {
        com.huhutalk.core.social.GroupTeamDelegation.observeCargo(server, goal.id(), maid);
    }

    static int handoffTeamCargo(ServerPlayer owner, Entity source, Entity target, String item, int count,
                               Map<String, Integer> storedEnchantments) {
        if (AgentNativeFishing.fishItem(item) || !(source instanceof EntityMaid from) || !(target instanceof EntityMaid to)
                || source.level() != owner.level() || !from.isOwnedBy(owner) || !to.isOwnedBy(owner)
                || !AgentGoalService.canStartTeamWorker(owner, source)
                || !AgentGoalService.canStartTeamWorker(owner, target)) return 0;
        if (!storedEnchantments.isEmpty()) {
            var goal = AgentGoalService.goalFor(owner.server, from.getUUID());
            var destination = to.getAvailableBackpackInv();
            if (goal == null || !goal.isTeamOrder() || !canHandoff(from, to) || destination == null) return 0;
            var requirement = new AgentGoalProgress.Requirement(item, count, storedEnchantments);
            var available = AgentExactBookCargo.slots(from, goal.id(), requirement);
            if (available.isEmpty()) return 0;
            AgentExactBookCargo.capture(to, goal.id());
            return moveExactBooks(from, destination, to, goal.id(), requirement, count).count();
        }
        Predicate<ItemStack> matches = stack -> AgentBookOrder.matches(stack, item, storedEnchantments);
        int moved = handoff(from, to, matches, count);
        if (moved < count && AgentLocationSource.isFood(item) && canHandoff(from, to)) {
            var backpack = to.getAvailableBackpackInv();
            if (backpack != null) moved += move(from.getHandsInvWrapper(), backpack, matches, count - moved).count();
        }
        return moved;
    }

    private static Move moveExactBooks(EntityMaid maid, IItemHandler destination, EntityMaid recipient, String goal,
                                       AgentGoalProgress.Requirement requirement, int limit) {
        var bag = maid.getAvailableBackpackInv();
        var available = AgentExactBookCargo.slots(maid, goal, requirement);
        int remaining = limit;
        boolean blocked = false;
        for (var entry : available.entrySet()) {
            if (remaining <= 0) break;
            int slot = entry.getKey();
            var stack = bag.getStackInSlot(slot).copy();
            var moved = move(bag, destination, requirement::matches, Math.min(remaining, entry.getValue()),
                    slot, slot + 1);
            blocked |= moved.blockedByCapacity();
            if (moved.count() == 0) continue;
            var transferred = stack.copyWithCount(moved.count());
            AgentExactBookCargo.debited(maid, goal, transferred);
            if (recipient != null) AgentExactBookCargo.received(recipient, goal, transferred);
            remaining -= moved.count();
        }
        return new Move(limit - remaining, !available.isEmpty(), blocked);
    }

    static int handoff(EntityMaid source, EntityMaid target, java.util.function.Predicate<ItemStack> matches,
                       int limit) {
        if (!canHandoff(source, target)) return 0;
        var from = source.getAvailableBackpackInv();
        var to = target.getAvailableBackpackInv();
        return from == null || to == null ? 0 : move(from, to, matches, limit).count();
    }

    static boolean canHandoff(EntityMaid source, EntityMaid target) {
        return source != target && source.getOwnerUUID() != null && source.getOwnerUUID().equals(target.getOwnerUUID())
                && source.level() == target.level() && source.isAlive() && target.isAlive()
                && source.onGround() && target.onGround() && !AgentNativeGeometry.inLiquid(source) && !AgentNativeGeometry.inLiquid(target)
                && source.distanceToSqr(target) <= 25 && handoffVisible(source, target);
    }

    static boolean handoffVisible(EntityMaid source, Entity recipient) {
        return source.level() instanceof net.minecraft.server.level.ServerLevel level
                && source.hasLineOfSight(recipient)
                && AgentToolUse.blockingEntity(level, source, source.getEyePosition(), recipient.getEyePosition(),
                        recipient) == null;
    }

    static boolean handoffVisibleFrom(net.minecraft.server.level.ServerLevel level, EntityMaid source,
                                      net.minecraft.world.phys.Vec3 feet, Entity recipient) {
        if (recipient.distanceToSqr(feet) > 9) return false;
        var eye = feet.add(0, source.getEyeHeight(), 0);
        var recipientEye = recipient.getEyePosition();
        return level.clip(new net.minecraft.world.level.ClipContext(eye, recipientEye,
                        net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, source)).getType()
                        == net.minecraft.world.phys.HitResult.Type.MISS
                && AgentToolUse.blockingEntity(level, source, eye, recipientEye, recipient) == null;
    }

    static int count(EntityMaid maid, String item) {
        return count(maid.getAvailableBackpackInv(), item);
    }

    static int countTeamCargo(EntityMaid maid, String item) {
        int inBag = count(maid, item);
        return AgentLocationSource.isFood(item)
                ? addCapped(inBag, count(maid.getHandsInvWrapper(), item)) : inBag;
    }

    static int countTeamCargo(EntityMaid maid, AgentGoalProgress.Requirement requirement) {
        if (requirement.storedEnchantments().isEmpty()) return countTeamCargo(maid, requirement.itemId());
        return count(maid.getAvailableBackpackInv(), requirement::matches);
    }

    private static int count(IItemHandler inventory, String item) {
        return count(inventory, stack -> item.equals(itemId(stack)));
    }

    static int count(IItemHandler inventory, Predicate<ItemStack> matches) {
        if (inventory == null) return 0;
        int count = 0;
        for (int slot = 0; slot < inventory.getSlots(); slot++) {
            var stack = inventory.getStackInSlot(slot);
            if (!stack.isEmpty() && matches.test(stack)) count = addCapped(count, stack.getCount());
        }
        return count;
    }

    static Move move(IItemHandlerModifiable source, IItemHandler destination,
                     java.util.function.Predicate<ItemStack> matches, int limit) {
        return move(source, destination, matches, limit, 0, source.getSlots());
    }

    static int moveReservedSlot(IItemHandlerModifiable source, IItemHandler destination, int slot,
                                String item, int limit) {
        var expected = source.getStackInSlot(slot).copy();
        if (!item.equals(itemId(expected))) return 0;
        return move(source, destination, stack -> ItemStack.isSameItemSameTags(expected, stack),
                limit, slot, slot + 1).count();
    }

    private static Move move(IItemHandlerModifiable source, IItemHandler destination,
                             java.util.function.Predicate<ItemStack> matches, int limit, int first, int end) {
        int remaining = limit;
        boolean sawCandidate = false;
        boolean blockedByCapacity = false;
        for (int slot = first; slot < end && remaining > 0; slot++) {
            ItemStack stack = source.getStackInSlot(slot);
            if (stack.isEmpty() || !matches.test(stack)) continue;
            int offer = Math.min(remaining, stack.getCount());
            ItemStack probe = stack.copyWithCount(offer);
            int room = offer - ItemHandlerHelper.insertItemStacked(destination, probe, true).getCount();
            if (room <= 0) {
                blockedByCapacity = true;
                continue;
            }
            sawCandidate = true;
            ItemStack original = stack.copy();
            ItemStack extracted = source.extractItem(slot, room, false);
            if (extracted.isEmpty()) continue;
            int extractedCount = extracted.getCount();
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(destination, extracted.copy(), false);
            int inserted = extractedCount - leftover.getCount();
            if (!leftover.isEmpty()) {
                original.shrink(inserted);
                source.setStackInSlot(slot, original);
                blockedByCapacity = true;
            }
            remaining -= inserted;
        }
        return new Move(limit - remaining, sawCandidate, blockedByCapacity);
    }

    private static Result completedOrFailed(AgentGoal goal, Map<String, Integer> claimedByItem,
                                            boolean blockedByCapacity, boolean sawCandidate) {
        if (claimedByItem.isEmpty()) {
            return Result.fail(blockedByCapacity ? "player_inventory_full"
                    : sawCandidate ? "inventory_commit_failed" : "no_items_in_backpack");
        }

        List<AgentGoalProgress.Delivery> receipts = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, Integer> entry : claimedByItem.entrySet()) {
            int count = entry.getValue();
            if (count <= 0) {
                continue;
            }
            receipts.add(new AgentGoalProgress.Delivery(UUID.randomUUID().toString(),
                    goal.id(), goal.ownerUuid(), goal.maidUuid(), entry.getKey(), count, true));
            total = addCapped(total, count);
        }
        return new Result("", receipts, total, receipts.size());
    }

    private static String itemId(ItemStack stack) {
        var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id == null ? null : id.toString();
    }

    private static int addCapped(int left, int right) {
        long sum = (long) left + (long) right;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }
}
