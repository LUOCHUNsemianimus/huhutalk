package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.task.IRangedAttackTask;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonObject;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** One order action temporarily owns the maid's native ranged mode and one attack target. */
final class AgentNativeHunt {
    private static final String KEY = "huhutalk_native_hunt";
    private static final int LEASE_TICKS = 160;
    private static final Map<EntityMaid, AgentNativeHunt> ACTIVE = new WeakHashMap<>();
    private static boolean listening;

    private final UUID id = UUID.randomUUID();
    private final String action;
    private final String goalId;
    private final String item;
    private final ServerLevel level;
    private final Mob target;
    private final IRangedAttackTask task;
    private final long deadline;
    private final List<ItemEntity> drops = new ArrayList<>();
    private final float initialHealth;
    private float damage;
    private boolean closed;

    private AgentNativeHunt(AgentReachInteract action, ServerLevel level, Mob target, IRangedAttackTask task) {
        this.action = action.actionId();
        goalId = action.goalId();
        item = action.item();
        this.level = level;
        this.target = target;
        this.task = task;
        deadline = level.getGameTime() + LEASE_TICKS;
        initialHealth = target.getHealth();
    }

    private record Equipment(IRangedAttackTask task, int slot) {}

    static IRangedAttackTask select(EntityMaid maid) {
        var run = ACTIVE.get(maid);
        // A final arrow can still be in flight after the ammunition slot becomes empty.
        if (run != null && !run.closed && run.ownsMode(maid)) return run.task;
        var equipment = equipment(maid, null);
        return equipment == null ? null : equipment.task();
    }

