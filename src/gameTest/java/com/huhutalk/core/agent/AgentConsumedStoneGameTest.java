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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.List;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentConsumedStoneGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void firstIronConsumedStoneReplay(GameTestHelper h) { new Trial(h).setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(826_008, 230, 826_008);
        final BlockPos stone = origin.east(2).above();
        final BlockPos unknown = stone.east();
        ServerPlayer owner;
        EntityMaid maid;
        HuhuTalkChatCallback phone;
        String goal;

        Trial(GameTestHelper h) { this.h = h; }
        void setup() {
            var level = h.getLevel();
            var cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> phone, () -> goal);
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                cleanup.forceChunk(x, z); level.getChunk(x, z);
            }
            for (int x = -4; x <= 9; x++) for (int z = -5; z <= 5; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - .5, origin.getY(), origin.getZ() + 3.5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.STONE_PICKAXE), false);
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            phone = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            phone.enableAgentGoal("帮我收集1个铁锭");
            h.runAfterDelay(10, this::start);
        }
        void start() {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            var server = h.getLevel().getServer();
            h.assertTrue(maid.onGround() && AgentScoutObservation.isUsableStand(h.getLevel(), maid.blockPosition())
                    && AgentOreObservation.isVisibleTarget(h.getLevel(), maid.getEyePosition(), stone), "Maid or stone not ready");
            h.assertTrue(AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(server, maid.getUUID())), "Not a first iron goal");
            h.assertTrue(AgentGoalService.captureForPlanning(server, maid.getUUID(), goal).isPresent(), "Planning observation missing");
            var accepted = submit(stone);
            h.assertTrue(accepted.ok(), "Stone binding rejected " + accepted.reason());
            String action = JsonParser.parseString(accepted.json()).getAsJsonObject().get("action_id").getAsString();
            System.out.println("[ConsumedStone] bound " + accepted.json());
            h.runAfterDelay(1, () -> await(action, 200));
        }
        AgentGoalService.ResourceAttempt submit(BlockPos pos) {
            return AgentGoalService.reachInteractForGoal(h.getLevel().getServer(), maid.getUUID(), goal,
                    "gather_stone", pos.getX(), pos.getY(), pos.getZ(), null, null, null, null);
        }
        void await(String id, int left) {
            var observed = JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject();
            var last = observed.get("last_resource_action");
            if (last != null && last.isJsonObject() && last.getAsJsonObject().has("action_id")
                    && id.equals(last.getAsJsonObject().get("action_id").getAsString())) {
                h.assertTrue("gathered".equals(last.getAsJsonObject().get("reason").getAsString())
                        && h.getLevel().getBlockState(stone).isAir() && countCobble() > 0
                        && maid.getMainHandItem().is(Items.STONE_PICKAXE) && maid.getMainHandItem().getDamageValue() > 0,
                        "Real stone gathering missing " + last);
                int cobble = countCobble(), damage = maid.getMainHandItem().getDamageValue();
                var replay = submit(stone);
                var other = submit(unknown);
                h.assertTrue(!replay.ok() && "target_already_gathered".equals(replay.reason()), "Replay " + replay.reason());
                h.assertTrue(!other.ok() && "target_not_known".equals(other.reason()), "Unknown " + other.reason());
                h.assertTrue(countCobble() == cobble && maid.getMainHandItem().getDamageValue() == damage
                        && goal.equals(AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID()).id()), "Replay changed inventory, tool or goal");
                var planning = JsonParser.parseString(AgentGoalService.captureForPlanning(h.getLevel().getServer(), maid.getUUID(), goal)
                        .orElseThrow().observationJson()).getAsJsonObject();
                var consumed = planning.getAsJsonObject("resource_memory").getAsJsonArray("consumed_resources");
                boolean found = false;
                for (var entry : consumed) {
                    var item = entry.getAsJsonObject(); var pos = item.getAsJsonObject("position");
                    if ("stone".equals(item.get("kind").getAsString()) && pos.get("x").getAsInt() == stone.getX()
                            && pos.get("y").getAsInt() == stone.getY() && pos.get("z").getAsInt() == stone.getZ()) found = true;
                }
                h.assertTrue(found, "Planning omitted consumed stone " + planning);
                h.getLevel().setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
                h.assertTrue(AgentOreObservation.isVisibleTarget(h.getLevel(), maid.getEyePosition(), stone), "Restored stone not visible");
                var restored = submit(stone);
                h.assertTrue(restored.ok(), "Visible replacement rejected " + restored.reason());
                System.out.println("[ConsumedStone] receipt=" + last + " replay=" + replay.reason() + " unknown=" + other.reason()
                        + " planning=" + planning + " restored=" + restored.json());
                h.succeed(); return;
            }
            h.assertTrue(left > 0, "No gathering receipt " + observed);
            h.runAfterDelay(1, () -> await(id, left - 1));
        }
        int countCobble() {
            int count = 0; var bag = maid.getAvailableBackpackInv();
            for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.COBBLESTONE)) count += bag.getStackInSlot(i).getCount();
            return count;
        }
    }
}
