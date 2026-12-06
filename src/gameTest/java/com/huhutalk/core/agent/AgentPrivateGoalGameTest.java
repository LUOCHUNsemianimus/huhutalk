package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.core.transfer.MaidTransferService;
import com.huhutalk.init.HuhuTalkItems;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentPrivateGoalGameTest {
    @GameTest(template = "workflow_empty", batch = "private_goal_supply", timeoutTicks = 350)
    public static void pausedWheatTaskKeepsGoalAndWaitsForActualStock(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var stand = helper.absolutePos(new BlockPos(1, 2, 1));
        var maid = new EntityMaid(level);
        var owner = ProbeOwner.register(level);
        owner.setPos(stand.getX() + 1.5, stand.getY(), stand.getZ() + .5);
        maid.setPos(stand.getX() + .5, stand.getY(), stand.getZ() + .5);
        maid.setTame(true, true);
        maid.setOwnerUUID(owner.getUUID());
        maid.setMaidBackpackType(new BigBackpack());
        maid.setNoAi(true);
        maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
        String stable = MaidStableIdHelper.getOrCreateStableId(maid);
        var phone = new Phone(maid, owner, stable);
        new AgentGameTestCleanup(helper, () -> owner, () -> maid, () -> phone, () -> null);
        helper.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
        phone.enableAgentGoal("帮我种植小麦");
        var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
        helper.assertTrue(begun.get("ok").getAsBoolean(), "Could not start wheat goal: " + begun);
        String id = begun.get("goal_id").getAsString();
        var context = AgentGoalService.backgroundContext(server, maid.getUUID(), id).orElseThrow();
        String seeds = "minecraft:wheat_seeds";
        helper.assertTrue(!AgentPrivateSupply.request(context, seeds, 2), "Requested items the owner did not have");
        owner.getInventory().setItem(0, new ItemStack(Items.WHEAT_SEEDS, 2));
        helper.assertTrue(AgentPrivateSupply.request(context, seeds, 2)
                && AgentPrivateSupply.request(context, seeds, 2), "Could not record or deduplicate shortage");
        helper.assertTrue(AgentGoalService.controlPrivateChatGoal(owner, stable, id, true, false)
                == AgentGoalService.TeamControlResult.PAUSED, "Could not pause current goal");
        helper.assertTrue(AgentGoalService.backgroundContext(server, maid.getUUID(), id).isEmpty(),
                "Paused goal remained eligible for background planning");
        phone.enableAgentGoal("帮我收集圆石");
        var ordinary = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
        helper.assertTrue("busy".equals(ordinary.get("reason").getAsString()), "Ordinary chat replaced pause");

        helper.runAfterDelay(205, () -> {
            var paused = AgentGoalService.privateChatGoal(owner, stable);
            helper.assertTrue(paused != null && paused.paused() && id.equals(paused.id()), "Pause lost goal identity");
            helper.assertTrue(AgentGoalService.controlPrivateChatGoal(owner, stable, id, false, false)
                    == AgentGoalService.TeamControlResult.RESUMED, "Could not resume current goal");
            var resumed = AgentGoalService.backgroundContext(server, maid.getUUID(), id).orElseThrow();
            var data = AgentGoalSavedData.get(server);
            helper.assertTrue(data.privateSupplies(resumed.goal()).size() == 1
                    && !data.privateSupplies(resumed.goal()).get(seeds).stalled(resumed.now()), "Pause consumed supply wait");
            var file = List.of(new MaidTransferService.PlayerSendEntry(0, Items.WHEAT_SEEDS, 1));
            helper.assertTrue(MaidTransferService.sendFromPlayer(owner, stable, file).code
                    == MaidTransferService.SendResult.OK, "File did not send one seed");
            helper.assertTrue(AgentPrivateSupply.waiting(resumed) && AgentPrivateSupply.waiting(resumed),
                    "Repeated inventory checks treated partial transfer as complete");
            maid.getAvailableBackpackInv().insertItem(1, new ItemStack(Items.WHEAT_SEEDS), false);
            helper.assertTrue(!AgentPrivateSupply.waiting(resumed)
                    && !AgentPrivateSupply.request(resumed, seeds, 2), "Actual backpack stock did not release the wait");
            helper.assertTrue(AgentGoalService.clearPrivateChatGoal(owner, stable, id), "Could not explicitly clear goal");
            helper.succeed();
        });
    }

    private static final class Phone extends HuhuTalkChatCallback {
        Phone(EntityMaid maid, ServerPlayer owner, String stable) {
            super(maid.getAiChatManager(), new ArrayList<>(), owner, stable, false, null, true);
        }
    }
}
