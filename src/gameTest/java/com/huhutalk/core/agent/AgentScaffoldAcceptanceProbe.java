package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentScaffoldAcceptanceProbe {
    private enum Case {
        COBBLESTONE, WOOL, LOW_CEILING, NO_MATERIAL, DENIED, WRONG_COORDINATE,
        CANCEL_BEFORE, CANCEL_AFTER, NEW_OBSTRUCTION, CONTENDED, ORDINARY, HIGH_PRIORITY
    }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void scaffoldWithCobblestone(GameTestHelper h) { new Run(h, Case.COBBLESTONE).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void scaffoldWithWool(GameTestHelper h) { new Run(h, Case.WOOL).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void rejectsLowCeiling(GameTestHelper h) { new Run(h, Case.LOW_CEILING).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void rejectsMissingMaterial(GameTestHelper h) { new Run(h, Case.NO_MATERIAL).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void honorsMaidPlacementPermission(GameTestHelper h) { new Run(h, Case.DENIED).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void rejectsAnOrderForAnotherCell(GameTestHelper h) { new Run(h, Case.WRONG_COORDINATE).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void cancelBeforePlacement(GameTestHelper h) { new Run(h, Case.CANCEL_BEFORE).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void cancelAfterPlacement(GameTestHelper h) { new Run(h, Case.CANCEL_AFTER).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void rechecksNewObstruction(GameTestHelper h) { new Run(h, Case.NEW_OBSTRUCTION).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void yieldsToNewWalkTarget(GameTestHelper h) { new Run(h, Case.CONTENDED).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void preservesOrdinaryPlacement(GameTestHelper h) { new Run(h, Case.ORDINARY).setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 160)
    public static void homeModePreemptsBeforePlacement(GameTestHelper h) { new Run(h, Case.HIGH_PRIORITY).setup(); }

    private static final class Run {
        final GameTestHelper h;
        final Case scenario;
        final BlockPos base;
        final Item material;
        final String materialId;
        final int initialCount;
        EntityMaid maid;
        ServerPlayer owner;
        Vec3 ownerStart;
        HuhuTalkChatCallback callback;
        String goalId;
        String actionId;
        boolean sawAirbornePlacement;
        boolean cancelledAfter;
        boolean insertedObstruction;
        boolean activatedHomeMode;
        int observations;

        Run(GameTestHelper h, Case scenario) {
            this.h = h;
            this.scenario = scenario;
            base = new BlockPos(800_008 + scenario.ordinal() * 64, 230, 800_008);
            material = scenario == Case.WOOL ? Items.WHITE_WOOL : Items.COBBLESTONE;
            materialId = scenario == Case.WOOL ? "minecraft:white_wool" : "minecraft:cobblestone";
            initialCount = scenario == Case.NO_MATERIAL ? 0 : 2;
        }

        void setup() {
            var level = h.getLevel();
            int cx = base.getX() >> 4, cz = base.getZ() >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) {
                for (int z = cz - 1; z <= cz + 1; z++) {
                    level.setChunkForced(x, z, true);
                    level.getChunk(x, z);
                }
            }
            for (int x = -3; x <= 5; x++) {
                for (int z = -3; z <= 4; z++) {
                    level.setBlockAndUpdate(base.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                    if (x >= 1) level.setBlockAndUpdate(base.offset(x, 0, z), Blocks.STONE.defaultBlockState());
                }
            }
            if (scenario == Case.LOW_CEILING) {
                level.setBlockAndUpdate(base.above(2), Blocks.STONE.defaultBlockState());
            }
            h.runAfterDelay(10, this::spawn);
        }

        void spawn() {
            var level = h.getLevel();
            owner = ProbeOwner.register(level);
            owner.setPos(base.getX() + .5, base.getY(), base.getZ() + 2.5);
            ownerStart = owner.position();
            if (scenario == Case.DENIED) {
                maid = new EntityMaid(level) {
                    @Override public boolean canPlaceBlock(BlockPos target) {
                        return !target.equals(base) && super.canPlaceBlock(target);
                    }
                };
            } else {
                maid = new EntityMaid(level);
            }
            maid.setPos(base.getX() + .5, base.getY() + .025, base.getZ() + .5);
            maid.setOwnerUUID(owner.getUUID());
            maid.setTame(true, true);
            maid.setHomeModeEnable(false);
            maid.setPersistenceRequired();
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            if (initialCount > 0) {
                maid.getAvailableBackpackInv().insertItem(0, new ItemStack(material, initialCount), false);
            }
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Normal AI maid failed to spawn");
            if (scenario == Case.WRONG_COORDINATE || scenario == Case.NEW_OBSTRUCTION) h.runAfterDelay(2, () -> awaitGroundedStart(0));
            else h.runAfterDelay(2, this::start);
        }

        void awaitGroundedStart(int waited) {
            var feet = maid.blockPosition();
            String state = "waitTicks=" + waited + " pos=" + maid.position() + " feet=" + feet
                    + " base=" + base + " onGround=" + maid.onGround();
            System.out.println("[ScaffoldAcceptance] " + scenario + " start readiness " + state);
            verifyOwnerAndAi();
            h.assertTrue(feet.equals(base), "Maid left original start cell: " + state);
            if (!maid.onGround()) {
                h.assertTrue(waited < 20, "Start did not naturally reach ground within 20 ticks: " + state);
                h.runAfterDelay(1, () -> awaitGroundedStart(waited + 1));
                return;
            }
            start();
        }

        void start() {
            verifyOwnerAndAi();
            h.assertTrue(maid.onGround() && maid.blockPosition().equals(base), "Start is not grounded at " + base
                    + " actual=" + maid.position());
            // This fixture begins at an idle checkpoint. Normal AI runs throughout the action.
            maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            maid.getNavigation().stop();
            var order = switch (scenario) {
                case WRONG_COORDINATE -> base.west();
                case ORDINARY -> base.south();
                default -> base;
            };
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal("放置 " + materialId + " " + order.getX() + " " + order.getY() + " " + order.getZ());
            var startedGoal = json(AgentGoalService.begin(callback));
            h.assertTrue(startedGoal.get("ok").getAsBoolean(), "Goal: " + startedGoal);
            goalId = startedGoal.get("goal_id").getAsString();
            if (scenario == Case.ORDINARY) {
                var attempt = AgentGoalService.reachInteractForGoal(h.getLevel().getServer(), maid.getUUID(),
                        goalId, "place_block", order.getX(), order.getY(), order.getZ(), null, materialId, null);
                h.assertTrue(attempt.ok(), "Ordinary placement rejected: " + attempt.reason());
                h.runAfterDelay(1, () -> inspectOrdinary(order));
                return;
            }
            var started = json(AgentGoalService.startScaffoldStep(h.getLevel().getServer(), maid.getUUID(), goalId));
            System.out.println("[ScaffoldAcceptance] " + scenario + " start=" + started + " from=" + base
                    + " owner=" + ownerStart);
            String expectedRejection = switch (scenario) {
                case LOW_CEILING -> "clearance_blocked";
                case NO_MATERIAL -> "item_not_in_backpack";
                case DENIED -> "place_not_permitted";
                case WRONG_COORDINATE -> "single_block_order_required";
                default -> null;
            };
            if (!started.get("ok").getAsBoolean()) {
                h.assertTrue(expectedRejection != null && expectedRejection.equals(started.get("reason").getAsString()),
                        "Wrong preflight result for " + scenario + ": " + started);
                h.assertTrue(maid.onGround() && count() == initialCount && h.getLevel().getBlockState(base).isAir(),
                        "Rejected action changed inventory, terrain or grounded state");
                cancelGoal();
                h.runAfterDelay(3, () -> {
                    verifyOwnerAndAi();
                    h.assertTrue(count() == initialCount && h.getLevel().getBlockState(base).isAir(),
                            "Rejected action changed inventory or terrain later");
                    pass(started);
                });
                return;
            }
            h.assertTrue(expectedRejection == null, "A rejected case was authorized: " + scenario);
            actionId = started.get("action_id").getAsString();
            var level = h.getLevel();
            var saved = AgentGoalSavedData.get(level.getServer());
            var reopened = AgentGoalSavedData.load(saved.save(new CompoundTag(), level.registryAccess()),
                    level.registryAccess()).get(maid.getUUID());
            h.assertTrue(reopened != null && reopened.id().equals(goalId) && reopened.status().terminal()
                    && "scaffold_interrupted_on_reload".equals(reopened.statusReason())
                    && !AgentGoalService.goalFor(level.getServer(), maid.getUUID()).status().terminal(),
                    "Saved in-flight jump can replay or the active in-memory order was stopped");
            h.assertTrue(AgentGoalService.shouldYieldFollowOwner(maid), "Accepted action did not own follow yield");
            if (scenario == Case.COBBLESTONE) {
                var conflicting = json(AgentGoalService.navigate(callback, goalId,
                        base.west().getX(), base.getY(), base.getZ()));
                h.assertTrue(!conflicting.get("ok").getAsBoolean(), "Normal navigation stole the action");
            }
            if (scenario == Case.CANCEL_BEFORE) cancelGoal();
            if (scenario == Case.CONTENDED) {
                maid.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(base.south(), .3F, 0));
            }
            h.runAfterDelay(1, this::inspect);
        }

        void cancelGoal() {
            var result = json(AgentGoalService.cancel(callback, goalId));
            h.assertTrue(result.get("ok").getAsBoolean(), "Cancellation failed: " + result);
        }

        void inspectOrdinary(BlockPos target) {
            verifyOwnerAndAi();
            var level = h.getLevel();
            var goal = AgentGoalService.goalFor(level.getServer(), maid.getUUID());
            if (goal != null && goal.status() == AgentGoal.Status.COMPLETED) {
                h.assertTrue(level.getBlockState(target).is(Blocks.COBBLESTONE)
                        && level.getBlockState(base).isAir() && count() == initialCount - 1,
                        "Ordinary placement changed the wrong cell or inventory");
                var evidence = new JsonObject();
                evidence.addProperty("status", goal.statusReason());
                pass(evidence);
                return;
            }
            h.assertTrue(++observations < 55, "Ordinary placement timed out");
            h.runAfterDelay(1, () -> inspectOrdinary(target));
        }

        void inspect() {
            verifyOwnerAndAi();
            var state = json(AgentGoalService.scaffoldStepOutcome(h.getLevel().getServer(), maid.getUUID(), actionId));
            var world = h.getLevel().getBlockState(base);
            boolean placed = world.is(material == Items.WHITE_WOOL ? Blocks.WHITE_WOOL : Blocks.COBBLESTONE);
            if (!sawAirbornePlacement && placed && !maid.onGround()) {
                sawAirbornePlacement = true;
                h.assertTrue(maid.getBoundingBox().minY >= base.getY() + 1.0 && count() == initialCount - 1,
                        "First airborne placement overlaps the maid or inventory did not decrement");
                System.out.println("[ScaffoldAcceptance] " + scenario + " placed airborne minY="
                        + maid.getBoundingBox().minY + " count=" + count() + " action=" + actionId);
            }
            if (scenario == Case.CANCEL_AFTER && sawAirbornePlacement && !cancelledAfter) {
                cancelledAfter = true;
                cancelGoal();
                h.runAfterDelay(1, this::inspect);
                return;
            }
            String status = state.has("status") ? state.get("status").getAsString() : "missing";
            if (status.equals("running")) {
                if (scenario == Case.NEW_OBSTRUCTION && !maid.onGround() && !placed && !insertedObstruction) {
                    h.getLevel().setBlockAndUpdate(base.above(3), Blocks.GLASS.defaultBlockState());
                    insertedObstruction = true;
                }
                if (scenario == Case.HIGH_PRIORITY && !maid.onGround() && !placed && !activatedHomeMode) {
                    maid.setHomeModeEnable(true);
                    activatedHomeMode = true;
                }
                h.assertTrue(++observations < 55, "Action did not terminate: " + state);
                h.runAfterDelay(1, this::inspect);
                return;
            }
            boolean positive = scenario == Case.COBBLESTONE || scenario == Case.WOOL;
            h.assertTrue(status.equals(positive ? "arrived" : "blocked"), "Wrong terminal " + state);
            boolean wrote = positive || scenario == Case.CANCEL_AFTER;
            h.assertTrue(placed == wrote && state.has("placed") && state.get("placed").getAsBoolean() == wrote
                    && count() == initialCount - (wrote ? 1 : 0),
                    "World, receipt and inventory disagree: " + state + ", inventory " + count());
            if (positive) {
                h.assertTrue(sawAirbornePlacement && maid.onGround() && maid.blockPosition().equals(base.above())
                        && h.getLevel().getBlockState(base.east()).is(Blocks.STONE),
                        "Arrival lacks physical landing or intact adjacent platform: " + maid.position());
            }
            if (scenario == Case.NEW_OBSTRUCTION) {
                h.assertTrue(insertedObstruction && h.getLevel().getBlockState(base.above(3)).is(Blocks.GLASS),
                        "The temporary obstruction was never installed during the jump or was altered");
            }
            if (scenario == Case.HIGH_PRIORITY) {
                h.assertTrue(activatedHomeMode && maid.isHomeModeEnable()
                        && state.get("reason").getAsString().equals("priority_interrupted"),
                        "Home mode did not preempt the airborne scaffold");
            }
            if (scenario == Case.CANCEL_AFTER) {
                h.assertTrue(cancelledAfter, "Cancellation did not happen during airborne placement");
            }
            h.runAfterDelay(3, () -> {
                verifyOwnerAndAi();
                var after = json(AgentGoalService.scaffoldStepOutcome(h.getLevel().getServer(), maid.getUUID(), actionId));
                h.assertTrue(after.equals(state) && count() == initialCount - (wrote ? 1 : 0),
                        "Terminal changed or a second material was consumed: " + after);
                var saved = AgentGoalSavedData.get(h.getLevel().getServer()).get(maid.getUUID());
                h.assertTrue(saved != null && saved.status().terminal()
                        && (saved.status() == AgentGoal.Status.COMPLETED) == positive
                        && !AgentGoalService.shouldYieldFollowOwner(maid),
                        "Terminal did not replace the interruption marker or release follow yield");
                pass(state);
            });
        }

        void verifyOwnerAndAi() {
            h.assertTrue(!maid.isNoAi() && owner.position().equals(ownerStart) && maid.isAlive(),
                    "Owner moved, maid AI disabled, or maid died");
        }

        int count() {
            var inv = maid.getAvailableBackpackInv();
            int result = 0;
            for (int i = 0; i < inv.getSlots(); i++) {
                var stack = inv.getStackInSlot(i);
                if (stack.is(material)) result += stack.getCount();
            }
            return result;
        }

        void pass(JsonObject state) {
            System.out.println("[ScaffoldAcceptance] PASS " + scenario + " owner=" + owner.position()
                    + " feet=" + maid.position() + " inventory=" + count() + " " + state);
            h.succeed();
        }
    }

    private static JsonObject json(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }
}
