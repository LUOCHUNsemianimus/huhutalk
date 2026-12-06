package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.mojang.authlib.GameProfile;
import java.util.ArrayList;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.event.level.BlockEvent.BlockToolModificationEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;

/** A single, synchronous native tool use, with the maid and proxy checked independently. */
final class AgentToolUse {
    private AgentToolUse() {}

    static BlockHitResult hit(ServerLevel level, EntityMaid maid, BlockPos target, Direction face) {
        return hit(level, maid, maid == null ? null : maid.getEyePosition(), target, face, AgentResourceAction.MAX_REACH);
    }

    static BlockHitResult hit(ServerLevel level, EntityMaid maid, Vec3 eye, BlockPos target, Direction face, double range) {
        if (level == null || maid == null || eye == null || target == null || !level.isInWorldBounds(target)
                || !level.getWorldBorder().isWithinBounds(target) || !AgentNavigation.isChunkLoaded(level, target)) return null;
        Vec3 center = target.getCenter();
        if (eye.distanceToSqr(center) > (range + 1.0D) * (range + 1.0D)) return null;
        int minX = Math.min(BlockPos.containing(eye).getX(), target.getX()) >> 4;
        int maxX = Math.max(BlockPos.containing(eye).getX(), target.getX()) >> 4;
        int minZ = Math.min(BlockPos.containing(eye).getZ(), target.getZ()) >> 4;
        int maxZ = Math.max(BlockPos.containing(eye).getZ(), target.getZ()) >> 4;
        for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++)
            if (!AgentNavigation.isChunkLoaded(level, new BlockPos(x << 4, target.getY(), z << 4))) return null;
        var outline = level.getBlockState(target).getShape(level, target, CollisionContext.of(maid));
        for (var localBox : outline.toAabbs()) {
            var box = localBox.move(target);
            var middle = box.getCenter();
            if (face == null) {
                var hit = clipTarget(level, maid, eye, middle, target, null, range);
                if (hit != null) return hit;
            }
            for (Direction candidate : Direction.values()) {
                if (face != null && candidate != face) continue;
                // End just inside the requested face of this part of the outline.
                for (double first : FACE_SAMPLES) {
                    for (double second : FACE_SAMPLES) {
                        Vec3 end = switch (candidate.getAxis()) {
                            case X -> new Vec3(faceProbe(box.minX, box.maxX, candidate),
                                    lerp(box.minY, box.maxY, first), lerp(box.minZ, box.maxZ, second));
                            case Y -> new Vec3(lerp(box.minX, box.maxX, first),
                                    faceProbe(box.minY, box.maxY, candidate), lerp(box.minZ, box.maxZ, second));
                            case Z -> new Vec3(lerp(box.minX, box.maxX, first),
                                    lerp(box.minY, box.maxY, second), faceProbe(box.minZ, box.maxZ, candidate));
                        };
                        var hit = clipTarget(level, maid, eye, end, target, face, range);
                        if (hit != null) return hit;
                    }
                }
            }
        }
        return null;
    }

    private static final double[] FACE_SAMPLES = {0.5D, 0.25D, 0.75D};

    private static double faceProbe(double min, double max, Direction face) {
        double inset = Math.min(0.001D, (max - min) * 0.25D);
        return face.getAxisDirection() == Direction.AxisDirection.POSITIVE ? max - inset : min + inset;
    }

    private static double lerp(double min, double max, double fraction) {
        return min + (max - min) * fraction;
    }

    private static BlockHitResult clipTarget(ServerLevel level, EntityMaid maid, Vec3 eye, Vec3 end,
                                             BlockPos target, Direction face, double range) {
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, maid));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target)
                && (face == null || hit.getDirection() == face)
                && eye.distanceToSqr(hit.getLocation()) <= range * range ? hit : null;
    }

    static net.minecraft.world.entity.Entity blockingEntity(ServerLevel level, EntityMaid maid, Vec3 eye, Vec3 hit) {
        return blockingEntity(level, maid, eye, hit, null);
    }

    static net.minecraft.world.entity.Entity blockingEntity(ServerLevel level, EntityMaid maid, Vec3 eye, Vec3 hit,
                                                            net.minecraft.world.entity.Entity recipient) {
        var bounds = new net.minecraft.world.phys.AABB(eye, hit).inflate(0.001D);
        return level.getEntities(maid, bounds, entity -> entity != recipient && entity.isAlive() && entity.isPickable()
                        && !entity.isSpectator()).stream()
                .filter(entity -> entity.getBoundingBox().contains(eye)
                        || entity.getBoundingBox().clip(eye, hit).isPresent())
                .min(java.util.Comparator.comparingDouble(entity -> entity.getBoundingBox().contains(eye) ? 0
                        : entity.getBoundingBox().clip(eye, hit).orElseThrow().distanceToSqr(eye)))
                .orElse(null);
    }

    static AgentResourceAction.Outcome use(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                                           InteractionHand hand, Direction requestedFace, String expectedItem) {
        return use(level, maid, goal, target, hand, requestedFace, expectedItem, null);
    }

    static AgentResourceAction.Outcome use(ServerLevel level, EntityMaid maid, AgentGoal goal, BlockPos target,
                                           InteractionHand hand, Direction requestedFace, String expectedItem, String expectedBlock) {
        String goalId = goal == null ? "" : goal.id();
        if (level == null || maid == null || goal == null || target == null || hand == null
                || !bound(level, maid, goal)) return AgentResourceAction.Outcome.fail("binding_invalid", goalId);
        if (AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target))
            return AgentResourceAction.Outcome.fail("route_support_protected", goalId);
        BlockHitResult hit = hit(level, maid, target, requestedFace);
        if (hit == null) return AgentResourceAction.Outcome.fail("target_not_reachable", goalId);
        ItemStack stack = maid.getItemInHand(hand);
        String heldId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (stack.isEmpty() || (expectedItem != null && !expectedItem.isEmpty() && !heldId.equals(expectedItem)))
            return AgentResourceAction.Outcome.fail("wrong_tool", goalId);
        ItemStack originalStack = stack.copy();
        BlockState before = level.getBlockState(target);
        boolean fertilizing = stack.is(Items.BONE_MEAL) && expectedBlock == null
                && permitsCropFertilizing(level, maid, goal, target, before);
        BlockState expected = fertilizing ? before : expectedState(level, target, hit, stack, before, AgentGoalService.isTeamGoal(goal));
        boolean planting = !fertilizing && expected != null && expected.getBlock() instanceof net.minecraft.world.level.block.CropBlock;
        BlockPos effectPos = planting ? target.above() : target;
        if (planting && (expectedBlock != null || !AgentGoalService.isTeamGoal(goal)
                || !AgentCraftAction.productionItems(level, goal).contains(AgentCropAction.product(expected))
                || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), effectPos))) {
            return AgentResourceAction.Outcome.fail("planting_not_authorized", goalId);
        }
        if (expectedBlock != null && (expected == null
                || !BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString().equals(expectedBlock)))
            return AgentResourceAction.Outcome.fail("effect_not_supported", goalId);
        if (expected == null) return AgentResourceAction.Outcome.fail("unsupported_tool_effect", goalId);
        if (!maid.canDestroyBlock(target) || planting && !maid.canDestroyBlock(effectPos)) return AgentResourceAction.Outcome.fail("maid_protection_denied", goalId);
        BlockHitResult afterMaid = hit(level, maid, target, requestedFace);
        if (!bound(level, maid, goal) || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)
                || maid.getItemInHand(hand) != stack || !ItemStack.matches(stack, originalStack)
                || !level.getBlockState(target).equals(before) || afterMaid == null
                || afterMaid.getDirection() != hit.getDirection() || !afterMaid.getLocation().equals(hit.getLocation()))
            return AgentResourceAction.Outcome.fail("precondition_changed", goalId);

        FakePlayer proxy = proxy(level, maid);
        UUID proxyId = proxy.getUUID();
        proxy.setItemInHand(hand, stack);
        try {
            if (!proxyPermitted(level, proxy, goal, effectPos)
                    || !proxyPermitted(level, proxy, goal, target)
                    || !proxy.mayUseItemAt(target.relative(hit.getDirection()), hit.getDirection(), stack))
                return AgentResourceAction.Outcome.fail("proxy_permission_denied", goalId);
            var event = CommonHooks.onRightClickBlock(proxy, hand, target, hit);
            if (event.isCanceled() || event.getUseItem() == TriState.FALSE)
                return AgentResourceAction.Outcome.fail("proxy_interaction_denied", goalId);
            UseOnContext context = new UseOnContext(proxy, hand, hit);
            var first = NeoForge.EVENT_BUS.post(new UseItemOnBlockEvent(context, UseItemOnBlockEvent.UsePhase.ITEM_BEFORE_BLOCK));
            if (first.isCanceled()) return AgentResourceAction.Outcome.fail("item_before_block_denied", goalId);
            BlockHitResult currentHit = hit(level, maid, target, requestedFace);
            if (!bound(level, maid, goal) || AgentNavigationRecovery.routeSupportProtected(goal, level.dimension(), target)
                    || maid.getItemInHand(hand) != stack || proxy.getItemInHand(hand) != stack || stack.isEmpty()
                    || !level.getBlockState(target).equals(before) || currentHit == null
                    || currentHit.getDirection() != hit.getDirection() || !currentHit.getLocation().equals(hit.getLocation())
                    || !ItemStack.matches(stack, originalStack)
                    || fertilizing && !permitsCropFertilizing(level, maid, goal, target, before)
                    || (planting && (!level.getBlockState(effectPos).isAir() || !level.mayInteract(proxy, effectPos)))
                    || !level.mayInteract(proxy, target) || !proxy.mayUseItemAt(target.relative(hit.getDirection()), hit.getDirection(), stack))
                return AgentResourceAction.Outcome.fail("precondition_changed", goalId);
            int damageBefore = stack.getDamageValue();
            int countBefore = stack.getCount();
            Consumer<BlockToolModificationEvent> guard = toolEvent -> {
                if (toolEvent.getContext() == context && toolEvent.getPos().equals(target)
                        && toolEvent.getState().equals(before) && toolEvent.getFinalState() != null
                        && !toolEvent.getFinalState().equals(before) && !toolEvent.getFinalState().equals(expected))
                    toolEvent.setCanceled(true);
            };
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockToolModificationEvent.class, guard);
            InteractionResult result;
            try {
                result = stack.useOn(context);
            } finally {
                NeoForge.EVENT_BUS.unregister(guard);
            }
            BlockState after = level.getBlockState(effectPos);
            boolean broke = stack.isEmpty();
            int damageAfter = broke ? -1 : stack.getDamageValue();
            int used = countBefore - stack.getCount();
            int ageBefore = AgentCropAction.age(before);
            int ageAfter = AgentCropAction.age(after);
            boolean confirmed = fertilizing
                    ? after.is(before.getBlock()) && ageAfter > ageBefore && used == 1 && result.consumesAction()
                    : after.equals(expected) && (!planting || result.consumesAction() && used == 1);
            String json = "{\"ok\":" + confirmed + ",\"status\":\"" + (confirmed ? "confirmed" : "uncertain")
                    + "\",\"goal_id\":\"" + AgentGoalJson.escape(goalId) + "\",\"proxy_uuid\":\"" + proxyId
                    + "\",\"owner_uuid\":\"" + goal.ownerUuid() + "\",\"hand\":\"" + hand
                    + "\",\"face\":\"" + hit.getDirection() + "\",\"native_result\":\"" + result
                    + "\",\"target\":{\"x\":" + target.getX() + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ()
                    + "},\"block_before\":\"" + AgentGoalJson.escape(planting ? "minecraft:air" : before.toString()) + "\",\"block_after\":\""
                    + AgentGoalJson.escape(after.toString()) + "\",\"item\":\"" + AgentGoalJson.escape(heldId)
                    + "\",\"damage_before\":" + damageBefore + ",\"damage_after\":" + damageAfter
                    + (fertilizing ? ",\"bone_meal_used\":" + used + ",\"age_before\":" + ageBefore + ",\"age_after\":" + ageAfter : "")
                    + ",\"count_before\":" + countBefore + ",\"count_after\":" + stack.getCount() + ",\"broke\":" + broke + "}";
            return new AgentResourceAction.Outcome(confirmed, confirmed ? "" : "result_uncertain", json);
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
        }
    }

    private static boolean permitsCropFertilizing(ServerLevel level, EntityMaid maid, AgentGoal goal,
                                                 BlockPos crop, BlockState state) {
        if (!AgentGoalService.isTeamGoal(goal) || AgentCropAction.mature(state) || !maid.isWithinRestriction(crop)) return false;
        if (AgentGoalService.requiresHuntedFertilizer(goal) && !AgentGoalService.fertilizerReady(level.getServer(), goal)
                && AgentGoalService.fertilizerStage(level, goal) != AgentHuntDemand.MEAL_CRAFTED) return false;
        String product = AgentCropAction.product(state);
        if (product == null) return false;
        var owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        if (owner == null || !owner.mayBuild() || !level.mayInteract(owner, crop)) return false;
        var plot = AgentGoalSavedData.get(level.getServer()).teamField(goal, product);
        return plot != null && plot.caretaker().equals(maid.getUUID())
                && plot.cells().stream().anyMatch(cell -> cell.soil().above().equals(crop));
    }

    private static final class ToolProxy extends FakePlayer {
        ToolProxy(ServerLevel level, GameProfile profile) {
            super(level, profile);
            attackStrengthTicker = 20;
        }
    }

    static FakePlayer proxy(ServerLevel level, EntityMaid maid) {
        UUID id = UUID.nameUUIDFromBytes(("huhutalk:tool-proxy:" + maid.getUUID()).getBytes(StandardCharsets.UTF_8));
        FakePlayer proxy = new ToolProxy(level, new GameProfile(id, "[HuhuTool]"));
        proxy.setPos(maid.getX(), maid.getY(), maid.getZ());
        proxy.setYRot(maid.getYRot());
        proxy.setXRot(maid.getXRot());
        return proxy;
    }

    static void attackWithMainHand(FakePlayer proxy, LivingEntity target, ItemStack weapon) {
        var modifiersToRemove = new ArrayList<Runnable>();
        try {
            proxy.setItemInHand(InteractionHand.MAIN_HAND, weapon);
            // FakePlayer does not tick. Apply the main-hand modifiers as LivingEntity does on equip.
            weapon.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
                var instance = proxy.getAttribute(attribute);
                if (instance != null) {
                    instance.removeModifier(modifier.id());
                    instance.addTransientModifier(modifier);
                    modifiersToRemove.add(() -> instance.removeModifier(modifier.id()));
                }
            });
            proxy.attack(target);
        } finally {
            // The weapon may already have broken, so clean up the modifiers applied before the hit.
            modifiersToRemove.forEach(Runnable::run);
            proxy.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
    }

    static boolean proxyPermitted(ServerLevel level, FakePlayer proxy, AgentGoal goal, BlockPos target) {
        var players = level.getServer().getPlayerList();
        return !proxy.getUUID().equals(goal.ownerUuid()) && players.getPlayer(proxy.getUUID()) == null
                && !proxy.isCreative() && !proxy.isSpectator() && !players.isOp(proxy.getGameProfile())
                && level.mayInteract(proxy, target);
    }

    static boolean bound(ServerLevel level, EntityMaid maid, AgentGoal goal) {
        if (maid.level() != level || !maid.isAlive() || goal.ownerUuid() == null || goal.maidUuid() == null
                || goal.dimension() == null || goal.stableId() == null || goal.status().terminal()
                || AgentGoalService.goalFor(level.getServer(), maid.getUUID()) != goal) return false;
        ServerPlayer owner = level.getServer().getPlayerList().getPlayer(goal.ownerUuid());
        return owner != null && owner.level() == level && AgentGoalService.invalidReasonForTick(goal, maid,
                level.getServer(), level.getServer().overworld().getGameTime()) == null;
    }

    private static BlockState expectedState(ServerLevel level, BlockPos pos, BlockHitResult hit, ItemStack stack, BlockState state, boolean team) {
        if (state.hasBlockEntity() || level.getBlockEntity(pos) != null) return null;
        Class<?> type = stack.getItem().getClass();
        if (state.is(Blocks.FARMLAND) && hit.getDirection() == Direction.UP
                && AgentNavigation.isChunkLoaded(level, pos.above()) && level.getBlockState(pos.above()).isAir()) {
            BlockState planted = AgentCropAction.plantedState(stack);
            if (planted != null) return planted;
        }
        if (type == HoeItem.class && (state.is(Blocks.DIRT) || team && state.is(Blocks.GRASS_BLOCK)) && hit.getDirection() != Direction.DOWN
                && AgentNavigation.isChunkLoaded(level, pos.above()) && level.getBlockState(pos.above()).isAir())
            return Blocks.FARMLAND.defaultBlockState();
        if (type == ShovelItem.class && state.is(Blocks.GRASS_BLOCK) && hit.getDirection() != Direction.DOWN
                && AgentNavigation.isChunkLoaded(level, pos.above()) && level.getBlockState(pos.above()).isAir())
            return Blocks.DIRT_PATH.defaultBlockState();
        if (type == AxeItem.class && state.getBlock() instanceof RotatedPillarBlock
                && BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("minecraft")) {
            String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
            boolean family = path.equals("bamboo_block") || path.matches("(oak|spruce|birch|jungle|acacia|dark_oak|mangrove|cherry)_(log|wood)")
                    || path.matches("(crimson|warped)_(stem|hyphae)");
            if (!family) return null;
            BlockState stripped = AxeItem.getAxeStrippingState(state);
            if (stripped != null && stripped.getBlock() instanceof RotatedPillarBlock
                    && BuiltInRegistries.BLOCK.getKey(stripped.getBlock()).getNamespace().equals("minecraft")
                    && BuiltInRegistries.BLOCK.getKey(stripped.getBlock()).getPath().equals("stripped_" + path)
                    && stripped.getValue(RotatedPillarBlock.AXIS) == state.getValue(RotatedPillarBlock.AXIS)) return stripped;
        }
        return null;
    }
}
