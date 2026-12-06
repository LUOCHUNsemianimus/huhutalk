package com.huhutalk.core.social;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.core.agent.AgentBookOrder;
import com.huhutalk.core.agent.AgentExactBookCargo;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.agent.ProbeOwner;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.chat.InventorySaveReceipt;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.transfer.MaidTransferService;
import com.huhutalk.init.HuhuTalkItems;
import com.huhutalk.network.GroupChatPayloads.Action;
import com.huhutalk.network.GroupChatPayloads.Request;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentBookOrderGameTest {
    private static final String ITEM = AgentBookOrder.ITEM;
    private static final String SPEC = "锋利Ⅴ/耐久Ⅲ/横扫之刃Ⅱ";
    private static final Map<String, Integer> EXACT = Map.of(
            "minecraft:sharpness", 5, "minecraft:unbreaking", 3, "minecraft:sweeping_edge", 2);
    private static final Map<String, Integer> WRONG = Map.of(
            "minecraft:sharpness", 4, "minecraft:unbreaking", 3, "minecraft:sweeping_edge", 2);
    private static final Map<String, Integer> EXTRA = Map.of(
            "minecraft:sharpness", 5, "minecraft:unbreaking", 3, "minecraft:sweeping_edge", 2, "minecraft:mending", 1);

    @GameTest(template = "workflow_empty", batch = "book_order_private")
    public static void privateBookOrder(GameTestHelper helper) {
        var origin = helper.absolutePos(new BlockPos(2, 2, 2));
        try (var connection = ProbeOwner.connect(helper.getLevel(), origin)) {
            var owner = connection.player();
            var maid = spawn(helper, owner, origin.offset(2, 0, 0));
            var bag = maid.getAvailableBackpackInv();
            try {
                helper.assertTrue(!begin(owner, maid, "帮我钓一本锋利VI的附魔书").get("ok").getAsBoolean(),
                        "An out-of-range enchantment level must reject the order");
                helper.assertTrue(!begin(owner, maid, "帮我钓一本锋利V/亡灵杀手V的附魔书").get("ok").getAsBoolean(),
                        "An incompatible enchantment pair must reject the order");
                bag.setStackInSlot(0, book(helper, WRONG));
                var start = begin(owner, maid, "帮我钓一本" + SPEC + "的附魔书");
                helper.assertTrue(start.get("ok").getAsBoolean(), "The phone order must start: " + start);
                String id = start.get("goal_id").getAsString();
                bag.setStackInSlot(1, book(helper, EXTRA));
                helper.assertTrue(!AgentGoalService.claimGoalItems(owner, id).ok(),
                        "Wrong levels and extra enchantments must leave private progress unfulfilled");
                bag.setStackInSlot(2, book(helper, EXACT));
                helper.assertTrue(AgentGoalService.claimGoalItems(owner, id).totalCount() == 1
                                && exactReceived(owner) == 1 && owner.getInventory().countItem(Items.ENCHANTED_BOOK) == 1
                                && AgentBookOrder.matches(bag.getStackInSlot(0), ITEM, WRONG)
                                && AgentBookOrder.matches(bag.getStackInSlot(1), ITEM, EXTRA) && bag.getStackInSlot(2).isEmpty(),
                        "The player must receive the exact book and leave both other books in place");
                helper.succeed();
            } finally {
                maid.discard();
            }
        }
    }

    @GameTest(template = "workflow_empty", batch = "book_order_team", timeoutTicks = 600)
    public static void restoredTeamBookOrderHandsOffAndSendsAttachments(GameTestHelper helper) throws IOException {
        new TeamTrial(helper).start();
    }

    private static com.google.gson.JsonObject begin(ServerPlayer owner, EntityMaid maid, String text) {
        var callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                MaidStableIdHelper.getOrCreateStableId(maid));
        callback.enableAgentGoal(text);
        return JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
    }

    private static EntityMaid spawn(GameTestHelper helper, ServerPlayer owner, BlockPos pos) {
        var level = helper.getLevel();
        var maid = new EntityMaid(level);
        maid.setPos(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setHomeModeEnable(false);
        maid.setTask(TaskManager.getIdleTask());
        maid.setMaidBackpackType(new BigBackpack());
        maid.setPersistenceRequired();
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_WATCH.get()));
        helper.assertTrue(level.addFreshEntity(maid), "The phone-equipped maid must join the world");
        return maid;
    }

    private static ItemStack book(GameTestHelper helper, Map<String, Integer> levels) {
        var registry = helper.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        var stored = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        levels.forEach((id, level) -> stored.set(registry.getHolder(ResourceLocation.parse(id)).orElseThrow(), level));
        var book = new ItemStack(Items.ENCHANTED_BOOK);
        book.set(DataComponents.STORED_ENCHANTMENTS, stored.toImmutable());
        return book;
    }

    private static long exactReceived(ServerPlayer owner) {
        return owner.getInventory().items.stream().filter(stack -> AgentBookOrder.matches(stack, ITEM, EXACT)).count();
    }

    private static final class TeamTrial implements GameTestListener {
        private final GameTestHelper helper;
        private final ProbeOwner.Connected connection;
        private final ServerPlayer owner;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.WorldPolicy prior;
        private final List<EntityMaid> maids = new ArrayList<>();
        private UUID group;
        private EntityMaid carrier;
        private String goal;

        TeamTrial(GameTestHelper helper) throws IOException {
            this.helper = helper;
            var level = helper.getLevel();
            var origin = helper.absolutePos(new BlockPos(2, 2, 2));
            for (int x = -2; x <= 13; x++) {
                for (int z = -3; z <= 3; z++) {
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                }
            }
            connection = ProbeOwner.connect(level, origin.offset(12, 0, 0));
            owner = connection.player();
            policy = SpaceService.socialPolicy(level.getServer());
            prior = policy.world();
            helper.testInfo.addListener(this);
            var activity = new SocialPolicyStore.ActivityPermissions(true, true);
            policy.setWorld(prior.withActivity(SocialPolicyStore.Activity.ACTIVE)
                    .withFreeWorld(true).withActivityPermissions(activity));
            for (int z : new int[]{-3, 0, 3}) {
                var maid = spawn(helper, owner, origin.offset(0, 0, z));
                maids.add(maid);
                var scope = new SocialPolicyStore.Scope(owner.getUUID(), MaidStableIdHelper.getOrCreateStableId(maid));
                policy.setMaidRestrictions(scope, policy.maidRestrictions(scope).withActivityPermissions(activity));
                var bag = maid.getAvailableBackpackInv();
                bag.setStackInSlot(0, book(helper, WRONG));
                bag.setStackInSlot(2, book(helper, EXTRA));
                var existing = book(helper, EXACT);
                existing.set(DataComponents.CUSTOM_NAME, Component.literal("Starting stock"));
                bag.setStackInSlot(1, existing);
            }
        }

        void start() {
            helper.startSequence().thenIdle(5)
                    .thenWaitUntil(() -> GroupChatGameTestAccess.requireCommissionContacts(helper, owner, members()))
                    .thenExecute(this::order).thenWaitUntil(this::assignment).thenExecute(() -> {
                        ship();
                        var bag = carrier.getAvailableBackpackInv();
                        bag.setStackInSlot(7, bag.extractItem(1, 1, false));
                        putReceivedBook(5);
                        roundTripInventory();
                    }).thenWaitUntil(this::handoff).thenSucceed();
        }

        private void putReceivedBook(int slot) {
            var obtained = book(helper, EXACT);
            carrier.getAvailableBackpackInv().setStackInSlot(slot, obtained);
            // This fixture isolates transfer replay. The hook and anvil fixtures prove physical acquisition.
            AgentExactBookCargo.received(carrier, goal, obtained);
        }

        private void roundTripInventory() {
            carrier.load(carrier.saveWithoutId(new CompoundTag()));
        }

        private List<Actor> members() {
            return maids.stream().map(maid -> Actor.maid(UUID.fromString(MaidStableIdHelper.getOrCreateStableId(maid)))).toList();
        }

        private void order() {
            try {
                var reply = GroupChatService.handleRequest(owner,
                        new Request(UUID.randomUUID(), Action.CREATE, null, 0, "Book orders", members()));
                helper.assertTrue(reply.status() == Status.OK && !reply.groups().isEmpty(), "The group must be created");
                group = reply.groups().getFirst().id();
                var ledger = GroupTeamLedger.get(owner.server);
                send("【不限感知】钓一本锋利VI的附魔书");
                send("【不限感知】钓一本锋利V和亡灵杀手V的附魔书");
                helper.assertTrue(ledger.order(group) == null, "Invalid book orders must not open a group commission");
                send("【不限感知】请钓两本附魔书（" + SPEC + "）");
                var restored = GroupTeamLedger.load(ledger.save(new CompoundTag(), owner.registryAccess()),
                        owner.registryAccess()).order(group);
                helper.assertTrue(restored != null && EXACT.equals(restored.bookLevels)
                                && restored.wanted.getOrDefault(ITEM, 0) == 2
                                && maids.stream().allMatch(maid -> restored.startingStock
                                        .getOrDefault(maid.getUUID(), Map.of()).getOrDefault(ITEM, 0) == 1),
                        "Reload must preserve the specification and count only the exact starting book");
                ledger.put(restored);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private void send(String text) throws IOException {
            var response = GroupChatService.handleRequest(owner,
                    new Request(UUID.randomUUID(), Action.SEND, group, 0, text, List.of()));
            helper.assertTrue(response.status() == Status.OK, "The commission text must reach normal group chat");
        }

        private void assignment() {
            var order = GroupTeamLedger.get(owner.server).order(group);
            helper.assertTrue(order.work.size() == 1, "Waiting for the exact book assignment");
            var assigned = order.work.values().iterator().next();
            goal = assigned.goal();
            carrier = maids.stream().filter(maid -> maid.getUUID().equals(assigned.worker().entity())).findFirst().orElseThrow();
        }

        private void ship() {
            String stableId = MaidStableIdHelper.getOrCreateStableId(carrier);
            var bag = carrier.getAvailableBackpackInv();
            traceAttachment("before_wrong", stableId, null);
            bag.setStackInSlot(3, book(helper, WRONG));
            var wrong = AgentGoalService.requestTeamCargoAttachment(owner, carrier, stableId, ITEM, null);
            traceAttachment("wrong_book", stableId, wrong);
            helper.assertTrue(wrong == MaidTransferService.IronReturnResult.UNAVAILABLE,
                    "A new wrong-level book must not authorize an attachment");
            bag.setStackInSlot(4, book(helper, EXACT));
            helper.assertTrue(AgentGoalService.requestTeamCargoAttachment(owner, carrier, stableId, ITEM, null)
                            == MaidTransferService.IronReturnResult.UNAVAILABLE,
                    "An exact book without a receipt must remain private");
            putReceivedBook(4);
            roundTripInventory();
            bag = carrier.getAvailableBackpackInv();
            traceAttachment("new_exact_before_send", stableId, null);
            var queued = AgentGoalService.requestTeamCargoAttachment(owner, carrier, stableId, ITEM, null);
            traceAttachment("first_send", stableId, queued);
            helper.assertTrue(queued == MaidTransferService.IronReturnResult.QUEUED
                            && bag.getStackInSlot(4).isEmpty() && bag.getStackInSlot(1).has(DataComponents.CUSTOM_NAME)
                            && exactReceived(owner) == 0,
                    "Early attachment must queue one net new matching book, observed " + queued);
            try {
                var receipt = GroupTeamDelegation.cargoReceipt(owner.server, goal, carrier.getUUID());
                helper.assertTrue(receipt != null && receipt.debited() && !receipt.claimed()
                                && receipt.owner().equals(owner.getUUID()) && receipt.goal().equals(goal)
                                && receipt.count() == 1 && EXACT.equals(receipt.storedEnchantments()),
                        "The attachment ledger must retain the exact specification");
                var repeated = AgentGoalService.requestTeamCargoAttachment(owner, carrier, stableId, ITEM, null);
                traceAttachment("repeat_send:" + receipt.id(), stableId, repeated);
                helper.assertTrue(repeated == MaidTransferService.IronReturnResult.QUEUED
                                && MaidTransferService.teamCargoReceipts(owner.server, GroupTeamLedger.get(owner.server)
                                        .order(group).id).equals(List.of(receipt))
                                && bag.getStackInSlot(1).has(DataComponents.CUSTOM_NAME),
                        "Resending must reuse the unique attachment without debiting starting stock");
                MaidTransferService.claim(owner, stableId, receipt.id());
                MaidTransferService.claim(owner, stableId, receipt.id());
                traceAttachment("repeat_claim:" + receipt.id(), stableId, null);
                helper.assertTrue(exactReceived(owner) == 1, "The attachment must credit the exact book once");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private void handoff() {
            var bag = carrier.getAvailableBackpackInv();
            helper.assertTrue(exactReceived(owner) == 2 && owner.getInventory().countItem(Items.ENCHANTED_BOOK) == 2
                            && AgentBookOrder.matches(bag.getStackInSlot(0), ITEM, WRONG)
                            && AgentBookOrder.matches(bag.getStackInSlot(2), ITEM, EXTRA)
                            && AgentBookOrder.matches(bag.getStackInSlot(3), ITEM, WRONG)
                            && bag.getStackInSlot(5).isEmpty() && bag.getStackInSlot(7).has(DataComponents.CUSTOM_NAME),
                    "Both routes together must move exactly two matching books and leave all baseline stock intact");
        }

        private void traceAttachment(String stage, String stableId, MaidTransferService.IronReturnResult result) {
            var order = GroupTeamLedger.get(owner.server).order(group);
            var bag = carrier.getAvailableBackpackInv();
            int exact = 0;
            int wrong = 0;
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                var stack = bag.getStackInSlot(slot);
                if (AgentBookOrder.matches(stack, ITEM, EXACT)) exact += stack.getCount();
                if (AgentBookOrder.matches(stack, ITEM, WRONG)) wrong += stack.getCount();
            }
            System.out.println("[book-attachment] stage=" + stage + " tick=" + owner.level().getGameTime()
                    + " goal=" + goal + " stableId=" + stableId + " worker=" + carrier.getUUID()
                    + " owner=" + owner.getUUID() + " ownerExact=" + exactReceived(owner)
                    + " ownerBooks=" + owner.getInventory().countItem(Items.ENCHANTED_BOOK)
                    + " workerExact=" + exact + " workerWrong=" + wrong + " remaining=" + order.remaining(ITEM)
                    + " distanceSquared=" + owner.distanceToSqr(carrier) + " task=" + carrier.getTask().getUid()
                    + " canSave=" + InventorySaveReceipt.canSaveEntity(carrier) + " active="
                    + AgentGoalService.activeTeamCargoItem(owner, carrier) + " limit="
                    + GroupTeamDelegation.earlyCargoLimit(owner, carrier, order.id, goal, ITEM) + " result=" + result
                    + " recentAudit=" + order.audit.stream().skip(Math.max(0, order.audit.size() - 5)).toList());
        }

        private void cleanup() {
            maids.forEach(EntityMaid::discard);
            connection.close();
            try {
                policy.setWorld(prior);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        @Override public void testStructureLoaded(GameTestInfo test) {}
        @Override public void testPassed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        @Override public void testFailed(GameTestInfo test, GameTestRunner runner) { cleanup(); }
        @Override public void testAddedForRerun(GameTestInfo oldTest, GameTestInfo newTest, GameTestRunner runner) {}
    }
}
