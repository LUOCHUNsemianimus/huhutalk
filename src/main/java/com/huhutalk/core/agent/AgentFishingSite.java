package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.item.EntityChair;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;

/** A loaded casting position with a dry approach and a dry dismount. */
record AgentFishingSite(BlockPos shore, BlockPos cast, BlockPos launch, Entity seat) {
    private static final int FIND_RADIUS = 9;

    static AgentFishingSite find(BackgroundContext ctx, java.util.Set<BlockPos> rejected) {
        var feet = ctx.maid().blockPosition();
        var level = ctx.level();
        var nearby = level.getEntities(ctx.maid(), new AABB(feet).inflate(FIND_RADIUS, 3, FIND_RADIUS),
                entity -> entity instanceof Boat || entity instanceof EntityChair chair && ownedChair(ctx, chair));
        for (var entity : nearby.stream().filter(AgentFishingSite::vacant)
                .sorted(Comparator.comparingInt((Entity e) -> e instanceof EntityChair ? 0 : 1)
                        .thenComparingDouble(ctx.maid()::distanceToSqr)).toList()) {
            var position = entity.blockPosition();
            if (!permitted(ctx, position)) continue;
            for (var land : BlockPos.withinManhattan(position, 2, 1, 2)) {
                if (rejected.contains(land) || !safeShore(ctx, land)
                        || land.getCenter().distanceToSqr(entity.position()) > 4
                        || !landingAt(ctx, entity, land)) continue;
                var fishing = findCast(ctx, position, land);
                if (fishing != null) return new AgentFishingSite(land.immutable(), fishing, null, entity);
            }
        }
        for (var land : BlockPos.withinManhattan(feet, FIND_RADIUS, 2, FIND_RADIUS)) {
            if (land.distSqr(feet) > FIND_RADIUS * FIND_RADIUS || rejected.contains(land) || !safeShore(ctx, land)) continue;
            for (var direction : Direction.Plane.HORIZONTAL) {
                var water = land.relative(direction).below();
                if (!sourceWater(ctx, water) || !permitted(ctx, water.above())
                        || !level.getBlockState(water.above()).isAir()) continue;
                var fishing = findCast(ctx, water, land);
                if (fishing == null) continue;
                var site = new AgentFishingSite(land.immutable(), fishing, water.immutable(), null);
                var boat = site.newBoat(ctx);
                if (level.noCollision(boat) && landingAt(ctx, boat, land)) return site;
            }
        }
        return null;
    }

    private static BlockPos findCast(BackgroundContext ctx, BlockPos center, BlockPos shore) {
        var eye = Vec3.atBottomCenterOf(shore).add(0, ctx.maid().getEyeHeight(), 0);
        return findCast(ctx, center, eye, pos -> true);
    }

    static BlockPos findCast(BackgroundContext ctx, BlockPos center, Vec3 eye,
                             java.util.function.Predicate<BlockPos> canCastAt) {
        for (var pos : BlockPos.withinManhattan(center, 6, 2, 6)) {
            if (pos.distSqr(center) <= 36 && canCastAt.test(pos) && clearCast(ctx, eye, pos)) return pos.immutable();
        }
        return null;
    }

    static boolean clearCast(BackgroundContext ctx, Vec3 eye, BlockPos pos) {
        return openWater(ctx, pos) && ctx.level().clip(new ClipContext(eye, Vec3.atCenterOf(pos.above()),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, ctx.maid())).getType() == HitResult.Type.MISS;
    }

