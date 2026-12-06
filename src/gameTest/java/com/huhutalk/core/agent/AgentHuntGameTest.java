package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentHuntGameTest {
    @GameTest(template = "workflow_empty")
    public static void nativeAxeStrikeUsesEquipmentAndDurability(GameTestHelper helper) {
        var level = helper.getLevel();
        var cow = helper.spawn(EntityType.COW, new BlockPos(1, 1, 1));
        var maid = new EntityMaid(level);
        maid.setPos(cow.getX() + 1, cow.getY(), cow.getZ());
        var axe = new ItemStack(Items.DIAMOND_AXE);
        maid.setItemInHand(InteractionHand.MAIN_HAND, axe);
        var proxy = AgentToolUse.proxy(level, maid);
        helper.assertTrue(!proxy.isCreative() && !proxy.isSpectator()
                && !level.getServer().getPlayerList().isOp(proxy.getGameProfile()),
                "The tool proxy must be nonprivileged");
        double baseDamage = proxy.getAttributeValue(Attributes.ATTACK_DAMAGE);
        double baseSpeed = proxy.getAttributeValue(Attributes.ATTACK_SPEED);
        float healthBefore = cow.getHealth();

        Consumer<AttackEntityEvent> deny = event -> {
            if (event.getEntity() == proxy && event.getTarget() == cow) {
                helper.assertTrue(proxy.getMainHandItem() == axe, "The permission event must see the real axe");
                helper.assertTrue(proxy.getAttributeValue(Attributes.ATTACK_DAMAGE) == 9.0
                        && proxy.getAttributeValue(Attributes.ATTACK_SPEED) == 1.0,
                        "The permission event must see vanilla main-hand attributes");
                event.setCanceled(true);
            }
        };
        NeoForge.EVENT_BUS.addListener(deny);
        try {
            AgentToolUse.attackWithMainHand(proxy, cow, maid.getMainHandItem());
        } finally {
            NeoForge.EVENT_BUS.unregister(deny);
        }
        helper.assertTrue(cow.getHealth() == healthBefore && axe.getDamageValue() == 0,
                "A cancelled strike must leave health and durability intact");
        helper.assertTrue(proxy.getMainHandItem().isEmpty()
                && proxy.getAttributeValue(Attributes.ATTACK_DAMAGE) == baseDamage
                && proxy.getAttributeValue(Attributes.ATTACK_SPEED) == baseSpeed,
                "A cancelled strike must clear the hand and equipment modifiers");

        AgentToolUse.attackWithMainHand(proxy, cow, maid.getMainHandItem());
        helper.assertTrue(cow.getHealth() == healthBefore - 9.0F, "A diamond axe must deal nine actual damage");
        helper.assertTrue(maid.getMainHandItem() == axe && axe.getDamageValue() == 2,
                "The axe in the maid's hand must lose two durability");
        helper.assertTrue(proxy.getMainHandItem().isEmpty()
                && proxy.getAttributeValue(Attributes.ATTACK_DAMAGE) == baseDamage
                && proxy.getAttributeValue(Attributes.ATTACK_SPEED) == baseSpeed,
                "A successful strike must clear the hand and equipment modifiers");
        cow.discard();
        helper.succeed();
    }
}
