package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.BlockItem;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;
import net.neoforged.neoforge.common.util.TriState;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

/** One bounded, level-ground worksite. The entrance remains open until both adults walk in. */
public final class AgentRanchField {
    static final int FENCES = 15;
    private static final int SIZE = 2;
    private static final int RANGE = 12;
    private static final String LEASH = "huhutalk_ranch_leash";
    private final BlockPos center;
    private final UUID first;
    private final UUID second;
    private final net.minecraft.resources.ResourceLocation species;
    private net.minecraft.world.level.pathfinder.Path guidePath;
    private UUID guidedAdult;

    private AgentRanchField(BlockPos center, Animal first, Animal second) {
        this.center = center.immutable();
        this.first = first.getUUID();
        this.second = second.getUUID();
        this.species = BuiltInRegistries.ENTITY_TYPE.getKey(first.getType());
    }

    List<UUID> parentIds() { return List.of(first, second); }

    BlockPos center() { return center; }

    AgentRanch.Lead lead(long now) { return new AgentRanch.Lead(center, species, now); }

    BlockPos gate() { return center.south(SIZE); }

    BlockPos lureStand() { return center.north(SIZE - 1); }

    BlockPos guideDestination(Animal animal) {
        // Walk straight through the narrow opening before turning toward a side of the pen.
        if (!clearOfEntrance(animal)) return center;
        var back = lureStand();
        return first.equals(animal.getUUID()) ? back.west() : back.east();
    }

    List<BlockPos> fences() {
        return cells(center).stream().filter(pos -> edge(center, pos) && !pos.equals(gate())).toList();
    }

    static AgentRanchField choose(AgentGoalService.BackgroundContext ctx, List<Animal> visible) {
        var available = visible.stream().filter(animal -> candidate(ctx, animal)).limit(8).toList();
        for (var a : available) {
            for (var b : available) {
                if (a == b || a.getType() != b.getType() || a.distanceToSqr(b) > RANGE * RANGE) continue;
                var origin = a.blockPosition();
                for (var pos : BlockPos.withinManhattan(origin, 6, 1, 6)) {
                    if (pos.distSqr(b.blockPosition()) > RANGE * RANGE) continue;
                    if (cells(pos).stream().allMatch(cell -> clearStand(ctx, cell))
                            && clearStand(ctx, pos.south(SIZE + 1)) && clearStand(ctx, pos.south(SIZE + 2))) {
                        return new AgentRanchField(pos, a, b);
                    }
                }
            }
        }
        return null;
    }

    private static List<BlockPos> cells(BlockPos center) {
        return IntStream.rangeClosed(-SIZE, SIZE).boxed()
                .flatMap(x -> IntStream.rangeClosed(-SIZE, SIZE).mapToObj(z -> center.offset(x, 0, z))).toList();
    }

    private static boolean edge(BlockPos center, BlockPos pos) {
        return Math.abs(center.getX() - pos.getX()) == SIZE || Math.abs(center.getZ() - pos.getZ()) == SIZE;
    }

