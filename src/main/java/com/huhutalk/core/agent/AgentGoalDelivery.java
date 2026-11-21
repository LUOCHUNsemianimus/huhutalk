package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 一次显式目标物资领取的服务端库存部分。
 *
 * <p>只从女仆真实可用背包扣除物品，并逐栈放入在线所有者背包；装备仍按
 * {@link AgentGoalProgress} 原口径计入进度，但绝不从这里取走。调用前由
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
            String itemId = entry.getKey();
            int remaining = entry.getValue();
            for (int slot = 0; slot < backpack.getSlots() && remaining > 0; slot++) {
                ItemStack stack = backpack.getStackInSlot(slot);
                if (stack.isEmpty() || !itemId.equals(itemId(stack))) {
                    continue;
                }
                int offer = Math.min(remaining, stack.getCount());
                ItemStack probe = stack.copy();
                probe.setCount(offer);
                ItemStack probeLeftover = ItemHandlerHelper.insertItemStacked(
                        playerInventory, probe, true);
                int room = offer - probeLeftover.getCount();
                if (room <= 0) {
                    blockedByCapacity = true;
                    continue;
                }
                sawCandidate = true;
                ItemStack original = stack.copy();
                ItemStack extracted = backpack.extractItem(slot, room, false);
                if (extracted.isEmpty()) {
                    continue;
                }
                int extractedCount = extracted.getCount();
                ItemStack leftover = ItemHandlerHelper.insertItemStacked(
                        playerInventory, extracted.copy(), false);
                int inserted = extractedCount - leftover.getCount();
                if (inserted > 0) {
                    claimedByItem.merge(itemId, inserted, AgentGoalDelivery::addCapped);
                }
                // CombinedInvWrapper exposes the exact source slot. Restore the
                // original stack minus the actual insertion if simulation and commit differ.
                if (!leftover.isEmpty()) {
                    original.shrink(inserted);
                    backpack.setStackInSlot(slot, original);
                    blockedByCapacity = true;
                }
                remaining -= inserted;
            }
        }

        return completedOrFailed(goal, claimedByItem, blockedByCapacity, sawCandidate);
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
