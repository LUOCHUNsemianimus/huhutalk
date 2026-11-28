package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentBedMemoryGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void bedObservationNavigationAndRemoval(GameTestHelper h) { new Trial(h).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 100)
    public static void bedVisibleHalfWithHiddenMissingPartner(GameTestHelper h) { new Trial(h, true).setup(); }
    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin;
        final BlockPos foot, head, wall;
        EntityMaid maid; ServerPlayer owner; HuhuTalkChatCallback phone; String goal, actionId; BlockPos stand;
        final boolean partialVisibility;
        Trial(GameTestHelper h) { this(h, false); }
        Trial(GameTestHelper h, boolean partialVisibility) {
            this.h = h; this.partialVisibility = partialVisibility;
            origin = new BlockPos(partialVisibility ? 825128 : 825000, 230, 825000);
            foot = origin.east(4); head = foot.east(); wall = origin.east(2);
        }
        void setup() {
            var level = h.getLevel();
            var cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> phone, () -> goal);
            for (int x=(origin.getX()>>4)-1; x<=(origin.getX()>>4)+1; x++)
                for (int z=(origin.getZ()>>4)-1; z<=(origin.getZ()>>4)+1; z++) { cleanup.forceChunk(x,z); level.getChunk(x,z); }
            for (int x=-4; x<=9; x++) for (int z=-5; z<=5; z++) {
                level.setBlockAndUpdate(origin.offset(x,-1,z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y=0; y<=3; y++) level.setBlockAndUpdate(origin.offset(x,y,z), Blocks.AIR.defaultBlockState());
            }
            var bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
            level.setBlockAndUpdate(foot, bed.setValue(BedBlock.PART, BedPart.FOOT));
            level.setBlockAndUpdate(head, bed.setValue(BedBlock.PART, BedPart.HEAD));
            owner = ProbeOwner.register(level); owner.setPos(origin.getX()-1.5, origin.getY(), origin.getZ()+3.5);
            maid = new EntityMaid(level); maid.setPos(origin.getX()+(partialVisibility ? 1.5 : .5), origin.getY(), origin.getZ()+.5);
            maid.setTame(true,true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.getMaidBauble().setStackInSlot(0,new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid), "spawn maid");
            phone = new HuhuTalkChatCallback(maid.getAiChatManager(), new ArrayList<>(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid), false, null, false) { };
            phone.enableAgentGoal("观察附近地点");
            h.runAfterDelay(10, this::start);
        }
        com.google.gson.JsonObject observe() { return JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject(); }
        void start() {
            var begin = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begin.get("ok").getAsBoolean(), "begin " + begin); goal = begin.get("goal_id").getAsString();
            var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
            h.assertTrue(scan.visibleBeds().contains(foot) && scan.resources().stream().noneMatch(s -> s.position().equals(foot) || s.position().equals(head)), "separate bed channel");
            var seen = observe().getAsJsonObject("bed_place");
            h.assertTrue(seen != null && "confirmed".equals(seen.get("status").getAsString()), "initial observation " + seen);
            if (partialVisibility) { hiddenPartner(seen); return; }
            for (int z=-1; z<=1; z++) for (int y=0; y<=2; y++) h.getLevel().setBlockAndUpdate(wall.offset(0,y,z), Blocks.STONE.defaultBlockState());
            var hidden = observe().getAsJsonObject("bed_place");
            h.assertTrue("remembered".equals(hidden.get("status").getAsString()) && !hidden.get("near_confirmed").getAsBoolean(), "occlusion " + hidden);
            // Suppress neighbour updates so the visible half remains a controlled fixture.
            h.getLevel().setBlock(head, Blocks.AIR.defaultBlockState(), 2);
            h.assertTrue(h.getLevel().getBlockState(foot).is(Blocks.RED_BED), "foot fixture preserved");
            var hiddenMissing = observe().getAsJsonObject("bed_place");
            h.assertTrue("remembered".equals(hiddenMissing.get("status").getAsString())
                    && !hiddenMissing.get("near_confirmed").getAsBoolean(), "hidden removal " + hiddenMissing);
            h.getLevel().setBlock(head, Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST)
                    .setValue(BedBlock.PART, BedPart.HEAD), 2);
            var stands = hidden.getAsJsonArray("stands");
            h.assertTrue(!stands.isEmpty(), "production stands " + hidden);
            var choice = stands.get(0).getAsJsonObject();
            stand = new BlockPos(choice.get("x").getAsInt(), choice.get("y").getAsInt(), choice.get("z").getAsInt());
            h.assertTrue(!stand.equals(maid.blockPosition()), "navigation must move");
            var nav = JsonParser.parseString(AgentGoalService.navigate(phone, goal, stand.getX(),stand.getY(),stand.getZ())).getAsJsonObject();
            h.assertTrue(nav.get("ok").getAsBoolean(), "navigate " + nav);
            actionId = nav.get("action_id").getAsString();
            h.runAfterDelay(1, () -> await(200));
        }
        void hiddenPartner(com.google.gson.JsonObject seen) {
            var level = h.getLevel();
            var feet = maid.blockPosition();
            h.assertTrue(level.hasChunkAt(foot) && level.hasChunkAt(head)
                    && feet.distSqr(foot) <= 16 && feet.distSqr(head) <= 16, "both halves loaded in scan range");
            level.setBlock(head, Blocks.AIR.defaultBlockState(), 2);
            h.assertTrue(level.getBlockState(foot).is(Blocks.RED_BED)
                    && level.getBlockState(foot).getValue(BedBlock.PART) == BedPart.FOOT
                    && level.getBlockState(foot).getValue(BedBlock.FACING) == Direction.EAST
                    && level.getBlockState(head).isAir(), "matching foot preserved and head absent");
            h.assertTrue(AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), foot)
                    && !AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), head), "only matching half visible");
            var remembered = observe().getAsJsonObject("bed_place");
            h.assertTrue(remembered != null && "remembered".equals(remembered.get("status").getAsString())
                    && !remembered.get("near_confirmed").getAsBoolean()
                    && remembered.get("id").equals(seen.get("id"))
                    && remembered.get("head").equals(seen.get("head"))
                    && remembered.get("foot").equals(seen.get("foot")), "hidden missing partner " + remembered);
            maid.setPos(head.getX()+1.5, head.getY(), head.getZ()+.5);
            h.assertTrue(AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), head), "missing head directly visible");
            var invalidated = observe().getAsJsonObject("bed_place");
            h.assertTrue(invalidated != null && "invalidated".equals(invalidated.get("status").getAsString()), "visible missing partner " + invalidated);
            h.succeed();
        }
        void await(int ticks) {
            var observed = observe(); var action = observed.getAsJsonObject("action");
            h.assertTrue(action != null && actionId.equals(action.get("action_id").getAsString()), "action identity " + observed);
            var bed = observed.getAsJsonObject("bed_place");
            var target = action.getAsJsonObject("target");
            h.assertTrue(goal.equals(action.get("goal_id").getAsString())
                    && target.get("x").getAsInt() == stand.getX() && target.get("y").getAsInt() == stand.getY()
                    && target.get("z").getAsInt() == stand.getZ(), "navigation binding " + action);
            if (bed != null && bed.get("near_confirmed").getAsBoolean()
                    && "arrived".equals(action.get("status").getAsString())) {
                h.assertTrue(!maid.blockPosition().equals(origin), "actual movement");
                h.assertTrue(AgentReachInteract.standCandidates(h.getLevel(), foot, true, maid.getEyeHeight()).contains(maid.blockPosition())
                        || AgentReachInteract.standCandidates(h.getLevel(), head, true, maid.getEyeHeight()).contains(maid.blockPosition()), "actual feet");
                h.assertTrue(AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), foot)
                        || AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), head), "actual sight");
                BlockPos visibleHalf = AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), foot) ? foot : head;
                BlockPos other = visibleHalf.equals(foot) ? head : foot;
                h.getLevel().setBlock(visibleHalf, Blocks.AIR.defaultBlockState(), 2);
                h.assertTrue(h.getLevel().getBlockState(other).is(Blocks.RED_BED), "other half preserved");
                var removed = observe().getAsJsonObject("bed_place");
                h.assertTrue("invalidated".equals(removed.get("status").getAsString()), "visible removal " + removed);
                h.getLevel().setBlock(visibleHalf, Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.EAST)
                        .setValue(BedBlock.PART, visibleHalf.equals(foot) ? BedPart.FOOT : BedPart.HEAD), 2);
                var restored = observe().getAsJsonObject("bed_place");
                h.assertTrue("confirmed".equals(restored.get("status").getAsString()), "complete bed reobserved " + restored);
                h.succeed(); return;
            }
            h.assertTrue(ticks > 0, "navigation did not reach visible neighbor " + observed);
            h.runAfterDelay(1, () -> await(ticks-1));
        }
    }
}
