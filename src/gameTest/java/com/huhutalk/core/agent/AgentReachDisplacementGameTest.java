package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentReachDisplacementGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void lateralReach(GameTestHelper h) { new Trial(h, false, false, 828_008).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void lateralOcclusion(GameTestHelper h) { new Trial(h, true, false, 828_136).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void lateralReachAtSegmentLimit(GameTestHelper h) { new Trial(h, false, true, 828_264).setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 350)
    public static void lateralOcclusionAtSegmentLimit(GameTestHelper h) { new Trial(h, true, true, 828_392).setup(); }

    private static final class Trial {
        final GameTestHelper h; final boolean wall, segmentLimit; final BlockPos origin, target;
        EntityMaid maid; ServerPlayer owner; HuhuTalkChatCallback phone; String goal, action;
        int baselineDamage, dispatchedAtBoundary; boolean displaced;
        AgentReachInteract parent; AgentNavigation finalSegment;
        Trial(GameTestHelper h, boolean wall, boolean segmentLimit, int x) {
            this.h = h; this.wall = wall; this.segmentLimit = segmentLimit; origin = new BlockPos(x, 230, 828_008); target = origin.east(6).above();
        }
        void setup() {
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
                level.setChunkForced(x, z, true); level.getChunk(x, z);
            }
            for (int x = -4; x <= 10; x++) for (int z = -6; z <= 6; z++) {
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
                for (int y = 0; y <= 3; y++) level.setBlockAndUpdate(origin.offset(x, y, z), Blocks.AIR.defaultBlockState());
            }
            level.setBlockAndUpdate(target, Blocks.STONE.defaultBlockState());
            owner = ProbeOwner.register(level); owner.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + 3.5);
            maid = new EntityMaid(level); maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID()); maid.setHomeModeEnable(false);
            maid.setPersistenceRequired(); maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_PICKAXE), false);
            h.assertTrue(level.addFreshEntity(maid), "Spawn failed");
            phone = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner, MaidStableIdHelper.getOrCreateStableId(maid));
            phone.enableAgentGoal("帮我收集2个圆石");
            var begun = JsonParser.parseString(AgentGoalService.begin(phone)).getAsJsonObject();
            h.assertTrue(begun.get("ok").getAsBoolean(), "Goal failed " + begun); goal = begun.get("goal_id").getAsString();
            h.runAfterDelay(10, this::start);
        }
        void start() {
            var level = h.getLevel();
            maid.setPos(origin.getX() + 3.5, origin.getY(), origin.getZ() + .5);
            h.assertTrue(!maid.isNoAi() && visible(), "Observation view " + maid.position());
            h.assertTrue(AgentGoalService.captureForPlanning(level.getServer(), maid.getUUID(), goal).isPresent(), "Observation failed");
            h.assertTrue(AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(level.getServer(), maid.getUUID()))
                    .matching("stone").stream().anyMatch(e -> target.equals(e.position())), "Stone not observed");
            System.out.println("[ReachDisplacement] wall=" + wall + " observed target=" + target + " eye=" + maid.getEyePosition());
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            h.assertTrue(distance() > AgentResourceAction.MAX_REACH && visible(), "Initial view/range " + maid.position());
            baselineDamage = damage();
            h.assertTrue(baselineDamage >= 0, "Pickaxe missing before action");
            System.out.println("[ReachDisplacement] wall=" + wall + " start=" + maid.position() + " distance=" + distance() + " damage=" + baselineDamage);
            var accepted = AgentGoalService.reachInteractForGoal(level.getServer(), maid.getUUID(), goal,
                    "gather_stone", target.getX(), target.getY(), target.getZ(), null);
            h.assertTrue(accepted.ok(), "Parent rejected " + accepted.reason());
            action = JsonParser.parseString(accepted.json()).getAsJsonObject().get("action_id").getAsString();
            h.runAfterDelay(1, () -> awaitSegment(80));
        }
        void awaitSegment(int left) {
            var observed = observe(); var active = observed.getAsJsonObject("reach_interact_action");
            h.assertTrue(active != null && action.equals(active.get("action_id").getAsString()), "Parent lost before displacement " + observed);
            if (active.get("segments_dispatched").getAsInt() > 0 && !maid.getNavigation().isDone()) {
                if (segmentLimit) {
                    parent = currentParent();
                    finalSegment = parent.segment();
                    h.assertTrue(action.equals(parent.actionId()) && goal.equals(parent.goalId()) && parent.running()
                            && finalSegment != null && finalSegment.running() && parent.ownsNavigation(finalSegment),
                            "Boundary requires the same live parent and native segment " + active);
                    dispatchedAtBoundary = active.get("segments_dispatched").getAsInt();
                    h.assertTrue(parent.segments() == active.get("segments").getAsInt()
                            && parent.segments() > 0 && parent.segments() <= AgentReachInteract.MAX_SEGMENTS,
                            "Unexpected initial segment count " + active);
                    while (parent.segments() < AgentReachInteract.MAX_SEGMENTS) parent.countSegment();
                    var boundary = observe().getAsJsonObject("reach_interact_action");
                    h.assertTrue(currentParent() == parent && parent.segment() == finalSegment && finalSegment.running()
                            && action.equals(boundary.get("action_id").getAsString())
                            && goal.equals(boundary.get("goal_id").getAsString())
                            && boundary.get("segments").getAsInt() == AgentReachInteract.MAX_SEGMENTS
                            && boundary.get("segments_dispatched").getAsInt() == dispatchedAtBoundary,
                            "Boundary identity or segment changed " + boundary);
                    System.out.println("[ReachDisplacement] wall=" + wall + " boundary=" + boundary);
                }
                var before = maid.position();
                maid.setPos(origin.getX() + 6.5, origin.getY(), origin.getZ() + 2.5);
                maid.getNavigation().stop(); displaced = true;
                if (wall) for (int x = 5; x <= 7; x++) for (int y = 0; y <= 2; y++)
                    h.getLevel().setBlockAndUpdate(origin.offset(x, y, 1), Blocks.DIRT.defaultBlockState());
                h.assertTrue(before.distanceToSqr(maid.position()) > 1 && distance() <= AgentResourceAction.MAX_REACH
                        && visible() != wall, "Bad displacement/view before=" + before + " after=" + maid.position());
                h.assertTrue(h.getLevel().getBlockState(target).is(Blocks.STONE) && count() == 0 && damage() == baselineDamage,
                        "Premature side effect");
                System.out.println("[ReachDisplacement] wall=" + wall + " parent=" + action + " segment=" + active + " before=" + before + " after=" + maid.position() + " distance=" + distance());
                if (segmentLimit) h.runAfterDelay(1, () -> awaitBoundaryResult(200));
                else h.runAfterDelay(1, () -> awaitResult(200, wall ? 3 : 0));
                return;
            }
            h.assertTrue(left > 0, "No active navigation " + observed);
            h.runAfterDelay(1, () -> awaitSegment(left - 1));
        }
        void awaitBoundaryResult(int left) {
            var observed = observe();
            h.assertTrue(displaced && !maid.isNoAi() && owner.getUUID().equals(maid.getOwnerUUID()), "Fixture changed");
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                    && action.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject();
                h.assertTrue(goal.equals(result.get("goal_id").getAsString())
                        && result.get("segments").getAsInt() == AgentReachInteract.MAX_SEGMENTS
                        && result.get("segments_dispatched").getAsInt() == dispatchedAtBoundary,
                        "Wrong parent or extra segment " + result);
                if (wall) {
                    h.assertTrue("blocked".equals(result.get("status").getAsString())
                            && !visible() && h.getLevel().getBlockState(target).is(Blocks.STONE)
                            && count() == 0 && damage() == baselineDamage,
                            "Hidden target changed or did not block " + result);
                } else {
                    h.assertTrue("succeeded".equals(result.get("status").getAsString())
                            && h.getLevel().getBlockState(target).isAir() && count() == 1 && damage() == baselineDamage + 1,
                            "Reachable target did not yield one real drop " + result + " count=" + count() + " damage=" + damage());
                }
                System.out.println("[ReachDisplacement] wall=" + wall + " terminal=" + result + " position=" + maid.position());
                h.succeed(); return;
            }
            var active = observed.getAsJsonObject("reach_interact_action");
            h.assertTrue(active != null && action.equals(active.get("action_id").getAsString())
                    && goal.equals(active.get("goal_id").getAsString()) && currentParent() == parent
                    && active.get("segments").getAsInt() == AgentReachInteract.MAX_SEGMENTS
                    && active.get("segments_dispatched").getAsInt() == dispatchedAtBoundary,
                    "Parent changed or extra segment dispatched " + observed);
            if (wall) h.assertTrue(!visible() && h.getLevel().getBlockState(target).is(Blocks.STONE)
                    && count() == 0 && damage() == baselineDamage, "Hidden target acted upon " + observed);
            h.assertTrue(left > 0, "No bounded result " + observed);
            h.runAfterDelay(1, () -> awaitBoundaryResult(left - 1));
        }
        void awaitResult(int left, int hiddenTicks) {
            var observed = observe();
            h.assertTrue(displaced && !maid.isNoAi() && owner.getUUID().equals(maid.getOwnerUUID()), "Fixture changed");
            if (hiddenTicks > 0) {
                System.out.println("[ReachDisplacement] wall=" + wall + " hiddenTicks=" + hiddenTicks + " position=" + maid.position() + " visible=" + visible() + " action=" + observed.get("reach_interact_action"));
                h.assertTrue(!visible() && h.getLevel().getBlockState(target).is(Blocks.STONE) && count() == 0 && damage() == baselineDamage,
                        "Hidden target acted upon " + observed);
                h.assertTrue(AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID()))
                        .matching("stone").stream().anyMatch(e -> target.equals(e.position())), "Hidden memory removed");
            }
            var fact = observed.get("last_resource_action");
            if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                    && action.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                var result = fact.getAsJsonObject();
                h.assertTrue(hiddenTicks == 0 && goal.equals(result.get("goal_id").getAsString())
                        && h.getLevel().getBlockState(target).isAir() && count() == 1 && damage() == baselineDamage + 1,
                        "Wrong parent or effect " + result + " count=" + count() + " damage=" + damage());
                System.out.println("[ReachDisplacement] wall=" + wall + " result=" + result + " position=" + maid.position());
                h.succeed(); return;
            }
            var active = observed.getAsJsonObject("reach_interact_action");
            h.assertTrue(active != null && action.equals(active.get("action_id").getAsString()), "Parent disappeared " + observed);
            h.assertTrue(left > 0, "No result " + observed);
            h.runAfterDelay(1, () -> awaitResult(left - 1, Math.max(0, hiddenTicks - 1)));
        }
        AgentReachInteract currentParent() {
            try {
                var method = AgentGoalService.class.getDeclaredMethod("existingState", MinecraftServer.class);
                method.setAccessible(true);
                var state = method.invoke(null, h.getLevel().getServer());
                h.assertTrue(state != null && state.getClass().getSimpleName().equals("PerServer"), "Missing server state");
                var field = state.getClass().getDeclaredField("reachActions");
                h.assertTrue(field.getType() == Map.class, "Unexpected reachActions field type");
                field.setAccessible(true);
                var value = field.get(state);
                h.assertTrue(value instanceof Map<?, ?>, "reachActions is not a map");
                if (!(value instanceof Map<?, ?> actions)) throw new IllegalStateException("reachActions is not a map");
                var entry = actions.get(maid.getUUID());
                if (!(entry instanceof AgentReachInteract reach)) throw new IllegalStateException("Missing live reach action");
                return reach;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot inspect live reach action", e);
            }
        }
        com.google.gson.JsonObject observe() { return JsonParser.parseString(AgentGoalService.observe(phone)).getAsJsonObject(); }
        boolean visible() { return AgentOreObservation.isVisibleResource(h.getLevel(), maid.getEyePosition(), target); }
        double distance() { return maid.getEyePosition().distanceTo(target.getCenter()); }
        int count() { int n = 0; var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.COBBLESTONE)) n += bag.getStackInSlot(i).getCount(); return n; }
        int damage() { var hand = maid.getMainHandItem(); if (hand.is(Items.WOODEN_PICKAXE)) return hand.getDamageValue(); var bag = maid.getAvailableBackpackInv(); for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.WOODEN_PICKAXE)) return bag.getStackInSlot(i).getDamageValue(); return -1; }
    }
}
