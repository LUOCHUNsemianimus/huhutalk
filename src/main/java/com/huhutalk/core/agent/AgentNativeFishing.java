package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidFishedEvent;
import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.fishing.DefaultFishingType;
import com.github.tartaricacid.touhoulittlemaid.entity.item.EntityChair;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.github.tartaricacid.touhoulittlemaid.entity.projectile.MaidFishingHook;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskFishing;
import com.github.tartaricacid.touhoulittlemaid.entity.task.TaskManager;
import com.google.gson.JsonObject;
import com.huhutalk.core.agent.AgentGoalService.BackgroundContext;
import com.huhutalk.core.social.GroupTeamDelegation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/** Order-owned lease of the native task, seat, rod and one hook at a time. */
public final class AgentNativeFishing {
    static final String SESSION = "huhutalk_native_fishing";
    private static final String CATCH = "huhutalk_fishing_catch";
    private static final String BOOK_DROP = "huhutalk_order_fishing_drop";
    private static final DefaultFishingType NATIVE = new DefaultFishingType();
    private static final Map<EntityMaid, AgentNativeFishing> ACTIVE = new WeakHashMap<>();
    private static final Map<EntityMaid, SeatRetry> SEAT_RETRIES = new WeakHashMap<>();
    private static final Map<EntityMaid, SupplyCheck> SUPPLY_CHECKS = new WeakHashMap<>();
    private static final int SEAT_RETRY_TICKS = 80;
    private static final int FAILED_SHORE_TICKS = 200;
    private static final int MAX_SESSION_TICKS = 1200;
    private static final int MAX_CAST_TICKS = 900;
    private static boolean listening;

    private final UUID session = UUID.randomUUID();
    private final String goal;
    private final String order;
    private final String item;
    private final AgentGoalProgress.Requirement requirement;
    private final ServerLevel level;
    private final AgentFishingSite site;
    private final long started;
    private final FishingActivitySession activity = new FishingActivitySession();
    private Entity seat;
    private MaidFishingHook hook;
    private BlockPos castWater;
    private ItemStack rod;
    private ItemStack pityCandidate = ItemStack.EMPTY;
    private boolean rollingNativeLoot;
    private boolean landingOccupied;

    private record SeatRetry(String goal, BlockPos shore, String reason, long retryAt, long shoreUntil) {}
    private record SupplyCheck(String goal, long retryAt) {}

    private AgentNativeFishing(BackgroundContext ctx, AgentFishingSite site) {
        goal = ctx.goal().id();
        order = ctx.goal().teamOrderPrefix();
        requirement = ctx.goal().contract().requirements().getFirst();
        item = requirement.itemId();
        level = ctx.level();
        started = ctx.now();
        this.site = site;
        castWater = site.cast();
    }

    static boolean fishItem(String item) {
        return switch (item) {
            case "minecraft:cod", "minecraft:salmon", "minecraft:tropical_fish", "minecraft:pufferfish" -> true;
            default -> false;
        };
    }

    static boolean applies(AgentGoal goal) {
        return goal != null && AgentGoalService.isTeamGoal(goal) && goal.contract().isVerified()
                && (fishItem(goal.contract().requirements().getFirst().itemId())
                || !goal.contract().requirements().getFirst().storedEnchantments().isEmpty());
    }

    private boolean bookOrder() {
        return !requirement.storedEnchantments().isEmpty();
    }

    static boolean ownsTask(EntityMaid maid, String goal) {
        var run = ACTIVE.get(maid);
        return run != null && goal.equals(run.goal) && maid.getTask() instanceof TaskFishing
                && maid.level() == run.level && run.session.equals(readSession(maid));
    }

    static boolean active(EntityMaid maid) {
        return ACTIVE.containsKey(maid);
    }

