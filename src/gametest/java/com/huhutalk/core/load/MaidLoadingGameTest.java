package com.huhutalk.core.load;

import com.huhutalk.HuhuTalk;
import com.huhutalk.init.MaidPhoneTier;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(HuhuTalk.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MaidLoadingGameTest {
    @GameTest(template = "port_empty")
    public static void ticketDistances(GameTestHelper helper) {
        helper.assertTrue(TicketManager.ticketDistance(MaidPhoneTier.SMART, false, () -> false) == 0,
                "standby must retain only the residence ticket");
        helper.assertTrue(TicketManager.ticketDistance(MaidPhoneTier.SMART, false, () -> true) == 2,
                "walking must tick the current chunk");
        helper.assertTrue(TicketManager.ticketDistance(MaidPhoneTier.WATCH, false, () -> true) == 2,
                "an eligible walking Watch must tick the current chunk");
        helper.assertTrue(TicketManager.ticketDistance(MaidPhoneTier.SMART, true, () -> false) == 3,
                "Smart Agent work must retain the wider ticking area");
        helper.succeed();
    }
}