    private static boolean clearStand(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        var level = ctx.level();
        return allowed(ctx, pos) && level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP);
    }

    private static boolean allowed(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        var level = ctx.level();
        return level.hasChunkAt(pos) && AgentRanch.permitted(level, ctx.owner(), ctx.maid(), pos)
                && AgentRanch.permitted(level, ctx.owner(), ctx.maid(), pos.below())
                && AgentRanch.permitted(level, ctx.owner(), ctx.maid(), pos.above());
    }

    private static boolean candidate(AgentGoalService.BackgroundContext ctx, Animal animal) {
        return AgentRanch.breedingAdult(animal)
                && !com.huhutalk.core.social.GroupTeamDelegation.claimsAnimal(ctx.level().getServer(), animal.getUUID())
                && !AgentRanchWork.get(ctx.level()).protectedParent(animal.getUUID())
                && allowed(ctx, animal.blockPosition());
    }

    List<Animal> adults(AgentGoalService.BackgroundContext ctx) {
        return List.of(first, second).stream().map(ctx.level()::getEntity).filter(Animal.class::isInstance)
                .map(Animal.class::cast).filter(animal -> (candidate(ctx, animal) || leads(ctx, animal))
                        && allowed(ctx, animal.blockPosition())
                        && animal.blockPosition().distSqr(center) <= RANGE * RANGE).toList();
    }

    boolean inside(BlockPos pos) {
        return pos.getY() == center.getY() && Math.abs(pos.getX() - center.getX()) < SIZE
                && Math.abs(pos.getZ() - center.getZ()) < SIZE;
    }

    boolean clearOfEntrance(Animal animal) {
        return inside(animal.blockPosition()) && animal.getBoundingBox().maxZ <= gate().getZ();
    }

    boolean guide(AgentGoalService.BackgroundContext ctx, Animal animal) {
        var destination = guideDestination(animal);
        boolean closed = matches(ctx, gate());
        if (!bound(ctx) || !candidate(ctx, animal) || !ctx.maid().hasLineOfSight(animal)
                || !lureStand().equals(ctx.maid().blockPosition()) || ctx.maid().distanceToSqr(animal) > 64
                || !animal.isFood(ctx.maid().getMainHandItem())
                || destination.equals(animal.blockPosition()) || !clearStand(ctx, destination)
                || !guideDestinationFree(ctx, animal, destination)
                || (closed ? !inside(animal.blockPosition()) : !ctx.level().getBlockState(gate()).isAir())) return false;
        var navigation = animal.getNavigation();
        if (animal.getUUID().equals(guidedAdult) && guidePath == navigation.getPath()
                && guidePath != null && !guidePath.isDone() && destination.equals(guidePath.getTarget())) return true;
        var path = navigation.createPath(destination, 0);
        if (path == null || !path.canReach() || !AgentScoutObservation.endsAt(path, destination)) return false;
        for (int index = 0; index < path.getNodeCount(); index++) {
            var node = path.getNode(index).asBlockPos();
            if (!clearStand(ctx, node) || closed && !inside(node)
                    || index > 0 && ctx.maid().blockPosition().equals(node)) return false;
        }
        if (!navigation.moveTo(path, 1.0)) return false;
        guidePath = navigation.getPath();
        guidedAdult = animal.getUUID();
        return true;
    }

    private boolean guideDestinationFree(AgentGoalService.BackgroundContext ctx, Animal animal, BlockPos destination) {
        var body = animal.getBoundingBox().move(destination.getX() + .5 - animal.getX(),
                destination.getY() - animal.getY(), destination.getZ() + .5 - animal.getZ());
        return ctx.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                body, entity -> entity != animal && entity.isAlive()).isEmpty();
    }

    boolean parkingInLane(Animal animal) {
        return clearOfEntrance(animal) && animal.getBoundingBox().minX < center.getX() + 1
                && animal.getBoundingBox().maxX > center.getX();
    }

    void stopGuide(AgentGoalService.BackgroundContext ctx) {
        if (guidedAdult != null && ctx.level().getEntity(guidedAdult) instanceof Animal animal
                && guidePath != null && animal.getNavigation().getPath() == guidePath) {
            animal.getNavigation().stop();
        }
        guidedAdult = null;
        guidePath = null;
    }

    boolean leads(AgentGoalService.BackgroundContext ctx, Animal animal) {
        var tag = animal.getPersistentData().getCompound(LEASH);
        return animal.isAlive() && !animal.isBaby() && animal.getLeashHolder() == ctx.maid()
                && ctx.goal().id().equals(tag.getString("goal"));
    }

    boolean attachLead(AgentGoalService.BackgroundContext ctx, Animal animal, long until) {
        var maid = ctx.maid();
        if (!bound(ctx) || !candidate(ctx, animal) || !animal.canHaveALeashAttachedToIt()
                || !AgentAnimalAction.inReach(maid, animal) || !maid.hasLineOfSight(animal)) return false;
        var bag = AgentCraftAction.backpack(maid);
        if (bag == null) return false;
        int slot = AgentResourceAction.findItemSlot(bag, BuiltInRegistries.ITEM.getKey(Items.LEAD));
        if (slot < 0) return false;
        var proxy = AgentToolUse.proxy(ctx.level(), maid);
        var hand = InteractionHand.MAIN_HAND;
        var lead = bag.extractItem(slot, 1, false);
        if (!lead.is(Items.LEAD)) return false;
        proxy.setItemInHand(hand, lead);
        try {
            if (!AgentToolUse.proxyPermitted(ctx.level(), proxy, ctx.goal(), animal.blockPosition())
                    || CommonHooks.onInteractEntity(proxy, animal, hand) != null
                    || !bound(ctx) || !candidate(ctx, animal) || !animal.canHaveALeashAttachedToIt()
                    || !AgentAnimalAction.inReach(maid, animal) || !maid.hasLineOfSight(animal)
                    || proxy.getItemInHand(hand) != lead
                    || !AgentToolUse.proxyPermitted(ctx.level(), proxy, ctx.goal(), animal.blockPosition())) return false;
            animal.interact(proxy, hand);
            if (animal.getLeashHolder() != proxy) return false;
            animal.setLeashedTo(maid, true);
            var tag = new net.minecraft.nbt.CompoundTag();
            tag.putUUID("maid", maid.getUUID());
            tag.putString("goal", ctx.goal().id());
            tag.putLong("until", until);
            animal.getPersistentData().put(LEASH, tag);
            return lead.isEmpty();
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
            if (!lead.isEmpty()) {
                var remainder = bag.insertItem(slot, lead, false);
                if (!remainder.isEmpty()) maid.spawnAtLocation(remainder);
            }
        }
    }

    void releaseLead(AgentGoalService.BackgroundContext ctx, Animal animal) {
        if (!leads(ctx, animal)) return;
        animal.dropLeash(true, false);
        animal.getPersistentData().remove(LEASH);
        var bag = AgentCraftAction.backpack(ctx.maid());
        var item = new ItemStack(Items.LEAD);
        var remainder = bag == null ? item : net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(bag, item, false);
        if (!remainder.isEmpty()) ctx.maid().spawnAtLocation(remainder);
    }

    public static void cleanupLeash(EntityTickEvent.Post event) {
        if (!(event.getEntity() instanceof Animal animal) || !(animal.level() instanceof ServerLevel level)
                || !animal.getPersistentData().contains(LEASH)) return;
        var tag = animal.getPersistentData().getCompound(LEASH);
        var holder = animal.getLeashHolder();
        if (holder == null && animal.mayBeLeashed()) return;
        if (holder != null && tag.hasUUID("maid") && holder.getUUID().equals(tag.getUUID("maid"))) {
            var goal = AgentGoalService.goalFor(level.getServer(), holder.getUUID());
            var work = AgentRanchWork.get(level);
            if (goal != null && !goal.status().terminal() && goal.id().equals(tag.getString("goal"))
                    && level.getGameTime() < tag.getLong("until")
                    && work.constructionParent(animal.getUUID(), level.getGameTime())) return;
            animal.dropLeash(true, true);
        }
        animal.getPersistentData().remove(LEASH);
    }

    boolean accepts(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        return clearStand(ctx, pos) && ctx.level().getEntitiesOfClass(Animal.class,
                new AABB(pos).expandTowards(0, 0.5, 0)).isEmpty();
    }

    boolean place(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        boolean entrance = gate().equals(pos);
        if (!bound(ctx) || !accepts(ctx, pos) || !ctx.maid().canPlaceBlock(pos)
                || entrance && ctx.level().hasNeighborSignal(pos)
                || (!entrance && !fences().contains(pos))) return false;
        var level = ctx.level();
        var maid = ctx.maid();
        var hit = AgentToolUse.hit(level, maid, pos.below(), Direction.UP);
        if (hit == null) return false;
        var bag = AgentCraftAction.backpack(maid);
        if (bag == null) return false;
        int slot = IntStream.range(0, bag.getSlots())
                .filter(index -> isPart(bag.getStackInSlot(index), entrance))
                .findFirst().orElse(-1);
        if (slot < 0) return false;

        var item = bag.getStackInSlot(slot).getItem();
        var proxy = AgentToolUse.proxy(level, maid);
        var hand = InteractionHand.MAIN_HAND;
        proxy.setYRot(0);
        var stack = bag.extractItem(slot, 1, false);
        if (stack.isEmpty()) return false;
        proxy.setItemInHand(hand, stack);
        try {
            if (!AgentToolUse.proxyPermitted(level, proxy, ctx.goal(), pos)
                    || !AgentToolUse.proxyPermitted(level, proxy, ctx.goal(), pos.below())
                    || !proxy.mayUseItemAt(pos, Direction.UP, stack)) return false;
            var event = CommonHooks.onRightClickBlock(proxy, hand, pos.below(), hit);
            if (event.isCanceled() || event.getUseItem() == TriState.FALSE) return false;
            var use = new UseOnContext(proxy, hand, hit);
            if (NeoForge.EVENT_BUS.post(new UseItemOnBlockEvent(use,
                    UseItemOnBlockEvent.UsePhase.ITEM_BEFORE_BLOCK)).isCanceled()
                    || !bound(ctx) || !accepts(ctx, pos) || !maid.canPlaceBlock(pos)
                    || proxy.getItemInHand(hand) != stack || !stack.is(item) || stack.getCount() != 1
                    || !stack.getOrDefault(DataComponents.BLOCK_STATE,
                                   net.minecraft.world.item.component.BlockItemStateProperties.EMPTY).properties().isEmpty()
                    || !AgentToolUse.proxyPermitted(level, proxy, ctx.goal(), pos)
                    || !AgentToolUse.proxyPermitted(level, proxy, ctx.goal(), pos.below())
                    || !proxy.mayUseItemAt(pos, Direction.UP, stack)
                    || entrance && (level.hasNeighborSignal(pos) || !parentsClearOfEntrance(ctx))) return false;
            var result = stack.useOn(use);
            return result.consumesAction() && stack.isEmpty() && matches(ctx, pos);
        } finally {
            proxy.setItemInHand(hand, ItemStack.EMPTY);
            if (!stack.isEmpty()) {
                var remainder = bag.insertItem(slot, stack, false);
                if (!remainder.isEmpty()) maid.spawnAtLocation(remainder);
            }
        }
    }

    private boolean parentsClearOfEntrance(AgentGoalService.BackgroundContext ctx) {
        var parents = adults(ctx);
        return parents.size() == 2 && parents.stream().allMatch(this::clearOfEntrance);
    }

    boolean matches(AgentGoalService.BackgroundContext ctx, BlockPos pos) {
        var state = ctx.level().getBlockState(pos);
        if (!gate().equals(pos)) return state.is(BlockTags.WOODEN_FENCES);
        return state.is(BlockTags.FENCE_GATES) && state.getBlock() instanceof FenceGateBlock
                && !state.getValue(FenceGateBlock.OPEN)
                && state.getValue(FenceGateBlock.FACING).getAxis() == Direction.Axis.Z;
    }

    static boolean isPart(ItemStack stack, boolean gate) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) return false;
        var block = item.getBlock();
        return gate ? block instanceof FenceGateBlock && block.defaultBlockState().is(BlockTags.FENCE_GATES)
                : block.defaultBlockState().is(BlockTags.WOODEN_FENCES);
    }

    static int partStock(AgentGoalService.BackgroundContext ctx, boolean gate) {
        var bag = AgentCraftAction.backpack(ctx.maid());
        if (bag == null) return 0;
        return IntStream.range(0, bag.getSlots()).mapToObj(bag::getStackInSlot)
                .filter(stack -> isPart(stack, gate)).mapToInt(ItemStack::getCount).sum();
    }

    private static boolean bound(AgentGoalService.BackgroundContext ctx) {
        return ctx.level().getServer().isSameThread() && ctx.owner().mayBuild()
                && AgentToolUse.bound(ctx.level(), ctx.maid(), ctx.goal())
                && com.huhutalk.core.social.GroupTeamDelegation.permits(ctx.level().getServer(),
                        ctx.goal().id(), ctx.maid().getUUID());
    }
}
