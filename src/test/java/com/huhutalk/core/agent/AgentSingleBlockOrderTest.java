package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import java.util.UUID;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentSingleBlockOrderTest {
    @Test
    public void exactOrderBindsOperationTypeAndCoordinates() {
        var order = AgentSingleBlockOrder.parse("请放置 圆石 12 64 -8");
        assertNotNull(order);
        assertTrue(order.authorizes(AgentReachInteract.Interaction.PLACE_BLOCK,
                "minecraft:cobblestone", new BlockPos(12, 64, -8)));
        assertFalse(order.authorizes(AgentReachInteract.Interaction.PLACE_BLOCK,
                "minecraft:cobblestone", new BlockPos(13, 64, -8)));
        assertFalse(order.authorizes(AgentReachInteract.Interaction.PLACE_BLOCK,
                "minecraft:oak_planks", new BlockPos(12, 64, -8)));
        assertFalse(order.authorizes(AgentReachInteract.Interaction.BREAK_BLOCK,
                "minecraft:cobblestone", new BlockPos(12, 64, -8)));
        assertEquals("block_broken", AgentSingleBlockOrder.parse("破坏 石头 12 64 -8").completionReason());
    }

    @Test
    public void excludesBatchRelativeAndOutOfScopeRequests() {
        assertTrue(AgentSingleBlockOrder.startsWithCommand("请 破坏 石头 12 64 -8 到 16 64 -8"));
        assertNull(AgentSingleBlockOrder.parse("破坏 石头 12 64 -8 到 16 64 -8"));
        assertNull(AgentSingleBlockOrder.parse("破坏 石头 ~ 64 -8"));
        assertNull(AgentSingleBlockOrder.parse("破坏 invalid:* 12 64 -8"));
        assertNull(AgentSingleBlockOrder.parse("不要破坏 石头 12 64 -8"));
    }

    @Test
    public void registeredBlockSyntaxSupportsDiamondIronAndModNamespaces() {
        assertEquals("minecraft:diamond_block",
                AgentSingleBlockOrder.parse("放置 钻石块 12 64 -8").block());
        assertEquals("minecraft:iron_block",
                AgentSingleBlockOrder.parse("破坏 minecraft:iron_block 12 64 -8").block());
        assertEquals("example:custom_bricks",
                AgentSingleBlockOrder.parse("放置 example:custom_bricks 12 64 -8").block());
    }

    @Test
    public void claimsOnlyReachableStandsForTheFixedAnimalInteraction() {
        var cow = new Vec3(8.5, 64, 0.5);
        assertTrue(AgentAnimalAction.standInReach(new BlockPos(7, 64, 0), cow));
        assertFalse(AgentAnimalAction.standInReach(new BlockPos(5, 64, 0), cow));
    }

    @Test
    public void specialActionsCannotBeInventedByTheModel() {
        for (String kind : new String[]{"milk", "place_block", "break_block"}) {
            assertNull(AgentBackgroundPlanner.parseDecision(
                    "{\"action\":\"reach_interact\",\"interaction\":\"" + kind
                            + "\",\"x\":3,\"y\":64,\"z\":-1}"));
        }
    }

    @Test
    public void effectReceiptRequiresTheServerTerminal() {
        AgentGoal goal = AgentGoal.begin("goal", UUID.randomUUID(), "maid", UUID.randomUUID(),
                Level.OVERWORLD, "破坏 石头 12 64 -8", 0,
                AgentGoalProgress.Contract.unverified("not_item_contract"),
                AgentGoalProgress.Baseline.unavailable("test"));
        var observation = new StringBuilder();
        AgentSingleBlockOrder.appendObservation(observation, goal);
        assertTrue(observation.toString().contains("\"effect_verified\":false"));
        observation.setLength(0);
        AgentSingleBlockOrder.appendObservation(observation,
                goal.withStatus(AgentGoal.Status.COMPLETED, "block_broken", 1));
        assertTrue(observation.toString().contains("\"effect_verified\":true"));
    }
}