    private static Equipment equipment(EntityMaid maid, Mob target) {
        var current = maid.getTask() instanceof IRangedAttackTask
                ? maid.getTask().getUid() : AgentAutonomousWork.previousMode(maid);
        var preferred = current == null ? null : TaskManager.findTask(current).orElse(null);
        if (preferred instanceof IRangedAttackTask ranged) {
            var match = equipment(maid, target, ranged);
            if (match != null) return match;
        }
        // Keep the established single-target axe route when no configured ranged mode applies.
        if (findSlot(maid, stack -> stack.is(ItemTags.AXES)) >= -1) return null;
        for (var task : TaskManager.getTaskIndex()) {
            if (task instanceof IRangedAttackTask ranged && task != preferred) {
                var match = equipment(maid, target, ranged);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static Equipment equipment(EntityMaid maid, Mob target, IRangedAttackTask task) {
        if (!task.isEnable(maid) || task.isHidden(maid) || target != null && !task.canAttack(maid, target)) return null;
        int slot = findSlot(maid, stack -> task.isWeapon(maid, stack) && hasAmmo(maid, stack));
        return slot < -1 ? null : new Equipment(task, slot);
    }

    // -1 denotes the main hand, -2 means no usable item.
    private static int findSlot(EntityMaid maid, Predicate<ItemStack> accepts) {
        if (usable(maid.getMainHandItem()) && accepts.test(maid.getMainHandItem())) return -1;
        var bag = maid.getAvailableBackpackInv();
        for (int i = 0; bag != null && i < bag.getSlots(); i++) {
            var stack = bag.getStackInSlot(i);
            if (usable(stack) && accepts.test(stack)) return i;
        }
        return -2;
    }

    private static boolean usable(ItemStack stack) {
        return !stack.isEmpty() && (!stack.isDamageableItem() || stack.getDamageValue() < stack.getMaxDamage() - 1);
    }

    private static boolean hasAmmo(EntityMaid maid, ItemStack stack) {
        if (!(stack.getItem() instanceof ProjectileWeaponItem weapon)) return true;
        var tag = stack.getTag();
        return tag != null && !tag.getList("ChargedProjectiles", Tag.TAG_COMPOUND).isEmpty()
                || weapon.getSupportedHeldProjectiles().test(maid.getOffhandItem())
                || findSlot(maid, weapon.getAllSupportedProjectiles()) >= -1;
    }

    static boolean permitsHostileHunt(EntityMaid maid, String goal, String item) {
        return GroupTeamDelegation.permitsHostileHunt(maid, goal, item);
    }

    static boolean canUse(EntityMaid maid, AgentGoal goal, Mob target, String item) {
        return item != null && !(AgentGoalService.requiresHuntedFertilizer(goal) && "minecraft:bone".equals(item))
                && equipment(maid, target) != null;
    }

    static boolean withinRange(EntityMaid maid, AgentGoal goal, Mob target, String item) {
        if (item == null || AgentGoalService.requiresHuntedFertilizer(goal) && "minecraft:bone".equals(item)) return false;
        var selected = equipment(maid, target);
        return selected != null && maid.hasLineOfSight(target)
                && maid.distanceTo(target) <= selected.task().searchRadius(maid);
    }

    static boolean begin(ServerLevel level, EntityMaid maid, AgentGoal goal, Mob target, AgentReachInteract action) {
        var equipment = equipment(maid, target);
        if (equipment == null || !safe(maid, target) || !AgentToolUse.bound(level, maid, goal)
                || !AgentAnimalAction.permitsHunt(maid, goal, target, action.item())
                || !GroupTeamDelegation.permitsLocationOuting(level.getServer(), goal.id(), maid.getUUID())
                || !AgentToolUse.proxyPermitted(level, AgentToolUse.proxy(level, maid), goal, target.blockPosition())
                || ACTIVE.containsKey(maid) || claimedByOther(maid, target)) return false;
        listen();
        var run = new AgentNativeHunt(action, level, target, equipment.task());
        var token = new CompoundTag();
        token.putUUID("id", run.id);
        token.putString("mode", run.task.getUid().toString());
        int slot = equipment.slot();
        if (slot >= 0) {
            var bag = maid.getAvailableBackpackInv();
            var original = maid.getMainHandItem();
            var weapon = bag.getStackInSlot(slot);
            token.putInt("slot", slot);
            token.put("hand", (original.isEmpty() ? new CompoundTag() : original.save(new CompoundTag())));
            token.put("weapon", (weapon.isEmpty() ? new CompoundTag() : weapon.save(new CompoundTag())));
            maid.setItemInHand(InteractionHand.MAIN_HAND, weapon);
            bag.setStackInSlot(slot, original);
        }
        maid.getPersistentData().put(KEY, token);
        ACTIVE.put(maid, run);
        maid.setTask(run.task);
        maid.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, target);
        return true;
    }

    static boolean claimedByOther(EntityMaid maid, Mob target) {
        return ACTIVE.entrySet().stream().anyMatch(entry -> entry.getKey() != maid
                && !entry.getValue().closed && entry.getValue().target == target);
    }

    static boolean ownsTask(EntityMaid maid, String goal) {
        var run = ACTIVE.get(maid);
        return run != null && !run.closed && run.goalId.equals(goal) && run.ownsMode(maid);
    }

    private boolean ownsMode(EntityMaid maid) {
        var token = maid.getPersistentData().getCompound(KEY);
        return maid.getTask() == task && token.hasUUID("id") && id.equals(token.getUUID("id"));
    }

    static AgentNativeHunt forAction(EntityMaid maid, AgentReachInteract action) {
        var run = ACTIVE.get(maid);
        return run != null && run.action.equals(action.actionId()) ? run : null;
    }

    static void release(EntityMaid maid, AgentReachInteract action) {
        var run = forAction(maid, action);
        if (run == null) return;
        ACTIVE.remove(maid);
        run.close(maid);
    }

    static void beforeMaidTick(EntityMaid maid) {
        listen();
        if (!maid.getPersistentData().contains(KEY)) return;
        var run = ACTIVE.get(maid);
        if (run == null) {
            restore(maid);
        } else if (!run.closed && run.target.isAlive()) {
            var goal = AgentGoalService.goalFor(run.level.getServer(), maid.getUUID());
            boolean danger = !safe(maid, run.target);
            if (danger || !run.authorized(maid, goal) || run.level.getGameTime() >= run.deadline) {
                boolean owned = run.ownsMode(maid);
                run.close(maid);
                if (owned && danger) run.retreat(maid);
            } else {
                maid.getBrain().setMemory(MemoryModuleType.ATTACK_TARGET, run.target);
            }
        } else {
            run.close(maid);
        }
    }

    private boolean authorized(EntityMaid maid, AgentGoal goal) {
        return !closed && ownsMode(maid) && goal != null && goalId.equals(goal.id())
                && AgentToolUse.bound(level, maid, goal)
                && GroupTeamDelegation.permitsLocationOuting(level.getServer(), goalId, maid.getUUID())
                && AgentAnimalAction.permitsHunt(maid, goal, target, item)
                && AgentToolUse.proxyPermitted(level, AgentToolUse.proxy(level, maid), goal, target.blockPosition())
                && task.canAttack(maid, target) && task.isWeapon(maid, maid.getMainHandItem())
                && maid.hasLineOfSight(target) && maid.distanceTo(target) <= task.searchRadius(maid)
                && !maid.isHomeModeEnable() && !maid.isOrderedToSit() && !maid.isPassenger() && !maid.isSleeping()
                && !maid.isUnderWater() && !maid.getSwimManager().isGoingToBreath();
    }

    private static boolean safe(EntityMaid maid, Mob target) {
        if (maid.getHealth() < maid.getMaxHealth() * 0.5f) return false;
        return !(target instanceof Enemy) || maid.getHealth() >= maid.getMaxHealth() * 0.6f
                && (maid.getArmorValue() >= 2 || maid.getOffhandItem().getItem() instanceof ShieldItem);
    }

    private void retreat(EntityMaid maid) {
        if (!(target instanceof Enemy) || maid.isOrderedToSit() || maid.level() != level || !maid.onGround()) return;
        var away = DefaultRandomPos.getPosAway(maid, 8, 3, target.position());
        var owner = level.getServer().getPlayerList().getPlayer(maid.getOwnerUUID());
        if (away == null || owner == null || owner.serverLevel() != level) return;
        var pos = BlockPos.containing(away);
        if (level.hasChunkAt(pos) && level.mayInteract(owner, pos)
                && AgentScoutObservation.isUsableStand(level, pos) && maid.isWithinRestriction(pos)) {
            maid.getBrain().setMemoryWithExpiry(MemoryModuleType.WALK_TARGET, new WalkTarget(pos, 0.8f, 0), 40);
        }
    }

    AgentResourceAction.Outcome outcome(EntityMaid maid, AgentGoal goal) {
        if (!closed && target.isAlive() && ownsMode(maid) && level.getGameTime() < deadline) return null;
        if (damage <= 0) return AgentResourceAction.Outcome.fail("native_attack_unconfirmed", goalId);
        boolean killed = target.isDeadOrDying();
        if (!killed && (closed || !ownsMode(maid))) {
            return AgentResourceAction.Outcome.fail("native_hunt_interrupted", goalId);
        }
        if (killed && !GroupTeamDelegation.permitsLocationOuting(level.getServer(), goalId, maid.getUUID())) {
            return AgentResourceAction.Outcome.fail("hunt_demand_released", goalId);
        }
        var pickup = AgentAnimalAction.pickUpHuntDrops(level, maid, goal, target, item, drops);
        var receipt = new JsonObject();
        boolean ok = !killed || pickup.get("proven_items").getAsInt() > 0;
        receipt.addProperty("ok", ok);
        receipt.addProperty("status", killed ? "hunted" : "struck");
        receipt.addProperty("entity_uuid", target.getUUID().toString());
        receipt.addProperty("worker_uuid", maid.getUUID().toString());
        receipt.addProperty("task", task.getUid().toString());
        receipt.addProperty("health_before", initialHealth);
        receipt.addProperty("health_after", target.getHealth());
        receipt.addProperty("damage", damage);
        receipt.addProperty("killed", killed);
        receipt.add("pickup", pickup);
        return ok ? AgentResourceAction.Outcome.success(receipt.toString())
                : new AgentResourceAction.Outcome(false, "hunt_pickup_unconfirmed", receipt.toString());
    }

    private void close(EntityMaid maid) {
        if (closed) return;
        closed = true;
        restore(maid);
    }

    private static void restore(EntityMaid maid) {
        var data = maid.getPersistentData();
        var token = data.getCompound(KEY);
        if (!token.contains("mode")) return;
        data.remove(KEY);
        boolean ownsMode = token.getString("mode").equals(maid.getTask().getUid().toString());
        var bag = maid.getAvailableBackpackInv();
        if (bag != null && token.contains("slot")) {
            int slot = token.getInt("slot");
            var original = ItemStack.of(token.getCompound("hand"));
            var expected = ItemStack.of(token.getCompound("weapon"));
            var current = maid.getMainHandItem();
            if (!current.isEmpty()) {
                expected.setDamageValue(current.getDamageValue());
                if (current.getItem() instanceof net.minecraft.world.item.CrossbowItem) {
                    var currentTag = current.getTag();
                    for (String key : List.of("Charged", "ChargedProjectiles")) {
                        var stored = currentTag == null ? null : currentTag.get(key);
                        if (stored == null) expected.removeTagKey(key);
                        else expected.addTagElement(key, stored.copy());
                    }
                }
            }
            if (slot >= 0 && slot < bag.getSlots() && ItemStack.matches(bag.getStackInSlot(slot), original)
                    && (current.isEmpty() || ItemStack.matches(current, expected))) {
                maid.setItemInHand(InteractionHand.MAIN_HAND, bag.getStackInSlot(slot));
                bag.setStackInSlot(slot, current);
            }
        }
        if (!ownsMode) return;
        maid.stopUsingItem();
        maid.getBrain().eraseMemory(MemoryModuleType.ATTACK_TARGET);
        maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        maid.getBrain().eraseMemory(MemoryModuleType.PATH);
        maid.getNavigation().stop();
        maid.setTask(TaskAutonomousWork.INSTANCE);
    }

    private static void listen() {
        if (listening) return;
        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener(AgentNativeHunt::projectileJoined);
        bus.addListener(AgentNativeHunt::maidLeft);
        bus.addListener(AgentNativeHunt::projectileImpact);
        bus.addListener(EventPriority.HIGHEST, false, LivingAttackEvent.class, AgentNativeHunt::incomingDamage);
        bus.addListener(EventPriority.LOWEST, false, LivingDamageEvent.class, AgentNativeHunt::damageApplied);
        bus.addListener(EventPriority.LOWEST, false, LivingDropsEvent.class, AgentNativeHunt::captureDrops);
        listening = true;
    }

    private static void projectileJoined(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel && event.getEntity() instanceof Projectile shot
                && !shot.getPersistentData().hasUUID(KEY) && shot.getOwner() instanceof EntityMaid maid) {
            var run = ACTIVE.get(maid);
            if (run != null && run.ownsMode(maid)) shot.getPersistentData().putUUID(KEY, run.id);
        }
    }

    private static void maidLeft(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel) || !(event.getEntity() instanceof EntityMaid maid)) return;
        var run = ACTIVE.remove(maid);
        if (run != null) run.close(maid);
    }

    private static void projectileImpact(ProjectileImpactEvent event) {
        var projectile = event.getProjectile();
        if (!(projectile.level() instanceof ServerLevel level) || !projectile.getPersistentData().hasUUID(KEY)
                || !(event.getRayTraceResult() instanceof EntityHitResult hit)) return;
        var maid = projectile.getOwner() instanceof EntityMaid worker ? worker : null;
        var run = maid == null ? null : ACTIVE.get(maid);
        if (run == null || hit.getEntity() != run.target || !run.id.equals(projectile.getPersistentData().getUUID(KEY))
                || level.getGameTime() >= run.deadline || !safe(maid, run.target)
                || !run.authorized(maid, AgentGoalService.goalFor(level.getServer(), maid.getUUID()))) {
            event.setCanceled(true);
            projectile.discard();
        }
    }

    private static boolean tagged(DamageSource source) {
        return source.getDirectEntity() instanceof Projectile shot && shot.getPersistentData().hasUUID(KEY);
    }

    private boolean matches(DamageSource source, EntityMaid maid) {
        if (source.getEntity() != maid) return false;
        if (source.getDirectEntity() instanceof Projectile shot && shot.getPersistentData().hasUUID(KEY)) {
            return id.equals(shot.getPersistentData().getUUID(KEY));
        }
        return source.getDirectEntity() == maid;
    }

    private static void incomingDamage(LivingAttackEvent event) {
        var source = event.getSource();
        if (!(event.getEntity().level() instanceof ServerLevel level)) return;
        var maid = source.getEntity() instanceof EntityMaid worker ? worker : null;
        var run = maid == null ? null : ACTIVE.get(maid);
        if (run == null && !tagged(source)) return;
        if (run == null || event.getEntity() != run.target || !run.matches(source, maid) || !safe(maid, run.target)
                || level.getGameTime() >= run.deadline
                || !run.authorized(maid, AgentGoalService.goalFor(level.getServer(), maid.getUUID()))) {
            event.setCanceled(true);
        }
    }

    private static void damageApplied(LivingDamageEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel) || !(event.getSource().getEntity() instanceof EntityMaid maid)) return;
        var run = ACTIVE.get(maid);
        if (run != null && event.getEntity() == run.target && run.matches(event.getSource(), maid)) {
            run.damage += Math.max(0, event.getAmount());
        }
    }

    private static void captureDrops(LivingDropsEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel) || !(event.getSource().getEntity() instanceof EntityMaid maid)) return;
        var run = ACTIVE.get(maid);
        if (run != null && !run.closed && event.getEntity() == run.target && run.matches(event.getSource(), maid)) {
            run.drops.addAll(event.getDrops());
        }
    }
}
