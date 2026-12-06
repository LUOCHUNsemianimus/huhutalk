package com.huhutalk.core.social;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupBookNativeHookGameTest {
    @GameTest(template = "workflow_empty", batch = "team_book_native", timeoutTicks = 140000)
    public static void groupExactBookComesFromNaturalHook(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(848726, 234, 832024)).startNaturalBookFishing();
    }
}