    static boolean openWater(BackgroundContext ctx, BlockPos water) {
        if (!sourceWater(ctx, water) || !permitted(ctx, water.above())) return false;
        var surface = ctx.level().getBlockState(water.above());
        if (!surface.isAir() && !surface.is(Blocks.LILY_PAD)) return false;
        for (var pos : BlockPos.betweenClosed(water.offset(-2, -1, -2), water.offset(2, 2, 2))) {
            if (!permitted(ctx, pos)) return false;
            var block = ctx.level().getBlockState(pos);
            if (pos.getY() <= water.getY()) {
                if (!block.getFluidState().is(FluidTags.WATER) || !block.getFluidState().isSource()
                        || !block.getCollisionShape(ctx.level(), pos).isEmpty()) return false;
            } else if (!block.isAir() && !block.is(Blocks.LILY_PAD)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sourceWater(BackgroundContext ctx, BlockPos pos) {
        return permitted(ctx, pos) && ctx.level().getFluidState(pos).is(FluidTags.WATER)
                && ctx.level().getFluidState(pos).isSource()
                && ctx.level().getBlockState(pos).getCollisionShape(ctx.level(), pos).isEmpty();
    }

    static boolean permitted(BackgroundContext ctx, BlockPos pos) {
        return ctx.level().hasChunkAt(pos) && AgentRanch.permitted(ctx.level(), ctx.owner(), ctx.maid(), pos);
    }

    static boolean safeShore(BackgroundContext ctx, BlockPos pos) {
        return permitted(ctx, pos) && AgentScoutObservation.isUsableStand(ctx.level(), pos)
                && !ctx.level().getBlockState(pos).is(Blocks.SWEET_BERRY_BUSH)
                && ctx.level().getEntitiesOfClass(LivingEntity.class, new AABB(pos),
                        entity -> entity != ctx.maid() && entity.isAlive()).isEmpty();
    }

    private static boolean ownedChair(BackgroundContext ctx, EntityChair chair) {
        return chair.getOwnerUUID().filter(ctx.owner().getUUID()::equals).isPresent();
    }

    static boolean vacant(Entity entity) {
        return entity.isAlive() && !entity.isPassenger() && !entity.isVehicle();
    }

    static boolean landingAt(BackgroundContext ctx, Entity vehicle, BlockPos shore) {
        return landingProblem(ctx, vehicle, shore) == null;
    }

    static String landingProblem(BackgroundContext ctx, Entity vehicle, BlockPos shore) {
        var maid = ctx.maid();
        if (vehicle instanceof EntityChair chair) {
            // TLM inherits the vanilla dismount directly above the chair's bounding box.
            var landing = chair.getDismountLocationForPassenger(maid);
            var feet = BlockPos.containing(landing);
            if (!ownedChair(ctx, chair)) return "fishing_chair_owner_changed";
            if (!permitted(ctx, feet)) return "fishing_landing_permission_lost";
            if (ctx.level().getBlockState(feet).is(Blocks.SWEET_BERRY_BUSH)
                    || landing.distanceToSqr(Vec3.atCenterOf(shore)) > 4) return "fishing_landing_changed";
            double ground = AgentScoutObservation.standHeight(ctx.level(), feet);
            if (!Double.isFinite(ground) || landing.y < ground || landing.y - ground > 0.5) {
                return "fishing_landing_ground_unsafe";
            }
            var body = maid.getDimensions(Pose.STANDING).makeBoundingBox(landing.x, ground, landing.z);
            var exit = body.expandTowards(0, landing.y - ground, 0);
            if (ctx.level().getBlockCollisions(maid, exit).iterator().hasNext()) {
                return "fishing_landing_blocked";
            }
            return occupied(ctx, exit, chair) ? "fishing_landing_occupied" : null;
        }
        float rotation = maid.getYRot();
        var pose = maid.getPose();
        faceShore(maid, vehicle, shore);
        var landing = vehicle.getDismountLocationForPassenger(maid);
        var exit = maid.getDimensions(maid.getPose()).makeBoundingBox(landing.x, landing.y, landing.z);
        var dry = BlockPos.containing(landing);
        maid.setYRot(rotation);
        maid.setPose(pose);
        if (!dry.equals(shore)) return "fishing_boat_landing_moved";
        if (!permitted(ctx, dry)) return "fishing_landing_permission_lost";
        if (!AgentScoutObservation.isUsableStand(ctx.level(), dry)
                || ctx.level().getBlockState(dry).is(Blocks.SWEET_BERRY_BUSH)) return "fishing_landing_ground_unsafe";
        return occupied(ctx, exit, vehicle) ? "fishing_landing_occupied" : null;
    }

    private static boolean occupied(BackgroundContext ctx, AABB exit, Entity vehicle) {
        var maid = ctx.maid();
        return !ctx.level().getEntities(maid, exit, entity -> entity != vehicle && entity.isAlive()
                && (maid.canCollideWith(entity) || entity.isPushable())).isEmpty();
    }

    static void faceShore(EntityMaid maid, Entity vehicle, BlockPos shore) {
        var land = Vec3.atCenterOf(shore).subtract(vehicle.position());
        maid.setYRot((float) Math.toDegrees(Math.atan2(-land.x, land.z)));
    }

    private Boat newBoat(BackgroundContext ctx) {
        var shoreward = Vec3.atCenterOf(shore).subtract(Vec3.atCenterOf(launch));
        var point = Vec3.atBottomCenterOf(launch.above()).subtract(shoreward.x * .24, 0, shoreward.z * .24);
        return new Boat(ctx.level(), point.x, point.y, point.z);
    }

    Entity placeBoat(BackgroundContext ctx, java.util.UUID session) {
        if (launch == null || !sourceWater(ctx, launch) || !permitted(ctx, launch.above())
                || !ctx.level().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return null;
        var boat = newBoat(ctx);
        if (!ctx.level().noCollision(boat) || !landingAt(ctx, boat, shore)) return null;
        var bag = ctx.maid().getAvailableBackpackInv();
        if (bag == null) return null;
        var table = AgentCraftAction.nearbyCraftingTable(ctx.level(), ctx.maid(), pos -> permitted(ctx, pos));
        for (var variant : Boat.Type.values()) {
            boat.setVariant(variant);
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                if (ordinaryBoatItem(bag.getStackInSlot(slot), boat)) return launch(ctx, boat, bag, slot, session);
            }
        }
        if (table == null) return null;
        for (var variant : Boat.Type.values()) {
            boat.setVariant(variant);
            var item = boat.getDropItem();
            var recipe = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
            var holder = ctx.level().getRecipeManager().byKey(recipe).orElse(null);
            if (holder == null || !(holder.value() instanceof net.minecraft.world.item.crafting.CraftingRecipe crafting)
                    || !ordinaryBoatItem(crafting.getResultItem(ctx.level().registryAccess()), boat)) continue;
            var result = AgentCraftAction.craftAt(ctx.level(), ctx.maid(), ctx.goal(), recipe.toString(), table);
            if (!result.ok()) continue;
            AgentNativeFishing.audit(ctx.maid(), ctx.goal().id(), "fishing_boat_crafted", result.json());
            for (int slot = 0; slot < bag.getSlots(); slot++) {
                if (ordinaryBoatItem(bag.getStackInSlot(slot), boat)) return launch(ctx, boat, bag, slot, session);
            }
        }
        return null;
    }

    private static boolean ordinaryBoatItem(net.minecraft.world.item.ItemStack stack, Boat boat) {
        return net.minecraft.world.item.ItemStack.isSameItemSameComponents(stack,
                boat.getDropItem().getDefaultInstance());
    }

    private static Entity launch(BackgroundContext ctx, Boat boat, net.neoforged.neoforge.items.IItemHandlerModifiable bag,
                                 int slot, java.util.UUID session) {
        var stack = bag.getStackInSlot(slot);
        if (!ordinaryBoatItem(stack, boat)) return null;
        var remaining = stack.copy();
        remaining.shrink(1);
        bag.setStackInSlot(slot, remaining);
        boat.getPersistentData().putUUID(AgentNativeFishing.SESSION, session);
        if (!ctx.level().addFreshEntity(boat)) {
            bag.setStackInSlot(slot, stack);
            return null;
        }
        ctx.level().gameEvent(ctx.maid(), GameEvent.ENTITY_PLACE, boat.position());
        return boat;
    }
}
