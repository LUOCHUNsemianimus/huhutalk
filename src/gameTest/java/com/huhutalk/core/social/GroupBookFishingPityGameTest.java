package com.huhutalk.core.social;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupBookFishingPityGameTest {
    @GameTest(template = "workflow_empty", batch = "team_book_fishing", timeoutTicks = 140000)
    public static void groupBookFishingPityUsesNativeCatchAndSurvivalAnvil(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(832344, 234, 832024)).startBookFishing();
    }
}
