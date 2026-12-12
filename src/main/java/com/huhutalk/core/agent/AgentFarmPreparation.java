package com.huhutalk.core.agent;

import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.eventbus.api.Event.Result;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** A four-cell preparation site with a separate standing position and, if needed, a one-block well. */
final class AgentFarmPreparation {
    static final String BUCKET = "minecraft:bucket";
    static final String WATER_BUCKET = "minecraft:water_bucket";
    static final String WOODEN_HOE = "minecraft:wooden_hoe";

    record Site(BlockPos stand, List<BlockPos> soils, BlockPos well) {
        CompoundTag save() {
            var tag = new CompoundTag();
            tag.putLong("stand", stand.asLong());
            tag.putLongArray("soils", soils.stream().mapToLong(BlockPos::asLong).toArray());
            if (well != null) tag.putLong("well", well.asLong());
            return tag;
        }

        static Site load(CompoundTag tag) {
            var soils = tag.getLongArray("soils");
            if (!tag.contains("stand", Tag.TAG_LONG) || soils.length != 4) return null;
            return new Site(BlockPos.of(tag.getLong("stand")),
                    java.util.Arrays.stream(soils).mapToObj(BlockPos::of).toList(),
                    tag.contains("well", Tag.TAG_LONG) ? BlockPos.of(tag.getLong("well")) : null);
        }

        BlockPos obstruction(AgentGoalService.BackgroundContext ctx) {
            return soils.stream().map(BlockPos::above)
                    .filter(pos -> !ctx.level().isEmptyBlock(pos)).findFirst().orElse(null);
        }

        long coveredCells(AgentGoalService.BackgroundContext ctx) {
            return soils.stream().filter(soil -> !ctx.level().isEmptyBlock(soil.above())).count();
        }
    }

    record WaterSource(BlockPos water, BlockPos stand) {}

    private AgentFarmPreparation() {}

    static Site select(AgentGoalService.BackgroundContext ctx, boolean bank, Set<BlockPos> reserved,
                       java.util.function.Predicate<BlockPos> available) {
        var feet = ctx.maid().blockPosition();
        var sites = new ArrayList<Site>();
        for (var pos : BlockPos.betweenClosed(feet.offset(-6, -2, -6), feet.offset(6, 2, 6))) {
            if (reserved.contains(pos.below()) || !available.test(pos)
                    || !AgentGroupMining.rendezvousStand(ctx.maid(), pos)) continue;
            var stand = pos.immutable();
            Site best = null;
            for (var direction : Direction.Plane.HORIZONTAL) {
                var across = direction.getClockWise();
                var first = stand.relative(direction).below();
                var cells = List.of(first, first.relative(direction), first.relative(across),
                        first.relative(direction).relative(across));
                var site = new Site(stand, cells, bank ? null : stand.relative(across.getOpposite()).below());
                if (valid(ctx, site, reserved) && (best == null || site.coveredCells(ctx) < best.coveredCells(ctx))) best = site;
            }
            if (best != null) sites.add(best);
        }
        sites.sort(Comparator.comparingLong((Site site) -> site.coveredCells(ctx))
                .thenComparingDouble(site -> feet.distSqr(site.stand())));
        int paths = 0;
        for (var site : sites) {
            if (site.stand().equals(feet) || AgentGroupMining.rendezvousPath(ctx.maid(), site.stand()) != null) return site;
            if (++paths >= 16) return null;
        }
        return null;
    }