    static void advance(BackgroundContext ctx) {
        var maid = ctx.maid();
        var server = ctx.level().getServer();
        var goal = ctx.goal().id();
        if (!ctx.owner().mayBuild() || !GroupTeamDelegation.permitsLocationOuting(server, goal, maid.getUUID())
                || GroupTeamDelegation.isSupplyWorker(server, goal, maid.getUUID())) return;
        var retry = SEAT_RETRIES.get(maid);
        if (retry != null && !goal.equals(retry.goal())) {
            SEAT_RETRIES.remove(maid);
            retry = null;
        }
        if (retry != null && ctx.now() < retry.retryAt()) return;
        if (AgentDecisionLoop.isBusy(ctx) || AgentGoalService.hasRunningNavigation(server, maid.getUUID(), goal)
                || AgentGoalService.externalNavigationBusy(server, maid.getUUID(), goal)
                || workerInterruption(maid) != null || maid.isPassenger()
                || !maid.onGround() || maid.isInLiquid()) return;
        String order = ctx.goal().teamOrderPrefix();
        if (ACTIVE.values().stream().anyMatch(run -> run.level.getServer() == server && run.order.equals(order))) return;
        var wanted = ctx.goal().contract().requirements().getFirst().storedEnchantments();
        if (!wanted.isEmpty()) {
            var check = SUPPLY_CHECKS.get(maid);
            if (check != null && goal.equals(check.goal()) && ctx.now() < check.retryAt()) return;
            var data = AgentGoalSavedData.get(server);
            var pending = data.pendingFishingDrop(order);
            if (pending != null && data.permitsFishingStock(order, maid.getUUID())) {
                recoverFishingDrop(ctx, pending);
                SUPPLY_CHECKS.put(maid, new SupplyCheck(goal, ctx.now() + 20));
                return;
            }
            if (AgentFishingBookSupply.advance(ctx, wanted)) {
                SUPPLY_CHECKS.put(maid, new SupplyCheck(goal, ctx.now() + 100));
                return;
            }
            SUPPLY_CHECKS.remove(maid);
        }
        // TLM's ride scheduler dismounts work-point tasks during idle and rest.
        if (!workShift(maid, ctx.level())) return;
        var task = TaskManager.findTask(TaskFishing.UID).orElse(null);
        if (!(task instanceof TaskFishing fishing) || !hasRod(maid)) {
            fail(ctx, "fishing_rod_or_task_unavailable");
            return;
        }
        var rejected = new HashSet<BlockPos>();
        if (retry != null && retry.shore() != null && ctx.now() < retry.shoreUntil()) rejected.add(retry.shore());
        while (rejected.size() < 6) {
            var site = AgentFishingSite.find(ctx, rejected);
            if (site == null) break;
            if (!site.shore().equals(maid.blockPosition())) {
                var navigation = AgentGoalService.navigateTeamSurfaceSegment(ctx, site.shore(), false);
                if (navigation.ok() || "external_navigation".equals(navigation.reason())) return;
                rejected.add(site.shore());
                continue;
            }
            var run = new AgentNativeFishing(ctx, site);
            String failure = run.mount(ctx, fishing);
            if (failure != null) waitForSeat(ctx, site.shore(), failure);
            return;
        }
        if (retry == null || retry.shore() == null || ctx.now() >= retry.shoreUntil()) {
            waitForSeat(ctx, null, "fishing_no_safe_open_water");
        }
    }

    private static void waitForSeat(BackgroundContext ctx, BlockPos shore, String reason) {
        var previous = SEAT_RETRIES.put(ctx.maid(), new SeatRetry(ctx.goal().id(), shore, reason,
                ctx.now() + SEAT_RETRY_TICKS, ctx.now() + FAILED_SHORE_TICKS));
        if (previous == null || !previous.goal().equals(ctx.goal().id()) || !previous.reason().equals(reason)) {
            audit(ctx.maid(), ctx.goal().id(), "fishing_waiting", reason + " shore=" + shore);
        }
    }

    private String mount(BackgroundContext ctx, TaskFishing task) {
        var maid = ctx.maid();
        if (maid.fishing != null) return "fishing_other_hook";
        if (!AgentFishingSite.safeShore(ctx, site.shore())) return "fishing_approach_unsafe";
        seat = site.seat() == null ? site.placeBoat(ctx, session) : site.seat();
        if (seat == null) return "fishing_boat_launch_unavailable";
        boolean chair = seat instanceof EntityChair;
        if (chair && (maid.distanceToSqr(seat) > 4 || !maid.hasLineOfSight(seat))) return "fishing_chair_out_of_reach";
        var token = new CompoundTag();
        token.putUUID("session", session);
        token.putUUID("seat", seat.getUUID());
        token.putString("goal", goal);
        token.putLong("shore", site.shore().asLong());
        maid.getPersistentData().put(SESSION, token);
        String failure = !AgentFishingSite.vacant(seat) ? "fishing_seat_occupied"
                : AgentFishingSite.landingProblem(ctx, seat, site.shore());
        if (failure == null && !maid.startRiding(seat, chair)) failure = "fishing_mount_refused";
        if (failure == null && !equip(maid, token)) failure = "fishing_rod_equip_failed";
        if (failure != null) {
            restore(maid, seat);
            return failure;
        }
        ACTIVE.put(maid, this);
        maid.setTask(task);
        audit(maid, goal, "fishing_started", session + " seat=" + seat.getUUID()
                + " seat_pos=" + seat.blockPosition() + " approach=" + site.shore());
        if (cast(ctx)) return null;
        close(maid, "cast_denied");
        return "fishing_cast_denied";
    }

    private static boolean hasRod(EntityMaid maid) {
        return NATIVE.isFishingRod(maid.getMainHandItem()) || rodSlot(maid) >= 0;
    }

