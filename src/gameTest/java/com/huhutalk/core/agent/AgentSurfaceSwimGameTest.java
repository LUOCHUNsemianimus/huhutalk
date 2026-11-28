package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.backpack.BigBackpack;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.common.MaidStableIdHelper;
import com.huhutalk.core.chat.HuhuTalkChatCallback;
import com.huhutalk.init.HuhuTalkItems;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("huhutalk")
@PrefixGameTestTemplate(false)
public final class AgentSurfaceSwimGameTest {
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void ordinaryNavigationCrossesWater(GameTestHelper h) { new Trial(h, "ordinary").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void nonIronStoneAcrossWater(GameTestHelper h) { new Trial(h, "stone").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void firstIronStoneAcrossWater(GameTestHelper h) { new Trial(h, "firstIron").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void crossCurrentReplansSameAction(GameTestHelper h) { new Trial(h, "current").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void reverseCrossCurrentReplansSameAction(GameTestHelper h) { new Trial(h, "reverseCurrent").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void blockedExitAfterEntry(GameTestHelper h) { new Trial(h, "blocked").setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 500)
    public static void naturalTlmHandoffToDryTarget(GameTestHelper h) { new Trial(h, "handoff").setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void dryBridgeRemovedReplansThroughWater(GameTestHelper h) { new Trial(h, "dryToWet").setup(); }
    @GameTest(template = "workflow_empty", timeoutTicks = 400)
    public static void wetExternalPathYieldsAndResumes(GameTestHelper h) { new Trial(h, "wetControl").setup(); }

    @GameTest(template = "workflow_empty", timeoutTicks = 420)
    public static void surfaceCaveSearchCrossesStillWater(GameTestHelper h) { new Trial(h, "caveSearch").setup(); }

    private static final class Trial {
        final GameTestHelper h;
        final String kind;
        final BlockPos origin, target, stone;
        final int basinStart, basinEnd, eastWall;
        BlockPos selectedStone;
        int initialCobble;
        final Set<BlockPos> samples = new HashSet<>();
        EntityMaid maid;
        net.minecraft.server.level.ServerPlayer owner;
        net.minecraft.world.phys.Vec3 ownerPos;
        HuhuTalkChatCallback callback;
        String goal, action;
        boolean water, changed, flow, drift, dryFar;
        double waterZ;
        Object previousNav, previousPath, initialNav, initialPath;
        long initialWrites;
        long previousWrites;
        boolean handoffObserved, handoffPreflightLogged;
        Object blockedNav, blockedReplacement;
        BlockPos blockedEventFeet;
        long blockedEventTick;
        net.minecraft.world.phys.Vec3 previousStoneStartPos;
        int stableStoneStartTicks;
        net.minecraft.world.level.pathfinder.Path controlOriginal, externalPath;
        Object controlNav, recomputedPath;
        long controlWrites, externalWrites, recomputeTick, externalTick;
        boolean externalObserved, externalReleased, resumed, firstRecomputeObserved;
        int lastAttempts;


        Trial(GameTestHelper h, String kind) {
            this.h = h; this.kind = kind;
            int index = switch (kind) { case "ordinary" -> 0; case "stone" -> 1; case "current" -> 2; case "blocked" -> 3; case "handoff" -> 5; case "firstIron" -> 6; case "dryToWet" -> 7; case "wetControl" -> 8; case "caveSearch" -> 9; default -> 4; };
            origin = new BlockPos(810_008 + index * 64,
                    index >= 7 ? 170 : 170 + index * 20, 810_008);
            target = origin.east(kind.equals("handoff") ? 11 : 8); stone = isStone() ? origin.east(8) : origin.east(8).above();
            basinStart = isStone() ? 1 : 2;
            basinEnd = isStone() ? 3 : kind.equals("handoff") ? 9 : 6;
            eastWall = 12;
        }
        void setup() {
            AgentGameTestCleanup cleanup = new AgentGameTestCleanup(h, () -> owner, () -> maid, () -> callback, () -> goal);
            var level = h.getLevel();
            int cx = origin.getX() >> 4, cz = origin.getZ() >> 4;
            for (int x = cx - 1; x <= cx + (kind.equals("handoff") ? 2 : 1); x++) for (int z = cz - 1; z <= cz + 1; z++) {
                cleanup.forceChunk(x, z);
                level.getChunk(x, z);
            }
            for (int x = -3; x <= eastWall; x++) for (int z = -4; z <= 4; z++) {
                boolean wall = x == -3 || x == eastWall || z == -4 || z == 4;
                boolean basin = x >= basinStart && x <= basinEnd && !wall;
                level.setBlockAndUpdate(origin.offset(x, -2, z), Blocks.DIRT.defaultBlockState());
                level.setBlockAndUpdate(origin.offset(x, -1, z),
                        (basin ? Blocks.AIR : Blocks.DIRT).defaultBlockState());
                for (int y = 0; y <= 3; y++)
                    level.setBlockAndUpdate(origin.offset(x, y, z),
                            (wall ? Blocks.DIRT : Blocks.AIR).defaultBlockState());
            }
            for (int x = basinStart; x <= basinEnd; x++) for (int z = -3; z <= 3; z++) {
                if (!isCurrent() || z == (kind.equals("current") ? -3 : 3))
                    level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.WATER.defaultBlockState());
            }
            if (kind.equals("dryToWet")) for (int x = basinStart; x <= basinEnd; x++) for (int z = -3; z <= 3; z++)
                level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.DIRT.defaultBlockState());
            if (isStone()) level.setBlockAndUpdate(stone, Blocks.STONE.defaultBlockState());
            h.runAfterDelay(isCurrent() ? 50 : 5, this::spawn);
        }
        boolean isStone() { return kind.equals("stone") || kind.equals("firstIron"); }
        boolean isCurrent() { return kind.equals("current") || kind.equals("reverseCurrent"); }
        void spawn() {
            var level = h.getLevel();
            owner = ProbeOwner.register(level);
            owner.setPos(origin.getX() - 1.5, origin.getY(), origin.getZ() + 3.5);
            ownerPos = owner.position();
            maid = new EntityMaid(level);
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            maid.setTame(true, true); maid.setOwnerUUID(owner.getUUID());
            maid.setPersistenceRequired(); maid.setHomeModeEnable(false);
            maid.setMaidBackpackType(new BigBackpack());
            maid.getMaidBauble().setStackInSlot(0, new ItemStack(HuhuTalkItems.PHONE_SMART.get()));
            maid.getAvailableBackpackInv().insertItem(0, new ItemStack(Items.WOODEN_PICKAXE), false);
            h.assertTrue(level.addFreshEntity(maid) && !maid.isNoAi(), "Real AI maid required");
            if (kind.equals("caveSearch")) awaitCaveGround(40);
            else begin();
        }

        void awaitCaveGround(int remaining) {
            if (maid.onGround() && maid.blockPosition().equals(origin)) {
                begin();
                return;
            }
            h.assertTrue(remaining > 0, "Need confirmed dry footing before registering the cave route");
            h.runAfterDelay(1, () -> awaitCaveGround(remaining - 1));
        }

        void begin() {
            callback = new HuhuTalkChatCallback(maid.getAiChatManager(), List.of(), owner,
                    MaidStableIdHelper.getOrCreateStableId(maid));
            callback.enableAgentGoal(switch (kind) {
                case "firstIron" -> "帮我收集1个铁锭";
                case "caveSearch" -> "寻找矿洞并撤离";
                default -> "帮我收集2个圆石";
            });
            var result = JsonParser.parseString(AgentGoalService.begin(callback)).getAsJsonObject();
            h.assertTrue(result.get("ok").getAsBoolean(), "Goal failed " + result);
            goal = result.get("goal_id").getAsString();
            if (kind.equals("caveSearch")) {
                try {
                    var release = HuhuTalkChatCallback.class.getDeclaredMethod("clearPhoneChatActivity");
                    release.setAccessible(true);
                    release.invoke(callback);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                h.runAfterDelay(1, () -> observeCaveCrossing(300));
            } else if (isStone()) prepareStoneObservation(0);
            else if (kind.equals("dryToWet") || kind.equals("wetControl"))
                h.runAfterDelay(kind.equals("dryToWet") ? 25 : 5, () -> awaitStoneStart(0));
            else h.runAfterDelay(5, this::start);
        }
        void observeCaveCrossing(int remaining) {
            var current = AgentGoalService.goalFor(h.getLevel().getServer(), maid.getUUID());
            BlockPos feet = maid.blockPosition();
            water |= maid.isInWater();
            var route = current.caveRoute();
            if (water && route != null && route.phase() == AgentCaveRoute.Phase.SEARCHING
                    && route.route().getLast().equals(feet) && feet.getX() > origin.getX() + basinEnd
                    && maid.onGround() && !maid.isInWater()) {
                System.out.println("[SurfaceSwim] caveSearch crossed from " + origin + " to " + feet);
                h.succeed();
                return;
            }
            h.assertTrue(!current.status().terminal() && remaining > 0,
                    "Surface cave search did not swim and settle on the far bank: " + feet + " " + current.statusReason());
            h.runAfterDelay(1, () -> observeCaveCrossing(remaining - 1));
        }
        void prepareStoneObservation(int waited) {
            var level = h.getLevel();
            var live = level.getEntity(maid.getUUID());
            if (live != maid) {
                h.assertTrue(waited < 40, "Maid absent from entity lookup after bounded wait: uuid="
                        + maid.getUUID() + " live=" + live + " ticks=" + waited);
                h.runAfterDelay(1, () -> prepareStoneObservation(waited + 1));
                return;
            }
            // Fixture preparation: observe from a real dry viewpoint, then begin the trial at origin.
            maid.setPos(origin.getX() + 6.5, origin.getY(), origin.getZ() + .5);
            h.assertTrue(AgentGoalService.captureForPlanning(level.getServer(), maid.getUUID(), goal).isPresent(),
                    "Could not capture stone from observation station");
            System.out.println("[SurfaceSwim] preparation eye=" + maid.getEyePosition()
                    + " visible=" + AgentOreObservation.isVisibleResource(level, maid.getEyePosition(), stone));
            maid.setPos(origin.getX() + .5, origin.getY(), origin.getZ() + .5);
            h.runAfterDelay(5, () -> awaitStoneStart(0));
        }
        void awaitStoneStart(int waited) {
            var level = h.getLevel();
            var position = maid.position();
            var feet = maid.blockPosition();
            var support = level.getBlockState(origin.below());
            boolean ownerStill = owner.position().equals(ownerPos);
            boolean ownerMatches = owner.getUUID().equals(maid.getOwnerUUID());
            boolean normalAi = !maid.isNoAi();
            boolean ready = maid.onGround() && !maid.isInWater() && normalAi && feet.equals(origin)
                    && support.is(Blocks.DIRT) && ownerStill && ownerMatches;
            boolean stationary = previousStoneStartPos != null && position.distanceToSqr(previousStoneStartPos) < 0.000001;
            stableStoneStartTicks = ready && stationary ? stableStoneStartTicks + 1 : 0;
            String state = "waitTicks=" + waited + " pos=" + position + " feet=" + feet + " origin=" + origin
                    + " onGround=" + maid.onGround() + " inWater=" + maid.isInWater() + " normalAi=" + normalAi
                    + " support=" + support + " dirtSupport=" + support.is(Blocks.DIRT)
                    + " owner=" + owner.position() + " ownerStart=" + ownerPos + " ownerStill=" + ownerStill
                    + " ownerMatches=" + ownerMatches + " stationary=" + stationary
                    + " stableTicks=" + stableStoneStartTicks + " ready=" + (stableStoneStartTicks >= 2);
            System.out.println("[SurfaceSwim] stone start " + state);
            h.assertTrue(ownerStill && ownerMatches && normalAi, "Stone start owner/AI changed before action: " + state);
            if (stableStoneStartTicks < 2) {
                h.assertTrue(waited < 20, "Stone start not ready before action after bounded wait: " + state);
                previousStoneStartPos = position;
                h.runAfterDelay(1, () -> awaitStoneStart(waited + 1));
                return;
            }
            start();
        }
        void start() {
            var server = h.getLevel().getServer();
            var level = h.getLevel();
            h.assertTrue(maid.onGround() && !maid.isInWater() && !maid.isNoAi()
                    && maid.blockPosition().equals(origin) && level.getBlockState(origin.below()).is(Blocks.DIRT),
                    "Expected normal AI on dry starting bank: " + maid.position());
            for (int x = basinStart; x <= basinEnd; x++) {
                if (kind.equals("dryToWet")) for (int z = -3; z <= 3; z++)
                    h.assertTrue(level.getBlockState(origin.offset(x, -1, z)).is(Blocks.DIRT),
                            "Dry corridor must span basin at x=" + x + " z=" + z);
                h.assertTrue(kind.equals("dryToWet") ? level.getBlockState(origin.offset(x, -1, 0)).is(Blocks.DIRT)
                        : level.getFluidState(origin.offset(x, -1, 0)).is(net.minecraft.tags.FluidTags.WATER),
                        "Missing water in main corridor at x=" + x);
                h.assertTrue(level.getBlockState(origin.offset(x, 0, -4)).is(Blocks.DIRT)
                        && level.getBlockState(origin.offset(x, 0, 4)).is(Blocks.DIRT), "Missing basin side wall");
                if (isCurrent()) h.assertTrue(AgentSurfaceSwim.flow(level, origin.offset(x, -1, 0)).z * (kind.equals("current") ? 1 : -1) > .01,
                        "Missing cross-current at x=" + x);
            }
            System.out.println("[SurfaceSwim] " + kind + " initial feet=" + maid.position() + " floor="
                    + level.getBlockState(origin.below()) + " basin=" + origin.offset(2, -1, 0)
                    + " flow=" + AgentSurfaceSwim.flow(level, origin.offset(4, -1, 0)));
            if (isStone()) {
                h.assertTrue(AgentGoalService.isSingleIronIngotGoal(AgentGoalService.goalFor(server, maid.getUUID()))
                        == kind.equals("firstIron"), "Unexpected goal contract");
                var observed = AgentGoalService.resourceMemoryFor(maid, AgentGoalService.goalFor(server, maid.getUUID())).matching("stone");
                System.out.println("[SurfaceSwim] stone observed=" + observed + " eye=" + maid.getEyePosition());
                selectedStone = observed.stream().filter(e -> e.position().equals(stone)
                        && "minecraft:stone".equals(e.id()) && level.getBlockState(e.position()).is(Blocks.STONE))
                        .map(AgentResourceMemory.Resource::position).findFirst().orElse(null);
                h.assertTrue(selectedStone != null, "No visible fixture stone in production memory: " + observed);
                double reach = AgentResourceAction.MAX_REACH;
                double eyeDistance = maid.getEyePosition().distanceTo(selectedStone.getCenter());
                h.assertTrue(eyeDistance > reach, "Stone reachable from start: eye=" + eyeDistance + " reach=" + reach);
                for (int z = -3; z <= 3; z++) {
                    h.assertTrue(level.getBlockState(origin.offset(0, -1, z)).is(Blocks.DIRT)
                            && level.getBlockState(origin.offset(0, 0, z)).isAir()
                            && level.getBlockState(origin.offset(0, 1, z)).isAir(), "Near bank must be flat");
                    for (int x = 1; x <= 3; x++) {
                        h.assertTrue(level.getFluidState(origin.offset(x, -1, z)).is(net.minecraft.tags.FluidTags.WATER),
                                "Water must span the traversable width at x=" + x + " z=" + z);
                    }
                }
                var candidates = AgentReachInteract.standCandidates(level, selectedStone, true, maid.getEyeHeight());
                boolean farCandidate = false;
                for (BlockPos stand : candidates) {
                    var eye = new net.minecraft.world.phys.Vec3(stand.getX() + .5, stand.getY() + maid.getEyeHeight(), stand.getZ() + .5);
                    h.assertTrue(level.getChunkSource().getChunkNow(stand.getX() >> 4, stand.getZ() >> 4) != null
                            && AgentScoutObservation.isUsableStand(level, stand)
                            && eye.distanceTo(selectedStone.getCenter()) <= reach
                            && AgentOreObservation.isVisibleResource(level, eye, selectedStone),
                            "Invalid production stand candidate " + stand);
                    h.assertTrue(stand.getX() > origin.getX(), "Near-bank stand bypasses water: " + stand);
                    farCandidate |= stand.getX() >= origin.getX() + 4 && stand.getY() == origin.getY()
                            && level.getBlockState(stand.below()).is(Blocks.DIRT);
                }
                h.assertTrue(farCandidate, "No supported dry far-bank production candidate: " + candidates);
                System.out.println("[SurfaceSwim] stone production candidates=" + candidates);
                initialCobble = cobbleCount();
                System.out.println("[SurfaceSwim] stone selected=" + selectedStone + " start=" + maid.position()
                        + " eyeDistance=" + eyeDistance + " reach=" + reach
                        + " cobbleBaseline=" + initialCobble);
                var accepted = AgentGoalService.reachInteractForGoal(server, maid.getUUID(), goal,
                        "gather_stone", selectedStone.getX(), selectedStone.getY(), selectedStone.getZ(), null);
                h.assertTrue(accepted.ok(), "Stone entry rejected " + accepted.reason() + " " + accepted.json());
                action = JsonParser.parseString(accepted.json()).getAsJsonObject().get("action_id").getAsString();
            } else {
                if (kind.equals("handoff")) {
                    double distanceSquared = maid.blockPosition().distSqr(target);
                    double limitSquared = AgentNavigation.MAX_TARGET_DISTANCE * AgentNavigation.MAX_TARGET_DISTANCE;
                    System.out.println("[TlmHandoff] admission feet=" + maid.blockPosition() + " target=" + target
                            + " distanceSquared=" + distanceSquared + " limitSquared=" + limitSquared);
                    h.assertTrue(distanceSquared <= limitSquared, "Handoff target exceeds navigation range");
                    h.assertTrue(level.getBlockState(target.below()).is(Blocks.DIRT)
                            && level.getFluidState(target).isEmpty(), "Handoff target must be dry ground");
                }
                var accepted = AgentGoalService.navigateForGoal(server, maid.getUUID(), goal,
                        target.getX(), target.getY(), target.getZ());
                h.assertTrue(accepted.ok(), "Navigation entry rejected " + accepted.reason() + " feet=" + maid.position() + " target=" + target);
                action = accepted.actionId();
                if (kind.equals("dryToWet")) {
                    controlNav = maid.getNavigation(); controlOriginal = maid.getNavigation().getPath();
                    h.assertTrue(controlOriginal != null && controlOriginal.canReach(), "Dry bridge path missing");
                    var inspected = AgentSurfaceSwim.inspect(level, controlOriginal, target);
                    h.assertTrue(!inspected.water() && inspected.failure() == null, "Original path must be dry: " + inspected);
                    System.out.println("[SwimControl] dry original=" + identity(controlOriginal) + " nav=" + identity(controlNav) + " inspection=" + inspected);
                }
            }
            System.out.println("[SurfaceSwim] " + kind + " goal=" + goal + " action=" + action + " start=" + maid.position() + " target=" + target + " stone=" + stone);
            h.runAfterDelay(1, () -> sample(kind.equals("handoff") ? 400 : 300));
        }
        void sample(int left) {
            var level = h.getLevel();
            h.assertTrue(owner.position().equals(ownerPos) && !maid.isNoAi() && owner.getUUID().equals(maid.getOwnerUUID()),
                    kind + " owner/AI changed owner=" + owner.position() + " maid=" + maid.position());
            boolean inWater = maid.isInWater();
            if (inWater && !water) waterZ = maid.getZ();
            water |= inWater;
            if (inWater) {
                samples.add(maid.blockPosition().immutable());
                var current = AgentSurfaceSwim.flow(level, maid.blockPosition());
                flow |= Math.abs(current.z) > .01;
                drift |= Math.abs(maid.getZ() - waterZ) > .2;
                System.out.println("[SurfaceSwim] " + kind + " flow=" + current);
                if (kind.equals("blocked") && !changed) {
                    changed = true;
                    for (int z = -3; z <= 3; z++) for (int y = 0; y <= 2; y++) {
                        traceBlockUpdate("before", z, y);
                        level.setBlockAndUpdate(origin.offset(7, y, z), Blocks.DIRT.defaultBlockState());
                        traceBlockUpdate("after", z, y);
                        var access = maid.getNavigation() instanceof NativePathObservationAccess a ? a : null;
                        var evidence = access == null ? null : access.huhutalk$currentPathObservation();
                        if (blockedEventFeet == null && evidence != null && evidence.source() == NativePathObservation.Source.RECOMPUTE) {
                            blockedNav = maid.getNavigation(); blockedReplacement = evidence.newPath();
                            blockedEventFeet = maid.blockPosition().immutable(); blockedEventTick = evidence.tick();
                        }
                    }
                }
            }
            dryFar |= water && maid.blockPosition().getX() >= origin.getX() + (isStone() ? 4 : 7) && maid.onGround() && !inWater;
            var observation = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject();
            var nav = maid.getNavigation();
            var path = nav.getPath();
            if (kind.equals("dryToWet") || kind.equals("wetControl")) {
                var access = nav instanceof NativePathObservationAccess a ? a : null;
                h.assertTrue(access != null && !maid.isUnderWater() && !maid.getSwimManager().isGoingToBreath()
                        && maid.getAirSupply() > 100, "Unsafe body or missing path observation at " + maid.position());
                var receipt = observation.getAsJsonObject("action");
                if (receipt != null && !receipt.has("surface_replans") && receipt.has("native_recovery") && receipt.get("native_recovery").isJsonObject()) {
                    int attempts = receipt.getAsJsonObject("native_recovery").get("attempts").getAsInt();
                    h.assertTrue(attempts >= lastAttempts && attempts <= 2, "Recovery attempts reset or exceeded: " + receipt);
                    lastAttempts = attempts;
                }
                if (receipt != null && receipt.has("surface_replans")) {
                    int attempts = receipt.get("surface_replans").getAsInt();
                    h.assertTrue(attempts >= lastAttempts && attempts <= 2, "Surface attempts reset or exceeded: " + receipt);
                    lastAttempts = attempts;
                    if (kind.equals("dryToWet") && changed && recomputeTick != 0
                            && AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                            && receipt.has("action_id") && action.equals(receipt.get("action_id").getAsString())
                            && receipt.has("goal_id") && goal.equals(receipt.get("goal_id").getAsString())
                            && receipt.has("native_path_change") && receipt.get("native_path_change").isJsonObject()) {
                        var firstChange = receipt.getAsJsonObject("native_path_change");
                        if (firstChange.has("source") && "recompute".equals(firstChange.get("source").getAsString())
                                && firstChange.has("tick") && firstChange.get("tick").getAsLong() == recomputeTick
                                && attempts >= 1) firstRecomputeObserved = true;
                    }
                }
                if (kind.equals("dryToWet") && !changed && maid.getX() > origin.getX() + .55) {
                    h.assertTrue(maid.onGround() && !inWater && maid.blockPosition().getX() < origin.getX() + basinStart
                            && nav == controlNav && path == controlOriginal && !nav.isDone(), "Dry original must have started on safe bank");
                    controlWrites = access.huhutalk$pathWriteCount();
                    int waterUpdates = 0, waterBlocks = 0;
                    for (int x = basinStart; x <= basinEnd; x++) for (int z = -3; z <= 3; z++) {
                        long beforeWrites = access.huhutalk$pathWriteCount();
                        if (level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.WATER.defaultBlockState())) waterUpdates++;
                        if (level.getFluidState(origin.offset(x, -1, z)).is(net.minecraft.tags.FluidTags.WATER)) waterBlocks++;
                        var event = access.huhutalk$currentPathObservation();
                        long afterWrites = access.huhutalk$pathWriteCount();
                        if (afterWrites != beforeWrites)
                            System.out.println("[SwimControl] terrain update x=" + x + " z=" + z
                                    + " writes=" + beforeWrites + "->" + afterWrites + " event=" + event);
                        if (recomputeTick == 0 && event != null && event.source() == NativePathObservation.Source.RECOMPUTE && event.oldPath() == controlOriginal) {
                            recomputedPath = event.newPath(); recomputeTick = event.tick();
                        }
                    }
                    changed = true;
                    System.out.println("[SwimControl] bridge updates=" + waterUpdates + " waterBlocks=" + waterBlocks
                            + " gameTime=" + level.getGameTime() + " nav=" + identity(nav)
                            + " original=" + identity(controlOriginal) + " current=" + identity(nav.getPath())
                            + " writes=" + controlWrites + "->" + access.huhutalk$pathWriteCount()
                            + " event=" + access.huhutalk$currentPathObservation());
                    h.assertTrue(waterUpdates == (basinEnd - basinStart + 1) * 7 && waterBlocks == (basinEnd - basinStart + 1) * 7,
                            "Bridge replacement did not install water throughout the basin");
                    if (recomputeTick == 0) {
                        System.out.println("[SwimControl] test driver requests native recompute gameTime=" + level.getGameTime()
                                + " nav=" + identity(nav) + " current=" + identity(nav.getPath()));
                        nav.recomputePath();
                        var event = access.huhutalk$currentPathObservation();
                        if (event != null && event.source() == NativePathObservation.Source.RECOMPUTE && event.oldPath() == controlOriginal) {
                            recomputedPath = event.newPath(); recomputeTick = event.tick();
                        }
                    }
                    var currentEvent = access.huhutalk$currentPathObservation();
                    System.out.println("[SwimControl] recompute gameTime=" + level.getGameTime() + " event=" + currentEvent
                            + " nav=" + identity(nav) + " original=" + identity(controlOriginal)
                            + " replacement=" + identity(recomputedPath) + " current=" + identity(nav.getPath())
                            + " writes=" + controlWrites + "->" + access.huhutalk$pathWriteCount());
                    h.assertTrue(recomputeTick != 0 && currentEvent != null
                                    && currentEvent.source() == NativePathObservation.Source.RECOMPUTE
                                    && currentEvent.oldPath() == controlOriginal && currentEvent.newPath() == recomputedPath
                                    && nav == controlNav && nav.getPath() == recomputedPath && recomputedPath != controlOriginal
                                    && AgentScoutObservation.isUsableStand(level, maid.blockPosition()),
                            "Bridge removal did not produce current native recompute on safe bank");
                }
                if (kind.equals("wetControl") && inWater && externalPath == null) {
                    controlNav = nav; controlOriginal = path; controlWrites = access.huhutalk$pathWriteCount();
                    h.assertTrue(path != null && !nav.isDone(), "Wet original path missing");
                    h.assertTrue(nav.moveTo(origin.getX() + 3.5, origin.getY(), origin.getZ() + 2.5, 1.0), "External path rejected");
                    externalPath = nav.getPath(); externalWrites = access.huhutalk$pathWriteCount(); externalTick = level.getGameTime();
                    h.assertTrue(externalPath != null && externalPath != controlOriginal && externalWrites > controlWrites,
                            "External native path write missing");
                    System.out.println("[SwimControl] external tick=" + externalTick + " original=" + identity(controlOriginal)
                            + " external=" + identity(externalPath) + " writes=" + controlWrites + "->" + externalWrites);
                } else if (kind.equals("wetControl") && externalPath != null && !externalReleased) {
                    h.assertTrue(nav == controlNav && path == externalPath && access.huhutalk$pathWriteCount() == externalWrites
                            && level.getGameTime() > externalTick, "External control was replaced or agent wrote during yield");
                    externalObserved = true;
                    System.out.println("[SwimControl] release tick=" + level.getGameTime() + " path=" + identity(path) + " writes=" + externalWrites);
                    nav.stop(); externalReleased = true;
                } else if (kind.equals("wetControl") && externalReleased && path != null && path != externalPath && !nav.isDone()) {
                    resumed = true;
                    System.out.println("[SwimControl] resumed tick=" + level.getGameTime() + " path=" + identity(path) + " writes=" + access.huhutalk$pathWriteCount());
                }
            }
            if (kind.equals("handoff")) {
                var access = nav instanceof NativePathObservationAccess a ? a : null;
                long writes = access == null ? -1 : access.huhutalk$pathWriteCount();
                AgentNavigation active = activeAction();
                var binding = active == null ? null : active.nativeBinding();
                System.out.println("[TlmHandoff] action=" + action + " nav=" + identity(nav) + " path=" + identity(path)
                        + " writes=" + writes + " binding=" + binding + " feet=" + maid.position() + " water=" + inWater);
                if (!handoffPreflightLogged && previousNav != null && previousNav != nav
                        && previousPath != path && path != null) {
                    handoffPreflightLogged = true;
                    System.out.println("[TlmHandoff] preflight tick=" + level.getGameTime() + " action=" + action
                            + " observedAction=" + observation.get("action") + " target=" + target
                            + " oldNav=" + identity(previousNav) + " oldPath=" + identity(previousPath)
                            + " oldWrites=" + previousWrites + " newNav=" + identity(nav)
                            + " newPath=" + identity(path) + " newWrites=" + writes + " binding=" + binding
                            + " pos=" + maid.position() + " feet=" + maid.blockPosition() + " water=" + inWater
                            + " underwater=" + maid.isUnderWater() + " ground=" + maid.onGround());
                    if (active != null) {
                        BlockPos segmentTarget = active.surfaceSegmentTarget();
                        boolean dryContinuation = active.surfaceDryContinuation();
                        var inspected = AgentSurfaceSwim.inspect(level, path, segmentTarget);
                        var remaining = AgentSurfaceSwim.inspectRemaining(level, path, segmentTarget);
                        System.out.println("[TlmHandoff] preflight segmentTarget=" + segmentTarget
                                + " dryContinuation=" + dryContinuation + " canReach=" + path.canReach()
                                + " pathTarget=" + path.getTarget() + " endNode="
                                + (path.getNodeCount() == 0 ? "null" : path.getNode(path.getNodeCount() - 1).asBlockPos())
                                + " endsAt=" + AgentScoutObservation.endsAt(path, segmentTarget)
                                + " targetStand=" + AgentScoutObservation.isUsableStand(level, segmentTarget)
                                + " inspect=" + inspected + " inspectRemaining=" + remaining
                                + " safeSurfacePath=" + (dryContinuation ? AgentScoutRoutes.safeSurfacePath(level, path) : "not_applicable"));
                    } else {
                        System.out.println("[TlmHandoff] preflight activeAction=null; production checks unavailable");
                    }
                    int limit = Math.min(path.getNodeCount(), 128);
                    for (int i = 0; i < limit; i++) {
                        BlockPos p = path.getNode(i).asBlockPos();
                        System.out.println("[TlmHandoff] preflight node=" + i + "/" + path.getNodeCount()
                                + " cursor=" + path.getNextNodeIndex() + " beforeCursor=" + (i < path.getNextNodeIndex())
                                + " pos=" + p + " below=" + level.getBlockState(p.below())
                                + " belowFluid=" + level.getFluidState(p.below()) + " feet=" + level.getBlockState(p)
                                + " feetFluid=" + level.getFluidState(p) + " head=" + level.getBlockState(p.above())
                                + " headFluid=" + level.getFluidState(p.above())
                                + " stand=" + AgentScoutObservation.isUsableStand(level, p));
                    }
                    if (limit < path.getNodeCount()) System.out.println("[TlmHandoff] preflight nodes truncated at " + limit);
                }
                if (initialNav == null && path != null) {
                    initialNav = nav; initialPath = path; initialWrites = writes;
                    for (int i = 0; i < path.getNodeCount(); i++) {
                        var node = path.getNode(i);
                        var nodePos = new BlockPos(node.x, node.y, node.z);
                        System.out.println("[TlmHandoff] initial node=" + i + " pos=" + nodePos
                                + " fluid=" + level.getFluidState(nodePos) + " belowFluid=" + level.getFluidState(nodePos.below()));
                    }
                }
                if (!handoffObserved && initialNav != null && initialNav != nav && binding != null && binding.navigation() == nav
                        && binding.path() == path && binding.writes() == writes) {
                    handoffObserved = true;
                    System.out.println("[TlmHandoff] switched action=" + action + " oldNav=" + identity(initialNav)
                            + " oldPath=" + identity(initialPath) + " oldWrites=" + initialWrites
                            + " newNav=" + identity(nav) + " newPath=" + identity(path) + " newWrites=" + writes);
                }
                previousNav = nav; previousPath = path; previousWrites = writes;
            }
            String pathDetail = path == null ? "null" : path.getClass().getName() + "@" + System.identityHashCode(path)
                    + " target=" + path.getTarget() + " cursor=" + path.getNextNodeIndex()
                    + "/" + path.getNodeCount() + " next="
                    + (path.getNextNodeIndex() < path.getNodeCount() ? path.getNextNode() : "end");
            System.out.println("[SurfaceSwim] " + kind + " nav=" + nav.getClass().getName() + "@"
                    + System.identityHashCode(nav) + " pathDetail=" + pathDetail + " feet=" + maid.blockPosition() + " pos=" + maid.position()
                    + " water=" + inWater + " ground=" + maid.onGround() + " path=" + maid.getNavigation().getPath()
                    + " action=" + observation.get("action") + " resource=" + observation.get("last_resource_action"));
            if (isStone()) {
                var fact = observation.get("last_resource_action");
                if (fact != null && fact.isJsonObject() && fact.getAsJsonObject().has("action_id")
                        && action.equals(fact.getAsJsonObject().get("action_id").getAsString())) {
                    var result = fact.getAsJsonObject();
                    int cobble = cobbleCount();
                    System.out.println("[SurfaceSwim] stone receipt=" + result + " waterFeet=" + samples
                            + " dryFeet=" + maid.blockPosition() + " cobble=" + cobble + " baseline=" + initialCobble);
                    h.assertTrue(water && dryFar && maid.onGround() && !inWater && maid.blockPosition().getX() >= origin.getX() + 4
                            && level.getBlockState(selectedStone).isAir() && cobble > initialCobble
                            && maid.getMainHandItem().is(Items.WOODEN_PICKAXE)
                            && maid.getMainHandItem().getDamageValue() == 1 && "gathered".equals(result.get("reason").getAsString()),
                            "Expected crossing, dry interaction and cobblestone: " + result + " feet=" + maid.position());
                    h.succeed(); return;
                }
            } else if (!AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)) {
                var a = observation.getAsJsonObject("action");
                h.assertTrue(a != null && action.equals(a.get("action_id").getAsString()) && goal.equals(a.get("goal_id").getAsString())
                        && pos(a.getAsJsonObject("target")).equals(target), "Wrong navigation receipt " + observation);
                var terminal = a.getAsJsonObject("surface_terminal");
                h.assertTrue(terminal != null && pos(terminal.getAsJsonObject("feet")).equals(maid.blockPosition())
                        && terminal.get("in_water").getAsBoolean() == inWater && terminal.get("on_ground").getAsBoolean() == maid.onGround()
                        && a.has("surface_replans"), "Missing actual surface terminal " + a);
                int replans = a.get("surface_replans").getAsInt();
                if (kind.equals("blocked")) {
                    var change = a.getAsJsonObject("native_path_change");
                    var recovery = a.getAsJsonObject("native_recovery");
                    boolean sealed = true;
                    for (int z = -3; z <= 3; z++) for (int y = 0; y <= 2; y++)
                        sealed &= level.getBlockState(origin.offset(7, y, z)).is(Blocks.DIRT);
                    h.assertTrue(water && changed && sealed && blockedNav == maid.getNavigation()
                            && blockedEventFeet != null && samples.contains(blockedEventFeet)
                            && change != null && "recompute".equals(change.get("source").getAsString())
                            && blockedEventTick == change.get("tick").getAsLong()
                            && blockedEventFeet.equals(pos(change.getAsJsonObject("feet")))
                            && recovery != null && recovery.get("attempts").getAsInt() == 1
                            && "path_unreachable".equals(recovery.get("result").getAsString())
                            && recovery.get("target_safe").getAsBoolean() && AgentScoutObservation.isUsableStand(level, target)
                            && "blocked".equals(a.get("status").getAsString())
                            && "path_unreachable".equals(a.get("reason").getAsString())
                            && replans >= 0 && replans <= 2 && maid.getNavigation().getPath() != blockedReplacement
                            && a.get("elapsed_ticks").getAsLong() <= a.get("timeout_ticks").getAsLong(),
                            "Expected bounded native failure after sealed bank " + a);
                    h.runAfterDelay(5, () -> {
                        var later = JsonParser.parseString(AgentGoalService.observe(callback)).getAsJsonObject().getAsJsonObject("action");
                        h.assertTrue(!AgentGoalService.hasRunningNavigation(level.getServer(), maid.getUUID(), goal)
                                && action.equals(later.get("action_id").getAsString())
                                && maid.getNavigation().getPath() != blockedReplacement, "Navigation restarted after failure " + later);
                        h.succeed();
                    });
                    return;
                } else {
                    h.assertTrue(water && dryFar && maid.blockPosition().equals(target) && maid.onGround() && !inWater
                            && "arrived".equals(a.get("status").getAsString()) && "arrived".equals(a.get("reason").getAsString()),
                            "Expected exact dry arrival " + a + " feet=" + maid.position());
                    if (kind.equals("dryToWet")) {
                        var change = a.getAsJsonObject("native_path_change");
                        var recovery = a.getAsJsonObject("native_recovery");
                        h.assertTrue(changed && recomputeTick != 0 && firstRecomputeObserved && change != null && "recompute".equals(change.get("source").getAsString())
                                && change.get("tick").getAsLong() >= recomputeTick && recovery != null
                                && recovery.get("attempts").getAsInt() >= 1 && replans >= recovery.get("attempts").getAsInt()
                                && replans <= 2 && "installed".equals(recovery.get("result").getAsString()), "Dry to wet recovery missing " + a);
                    }
                    if (kind.equals("wetControl")) h.assertTrue(externalObserved && externalReleased && resumed, "Wet control handoff incomplete " + a);
                    if (kind.equals("dryToWet") || kind.equals("wetControl"))
                        h.assertTrue(a.get("timeout_ticks").getAsInt() == 200 && a.get("elapsed_ticks").getAsInt() <= 200
                                && AgentScoutObservation.isUsableStand(level, maid.blockPosition()), "Original deadline or safe arrival failed " + a);
                    if (kind.equals("handoff")) h.assertTrue(handoffObserved, "No bound natural TLM switch observed");
                    if (isCurrent()) h.assertTrue(flow && drift && replans >= 1 && replans <= 2
                            && a.get("surface_replan_from").isJsonObject() && samples.contains(pos(a.getAsJsonObject("surface_replan_from"))),
                            "Expected real cross-current drift and sampled replan origin " + a + " samples=" + samples);
                    if (isCurrent()) h.assertTrue(a.get("elapsed_ticks").getAsLong() <= a.get("timeout_ticks").getAsLong(),
                            "Recovery exceeded original action budget " + a);
                }
                h.succeed(); return;
            }
            h.assertTrue(left > 0, kind + " timeout feet=" + maid.position() + " observation=" + observation);
            h.runAfterDelay(1, () -> sample(left - 1));
        }
        AgentNavigation activeAction() {
            try {
                var method = AgentGoalService.class.getDeclaredMethod("existingState", net.minecraft.server.MinecraftServer.class);
                method.setAccessible(true);
                Object state = method.invoke(null, h.getLevel().getServer());
                var field = state.getClass().getDeclaredField("actions");
                field.setAccessible(true);
                return (AgentNavigation) ((java.util.Map<?, ?>) field.get(state)).get(maid.getUUID());
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }
        int cobbleCount() {
            int count = 0; var bag = maid.getAvailableBackpackInv();
            for (int i = 0; i < bag.getSlots(); i++) if (bag.getStackInSlot(i).is(Items.COBBLESTONE)) count += bag.getStackInSlot(i).getCount();
            return count;
        }
        void traceBlockUpdate(String phase, int z, int y) {
            var nav = maid.getNavigation();
            var access = nav instanceof NativePathObservationAccess a ? a : null;
            var evidence = access == null ? null : access.huhutalk$currentPathObservation();
            System.out.println("[SurfaceSwim] blocked update=" + phase + " z=" + z + " y=" + y
                    + " tick=" + h.getLevel().getGameTime() + " nav=" + identity(nav)
                    + " path=" + identity(nav.getPath()) + " writes=" + (access == null ? "unavailable" : access.huhutalk$pathWriteCount())
                    + " evidence=" + (evidence == null ? "null" : evidence.source() + ":" + identity(evidence.oldPath())
                        + "->" + identity(evidence.newPath()) + "@" + evidence.tick() + "/" + evidence.sequence() + "/" + evidence.writesBefore())
                    + " feet=" + maid.blockPosition() + " brainPath=" + identity(maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null))
                    + " walkTarget=" + identity(maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null))
                    + " underwater=" + maid.isUnderWater() + " breathing=" + maid.getSwimManager().isGoingToBreath());
        }
        String identity(Object value) { return value == null ? "null" : value.getClass().getName() + "@" + System.identityHashCode(value); }
        BlockPos pos(JsonObject p) { return new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt()); }
    }
}