    static boolean valid(AgentGoalService.BackgroundContext ctx, Site site, Set<BlockPos> reserved) {
        if (!AgentGroupMining.rendezvousStand(ctx.maid(), site.stand())
                || reserved.contains(site.stand().below()) || !allowed(ctx, site.stand().below())) return false;
        int raised = 0;
        for (var soil : site.soils()) {
            if (reserved.contains(soil) || !allowed(ctx, soil) || !allowed(ctx, soil.above())
                    || !allowed(ctx, soil.above(2)) || !naturalSoil(ctx.level().getBlockState(soil))
                    || !ctx.level().canSeeSky(soil.above(2)) || !AgentCropAction.hasRandomTicks(ctx.level(), soil)
                    || site.well() == null && !AgentCropAction.hasNearbyWater(ctx.level(), soil)) return false;
            var cover = ctx.level().getBlockState(soil.above());
            if (naturalSoil(cover)) {
                if (++raised > 2 || !ctx.level().isEmptyBlock(soil.above(2))) return false;
                for (var side : Direction.Plane.HORIZONTAL) {
                    var neighbor = soil.above().relative(side);
                    if (!allowed(ctx, neighbor)) return false;
                    var state = ctx.level().getBlockState(neighbor);
                    if (!state.isAir() && !state.is(Blocks.GRASS) && !naturalSoil(state)) return false;
                }
            } else if (cover.is(Blocks.TALL_GRASS)) {
                if (cover.getValue(net.minecraft.world.level.block.DoublePlantBlock.HALF)
                        != net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER
                        || !ctx.level().getBlockState(soil.above(2)).is(Blocks.TALL_GRASS)) return false;
            } else if (!cover.isAir() && !cover.is(Blocks.GRASS)) {
                return false;
            }
        }
        if (site.well() == null) return true;
        var well = site.well();
        return !reserved.contains(well) && allowed(ctx, well) && allowed(ctx, well.above())
                && ctx.level().isEmptyBlock(well.above())
                && (naturalSoil(ctx.level().getBlockState(well)) || ctx.level().isEmptyBlock(well) || source(ctx, well))
                && wellRim(ctx, well);
    }

