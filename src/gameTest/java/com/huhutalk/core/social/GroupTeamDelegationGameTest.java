package com.huhutalk.core.social;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class GroupTeamDelegationGameTest {
    @GameTest(template = "workflow_empty", batch = "working_group_conversation", timeoutTicks = 1200)
    public static void workingGroupChatAndVideoUseMembersOwnProgress(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(832408, 234, 832024)).startWorkingConversation();
    }

    @GameTest(template = "workflow_empty", batch = "natural_private_sharing", timeoutTicks = 12000)
    public static void naturalPrivateSharingScopesHistoryAndDropsRevokedReplies(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(832472, 234, 832024)).startPrivateSharing();
    }

    @GameTest(template = "workflow_empty", batch = "team_world_outputs", timeoutTicks = 1200)
    public static void teamDelegationHandsOffThreeWorldOutputs(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false).start();
    }

    @GameTest(template = "workflow_empty", batch = "team_cargo", timeoutTicks = 1200)
    public static void teamCargoSurvivesNewAssignmentAndDeliversOnce(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, true).startCargo();
    }

    @GameTest(template = "workflow_empty", batch = "team_partial", timeoutTicks = 1200)
    public static void teamSettlesNearbyCargoInBatches(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, true, new BlockPos(832600, 234, 832024)).startPartial();
    }

    @GameTest(template = "workflow_empty", batch = "team_live", timeoutTicks = 400)
    public static void teamLiveCommissionRejectsForeignPetsAndInvalidSpecies(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(832152, 234, 832024)).startLive();
    }

    @GameTest(template = "workflow_empty", batch = "team_fishing", timeoutTicks = 6000)
    public static void groupFishOrderReelsNativeCatchAndRestoresWork(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(832216, 234, 832024)).startFishing();
    }

    @GameTest(template = "workflow_empty", batch = "team_fishing_boat", timeoutTicks = 600)
    public static void groupFishOrderCraftsAndRecoversBoatOnCancel(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(848662, 234, 832024)).startFishingBoat();
    }

    @GameTest(template = "workflow_empty", batch = "team_book_trade", timeoutTicks = 1600)
    public static void groupBookBuysNativeSweepAndPausesForMissingPayment(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(848790, 234, 832024)).startBookSupply(true);
    }

    @GameTest(template = "workflow_empty", batch = "team_book_no_offer", timeoutTicks = 1000)
    public static void groupBookReportsUnavailableSweepOnce(GameTestHelper helper) throws IOException {
        new GroupTeamTrial(helper, false, new BlockPos(848854, 234, 832024)).startBookSupply(false);
    }
}
