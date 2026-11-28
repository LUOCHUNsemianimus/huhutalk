package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.MaidAIChatManager;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.ArrayList;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentLookAroundGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 250)
    public static void turnsBeforePlanning(GameTestHelper h) { new Trial(h).setup(); }

    private static final class Phone extends HuhuTalkChatCallback {
        Phone(MaidAIChatManager manager, ServerPlayer owner, String id) {
            super(manager, new ArrayList<>(), owner, id, false, null, true);
        }
    }

    private static final class Trial {
        final GameTestHelper h;
        final BlockPos origin = new BlockPos(824_008, 230, 824_008);
        final BlockPos visible = origin.offset(-2, 1, 3);
        final BlockPos hidden = origin.west(4).above();
        EntityMaid maid;
        String goal;
        long request = -1;
        float initialYaw;
        boolean turned;
        ServerPlayer owner;
        Phone phone;
        Vec3 stand;
        Vec3 previous;
        int stable;
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> blocks = new java.util.HashMap<>();
        final java.util.List<net.minecraft.world.level.ChunkPos> forcedChunks = new ArrayList<>();

        Trial(GameTestHelper h) { this.h = h; }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                if (level.setChunkForced(x, z, true)) forcedChunks.add(new net.minecraft.world.level.ChunkPos(x, z));
                level.getChunk(x, z);
            }
            for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) {
                put(origin.offset(x, -1, z), Blocks.GRASS_BLOCK.defaultBlockState());
                for (int y = 0; y <= 4; y++) put(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            put(visible, Blocks.OAK_LOG.defaultBlockState());
            put(hidden, Blocks.OAK_LOG.defaultBlockState());
            for (int y = 0; y <= 2; y++) for (int z = -1; z <= 1; z++)
                put(origin.offset(-2, y, z), Blocks.COBBLESTONE.defaultBlockState());
            h.testInfo.addListener(new net.minecraft.gametest.framework.GameTestListener() {
                public void testStructureLoaded(net.minecraft.gametest.framework.GameTestInfo test) {}
                public void testPassed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testFailed(net.minecraft.gametest.framework.GameTestInfo test, net.minecraft.gametest.framework.GameTestRunner runner) { cleanup(); }
                public void testAddedForRerun(net.minecraft.gametest.framework.GameTestInfo oldTest, net.minecraft.gametest.framework.GameTestInfo newTest, net.minecraft.gametest.framework.GameTestRunner runner) {}
            });
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + 1.5);
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setYRot(0); maid.setYHeadRot(0); maid.setYBodyRot(0);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setHomeModeEnable(false); maid.setPersistenceRequired();
            maid.setOrderedToSit(true);
            maid.setNoAi(true);
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            h.assertTrue(level.addFreshEntity(maid), "Could not spawn maid");
            maid.move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0, -.05, 0));
            phone = new Phone(maid.getAiChatManager(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            phone.enableAgentGoal("帮我收集1个铁锭");
            h.runAfterDelay(1, () -> awaitReady(0));
        }
        void awaitReady(int waited) {
            boolean registered = h.getLevel().getEntity(maid.getUUID()) == maid;
            String state = "wait=" + waited + " registered=" + registered + " pos=" + maid.position()
                    + " grounded=" + maid.onGround() + " velocity=" + maid.getDeltaMovement();
            h.assertTrue(maid.blockPosition().equals(origin), "Invalid start " + state);
            Vec3 now = maid.position();
            boolean ready = registered && maid.onGround() && maid.getDeltaMovement().lengthSqr() < .01
                    && maid.getNavigation().isDone();
            stable = ready && previous != null && now.distanceToSqr(previous) < .000001 ? stable + 1 : 0;
            previous = now;
            if (stable < 2) {
                h.assertTrue(waited < 40, "Maid not ready " + state);
                h.runAfterDelay(1, () -> awaitReady(waited + 1));
                return;
            }
            maid.setOrderedToSit(false);
            maid.setNoAi(false);
            h.assertTrue(!maid.isNoAi() && maid.getNavigation().isDone()
                    && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET).isEmpty()
                    && maid.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.PATH).isEmpty(),
                    "Normal AI and idle navigation required " + state);
            start(phone);
        }
        void start(HuhuTalkChatCallback phone) {
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun);
            goal = begun.get("goal_id").getAsString();
            var current = AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
            var progress = AgentGoalProgress.evaluate(current.contract(), current.baseline(), current.ownerUuid(),
                    current.maidUuid(), current.id(), java.util.Map.of(), current.deliveries());
            var scan = AgentOreObservation.scanResources(h.getLevel(), maid.blockPosition(), maid.getEyePosition());
            var prerequisites = AgentFirstIngotPrerequisites.collect(h.getLevel(), maid, current, progress, scan);
            var target = AgentScoutObservation.target(prerequisites.hasStoneCapablePickaxe(),
                    prerequisites.hasIronPickaxe(), prerequisites.hasRawIron(), prerequisites.woodChain().needsWood());
            String stage = "contract=" + current.contract() + " needs=" + progress.items()
                    + " applicable=" + prerequisites.applicable() + " needsWood=" + prerequisites.woodChain().needsWood()
                    + " target=" + target + " cave=" + (current.caveRoute() != null);
            h.assertTrue(AgentGoalService.isSingleIronIngotGoal(current) && current.caveRoute() == null
                    && prerequisites.applicable() && prerequisites.woodChain().needsWood()
                    && target == AgentScoutObservation.ResourceTarget.LOG, "Unexpected stage " + stage);
            h.assertTrue(AgentGoalService.resourceMemoryFor(maid, current).resources().isEmpty(), "Resources already remembered");
            h.assertTrue(maid.onGround() && maid.getDeltaMovement().lengthSqr() < .01, "Maid must be stable on ground");
            stand = maid.position();
            h.assertTrue(AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), visible), "Log must be visible");
            h.assertTrue(!AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), hidden), "Control log must be occluded");
            initialYaw = maid.getYHeadRot();
            h.assertTrue(!AgentLookAround.inSector(maid.getEyePosition(), visible, initialYaw), "Target initially in sector");
            h.assertTrue(AgentDecisionLoop.bindGameTestTransport(h.getLevel().getServer(), maid.getUUID(), goal,
                    (manager, id, complete, fail, callback) -> {
                        request = id;
                        complete.accept("{\"action\":\"wait\"}");
                    }), "Transport binding failed");
            sample(0);
        }
        void put(BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
            blocks.putIfAbsent(pos, h.getLevel().getBlockState(pos));
            h.getLevel().setBlockAndUpdate(pos, state);
        }
        @SuppressWarnings("unchecked")
        void cleanup() {
            if (phone != null && goal != null) AgentGoalService.cancel(phone, goal);
            if (phone != null) try {
                var method = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                method.setAccessible(true); method.invoke(phone);
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
            if (maid != null) maid.discard();
            blocks.forEach((pos, state) -> h.getLevel().setBlockAndUpdate(pos, state));
            forcedChunks.forEach(pos -> h.getLevel().setChunkForced(pos.x, pos.z, false));
            if (owner != null) try {
                var field = net.minecraft.server.players.PlayerList.class.getDeclaredField("playersByUUID");
                field.setAccessible(true);
                ((java.util.Map<java.util.UUID, ServerPlayer>) field.get(owner.getServer().getPlayerList())).remove(owner.getUUID(), owner);
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        void sample(int ticks) {
            var current = AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
            var memory = AgentGoalService.resourceMemoryFor(maid, current);
            boolean found = memory.matching("log").stream().anyMatch(e -> visible.equals(e.position()));
            boolean occluded = memory.matching("log").stream().anyMatch(e -> hidden.equals(e.position()));
            turned |= Math.abs(AgentLookAround.wrap(maid.getYHeadRot() - initialYaw)) > 30;
            boolean navigation = AgentGoalService.hasRunningNavigation(h.getLevel().getServer(), maid.getUUID(), goal);
            System.out.println("[LookAround] tick=" + ticks + " position=" + maid.position() + " head=" + maid.getYHeadRot()
                    + " memory=" + memory + " request=" + request + " navigation=" + navigation);
            h.assertTrue(maid.position().distanceToSqr(stand) <= .01 && maid.onGround(), "Maid left the observation stand");
            h.assertTrue(!occluded, "Occluded log entered memory");
            if (!found) h.assertTrue(request < 0 && !navigation, "Planning or navigation before discovery");
            if (request >= 0) {
                h.assertTrue(found && turned && ticks < AgentLookAround.TIMEOUT, "Missing real turn or timely discovery");
                h.succeed(); return;
            }
            h.assertTrue(ticks < 150, "No timely planning request after scan");
            h.runAfterDelay(1, () -> sample(ticks + 1));
        }
    }
}
