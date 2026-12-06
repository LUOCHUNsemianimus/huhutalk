package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentCallProgressGameTest {
    @GameTest(template = "workflow_empty")
    public static void ownerTaskFactsTrackNetGainAndRejectOtherPlayers(GameTestHelper helper) {
        var level = helper.getLevel();
        var owner = ProbeOwner.register(level);
        var other = ProbeOwner.register(level);
        var maid = new EntityMaid(level);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setMaidBackpackType(new BigBackpack());
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        var bag = maid.getAvailableBackpackInv();
        bag.insertItem(0, new ItemStack(Items.IRON_ORE, 3), false);
        String stableId = MaidStableIdHelper.getOrCreateStableId(maid);
        var callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, stableId);
        callback.enableAgentGoal("帮我收集2个铁矿石");
        try {
            var begin = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            helper.assertTrue(begin.get("ok").getAsBoolean(), "Task registration failed " + begin);
            String id = begin.get("goal_id").getAsString();
            var before = JsonParser.parseString(AgentGoalService.ownerTaskFacts(owner, maid, stableId).orElseThrow())
                    .getAsJsonObject();
            var starting = before.getAsJsonArray("requirements").get(0).getAsJsonObject();
            helper.assertTrue(starting.get("remaining").getAsInt() == 2, "Starting inventory counted as progress");
            bag.insertItem(0, new ItemStack(Items.IRON_ORE), false);
            var current = JsonParser.parseString(AgentGoalService.ownerTaskFacts(owner, maid, stableId).orElseThrow())
                    .getAsJsonObject();
            var item = current.getAsJsonArray("requirements").get(0).getAsJsonObject();
            helper.assertTrue(id.equals(current.get("goal_id").getAsString())
                    && item.get("currently_in_stock").getAsInt() == 4
                    && item.get("confirmed_for_goal").getAsInt() == 1
                    && item.get("remaining").getAsInt() == 1
                    && item.get("verified_delivery").getAsInt() == 0, "Incorrect live task facts " + current);
            helper.assertTrue(AgentGoalService.ownerTaskFacts(other, maid, stableId).isEmpty(),
                    "Private task facts were disclosed to a non-owner");
            helper.assertTrue(JsonParser.parseString(AgentGoalService.cancel(callback, id)).getAsJsonObject()
                    .get("ok").getAsBoolean(), "Explicit cancellation failed after reading task facts");
            helper.succeed();
        } finally {
            ProbeOwner.unregister(other);
            ProbeOwner.unregister(owner);
            maid.discard();
        }
    }
}