    private static boolean naturalSoil(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK);
    }

    private static boolean wellRim(AgentGoalService.BackgroundContext ctx, BlockPos well) {
        if (!allowed(ctx, well.below()) || !naturalSoil(ctx.level().getBlockState(well.below()))) return false;
        for (var side : Direction.Plane.HORIZONTAL) {
            var rim = well.relative(side);
            if (!allowed(ctx, rim) || !naturalSoil(ctx.level().getBlockState(rim))) return false;
        }
        return true;
    }

    private static boolean allowed(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        var level = ctx.level();
        return ctx.owner().mayBuild() && level.isInWorldBounds(pos) && level.getWorldBorder().isWithinBounds(pos)
                && AgentNavigation.isChunkLoaded(level, pos) && ctx.maid().isWithinRestriction(pos)
                && level.mayInteract(ctx.owner(), pos) && level.getBlockEntity(pos) == null
                && !AgentNavigationRecovery.routeSupportProtected(ctx.goal(), level.dimension(), pos);
    }

    static boolean source(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        return allowed(ctx, pos) && ctx.level().getBlockState(pos).is(Blocks.WATER)
                && ctx.level().getFluidState(pos).isSource();
    }

    static List<WaterSource> sources(AgentGoalService.BackgroundContext ctx, Set<BlockPos> reserved) {
        var feet = ctx.maid().blockPosition();
        var sources = new ArrayList<WaterSource>();
        for (var water : BlockPos.betweenClosed(feet.offset(-8, -4, -8), feet.offset(8, 2, 8))) {
            addWaterStands(ctx, reserved, sources, water);
        }
        // Observe loaded surface water at its actual elevation, including shores below a hill.
        int radius = 3 * (int) AgentNavigation.MAX_TARGET_DISTANCE;
        var level = ctx.level();
        for (var column : BlockPos.betweenClosed(feet.offset(-radius, 0, -radius), feet.offset(radius, 0, radius))) {
            var chunk = level.getChunkSource().getChunkNow(column.getX() >> 4, column.getZ() >> 4);
            if (chunk == null) continue;
            var surface = column.atY(chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    column.getX() & 15, column.getZ() & 15));
            if (level.getBlockState(surface).is(Blocks.WATER)) addWaterStands(ctx, reserved, sources, surface);
        }
        return sources.stream().distinct().sorted(Comparator.comparingDouble(candidate -> feet.distSqr(candidate.stand())))
                .limit(24).toList();
    }

    private static void addWaterStands(AgentGoalService.BackgroundContext ctx, Set<BlockPos> reserved,
                                       List<WaterSource> sources, BlockPos water) {
        if (!collectible(ctx, water, reserved)) return;
        if (waterHit(ctx, ctx.maid().getEyePosition(), water)) {
            sources.add(new WaterSource(water.immutable(), ctx.maid().blockPosition()));
        }
        for (var side : Direction.Plane.HORIZONTAL) {
            for (int step = 0; step <= 1; step++) {
                var stand = water.relative(side).above(step);
                if (AgentGroupMining.rendezvousStand(ctx.maid(), stand)
                        && waterHit(ctx, Vec3.atBottomCenterOf(stand).add(0, ctx.maid().getEyeHeight(), 0), water)) {
                    sources.add(new WaterSource(water.immutable(), stand));
                    break;
                }
            }
        }
    }

    static boolean collectible(AgentGoalService.BackgroundContext ctx, BlockPos water, Set<BlockPos> reserved) {
        return source(ctx, water) && reserved.stream().noneMatch(soil -> irrigates(water, soil));
    }

    private static boolean waterHit(AgentGoalService.BackgroundContext ctx, Vec3 eye, BlockPos water) {
        var point = water.getCenter().add(0, .2, 0);
        if (eye.distanceToSqr(point) > 16) return false;
        var hit = ctx.level().clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, ctx.maid()));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(water);
    }

    static AgentResourceAction.Outcome clear(AgentGoalService.BackgroundContext ctx, Site site,
                                             Set<BlockPos> reserved, BlockPos target) {
        var level = ctx.level();
        var maid = ctx.maid();
        if (!ready(ctx) || !valid(ctx, site, reserved) || !maid.blockPosition().equals(site.stand())
                || !(target.equals(site.well()) || target.equals(site.obstruction(ctx)))
                || AgentToolUse.hit(level, maid, target, null) == null
                || !level.getEntities(maid, new AABB(target).expandTowards(0, 1, 0),
                        entity -> entity.isAlive() && entity.isPickable() && !entity.isSpectator()).isEmpty()) {
            return AgentResourceAction.Outcome.fail("farm_clearance_denied", ctx.goal().id());
        }
        var state = level.getBlockState(target);
        if (state.is(Blocks.GRASS) || state.is(Blocks.TALL_GRASS)) {
            return AgentResourceAction.breakRegisteredBlock(level, maid, ctx.goal(), target, state);
        }
        if (!naturalSoil(state)) return AgentResourceAction.Outcome.fail("farm_clearance_changed", ctx.goal().id());
        return AgentResourceAction.breakAndCollect(level, maid, ctx.goal(), target, state, ItemStack.EMPTY,
                "broken", null, "farm preparation using native dirt drops").outcome();
    }

    static AgentResourceAction.Outcome bucket(AgentGoalService.BackgroundContext ctx, BlockPos target,
                                              Site site, Set<BlockPos> reserved) {
        var level = ctx.level();
        var maid = ctx.maid();
        var goal = ctx.goal();
        boolean filling = site == null;
        var hand = InteractionHand.MAIN_HAND;
        var input = maid.getMainHandItem();
        var output = filling ? Items.WATER_BUCKET : Items.BUCKET;
        if (!ready(ctx) || input.getCount() != 1 || !input.is(filling ? Items.BUCKET : Items.WATER_BUCKET)
                || !bucketSite(ctx, target, site, reserved)) {
            return AgentResourceAction.Outcome.fail("farm_bucket_precondition", goal.id());
        }
        var clicked = filling ? target : target.below();
        var mode = filling ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE;
        var proxy = AgentToolUse.proxy(level, maid);
        var snapshot = input.copy();
        var proxyStack = input.copy();
        proxy.setItemInHand(hand, proxyStack);
        try {
            proxy.lookAt(EntityAnchorArgument.Anchor.EYES, clicked.getCenter().add(0, filling ? .2 : .49, 0));
            var hit = BucketRay.trace(level, proxy, mode);
            if (!bucketHit(ctx, hit, clicked, filling)
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, clicked)
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, target)
                    || !proxy.mayUseItemAt(clicked.relative(hit.getDirection()), hit.getDirection(), proxyStack)
                    || !maid.canDestroyBlock(target)) {
                return AgentResourceAction.Outcome.fail("farm_bucket_permission_denied", goal.id());
            }
            var event = ForgeHooks.onRightClickBlock(proxy, hand, clicked, hit);
            if (event.isCanceled() || event.getUseItem() == Result.DENY
                    || ForgeHooks.onItemRightClick(proxy, hand) != null) {
                return AgentResourceAction.Outcome.fail("farm_bucket_interaction_denied", goal.id());
            }
            var rechecked = BucketRay.trace(level, proxy, mode);
            if (!ready(ctx) || !bucketSite(ctx, target, site, reserved) || !bucketHit(ctx, rechecked, clicked, filling)
                    || rechecked.getDirection() != hit.getDirection() || proxy.getItemInHand(hand) != proxyStack
                    || maid.getMainHandItem() != input || !ItemStack.matches(input, snapshot)
                    || !ItemStack.matches(proxyStack, snapshot)
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, clicked)
                    || !AgentToolUse.proxyPermitted(level, proxy, goal, target)) {
                return AgentResourceAction.Outcome.fail("farm_bucket_precondition_changed", goal.id());
            }
            var result = proxyStack.use(level, proxy, hand);
            var actual = result.getObject();
            if (!result.getResult().consumesAction() || !actual.is(output) || actual.getCount() != 1) {
                return AgentResourceAction.Outcome.fail("farm_bucket_native_result", goal.id());
            }
            maid.setItemInHand(hand, actual.copy());
            if (source(ctx, target) == filling || !ItemStack.matches(maid.getMainHandItem(), actual)) {
                return AgentResourceAction.Outcome.fail("farm_bucket_result_unconfirmed", goal.id());
            }
            maid.swing(hand);
            return AgentResourceAction.Outcome.success("{\"ok\":true,\"water\":\"" + target.toShortString()
                    + "\",\"operation\":\"" + (filling ? "fill" : "empty") + "\",\"buckets_exchanged\":1}");
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
        }
    }

    private static boolean bucketSite(AgentGoalService.BackgroundContext ctx, BlockPos target, Site site,
                                      Set<BlockPos> reserved) {
        if (site == null) return source(ctx, target)
                && reserved.stream().noneMatch(soil -> irrigates(target, soil));
        return target.equals(site.well()) && ctx.maid().blockPosition().equals(site.stand())
                && !ctx.level().dimensionType().ultraWarm() && valid(ctx, site, reserved) && ctx.level().isEmptyBlock(target);
    }

    private static boolean irrigates(BlockPos water, BlockPos soil) {
        return water.getY() >= soil.getY() && water.getY() <= soil.getY() + 1
                && Math.abs(water.getX() - soil.getX()) <= 4 && Math.abs(water.getZ() - soil.getZ()) <= 4;
    }

    private static boolean bucketHit(AgentGoalService.BackgroundContext ctx, BlockHitResult hit,
                                     BlockPos clicked, boolean filling) {
        var eye = ctx.maid().getEyePosition();
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(clicked)
                && (filling || hit.getDirection() == Direction.UP)
                && eye.distanceToSqr(hit.getLocation()) <= AgentResourceAction.MAX_REACH * AgentResourceAction.MAX_REACH
                && AgentToolUse.blockingEntity(ctx.level(), ctx.maid(), eye, hit.getLocation()) == null;
    }

    private static boolean ready(AgentGoalService.BackgroundContext ctx) {
        return AgentGoalService.isTeamGoal(ctx.goal()) && AgentToolUse.bound(ctx.level(), ctx.maid(), ctx.goal())
                && ctx.maid().onGround() && ctx.maid().getAirSupply() > 100
                && AgentWorkWalk.highPriorityAllowsYield(ctx.maid())
                && AgentScoutObservation.MaidFooting.isGroundedStand(ctx.level(), ctx.maid());
    }

    private static final class BucketRay extends Item {
        private BucketRay(Properties properties) {
            super(properties);
        }

        static net.minecraft.world.phys.BlockHitResult trace(
                net.minecraft.world.level.Level level, net.minecraft.world.entity.player.Player player,
                ClipContext.Fluid fluid) {
            return getPlayerPOVHitResult(level, player, fluid);
        }
    }

}
