package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 单个服务端导航动作的有界状态与路径语义。
 *
 * <p>动作只保存建立时校验过的事实和女仆原版导航实际使用的路径引用。它不迁移家点、
 * 不传送、不加载区块：路径由 {@link PathNavigation#createPath} 在已加载地形上生成，
 * 且每个节点必须能通过 {@code getChunkNow} 读到。动作的生命周期独立于某个 LLM
 * 回调；回调只用于接受操作。</p>
 */
final class AgentNavigation {

    /** 目标与女仆的最大直线距离（格）。 */
    static final double MAX_TARGET_DISTANCE = 12.0D;
    /** 动作存活上限（游戏刻）。 */
    static final int TIMEOUT_TICKS = 200;
    static final int LANDING_TICKS = 8;

    enum Status {
        RUNNING,
        ARRIVED,
        LANDED,
        BLOCKED,
        CANCELLED
    }

    private final String actionId;
    private final String goalId;
    private final UUID maidUuid;
    private final ResourceKey<Level> dimension;
    private final BlockPos target;
    private BlockPos ownerFeet;
    private int ownerMovementToleranceSquared;
    private boolean locationRecall;
    void markLocationRecall() { locationRecall = true; }
    boolean locationRecall() { return locationRecall; }
    private boolean privateRecall;
    void markPrivateRecall() { privateRecall = true; }
    boolean privateRecall() { return privateRecall; }
    void bindOwnerFeet(BlockPos feet) { ownerFeet = feet.immutable(); }
    void bindCargoRecipient(BlockPos feet) {
        bindOwnerFeet(feet);
        ownerMovementToleranceSquared = 4;
    }
    BlockPos ownerFeet() { return ownerFeet; }
    boolean keepsOwnerTarget(BlockPos feet) {
        return ownerFeet.distSqr(feet) <= ownerMovementToleranceSquared
                && (ownerMovementToleranceSquared == 0 || !target.equals(feet));
    }
    private final long startGameTime;
    private final boolean exactStand;
    private Path path;
    private AgentNativePathBinding nativeBinding;
    private String nativePathChange;
    private boolean yieldingExternal;
    boolean yieldingExternal() { return yieldingExternal; }
    void yieldExternal() { yieldingExternal = true; clearEvidence(); }
    void resumedExternal() { yieldingExternal = false; }
    AgentNativePathBinding nativeBinding() { return nativeBinding; }
    void bindNativePath(AgentNativePathBinding binding) { nativeBinding = binding; }
    void recordNativePathChange(NativePathObservation.Evidence<Path> evidence, BlockPos feet) {
        nativePathChange = "{\"source\":\"" + evidence.source().name().toLowerCase(Locale.ROOT)
                + "\",\"feet\":" + positionJson(feet) + ",\"tick\":" + evidence.tick()
                + ",\"result_empty\":" + (evidence.newPath() == null) + "}";
    }
    private PathNavigation fallNavigation;
    private Object fallMoveControl;
    private long fallWrites, fallStart = -1, fallDescent = -1, fallContact = -1;
    private net.minecraft.world.phys.Vec3 fallPosition;
    private boolean activeFall;
    boolean observingFall() { return activeFall; }
    void stopObservingFall() { activeFall = false; clearEvidence(); dropDeparture = null; dropTick = -1; }
    void beginFall(EntityMaid maid, PathNavigation navigation, long writes, long now) {
        activeFall = true; fallNavigation = navigation; fallMoveControl = maid.getMoveControl(); fallWrites = writes;
        fallStart = now; fallPosition = maid.position(); fallDescent = -1; fallContact = -1;
    }
    boolean fallControlMatches(EntityMaid maid, PathNavigation navigation, long writes) {
        return navigation == fallNavigation && maid.getMoveControl() == fallMoveControl && writes == fallWrites;
    }
    long fallStart() { return fallStart; }
    boolean fallDescended() { return fallDescent >= 0; }
    void recordFallDescent(long now) { fallDescent = now; }
    void recordFallContact(long now) { fallContact = now; }
    double fallY() { return fallPosition.y; }
    private int nativeRecoveryAttempts;
    private long nativeRecoveryTime = -1;
    private BlockPos nativeRecoveryFeet;
    private String nativeRecoveryResult;
    private boolean nativeRecoveryTargetSafe;
    AgentSurfaceSwim.Retry nativeRetryState(long now) {
        return surfaceSwim ? surfaceRetryState(now)
                : AgentSurfaceSwim.retryState(nativeRecoveryAttempts, nativeRecoveryTime, now);
    }
    void nativeRecoveryAttempt(long now, BlockPos feet, boolean targetSafe) {
        nativeRecoveryAttempts++;
        nativeRecoveryTime = now;
        nativeRecoveryFeet = feet.immutable();
        nativeRecoveryTargetSafe = targetSafe;
        if (surfaceSwim) surfaceAttempt(now, feet);
    }
    boolean hasNativeRecovery() { return nativeRecoveryResult != null; }
    void nativeRecoveryResult(String result, boolean targetSafe) {
        nativeRecoveryResult = result;
        nativeRecoveryTargetSafe = targetSafe;
    }
    final AgentSurfaceSwim.DipWindow surfaceDipWindow = new AgentSurfaceSwim.DipWindow();
    private boolean surfaceSwim;
    private boolean fluidEgress;
    private net.neoforged.neoforge.fluids.FluidType egressFluid;
    private BlockPos egressStart, egressTarget, egressContact, egressLanded;
    private long egressTick;
    private String egressFailure;
    void useFluidEgress(BlockPos start, net.neoforged.neoforge.fluids.FluidType fluid) {
        useFluidEgress(start, target, fluid, startGameTime);
    }
    void useFluidEgress(BlockPos start, BlockPos shore, net.neoforged.neoforge.fluids.FluidType fluid, long now) {
        fluidEgress = true; egressStart = start.immutable(); egressContact = egressStart;
        egressTarget = shore.immutable(); egressFluid = fluid; egressTick = now;
    }
    boolean fluidEgress() { return fluidEgress; }
    BlockPos egressStart() { return egressStart; }
    BlockPos egressTarget() { return egressTarget; }
    long egressTick() { return egressTick; }
    void egressFailure(BlockPos feet, String reason) { egressContact = feet.immutable(); egressFailure = reason; }
    void finishEgress(BlockPos feet) { egressLanded = feet.immutable(); fluidEgress = false; clearEvidence(); dropDeparture = null; dropTick = -1; }
    net.neoforged.neoforge.fluids.FluidType egressFluid() { return egressFluid; }
    private BlockPos surfaceSegmentExit;
    private BlockPos surfaceSelectedExit;
    private boolean surfaceDryContinuation;
    private String surfaceRouteFailure;
    BlockPos surfaceSegmentTarget() { return surfaceSegmentExit == null ? target : surfaceSegmentExit; }
    boolean surfaceDryContinuation() { return surfaceDryContinuation; }
    void surfaceExit(BlockPos exit) { surfaceSegmentExit = exit.immutable(); surfaceSelectedExit = exit.immutable(); }
    void surfaceContinueDry() { surfaceSegmentExit = null; surfaceDryContinuation = true; }
    void surfaceRouteFailure(String failure) { surfaceRouteFailure = failure; }
    private BlockPos surfaceTerminalFeet;
    private boolean surfaceTerminalWater;
    private boolean surfaceTerminalGround;
    private double surfaceTerminalY, surfaceTerminalEyeY;
    private int surfaceTerminalAir;
    private boolean surfaceTerminalUnderWater, surfaceTerminalBreath;
    private Boolean surfaceTerminalHeadWater, surfaceTerminalEyeWater;
    private Double surfaceTerminalEyeWaterSurfaceY;
    private int surfaceAttempts;
    private boolean surfaceDriftConfirmed;
    private long surfaceAttemptTime = -1, surfaceSampleTime = -1;
    private BlockPos surfaceAttemptFeet;
    private Path surfaceSamplePath;
    private net.minecraft.world.phys.Vec3 surfaceFlow = net.minecraft.world.phys.Vec3.ZERO;
    private long surfaceFlowTime = -1;
    net.minecraft.world.phys.Vec3 surfaceFlow(Path path, long now) {
        return path == surfaceSamplePath && now >= surfaceFlowTime && now - surfaceFlowTime <= 20
                ? surfaceFlow : net.minecraft.world.phys.Vec3.ZERO;
    }
    private double surfaceX, surfaceZ;
    private int surfaceProgress;
    AgentSurfaceSwim.Retry surfaceRetryState(long now) { return AgentSurfaceSwim.retryState(surfaceAttempts, surfaceAttemptTime, now); }
    boolean surfaceDriftConfirmed() { return surfaceDriftConfirmed; }
    void surfaceAttempt(long now, BlockPos feet) {
        surfaceAttempts++; surfaceAttemptTime = now; surfaceAttemptFeet = feet.immutable();
        surfaceSampleTime = -1; surfaceDriftConfirmed = false; surfaceFlowTime = -1;
    }
    boolean surfaceDrift(EntityMaid maid, Path current, long now, net.minecraft.world.phys.Vec3 flow) {
        if (current != surfaceSamplePath || surfaceSampleTime < 0 || now < surfaceSampleTime) {
            surfaceSamplePath = current; surfaceSampleTime = now; surfaceFlowTime = -1; surfaceX = maid.getX();
            surfaceZ = maid.getZ(); surfaceProgress = current.getNextNodeIndex(); return false;
        }
        if (flow.x * flow.x + flow.z * flow.z >= 0.000001D) { surfaceFlow = flow; surfaceFlowTime = now; }
        if (now - surfaceSampleTime < 10) return surfaceDriftConfirmed;
        int index = Math.min(current.getNextNodeIndex(), current.getNodeCount() - 1);
        if (index < 0) return false;
        var next = current.getNode(index);
        var previous = current.getNode(Math.max(0, index - 1));
        double rx = next.x - previous.x, rz = next.z - previous.z;
        double nx = maid.getX() - (next.x + 0.5D), nz = maid.getZ() - (next.z + 0.5D);
        double dx = maid.getX() - surfaceX, dz = maid.getZ() - surfaceZ;
        boolean drift = AgentSurfaceSwim.drift(flow.x, flow.z, dx,
                dz, rx, rz, nx * nx + nz * nz, current.getNextNodeIndex() - surfaceProgress);
        surfaceSampleTime = now; surfaceX = maid.getX(); surfaceZ = maid.getZ();
        surfaceProgress = current.getNextNodeIndex();
        surfaceDriftConfirmed |= drift;
        return surfaceDriftConfirmed;
    }
    private final Handoff handoff = new Handoff();
    static final class Handoff {
        private Object navigation, path, oldNavigation, oldPath;
        private long time = -1, writes, oldWrites;
        void record(Object oldNavigation, Object oldPath, long oldWrites, Object navigation, Object path, long writes, long now) {
            this.oldNavigation = oldNavigation; this.oldPath = oldPath; this.oldWrites = oldWrites;
            this.navigation = navigation; this.path = path; this.writes = writes; this.time = now;
        }
        boolean consume(Object oldNavigation, Object oldActual, long oldWrites, Object navigation, Object actual, long writes, long now) {
            boolean matches = this.oldNavigation == oldNavigation && oldPath != null && oldActual == null
                    && oldWrites == this.oldWrites + 1 && this.navigation == navigation && path != null && path == actual
                    && writes == this.writes && now >= time && now - time <= 1;
            this.navigation = null; path = null; this.oldNavigation = null; oldPath = null; time = -1;
            return matches;
        }
    }
    private boolean drySurface;
    private boolean villageReturn;
    private Path previouslyCheckedSurfacePath;
    private boolean viaWalkTarget;
    private Status status = Status.RUNNING;
    private String reason = "running";
    private long endGameTime = -1L;
    private long landingStart = -1L;
    private BlockState landingSupport;
    private WalkTarget evidenceWalkTarget;
    private Path evidencePath;
    private BlockPos evidenceFeet;
    private BlockPos evidenceNextNode;
    private boolean evidenceOnGround;
    private long evidenceTime = -1L;
    private long evidencePathTicks;
    private double evidenceStartX, evidenceStartZ;
    private int evidencePathProgress;
    private long stalledSince = -1L;
    private boolean recoveryAttempted;
    private long retryStart = -1L;
    private String recoveryJson;
    private BlockPos repairedStand;
    private String landingJson;
    private BlockPos dropDeparture;
    private long dropTick = -1;
    private double dropX, dropY, dropZ;
    private float dropHealth;
    private boolean dropAir, dropFalling;
    private int dropUnsupportedTicks;

    /** Observe only uninterrupted, owned navigation; all coordinates are actual entity samples. */
    AgentResourceMemory.Drop sampleDrop(EntityMaid maid, ServerLevel level, long now, boolean eligible) {
        if (!eligible || evidenceTime != now || now - startGameTime > TIMEOUT_TICKS) {
            dropDeparture = null;
            dropTick = -1;
            return null;
        }
        double x = maid.getX(), y = maid.getY(), z = maid.getZ();
        float health = maid.getHealth();
        boolean continuous = dropTick == now - 1
                && (x - dropX) * (x - dropX) + (z - dropZ) * (z - dropZ) <= 2.25D
                && Math.abs(y - dropY) <= 4.0D;
        if (health < dropHealth) continuous = false;
        if (!continuous) {
            dropDeparture = null;
            dropAir = false;
            dropFalling = false;
        }
        AgentResourceMemory.Drop result = null;
        BlockPos feet = maid.blockPosition();
        if (maid.onGround()) {
            boolean safe = isChunkLoaded(level, feet) && isChunkLoaded(level, feet.below())
                    && AgentScoutObservation.isUsableStand(level, feet);
            if (safe && continuous && dropDeparture != null && dropAir && dropFalling
                    && dropDeparture.getY() - feet.getY() >= 2
                    && (dropDeparture.getX() != feet.getX() || dropDeparture.getZ() != feet.getZ())
                    && isChunkLoaded(level, dropDeparture) && isChunkLoaded(level, dropDeparture.below())
                    && AgentScoutObservation.isUsableStand(level, dropDeparture)) {
                result = new AgentResourceMemory.Drop(dropDeparture, feet.immutable(), now);
            }
            if (safe) {
                dropDeparture = feet.immutable();
                dropUnsupportedTicks = 0;
            } else if (!continuous || dropAir || !retainDropDeparture(dropDeparture, feet, x, z, ++dropUnsupportedTicks)) {
                dropDeparture = null;
                dropUnsupportedTicks = 0;
            }
            dropAir = false;
            dropFalling = false;
        } else if (continuous && dropDeparture != null) {
            dropAir = true;
            if (y < dropY) dropFalling = true;
        }
        dropTick = now;
        dropX = x; dropY = y; dropZ = z; dropHealth = health;
        return result;
    }

    static boolean retainDropDeparture(BlockPos departure, BlockPos feet, double x, double z, int ticks) {
        if (departure == null || feet == null || feet.getY() != departure.getY() || ticks > 3) return false;
        double dx = x - departure.getX() - 0.5D, dz = z - departure.getZ() - 0.5D;
        return dx * dx + dz * dz <= 1.45D * 1.45D;
    }

    boolean dropInProgress(long now) {
        return dropTick == now && dropDeparture != null && dropAir && dropFalling;
    }

    static boolean recoveryEligible(boolean attempted, long pathTicks, long stalledTicks) {
        return !attempted && pathTicks > 0 && stalledTicks >= 15;
    }

    long segmentStart() { return retryStart >= 0 ? retryStart : startGameTime; }
    boolean recoveryReady(long now) {
        return evidenceTime == now && evidenceOnGround && evidenceNextNode != null
                && recoveryEligible(recoveryAttempted, evidencePathTicks, now - stalledSince);
    }
    static boolean supportEdgeProgress(long pathTicks, double startX, double startZ, double x, double z) {
        double dx = x - startX, dz = z - startZ;
        return pathTicks > 0 && dx * dx + dz * dz >= 0.15D * 0.15D;
    }
    boolean supportEdgeReady(long now, double x, double z) {
        return evidenceTime == now && evidenceOnGround && evidenceFeet != null && evidenceNextNode != null
                && supportEdgeProgress(evidencePathTicks, evidenceStartX, evidenceStartZ, x, z);
    }
    boolean recoveryAttempted() { return recoveryAttempted; }
    BlockPos evidenceFeet() { return evidenceFeet; }
    BlockPos evidenceNextNode() { return evidenceNextNode; }
    void recordRecovery(String json, BlockPos stand, boolean attempted) {
        if (recoveryAttempted) return;
        recoveryAttempted = attempted;
        recoveryJson = json;
        repairedStand = stand;
    }
    void startRetry(long now) { retryStart = now; clearEvidence(); }
    void recordRecoveryLanding(EntityMaid maid) {
        if (retryStart >= 0 && repairedStand != null && maid.onGround() && repairedStand.equals(maid.blockPosition())) {
            landingJson = "{\"feet\":" + positionJson(maid.blockPosition())
                    + ",\"on_ground\":" + maid.onGround() + "}";
        }
    }
    boolean terminalHeightDifference(long now) {
        return evidenceTime == now && evidenceFeet != null && evidenceNextNode != null
                && higherThanStep(evidenceFeet, evidenceNextNode);
    }
    static boolean previousEvidenceValid(long now, long sampled, boolean emptyMemory, Object actual, Object evidence) {
        return emptyMemory && evidence != null && (actual == null || actual == evidence)
                && sampled >= 0 && now > sampled && now - sampled == 1;
    }
    void recordPreviousHeight(long now, boolean emptyMemory, Path actual, BlockPos feet) {
        if (previousEvidenceValid(now, evidenceTime, emptyMemory, actual, evidencePath)
                && feet != null && evidenceNextNode != null && higherThanStep(feet, evidenceNextNode)) {
            recordHeightFact(feet, evidenceNextNode, true);
        } else if (!recoveryAttempted) {
            recoveryJson = null;
        }
    }
    void recordHeightFact(BlockPos feet, BlockPos next, boolean previousSample) {
        if (feet == null || next == null || !higherThanStep(feet, next)) return;
        recordRecovery("{\"feet\":" + positionJson(feet) + ",\"next_node\":" + positionJson(next)
                + ",\"category\":\"height_difference\",\"block\":null,\"result\":\"no_candidate\",\"edit_receipt\":null,\"previous_sample\":"
                + previousSample + "}", null, false);
    }
    static boolean higherThanStep(BlockPos feet, BlockPos next) {
        return (long) next.getY() - feet.getY() > 1;
    }
    String recoverySummary() {
        if (recoveryJson == null) return "null";
        return "{\"fact\":" + recoveryJson + ",\"retry_started\":" + (retryStart >= 0)
                + ",\"landing\":" + (landingJson == null ? "null" : landingJson) + "}";
    }
    static String positionJson(BlockPos p) {
        return p == null ? "null" : "{\"x\":" + p.getX() + ",\"y\":" + p.getY() + ",\"z\":" + p.getZ() + "}";
    }

    AgentNavigation(String actionId, String goalId, UUID maidUuid, ResourceKey<Level> dimension,
                    BlockPos target, long startGameTime, boolean exactStand) {
        this.actionId = actionId;
        this.goalId = goalId;
        this.maidUuid = maidUuid;
        this.dimension = dimension;
        this.target = target;
        this.startGameTime = startGameTime;
        this.exactStand = exactStand;
    }

    String actionId() {
        return actionId;
    }

    String goalId() {
        return goalId;
    }

    UUID maidUuid() {
        return maidUuid;
    }

    ResourceKey<Level> dimension() {
        return dimension;
    }

    BlockPos target() {
        return target;
    }

    boolean exactStand() {
        return exactStand;
    }

    void captureLandingSupport(BlockState support) {
        landingSupport = support;
    }

    boolean landingStarted() {
        return landingStart >= 0L;
    }

    boolean landingContextValid(long now, boolean emptyMemory, BlockPos feet,
                                boolean workActive, boolean supportUnchanged) {
        return landingStarted() && now >= landingStart && now - landingStart < LANDING_TICKS
                && now - startGameTime <= TIMEOUT_TICKS && emptyMemory && target.equals(feet)
                && workActive && supportUnchanged;
    }

    boolean waitForLanding(long now, boolean emptyMemory, BlockPos feet, boolean onGround,
                           double verticalSpeed, boolean workActive, boolean supportUnchanged) {
        if (!exactStand || !emptyMemory || !target.equals(feet) || onGround
                || verticalSpeed > 0.0D || !workActive || !supportUnchanged
                || now - startGameTime > TIMEOUT_TICKS) {
            return false;
        }
        if (landingStart < 0L) {
            landingStart = now;
        }
        return now >= landingStart && now - landingStart < LANDING_TICKS;
    }

    boolean landingSupportUnchanged(BlockState support) {
        return landingSupport != null && landingSupport.equals(support)
                && support.isSolid() && support.getFluidState().isEmpty();
    }

    static boolean requiresExactStand(boolean firstIron, String goalId,
                                      AgentProspectStair.State stair, BlockPos target) {
        return firstIron && stair != null && stair.started() && goalId != null
                && goalId.equals(stair.goalId()) && target != null
                && (target.equals(stair.entrance()) || target.equals(stair.nextStand()));
    }

    static boolean requiresExactStand(boolean firstIron, String goalId,
                                      AgentProspectStair.State stair, BlockPos feet, BlockPos target) {
        return requiresExactStand(firstIron, goalId, stair, target)
                || firstIron && stair != null && stair.started() && goalId != null
                && goalId.equals(stair.goalId()) && target != null
                && (target.equals(stair.followingStand(feet)) || target.equals(stair.previousStand(feet)));
    }

    static boolean arrived(boolean exact, BlockPos feet, boolean onGround, BlockPos target,
                           double horizontalSq, double vertical) {
        return exact ? onGround && target.equals(feet)
                : horizontalSq <= 1.5D * 1.5D && Math.abs(vertical) <= 1.5D;
    }

    long startGameTime() {
        return startGameTime;
    }

    static boolean currentGeneration(Object action, Object current, String actionGoal, String currentGoal) {
        return action != null && action == current && actionGoal != null && actionGoal.equals(currentGoal);
    }

    static boolean useWorkRoute(boolean yieldActive, boolean caveRoute, boolean registeredStand,
                                boolean followingOwner, boolean ownWork) {
        return yieldActive && (caveRoute || registeredStand || followingOwner || ownWork);
    }

    void useSurfaceSwim() { surfaceSwim = true; }
    void useRecoveredSurfaceSwim() {
        if (!surfaceSwim) {
            surfaceAttempts = nativeRecoveryAttempts;
            surfaceAttemptTime = nativeRecoveryTime;
            surfaceAttemptFeet = nativeRecoveryFeet;
            surfaceSwim = true;
        }
        surfaceDryContinuation = false;
    }
    boolean surfaceSwim() { return surfaceSwim; }
    void captureSurfaceTerminal(EntityMaid maid) {
        if (surfaceSwim && maid != null) {
            surfaceTerminalFeet = maid.blockPosition().immutable();
            surfaceTerminalWater = maid.isInWater();
            surfaceTerminalGround = maid.onGround();
            surfaceTerminalY = maid.getY();
            surfaceTerminalEyeY = maid.getEyeY();
            surfaceTerminalAir = maid.getAirSupply();
            surfaceTerminalUnderWater = maid.isUnderWater();
            surfaceTerminalBreath = maid.getSwimManager().isGoingToBreath();
            surfaceTerminalHeadWater = null;
            surfaceTerminalEyeWater = null;
            surfaceTerminalEyeWaterSurfaceY = null;
            if (maid.level() instanceof ServerLevel level) {
                BlockPos head = surfaceTerminalFeet.above();
                BlockPos eye = BlockPos.containing(maid.getX(), surfaceTerminalEyeY, maid.getZ());
                if (!level.isOutsideBuildHeight(head) && isChunkLoaded(level, head)) {
                    surfaceTerminalHeadWater = level.getFluidState(head).is(FluidTags.WATER);
                }
                if (!level.isOutsideBuildHeight(eye) && isChunkLoaded(level, eye)) {
                    var fluid = level.getFluidState(eye);
                    surfaceTerminalEyeWater = fluid.is(FluidTags.WATER);
                    if (surfaceTerminalEyeWater && !level.isOutsideBuildHeight(eye.above())
                            && isChunkLoaded(level, eye.above())) {
                        surfaceTerminalEyeWaterSurfaceY = eye.getY() + (double) fluid.getHeight(level, eye);
                    }
                }
            }
        }
    }
    void recordHandoff(PathNavigation oldNavigation, Path oldPath, long oldWrites,
                       PathNavigation navigation, Path nextPath, long writes, long now) {
        handoff.record(oldNavigation, oldPath, oldWrites, navigation, nextPath, writes, now);
    }
    boolean consumeHandoff(EntityMaid maid, ServerLevel level, PathNavigation navigation, long now) {
        AgentNativePathBinding old = nativeBinding;
        var previous = old == null ? null : AgentNativePathBinding.before(old.navigation());
        var current = AgentNativePathBinding.before(navigation);
        boolean matches = old != null && old.maid() == maid && old.level() == level && old.path() == path
                && previous != null && current != null
                && handoff.consume(old.navigation(), previous.path(), previous.writes(), navigation, current.path(), current.writes(), now);
        if (matches) {
            path = current.path();
            nativeBinding = new AgentNativePathBinding(maid, level, navigation, path, current.writes());
        }
        return matches;
    }
    static boolean landed(boolean onGround, boolean inWater, BlockPos feet, BlockPos target, boolean usable) {
        return onGround && !inWater && target.equals(feet) && usable;
    }

    void requireDrySurfacePath(boolean villageReturn) {
        drySurface = true;
        this.villageReturn = villageReturn;
    }

    boolean villageReturn() { return villageReturn; }

    boolean unsafeSurfacePath(ServerLevel level, EntityMaid maid, Path candidate) {
        if (!drySurface || candidate == null || candidate.isDone()) return false;
        if (villageReturn) return AgentScoutRoutes.villageReturnLimit(level, maid, candidate) < candidate.getNodeCount();
        if (!AgentScoutObservation.isUsableStand(level, candidate.getNextNode().asBlockPos())) return true;
        if (previouslyCheckedSurfacePath != candidate) {
            if (!AgentScoutRoutes.safeSurfacePath(level, candidate)) return true;
            previouslyCheckedSurfacePath = candidate;
        }
        return false;
    }

    Path path() {
        return path;
    }

    boolean running() {
        return status == Status.RUNNING;
    }

    /** 已结束/运行中的真实导航状态；供上层组合动作读取，不改变路径所有权。 */
    Status status() {
        return status;
    }

    String reason() {
        return reason;
    }

    /** 当前导航路径是否仍是本动作设置的那一条；调用方据此只停止自己的路。 */
    boolean owns(PathNavigation navigation) {
        return path != null && navigation.getPath() == path;
    }

    void attachPath(Path path) {
        nativeBinding = null;
        this.path = path;
        this.viaWalkTarget = false;
    }

    /**
     * 本动作改由原生 {@code WALK_TARGET} 驱动：路径由 MoveToTargetSink 自建和重算，
     * 因此不持有路径引用；完成/替换判断只认目标位置本身。
     */
    void useWalkTarget() {
        nativeBinding = null;
        this.viaWalkTarget = true;
        this.path = null;
    }

    boolean usesWalkTarget() {
        return viaWalkTarget;
    }

    void captureEvidenceWalkTarget(WalkTarget target) {
        evidenceWalkTarget = target;
    }

    boolean ownsWalkTarget(EntityMaid maid) {
        return viaWalkTarget && evidenceWalkTarget != null
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null) == evidenceWalkTarget;
    }

    /** Stop only the direct path or the native walk target installed by this action. */
    boolean stopAtInteractionRange(EntityMaid maid) {
        PathNavigation navigation = maid.getNavigation();
        var current = AgentNativePathBinding.before(navigation);
        if (nativeBinding != null && current != null && nativeBinding.maid() == maid
                && nativeBinding.level() == maid.level() && nativeBinding.navigation() == navigation
                && nativeBinding.path() == path && current.path() == path
                && current.writes() == nativeBinding.writes()
                && maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).isEmpty()
                && maid.getBrain().getMemory(MemoryModuleType.PATH).isEmpty()) {
            navigation.stop();
            return true;
        }
        var brain = maid.getBrain();
        if (!viaWalkTarget || evidenceWalkTarget == null
                || brain.getMemory(MemoryModuleType.WALK_TARGET).orElse(null) != evidenceWalkTarget) {
            return false;
        }
        Path actual = navigation.getPath();
        if (actual != null && !navigation.isDone()
                && (!target.equals(actual.getTarget())
                || brain.getMemory(MemoryModuleType.PATH).orElse(null) != actual)) {
            return false;
        }
        brain.eraseMemory(MemoryModuleType.WALK_TARGET);
        if (actual != null && !navigation.isDone()) navigation.stop();
        return true;
    }

    void clearEvidence() {
        evidencePath = null;
        evidenceFeet = null;
        evidenceNextNode = null;
        evidenceTime = -1L;
        evidencePathTicks = 0L;
        stalledSince = -1L;
    }

    /** 只记录当前动作确实拥有的路径；不影响原生导航或它的归属判定。 */
    void sampleEvidence(EntityMaid maid, long now) {
        PathNavigation navigation = maid.getNavigation();
        Path actual = navigation.getPath();
        WalkTarget current = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET).orElse(null);
        Path brainPath = maid.getBrain().getMemory(MemoryModuleType.PATH).orElse(null);
        if (actual == null || !target.equals(actual.getTarget())
                || (viaWalkTarget ? evidenceWalkTarget == null || current != evidenceWalkTarget
                : !owns(navigation)) || (brainPath != null && brainPath != actual)) {
            clearEvidence();
            return;
        }
        boolean retainTerminalNode = actual.isDone() && evidencePath == actual
                && evidenceTime >= 0 && now >= evidenceTime && now - evidenceTime <= 1;
        BlockPos terminalNode = retainTerminalNode ? evidenceNextNode : null;
        if (evidencePath != actual || evidenceTime < 0 || now < evidenceTime || now - evidenceTime > 1) {
            evidenceStartX = maid.getX();
            evidenceStartZ = maid.getZ();
            evidencePathTicks = 0L;
            evidenceNextNode = null;
            stalledSince = -1L;
        } else if (evidenceTime >= 0L) {
            evidencePathTicks += now - evidenceTime;
        }
        BlockPos feetNow = maid.blockPosition();
        BlockPos nextNow = actual.isDone() ? terminalNode : actual.getNextNode().asBlockPos();
        if (stalledSince < 0 || !feetNow.equals(evidenceFeet) || !java.util.Objects.equals(nextNow, evidenceNextNode)) {
            stalledSince = now;
        }
        evidencePath = actual;
        evidenceTime = now;
        evidenceFeet = maid.blockPosition().immutable();
        evidenceOnGround = maid.onGround();
        evidencePathProgress = actual.getNextNodeIndex();
        evidenceNextNode = nextNow == null ? null : nextNow.immutable();
    }

    /** 记忆中的行走目标是否仍指向本动作的目标方块。 */
    static boolean matchesWorkTarget(EntityMaid maid, BlockPos target) {
        if (maid == null || target == null) {
            return false;
        }
        Optional<WalkTarget> memory = maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET);
        return memory.isPresent() && sameTarget(memory.get(), target);
    }

    /** {@link WalkTarget} 的当前方块位置是否等于给定目标；实体追踪目标会随实体移动。 */
    static boolean sameTarget(WalkTarget walkTarget, BlockPos target) {
        return walkTarget != null && target != null
                && walkTarget.getTarget().currentBlockPosition().equals(target);
    }

    /** 该行走目标是否只是普通的“跟随主人”：只有这种原生命令允许被授权目标暂时让路。 */
    static boolean tracksOwner(EntityMaid maid, WalkTarget walkTarget) {
        return maid != null && walkTarget != null
                && walkTarget.getTarget() instanceof EntityTracker tracker
                && tracker.getEntity() == maid.getOwner();
    }

    /** 当前记忆是否仍是原生跟随主人的命令（用于判断能否停止该跟随路径）。 */
    static boolean isFollowingOwner(EntityMaid maid) {
        if (maid == null) {
            return false;
        }
        return maid.getBrain().getMemory(MemoryModuleType.WALK_TARGET)
                .map(target -> tracksOwner(maid, target))
                .orElse(false);
    }

    /** 目标追踪者实际指向的实体，用于恢复只属于当前主人的跟随目标。 */
    static Entity trackedEntity(WalkTarget walkTarget) {
        return walkTarget != null && walkTarget.getTarget() instanceof EntityTracker tracker
                ? tracker.getEntity() : null;
    }

    void finish(Status status, String reason, long endGameTime) {
        nativeBinding = null;
        this.status = status;
        this.reason = reason == null ? "" : reason;
        this.endGameTime = endGameTime;
    }

    /** 已结束动作的不可变终态回执；未结束时按开始刻收口，避免暴露负的结束时间。 */
    AgentActionOutcome outcome() {
        long end = endGameTime >= 0L ? endGameTime : startGameTime;
        return new AgentActionOutcome(goalId, actionId, status.name().toLowerCase(Locale.ROOT), reason,
                target.getX(), target.getY(), target.getZ(), dimension.location().toString(),
                startGameTime, end, Math.max(0L, end - startGameTime));
    }

    /** 已加载区块检查；只读 {@code getChunkNow}，绝不触发加载。 */
    static boolean isChunkLoaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** 原版寻路结果；失败时带回实际原因。 */
    record PathResult(Path path, String failureReason) {
        boolean ok() {
            return path != null;
        }
    }

    /**
     * 用女仆原版导航生成路径，并要求目标、女仆当前所在列和路径的每个节点都已加载。
     * 不添加票据、不加载区块，也不接受 {@link Path#canReach()} 为假的路线。
     */
    static PathResult createPath(EntityMaid maid, ServerLevel level, BlockPos target, boolean exactStand) {
        Path path = maid.getNavigation().createPath(target, exactStand ? 0 : 1);
        if (path == null) {
            return new PathResult(null, "no_path");
        }
        if (!path.canReach()) {
            return new PathResult(null, "path_unreachable");
        }
        for (int i = 0; i < path.getNodeCount(); i++) {
            Node node = path.getNode(i);
            if (node == null || !isChunkLoaded(level, node.asBlockPos())) {
                return new PathResult(null, "path_chunk_unloaded");
            }
        }
        return new PathResult(path, null);
    }

    /** 观察使用的有界动作 JSON；running 带剩余刻数，terminal 保留结束原因。 */
    String toJson(long now) {
        long end = endGameTime >= 0L ? endGameTime : now;
        long elapsed = Math.max(0L, end - startGameTime);
        StringBuilder json = new StringBuilder(256);
        json.append("{\"action_id\":\"").append(AgentGoalJson.escape(actionId))
                .append("\",\"goal_id\":\"").append(AgentGoalJson.escape(goalId))
                .append("\",\"status\":\"").append(status.name().toLowerCase(Locale.ROOT))
                .append("\",\"reason\":\"").append(AgentGoalJson.escape(reason))
                .append("\",\"target\":{\"x\":").append(target.getX())
                .append(",\"y\":").append(target.getY())
                .append(",\"z\":").append(target.getZ()).append('}')
                .append(",\"dimension\":\"").append(AgentGoalJson.escape(dimension.location().toString()))
                .append("\",\"elapsed_ticks\":").append(elapsed)
                .append(",\"timeout_ticks\":").append(TIMEOUT_TICKS);
        if (status == Status.RUNNING) {
            json.append(",\"remaining_ticks\":").append(Math.max(0L, TIMEOUT_TICKS - Math.max(0L, now - segmentStart())));
        }
        if (status == Status.BLOCKED && ("timeout".equals(reason) || "path_ended_before_target".equals(reason))
                && evidenceFeet != null && evidenceTime == endGameTime) {
            json.append(",\"start_game_time\":").append(startGameTime)
                    .append(",\"evidence_game_time\":").append(evidenceTime)
                    .append(",\"path_valid_ticks\":").append(evidencePathTicks)
                    .append(",\"path_progress\":").append(evidencePathProgress)
                    .append(",\"current_feet\":{\"x\":").append(evidenceFeet.getX())
                    .append(",\"y\":").append(evidenceFeet.getY())
                    .append(",\"z\":").append(evidenceFeet.getZ()).append('}')
                    .append(",\"on_ground\":").append(evidenceOnGround);
            if (evidenceNextNode != null) {
                json.append(",\"next_node\":{\"x\":").append(evidenceNextNode.getX())
                        .append(",\"y\":").append(evidenceNextNode.getY())
                        .append(",\"z\":").append(evidenceNextNode.getZ()).append('}')
                        .append(",\"vertical_delta\":").append(evidenceNextNode.getY() - evidenceFeet.getY());
            }
        }
        if (fallStart >= 0) {
            json.append(",\"fall_observation\":{\"start_tick\":").append(fallStart)
                    .append(",\"x\":").append(fallPosition.x).append(",\"y\":").append(fallPosition.y)
                    .append(",\"z\":").append(fallPosition.z).append(",\"writes\":").append(fallWrites)
                    .append(",\"descent_tick\":").append(fallDescent)
                    .append(",\"contact_tick\":").append(fallContact).append('}');
        }
        if (egressContact != null) json.append(",\"fluid_egress\":{\"contact\":").append(positionJson(egressContact))
                .append(",\"shore\":").append(positionJson(egressTarget)).append(",\"landed\":").append(positionJson(egressLanded))
                .append(",\"failure\":").append(egressFailure == null ? "null" : "\"" + AgentGoalJson.escape(egressFailure) + "\"").append('}');
        if (nativePathChange != null) json.append(",\"native_path_change\":").append(nativePathChange);
        json.append(",\"recovery\":").append(recoverySummary());
        if (nativeRecoveryResult != null) {
            json.append(",\"native_recovery\":{\"attempts\":").append(nativeRecoveryAttempts)
                    .append(",\"from\":").append(positionJson(nativeRecoveryFeet))
                    .append(",\"result\":\"").append(AgentGoalJson.escape(nativeRecoveryResult))
                    .append("\",\"target_safe\":").append(nativeRecoveryTargetSafe).append('}');
        }
        if (surfaceSwim) {
            json.append(",\"surface_replans\":").append(surfaceAttempts)
                    .append(",\"surface_replan_from\":").append(positionJson(surfaceAttemptFeet))
                    .append(",\"surface_selected_exit\":").append(positionJson(surfaceSelectedExit))
                    .append(",\"surface_route_failure\":").append(surfaceRouteFailure == null ? "null" : "\"" + AgentGoalJson.escape(surfaceRouteFailure) + "\"");
        }
        if (surfaceSwim && surfaceTerminalFeet != null) {
            json.append(",\"surface_terminal\":{\"feet\":").append(positionJson(surfaceTerminalFeet))
                    .append(",\"in_water\":").append(surfaceTerminalWater)
                    .append(",\"on_ground\":").append(surfaceTerminalGround)
                    .append(",\"body_y\":").append(surfaceTerminalY)
                    .append(",\"eye_y\":").append(surfaceTerminalEyeY)
                    .append(",\"air\":").append(surfaceTerminalAir)
                    .append(",\"under_water\":").append(surfaceTerminalUnderWater)
                    .append(",\"going_to_breath\":").append(surfaceTerminalBreath)
                    .append(",\"head_water\":").append(surfaceTerminalHeadWater)
                    .append(",\"eye_water\":").append(surfaceTerminalEyeWater)
                    .append(",\"eye_water_surface_y\":").append(surfaceTerminalEyeWaterSurfaceY).append('}');
        }
        return json.append('}').toString();
    }
}