    private static int rodSlot(EntityMaid maid) {
        var bag = maid.getAvailableBackpackInv();
        if (bag == null) return -1;
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            if (NATIVE.isFishingRod(bag.getStackInSlot(slot))) return slot;
        }
        return -1;
    }

    private boolean equip(EntityMaid maid, CompoundTag token) {
        if (NATIVE.isFishingRod(maid.getMainHandItem())) {
            rod = maid.getMainHandItem();
            return true;
        }
        int slot = rodSlot(maid);
        if (slot < 0) return false;
        var bag = maid.getAvailableBackpackInv();
        var hand = maid.getMainHandItem();
        var backpackRod = bag.getStackInSlot(slot);
        token.putInt("rod_slot", slot);
        token.put("rod", backpackRod.save(level.registryAccess()));
        token.put("hand", hand.saveOptional(level.registryAccess()));
        bag.setStackInSlot(slot, hand);
        maid.setItemSlot(EquipmentSlot.MAINHAND, backpackRod);
        rod = maid.getMainHandItem();
        return true;
    }

    private boolean cast(BackgroundContext ctx) {
        var maid = ctx.maid();
        if (maid.fishing != null) return false;
        if (!withinCastReach(ctx, castWater) || !AgentFishingSite.clearCast(ctx, maid.getEyePosition(), castWater)) {
            castWater = AgentFishingSite.findCast(ctx, seat.blockPosition(), maid.getEyePosition(),
                    pos -> withinCastReach(ctx, pos));
            if (castWater == null) return false;
        }
        var center = Vec3.atCenterOf(castWater);
        hook = NATIVE.getFishingHook(maid, level, rod, center);
        if (!level.addFreshEntity(hook)) {
            hook.discard();
            return false;
        }
        activity.cast(level.getGameTime());
        pityCandidate = ItemStack.EMPTY;
        maid.swing(InteractionHand.MAIN_HAND);
        maid.getLookControl().setLookAt(center);
        level.playSound(null, maid.getX(), maid.getY(), maid.getZ(), SoundEvents.FISHING_BOBBER_THROW,
                SoundSource.NEUTRAL, 0.5F, 1.0F);
        audit(maid, goal, "fishing_cast", session + " hook=" + hook.getUUID() + " water=" + castWater.asLong());
        return true;
    }

    private boolean withinCastReach(BackgroundContext ctx, BlockPos water) {
        var maid = ctx.maid();
        return Vec3.atCenterOf(water).distanceToSqr(maid.position()) < 64
                && NATIVE.suitableFishingHook(maid, level, rod, water);
    }

    static void tick(EntityMaid maid) {
        var run = ACTIVE.get(maid);
        if (run != null) run.step(maid);
        else if (readSession(maid) != null && maid.level() instanceof ServerLevel level) {
            var token = maid.getPersistentData().getCompound(SESSION);
            Entity seat = maid.getVehicle();
            if (seat == null && token.hasUUID("seat")) seat = level.getEntity(token.getUUID("seat"));
            restore(maid, seat);
        }
    }

    private static String workerInterruption(EntityMaid maid) {
        if (!maid.isAlive() || maid.isRemoved()) return "fishing_worker_unavailable";
        if (maid.isOrderedToSit()) return "fishing_worker_sitting";
        if (maid.isHomeModeEnable()) return "fishing_worker_home_mode";
        if (maid.isSleeping()) return "fishing_worker_sleeping";
        if (maid.isUnderWater() || maid.getSwimManager().isGoingToBreath()) return "fishing_worker_needs_air";
        if (maid.getTarget() != null && maid.getTarget().isAlive()) return "fishing_worker_in_combat";
        return null;
    }

    private static boolean workShift(EntityMaid maid, ServerLevel level) {
        int dayTick = Math.floorMod(level.getDayTime(), 24_000);
        return Activity.WORK.equals(maid.getBrain().getSchedule().getActivityAt(dayTick));
    }

    private String authorizationProblem(EntityMaid maid, BackgroundContext ctx) {
        if (maid.level() != level) return "fishing_worker_changed_level";
        if (!seat.isAlive()) return "fishing_seat_removed";
        if (maid.getVehicle() != seat) {
            return workShift(maid, level) ? "fishing_worker_dismounted" : "fishing_schedule_paused";
        }
        if (!workShift(maid, level)) return "fishing_schedule_paused";
        if (seat.getPassengers().size() != 1) return "fishing_seat_shared";
        if (!(maid.getTask() instanceof TaskFishing) || !session.equals(readSession(maid))) {
            return "fishing_task_lease_lost";
        }
        if (maid.fishing != hook && (maid.fishing != null || hook == null || !hook.isRemoved())) {
            return "fishing_hook_lease_lost";
        }
        String workerProblem = workerInterruption(maid);
        if (workerProblem != null) return workerProblem;
        if (ctx == null || ctx.maid() != maid) return "fishing_goal_context_unavailable";
        if (!ctx.owner().mayBuild()
                || !GroupTeamDelegation.permitsLocationOuting(level.getServer(), goal, maid.getUUID())) {
            return "fishing_outing_permission_lost";
        }
        if (!AgentFishingSite.permitted(ctx, seat.blockPosition())) return "fishing_seat_permission_lost";
        if (AgentDecisionLoop.isBusy(ctx)) return "fishing_worker_busy";
        return AgentFishingSite.landingProblem(ctx, seat, site.shore());
    }

    private BackgroundContext authorized(EntityMaid maid) {
        var ctx = AgentGoalService.backgroundContext(level.getServer(), maid.getUUID(), goal).orElse(null);
        return authorizationProblem(maid, ctx) == null ? ctx : null;
    }

    private void step(EntityMaid maid) {
        var ctx = AgentGoalService.backgroundContext(level.getServer(), maid.getUUID(), goal).orElse(null);
        String interruption = authorizationProblem(maid, ctx);
        if ("fishing_landing_occupied".equals(interruption)) {
            if (!landingOccupied) {
                landingOccupied = true;
                audit(maid, goal, "fishing_waiting", interruption + " shore=" + site.shore());
            }
            return;
        }
        if (landingOccupied && interruption == null) {
            landingOccupied = false;
            audit(maid, goal, "fishing_landing_clear", "shore=" + site.shore());
        }
        if (interruption != null) {
            if (ctx != null && !"fishing_schedule_paused".equals(interruption)) {
                waitForSeat(ctx, site.shore(), interruption);
            }
            close(maid, interruption);
            return;
        }
        if (hook.isRemoved()) {
            collect(maid);
            if (bookOrder() && !AgentGoalService.teamReturnReady(ctx.goal(), maid)) {
                AgentFishingAnvil.combine(ctx, requirement.storedEnchantments());
            }
            if (AgentGoalService.teamReturnReady(ctx.goal(), maid)) {
                close(maid, "fishing_cargo_ready");
                return;
            }
            if (bookOrder() && AgentFishingBookSupply.needsAnvil(ctx, requirement.storedEnchantments())) {
                close(maid, "fishing_anvil_needed");
                return;
            }
            if ((!bookOrder() && ctx.now() - started >= MAX_SESSION_TICKS) || !NATIVE.isFishingRod(maid.getMainHandItem())) {
                close(maid, "fishing_session_finished");
            } else if (workShift(maid, level) && !cast(ctx)) {
                waitForSeat(ctx, site.shore(), "fishing_recast_denied");
                close(maid, "fishing_recast_denied");
            }
            return;
        }
        if (maid.getMainHandItem() != rod || !NATIVE.isFishingRod(rod) || hook.getMaidOwner() != maid
                || !AgentFishingSite.permitted(ctx, hook.blockPosition()) || hook.distanceToSqr(maid) >= 256
                || level.getGameTime() - activity.castAt() >= MAX_CAST_TICKS) {
            close(maid, "fishing_cast_interrupted");
            return;
        }
        if (workShift(maid, level) && effectiveWater(ctx)) {
            activity.observedFishingTick();
            if (bookOrder() && AgentFriendlyEncounter.enabled(level)) {
                AgentGoalSavedData.get(level.getServer()).recordFishingTick(order, ctx.now());
            }
        }
    }

    private boolean effectiveWater(BackgroundContext ctx) {
        var fluid = level.getFluidState(hook.blockPosition());
        return hook.isOpenWaterFishing() && fluid.is(FluidTags.WATER)
                && (!bookOrder() || fluid.isSource() && AgentFishingSite.openWater(ctx, castWater));
    }

    public static void listen() {
        if (listening) return;
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, MaidFishedEvent.class, AgentNativeFishing::reeling);
        NeoForge.EVENT_BUS.addListener(EntityLeaveLevelEvent.class, AgentNativeFishing::entityLeft);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, MaidPickupEvent.ItemResultPre.class, event -> {
            if (event.getEntityItem().getPersistentData().contains(BOOK_DROP)) {
                event.setCanPickup(false);
                event.setCanceled(true);
            }
        });
        NeoForge.EVENT_BUS.addListener(EntityJoinLevelEvent.class, event -> {
            if (event.getLevel() instanceof ServerLevel && event.getEntity() instanceof ItemEntity drop) {
                var tag = drop.getPersistentData().getCompound(BOOK_DROP);
                if (tag.hasUUID("owner") && !tag.getBoolean("ashore")) stash(drop, tag);
            }
        });
        listening = true;
    }

    private static void entityLeft(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel)) return;
        if (event.getEntity() instanceof EntityMaid maid) {
            var run = ACTIVE.get(maid);
            if (run != null) run.close(maid, "fishing_worker_left_level");
        }
    }

    private static void reeling(MaidFishedEvent event) {
        var maid = event.getMaid();
        var run = ACTIVE.get(maid);
        if (run == null || run.hook != event.getHook()) return;
        var ctx = run.authorized(maid);
        if (ctx == null || !workShift(maid, run.level) || maid.getMainHandItem() != run.rod || run.hook.getMaidOwner() != maid
                || run.activity.effectiveWaterTicks() == 0 || !run.hook.isOpenWaterFishing()
                || !AgentFishingSite.openWater(ctx, run.castWater) || run.bookOrder() && !run.effectiveWater(ctx)) {
            event.setCanceled(true);
            if (run.bookOrder()) run.pityPending(maid, null, "native_reel_denied");
            audit(maid, run.goal, "fishing_reel_denied", run.session + " hook=" + run.hook.getUUID());
            return;
        }
        run.activity.reeled(run.hook.getUUID(), run.level.getGameTime());
    }

    /** Limits the loot adjustment to the original TLM retrieve call. */
    public static List<ItemStack> nativeLoot(EntityMaid maid, UUID hook, Supplier<List<ItemStack>> roll) {
        var run = maid == null ? null : ACTIVE.get(maid);
        if (run == null || !run.bookOrder() || run.hook == null || !hook.equals(run.hook.getUUID())) return roll.get();
        run.rollingNativeLoot = true;
        try {
            return roll.get();
        } finally {
            run.rollingNativeLoot = false;
        }
    }

    /** Adjusts the single base roll before NeoForge applies its loot modifiers. */
    public static void adjustNativeLoot(net.minecraft.resources.ResourceLocation table, List<ItemStack> loot,
                                        LootContext context) {
        if (!BuiltInLootTables.FISHING.location().equals(table)
                || !(context.getParamOrNull(LootContextParams.THIS_ENTITY) instanceof MaidFishingHook hook)) return;
        var maid = hook.getMaidOwner();
        var run = ACTIVE.get(maid);
        if (run == null || !run.bookOrder() || !run.rollingNativeLoot) return;
        var data = AgentGoalSavedData.get(run.level.getServer());
        if (!data.fishingPityReady(run.order) || !data.permitsFishingStock(run.order, maid.getUUID())) return;
        if (run.hook != hook || run.level != context.getLevel()
                || context.getParamOrNull(LootContextParams.TOOL) != run.rod) {
            run.pityPending(maid, null, "native_loot_lease_mismatch");
            return;
        }
        var ctx = run.authorized(maid);
        if (ctx == null) {
            run.pityPending(maid, null, "fishing_authorization_lost");
            return;
        }
        if (run.activity.effectiveWaterTicks() == 0 || !run.effectiveWater(ctx)) {
            run.pityPending(maid, null, "fishing_water_ineligible");
            return;
        }
        if (!AgentFriendlyEncounter.enabled(run.level)) {
            run.pityPending(maid, null, "friendly_resources_disabled");
            return;
        }
        if (loot.stream().anyMatch(run.requirement::matches)) return;
        var bag = maid.getAvailableBackpackInv();
        if (bag == null) {
            run.pityPending(maid, ctx.owner(), "backpack_unavailable");
            return;
        }
        var candidate = AgentFishingBookLoot.candidate(context, run.requirement.storedEnchantments(),
                AgentExactBookCargo.committed(maid, run.goal));
        if (candidate.isEmpty()) {
            if (!AgentFishingBookLoot.provesBookPath(context)) {
                run.pityPending(maid, ctx.owner(), "no_proven_fishing_book");
            }
            return;
        }
        if (loot.stream().anyMatch(stack -> ItemStack.isSameItemSameComponents(stack, candidate))) return;
        if (!run.canKeep(maid, candidate, true)) {
            run.pityPending(maid, ctx.owner(), "backpack_full");
            return;
        }
        loot.clear();
        loot.add(candidate);
        run.pityCandidate = candidate.copy();
    }

    private void pityPending(EntityMaid maid, ServerPlayer owner, String reason) {
        var data = AgentGoalSavedData.get(level.getServer());
        if (!data.markFishingPityRefusal(order, reason)) return;
        audit(maid, goal, "fishing_pity_pending", reason);
        if (owner == null) return;
        if ("no_proven_fishing_book".equals(reason)) {
            owner.displayClientMessage(Component.translatable("message.huhutalk.team.fishing_pity_pending"), false);
        } else if ("backpack_full".equals(reason) || "backpack_unavailable".equals(reason)) {
            owner.displayClientMessage(Component.translatable("message.huhutalk.team.fishing_book_backpack_full"), false);
        }
    }

    private boolean canKeep(EntityMaid maid, ItemStack stack, boolean material) {
        var bag = maid.getAvailableBackpackInv();
        if (bag == null || !ItemHandlerHelper.insertItemStacked(bag, stack.copy(), true).isEmpty()) return false;
        int empty = 0;
        int unstacked = stack.getCount();
        for (int slot = 0; slot < bag.getSlots(); slot++) {
            var held = bag.getStackInSlot(slot);
            if (held.isEmpty()) empty++;
            else if (ItemStack.isSameItemSameComponents(held, stack)) {
                unstacked -= stack.getCount() - bag.insertItem(slot, stack.copy(), true).getCount();
            }
        }
        if (unstacked <= 0) return true;
        var token = maid.getPersistentData().getCompound(SESSION);
        int reserve = token.contains("rod_slot") && token.getCompound("hand").isEmpty() ? 1 : 0;
        if (seat instanceof Boat && seat.getPersistentData().hasUUID(SESSION)) reserve++;
        // Small backpacks keep their free slots for the actual book inputs.
        if (!material) reserve += bag.getSlots() <= 6 ? bag.getSlots() : 2;
        return empty > reserve;
    }

    private static void stash(ItemEntity drop, CompoundTag tag) {
        var shore = BlockPos.of(tag.getLong("shore"));
        drop.setPos(shore.getX() + 0.5, shore.getY() + 0.2, shore.getZ() + 0.5);
        drop.setDeltaMovement(Vec3.ZERO);
        drop.setNoPickUpDelay();
        drop.setUnlimitedLifetime();
        drop.setTarget(tag.getUUID("owner"));
        tag.putBoolean("ashore", true);
        drop.getPersistentData().put(BOOK_DROP, tag);
    }

    private static void recoverFishingDrop(BackgroundContext ctx, UUID pending) {
        if (!(ctx.level().getEntity(pending) instanceof ItemEntity drop) || !drop.isAlive()) return;
        var tag = drop.getPersistentData().getCompound(BOOK_DROP);
        var maid = ctx.maid();
        String goal = ctx.goal().id();
        if (!tag.getString("goal").startsWith(ctx.goal().teamOrderPrefix()) || !tag.getBoolean("ashore")
                || !AgentFishingSite.permitted(ctx, drop.blockPosition())) return;
        var shore = BlockPos.of(tag.getLong("shore"));
        if (maid.distanceToSqr(drop) > 4) {
            AgentGoalService.navigateTeamSurfaceSegment(ctx, shore, false);
            return;
        }
        var bag = maid.getAvailableBackpackInv();
        var stack = drop.getItem().copy();
        if (bag == null || !ItemHandlerHelper.insertItemStacked(bag, stack.copy(), true).isEmpty()) return;
        AgentExactBookCargo.capture(maid, goal);
        int before = AgentGoalDelivery.count(bag, held -> ItemStack.isSameItemSameComponents(held, stack));
        drop.getPersistentData().remove(BOOK_DROP);
        maid.pickupItem(drop, false);
        int after = AgentGoalDelivery.count(bag, held -> ItemStack.isSameItemSameComponents(held, stack));
        if (!drop.isRemoved() || after - before != stack.getCount()) {
            if (drop.isAlive()) stash(drop, tag);
            return;
        }
        AgentExactBookCargo.received(maid, goal, stack);
        AgentGoalSavedData.get(ctx.level().getServer()).collectFishingDrop(ctx.goal().teamOrderPrefix(), pending,
                ctx.goal().contract().requirements().getFirst().matches(stack));
        audit(maid, goal, "fishing_material_recovered", pending + " " + stack.save(ctx.level().registryAccess()));
    }

    /** Called only after TLM's fishing spawn call successfully adds the entity to the level. */
    public static void observeNativeSpawn(EntityMaid maid, UUID hook, Entity entity) {
        if (maid == null || entity.level().isClientSide()) return;
        var run = ACTIVE.get(maid);
        if (run == null || entity.level() != run.level) return;
        long tick = run.level.getGameTime();
        if (!run.activity.isRetrieval(hook, tick)) return;
        run.activity.observeSpawn(hook, tick, entity);
        if (!run.bookOrder()) return;
        if (entity instanceof ItemEntity drop && maid.getOwnerUUID() != null) {
            var tag = new CompoundTag();
            tag.putUUID("owner", maid.getOwnerUUID());
            tag.putLong("shore", run.site.shore().asLong());
            tag.putString("goal", run.goal);
            if (!run.pityCandidate.isEmpty() && ItemStack.matches(run.pityCandidate, drop.getItem())) {
                AgentGoalSavedData.get(run.level.getServer()).holdFishingDrop(run.order, maid.getUUID(), drop.getUUID());
            }
            drop.getPersistentData().put(BOOK_DROP, tag);
            drop.setNeverPickUp();
        }
        if (entity instanceof ExperienceOrb orb && AgentFishingAnvil.receiveOrb(maid, run.order, orb)) {
            audit(maid, run.goal, "fishing_experience", "hook=" + hook + " orb=" + orb.getUUID() + " points=" + orb.getValue());
        }
    }

    private void collect(EntityMaid maid) {
        var result = activity.takeRetrieval();
        if (result == null) return;
        var receipt = new JsonObject();
        receipt.addProperty("session", session.toString());
        receipt.addProperty("hook", result.hook().toString());
        receipt.addProperty("effective_water_ticks", result.effectiveWaterTicks());
        if (bookOrder()) receipt.addProperty("order_effective_water_ticks",
                AgentGoalSavedData.get(level.getServer()).fishingTicks(order));
        receipt.addProperty("item", item);
        int before = AgentGoalDelivery.countTeamCargo(maid, requirement);
        var drops = new com.google.gson.JsonArray();
        int earned = 0;
        for (var drop : result.drops()) {
            if (!drop.isAlive() || level.getEntity(drop.getUUID()) != drop) continue;
            if (!bookOrder() && maid.distanceToSqr(drop) > 4) continue;
            var row = new JsonObject();
            row.addProperty("entity", drop.getUUID().toString());
            String dropItem = BuiltInRegistries.ITEM.getKey(drop.getItem().getItem()).toString();
            row.addProperty("item", dropItem);
            var catchStack = drop.getItem().copy();
            int count = catchStack.getCount();
            row.addProperty("native_count", count);
            var levels = AgentFishingAnvil.stored(drop.getItem());
            if (!levels.isEmpty()) {
                var stored = new JsonObject();
                levels.forEach(stored::addProperty);
                row.add("stored_enchantments", stored);
            }
            boolean matches = requirement.matches(drop.getItem());
            int stock = AgentGoalDelivery.countTeamCargo(maid, requirement);
            var tag = drop.getPersistentData().getCompound(BOOK_DROP);
            boolean material = matches || AgentFishingAnvil.isMaterial(levels, requirement.storedEnchantments());
            int sameBefore = 0;
            if (bookOrder() && material && maid.getAvailableBackpackInv() != null) {
                AgentExactBookCargo.capture(maid, goal);
                sameBefore = AgentGoalDelivery.count(maid.getAvailableBackpackInv(),
                        stack -> ItemStack.isSameItemSameComponents(stack, catchStack));
            }
            if (maid.distanceToSqr(drop) <= 4 && (!bookOrder() || canKeep(maid, catchStack, material))) {
                if (tag.hasUUID("owner")) {
                    drop.getPersistentData().remove(BOOK_DROP);
                    drop.setNoPickUpDelay();
                }
                maid.pickupItem(drop, false);
            }
            int left = drop.isRemoved() ? 0 : drop.getItem().getCount();
            int gain = AgentGoalDelivery.countTeamCargo(maid, requirement) - stock;
            if (matches && gain > 0 && gain == count - left) earned += gain;
            if (bookOrder() && material) {
                int inserted = AgentGoalDelivery.count(maid.getAvailableBackpackInv(),
                        stack -> ItemStack.isSameItemSameComponents(stack, catchStack)) - sameBefore;
                if (inserted > 0 && inserted == count - left) {
                    AgentExactBookCargo.received(maid, goal, catchStack.copyWithCount(inserted));
                    var data = AgentGoalSavedData.get(level.getServer());
                    data.holdFishingStock(order, maid.getUUID());
                    row.addProperty("order_material_collected", inserted);
                    row.addProperty("components", catchStack.save(level.registryAccess()).toString());
                    row.addProperty("same_components_before", sameBefore);
                }
                if (!pityCandidate.isEmpty() && ItemStack.matches(pityCandidate, catchStack)) {
                    var data = AgentGoalSavedData.get(level.getServer());
                    if (inserted == count && left == 0 && data.collectFishingDrop(order, drop.getUUID(), matches)) {
                        audit(maid, goal, "fishing_pity", "hook=" + result.hook() + " ticks=" + data.fishingTicks(order)
                                + " item=" + drop.getUUID() + " " + levels);
                    } else {
                        audit(maid, goal, "fishing_pity_pending", "native_book_not_collected item=" + drop.getUUID());
                    }
                    pityCandidate = ItemStack.EMPTY;
                }
            }
            if (left > 0 && tag.hasUUID("owner")) stash(drop, tag);
            row.addProperty("remaining", left);
            if (bookOrder()) {
                row.addProperty("backpack_collected", count - left);
                row.addProperty("ashore", left > 0 && tag.hasUUID("owner") ? left : 0);
            }
            row.addProperty("requested_stock_gain", gain);
            drops.add(row);
        }
        if (!pityCandidate.isEmpty()) pityPending(maid, null, "native_book_not_spawned");
        receipt.add("native_drops", drops);
        var experience = new com.google.gson.JsonArray();
        for (var spawn : result.experience()) {
            var row = new JsonObject();
            row.addProperty("entity", spawn.entity().toString());
            row.addProperty("value", spawn.value());
            experience.add(row);
        }
        receipt.add("native_experience_spawns", experience);
        receipt.addProperty("backpack_before", before);
        receipt.addProperty("backpack_after", AgentGoalDelivery.countTeamCargo(maid, requirement));
        receipt.addProperty("credited", earned);
        if (earned > 0) {
            var proof = new CompoundTag();
            proof.putString("goal", goal);
            proof.putInt("count", credited(maid, goal) + earned);
            maid.getPersistentData().put(CATCH, proof);
        }
        audit(maid, goal, "fishing_reel", receipt.toString());
    }

    static int credited(EntityMaid maid, String goal) {
        var proof = maid.getPersistentData().getCompound(CATCH);
        return goal.equals(proof.getString("goal")) ? proof.getInt("count") : 0;
    }

    private static void fail(BackgroundContext ctx, String reason) {
        audit(ctx.maid(), ctx.goal().id(), "fishing_unavailable", reason);
        AgentGoalService.stopTeamWorker(ctx.level().getServer(), ctx.maid().getUUID(), ctx.goal().id(), reason);
    }

    static void audit(EntityMaid maid, String goal, String action, String detail) {
        GroupTeamDelegation.recordReceipt(maid.getServer(), goal, maid.getUUID(), action, detail);
    }

    static void release(MinecraftServer server, AgentGoal goal, String reason) {
        SUPPLY_CHECKS.entrySet().removeIf(entry -> entry.getKey().getServer() == server
                && entry.getValue().goal().equals(goal.id()));
        SEAT_RETRIES.entrySet().removeIf(entry -> entry.getKey().getServer() == server
                && entry.getValue().goal().equals(goal.id()));
        for (var entry : List.copyOf(ACTIVE.entrySet())) {
            var run = entry.getValue();
            if (run.level.getServer() == server && run.goal.equals(goal.id())) run.close(entry.getKey(), reason);
        }
    }

    static void stop(MinecraftServer server) {
        SUPPLY_CHECKS.keySet().removeIf(maid -> maid.getServer() == server);
        SEAT_RETRIES.keySet().removeIf(maid -> maid.getServer() == server);
        for (var entry : List.copyOf(ACTIVE.entrySet())) {
            var run = entry.getValue();
            if (run.level.getServer() == server) run.close(entry.getKey(), "server_stopping");
        }
    }

    private void close(EntityMaid maid, String reason) {
        if (!ACTIVE.remove(maid, this)) return;
        if (bookOrder()) {
            var retrieval = activity.takeRetrieval();
            if (retrieval != null) for (var drop : retrieval.drops()) {
                var tag = drop.getPersistentData().getCompound(BOOK_DROP);
                if (drop.isAlive() && tag.hasUUID("owner")) stash(drop, tag);
            }
        }
        if (hook != null && !hook.isRemoved()) hook.discard();
        restore(maid, seat);
        GroupTeamDelegation.recordReceipt(level.getServer(), goal, maid.getUUID(), "fishing_restored",
                session + " " + reason + " task=" + maid.getTask().getUid());
    }

    private static UUID readSession(EntityMaid maid) {
        var token = maid.getPersistentData().getCompound(SESSION);
        return token.hasUUID("session") ? token.getUUID("session") : null;
    }

    private static void restore(EntityMaid maid, Entity seat) {
        var token = maid.getPersistentData().getCompound(SESSION);
        if (!token.hasUUID("session")) return;
        if (seat != null && token.hasUUID("seat") && token.getUUID("seat").equals(seat.getUUID())) {
            if (maid.getVehicle() == seat) {
                AgentFishingSite.faceShore(maid, seat, BlockPos.of(token.getLong("shore")));
                maid.stopRiding();
            }
            if (seat instanceof Boat boat && boat.isAlive() && !boat.isVehicle()
                    && boat.getPersistentData().hasUUID(SESSION)
                    && token.getUUID("session").equals(boat.getPersistentData().getUUID(SESSION))) {
                var recovered = new ItemStack(boat.getDropItem());
                var bag = maid.getAvailableBackpackInv();
                if (maid.isAlive() && bag != null && ItemHandlerHelper.insertItemStacked(bag, recovered, true).isEmpty()) {
                    var remaining = ItemHandlerHelper.insertItemStacked(bag, recovered, false);
                    if (remaining.isEmpty()) boat.discard();
                }
                boat.getPersistentData().remove(SESSION);
            }
        }
        restoreRod(maid, token);
        maid.getPersistentData().remove(SESSION);
        if (maid.getTask() instanceof TaskFishing) maid.setTask(TaskAutonomousWork.INSTANCE);
    }

    private static void restoreRod(EntityMaid maid, CompoundTag token) {
        var bag = maid.getAvailableBackpackInv();
        if (bag == null || !token.contains("rod_slot")) return;
        int slot = token.getInt("rod_slot");
        if (slot < 0 || slot >= bag.getSlots()) return;
        var original = ItemStack.parseOptional(maid.registryAccess(), token.getCompound("hand"));
        var current = maid.getMainHandItem();
        if (!current.isEmpty()) {
            var expected = ItemStack.parseOptional(maid.registryAccess(), token.getCompound("rod"));
            if (expected.isEmpty() || !NATIVE.isFishingRod(current)) return;
            expected.setDamageValue(current.getDamageValue());
            if (!ItemStack.matches(expected, current)) return;
        }
        var stowed = bag.getStackInSlot(slot);
        if (ItemStack.matches(original, stowed)) {
            maid.setItemSlot(EquipmentSlot.MAINHAND, stowed);
            bag.setStackInSlot(slot, current);
        } else if (original.isEmpty() && ItemHandlerHelper.insertItemStacked(bag, current, true).isEmpty()) {
            if (ItemHandlerHelper.insertItemStacked(bag, current, false).isEmpty()) {
                maid.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            }
        }
    }
}
