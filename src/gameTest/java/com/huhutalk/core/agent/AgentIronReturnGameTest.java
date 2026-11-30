package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentIronReturnGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 700)
    public static void furnaceIngotWalksUpToMovingOwner(GameTestHelper helper) {
        new Trial(helper).setup();
    }

    private static final class Trial {
        private final GameTestHelper helper;
        private final BlockPos origin = new BlockPos(824_008, 230, 824_008);
        private EntityMaid maid;
        private ServerPlayer owner;
        private HuhuTalkChatCallback phone;
        private String goalId;
        private Vec3 previous;
        private boolean sawReturn;
        private boolean sawAscent;

        Trial(GameTestHelper helper) { this.helper = helper; }

        void setup() {
            var level = helper.getLevel();
            var cleanup = new AgentGameTestCleanup(helper, () -> owner, () -> maid, () -> phone, () -> goalId);
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) {
                cleanup.forceChunk(x, cz);
                level.getChunk(x, cz);
            }
            for (int x = -4; x <= 20; x++) {
                int height = Math.clamp(x - 5, 0, 4);
                for (int z = -3; z <= 4; z++) {
                    for (int y = -1; y <= height + 2; y++) {
                        level.setBlockAndUpdate(origin.offset(x, y, z),
                                (y < height ? Blocks.STONE : Blocks.AIR).defaultBlockState());
                    }
                }
            }
            owner = ProbeOwner.register(level);
            placeOwner(origin.north(2));
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true);
            maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            var bag = maid.getAvailableBackpackInv();
            bag.insertItem(0, new ItemStack(Items.IRON_INGOT, 2), false);
            bag.insertItem(1, new ItemStack(Items.RAW_IRON), false);
            bag.insertItem(2, new ItemStack(Items.FURNACE), false);
            bag.insertItem(3, new ItemStack(Items.COAL), false);
            helper.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            phone = new HuhuTalkChatCallback(maid.getAiChatManager(), new ArrayList<>(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid), false, null, true) {};
            phone.enableAgentGoal("【不限感知】请炼一块铁并带回来");
            helper.runAfterDelay(5, this::begin);
        }

        private void placeOwner(BlockPos stand) {
            owner.setPos(stand.getX() + .5, stand.getY(), stand.getZ() + .5);
        }

        private void begin() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone,
                    new AgentGoalBeginTool.Result("minecraft:iron_ingot", 1))).getAsJsonObject();
            helper.assertTrue(begun.get("ok").getAsBoolean(), "Could not begin " + begun);
            goalId = begun.get("goal_id").getAsString();
            placeOwner(origin.offset(13, 4, 0));
            check();
        }

        private void check() {
            Vec3 position = maid.position();
            helper.assertTrue(previous == null || position.distanceTo(previous) < 2.0, "Maid position jumped");
            previous = position;
            var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            helper.assertTrue(observed.get("ok").getAsBoolean(), "Observation failed " + observed);
            var trip = observed.getAsJsonObject("iron_return");
            var goal = observed.getAsJsonObject("goal");
            helper.assertTrue(!owner.getInventory().contains(new ItemStack(Items.IRON_INGOT)), "Iron was inserted into the owner's inventory");
            if (trip == null) {
                helper.assertTrue("active".equals(goal.get("status").getAsString()), "Production stopped " + observed);
            } else {
                helper.assertTrue("completed".equals(goal.get("status").getAsString()), "Production and return status conflated " + observed);
                helper.assertTrue(trip.get("unsent_in_backpack").getAsInt() == 1, "Expected one proven ingot " + observed);
                String status = trip.get("status").getAsString();
                if ("arrived".equals(status)) {
                    checkPickup();
                    return;
                }
                helper.assertTrue("returning".equals(status), "Return interrupted " + observed);
                if (!sawReturn) {
                    helper.assertTrue(maid.distanceToSqr(owner.getX(), owner.getY(), owner.getZ()) > 9, "Maid already at owner");
                    sawReturn = true;
                    checkSavedReturn();
                }
                if (!sawAscent && position.y >= origin.getY() + 1) {
                    sawAscent = true;
                    placeOwner(origin.offset(18, 4, 2));
                }
            }
            helper.runAfterDelay(1, this::check);
        }

        private void checkSavedReturn() {
            var level = helper.getLevel();
            var saved = AgentGoalSavedData.get(level.getServer());
            var restored = AgentGoalSavedData.load(saved.save(new CompoundTag(), level.registryAccess()), level.registryAccess());
            var pending = restored.ironReturn(maid.getUUID());
            helper.assertTrue(pending != null && pending.returning() && pending.goalId().equals(goalId)
                    && pending.backpackBefore() == 2 && !pending.trail().isEmpty(), "In-flight state was lost on save/load");
        }

        private void checkPickup() {
            helper.assertTrue(sawReturn && sawAscent, "Did not observe a return up the steps");
            helper.assertTrue(maid.distanceToSqr(owner.getX(), owner.getY(), owner.getZ()) <= 9
                    && maid.hasLineOfSight(owner), "Arrival did not reach the moved owner");
            helper.assertTrue(maid.getNavigation().isDone(), "Return still owns a moving path at arrival");
            var bag = maid.getAvailableBackpackInv();
            helper.assertTrue(bag.getStackInSlot(0).getCount() == 3, "Furnace ingot did not stack with ordinary ingots");
            helper.assertTrue(!AgentGoalService.claimGoalItems(owner, goalId).ok(), "Goal claim bypassed manual pickup");
            ItemStack taken = bag.extractItem(0, 1, false);
            helper.assertTrue(taken.is(Items.IRON_INGOT) && taken.getCount() == 1, "Manual backpack extraction failed");
            var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            helper.assertTrue(observed.getAsJsonObject("iron_return").get("unsent_in_backpack").getAsInt() == 0,
                    "Unsent gain still available after extraction");
            helper.succeed();
        }
    }
}
