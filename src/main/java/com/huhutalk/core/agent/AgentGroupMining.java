package com.huhutalk.core.agent;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.social.GroupActivity;
import com.huhutalk.integration.maid.MaidPicnicMovement;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.Set;

/** Agent goal and material query for the current miner in a committed group activity. */
public final class AgentGroupMining {
    private static final String ITEM = "minecraft:raw_iron";
    private final AgentGoal goal;
    private final AgentMaterialRun run;
    private static final WeakHashMap<EntityMaid, PassageWork> PASSAGES = new WeakHashMap<>();
    private record PassageWork(UUID activity, GroupActivity.DiamondStage stage, AgentIronReturnEgress egress) {}
    private final EntityMaid miner;
    private final ServerLevel level;
    private final Set<UUID> failedWoodDonors = new HashSet<>();
    private UUID woodDonor;
    private long woodHandoffDeadline;

    private AgentGroupMining(GroupActivity activity, GroupActivity.Member member, EntityMaid miner,
                             ServerLevel level) {
        this.miner = miner;
        this.level = level;
        goal = newGoal(activity, member, miner, level);
        var requirement = goal.contract().requirements().getFirst();
        run = new AgentMaterialRun(goal, new AgentMaterialRun.Order(requirement.itemId(), requirement.count(), null),
                level, miner, true, activity.mining().diamond() != null);
        if (activity.mining().diamond() != null) run.production().shareTrunksInExpedition(activity.plan().id());
    }

    public record Progress(int gained, BlockPos confirmedOre, String stopped) {}
    public record ExpeditionProgress(int produced, String report, BlockPos workTarget, BlockPos minedDiamond,
                                     boolean prepared, boolean crafted, String stopped, int workCompleted,
                                     int rejectedTargets, String lastRejection) {}

    // Keep EntityMaid-to-Entity verification in the optional maid integration path.
    static boolean isMining(EntityMaid maid) {
        return MaidPicnicMovement.isMining(maid);
    }

    public static boolean eligible(MinecraftServer server, Entity entity, GroupActivity.Original original) {
        return eligible(server, entity, original, false);
    }

    public static boolean eligible(MinecraftServer server, Entity entity, GroupActivity.Original original, boolean expedition) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || level.getServer() != server || !server.isSameThread() || !original.entity().equals(maid.getUUID())
                || !maid.isAlive() || maid.isRemoved() || !PhoneHelper.hasPhone(maid) || authorizedOwner(server, maid) == null) {
            return false;
        }
        var inventory = AgentCraftAction.backpack(maid);
        if (inventory == null) return false;
        if (!expedition) return AgentIronProduction.hasPick(maid, inventory, Blocks.IRON_ORE.defaultBlockState());
        return AgentIronProduction.hasPick(maid, inventory, Blocks.STONE.defaultBlockState())
                && (AgentResourceAction.toolAllowed(AgentResourceAction.Kind.LOG, maid.getMainHandItem(), Blocks.OAK_LOG.defaultBlockState())
                || AgentResourceAction.compatibleBackpackTool(maid, AgentResourceAction.Kind.LOG, Blocks.OAK_LOG.defaultBlockState()) != null)
                && !AgentIronProduction.hasPick(maid, inventory, Blocks.DIAMOND_ORE.defaultBlockState())
                && count(maid, Items.IRON_INGOT) == 0 && count(maid, Items.RAW_IRON) == 0 && count(maid, Items.DIAMOND) == 0;
    }

    public ExpeditionProgress tickExpedition(MinecraftServer server, GroupActivity activity, GroupActivity.Member member,
                                              long now) {
        var owner = authorizedOwner(server, miner);
        var production = run.production();
        String stopped = null;
        boolean prepared = false;
        boolean crafted = false;
        if (owner == null || !goal.id().equals(activity.plan().id().toString()) || miner.level() != level
                || !authorized(server, activity, member, miner)) {
            stopped = "mining_authorization_lost";
        } else if (!owner.mayBuild() || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || !level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) {
            stopped = "mining_world_rules_denied";
        } else if (production.expeditionNavigationReady(run, miner, goal, now, safe(miner))) {
            run.sharedPassageSupports(groupSupports(activity, level));
            switch (activity.mining().diamond().stage()) {
                case PREPARE_LEADER -> {
                    stopped = production.prepareExpeditionSupplies(run, miner, owner, goal, now,
                            missing -> obtainWood(server, activity, member, missing, now));
                    prepared = stopped == null && production.expeditionSuppliesReady(miner);
                }
                case ASSIGNED -> stopped = production.tick(run, miner, owner, goal, now);
                case CRAFT_PICK -> {
                    stopped = production.craftExpeditionPick(run, miner, owner, goal, now);
                    crafted = stopped == null && count(miner, Items.IRON_INGOT) == 0 && count(miner, Items.IRON_PICKAXE) == 1;
                }
                case FIND_DIAMOND -> stopped = production.tickDiamond(run, miner, owner, goal, now);
                default -> throw new IllegalStateException("Unexpected expedition work stage");
            }
        }
        if ((stopped != null || now % 100 == 0)
                && "diamond-coop".equals(System.getProperty("huhutalk.acceptanceProfile"))) {
            var receipt = production.receipt();
            receipt.remove("target");
            if (stopped != null) receipt.addProperty("stopped", stopped);
            AgentIronProduction.traceExpedition(goal, miner, "production", receipt.toString());
        }
        return new ExpeditionProgress(production.produced(), production.phase(), production.workTarget(),
                production.minedDiamond(), prepared, crafted, stopped, production.workCompleted(),
                production.rejectedTargets(), production.lastRejection());
    }

    private boolean obtainWood(MinecraftServer server, GroupActivity activity, GroupActivity.Member recipient,
                               int missing, long now) {
        if (!activity.plan().organizer().equals(recipient.scope()) || !rendezvousStand(miner, miner.blockPosition())) {
            return false;
        }
        UUID id = activity.plan().id();
        for (var member : activity.members()) {
            if (member.equals(recipient) || !member.scope().owner().equals(recipient.scope().owner())
                    || !(level.getEntity(member.original().entity()) instanceof EntityMaid donor)
                    || failedWoodDonors.contains(donor.getUUID()) || !authorized(server, activity, member, donor)
                    || donor.distanceToSqr(miner) > 24 * 24) continue;
            if (woodDonor != null && !woodDonor.equals(donor.getUUID())) continue;
            var inventory = AgentCraftAction.backpack(donor);
            if (inventory == null) continue;
            for (int slot = 0; slot < inventory.getSlots(); slot++) {
                var offered = inventory.getStackInSlot(slot).copy();
                boolean planks = offered.is(ItemTags.PLANKS);
                if (!planks && run.production().plankRecipe(offered) == null) continue;
                if (donor.distanceToSqr(miner) <= 9 && canHandoffAtCurrentStands(donor, miner)) {
                    int moved = AgentGoalDelivery.handoff(donor, miner,
                            stack -> ItemStack.isSameItemSameComponents(stack, offered), planks ? missing : 1);
                    if (moved > 0) {
                        var receipt = new com.google.gson.JsonObject();
                        receipt.addProperty("donor", donor.getUUID().toString());
                        receipt.addProperty("item", net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(offered.getItem()).toString());
                        receipt.addProperty("count", moved);
                        receipt.addProperty("leader_stand", miner.blockPosition().toShortString());
                        receipt.addProperty("donor_stand", donor.blockPosition().toShortString());
                        AgentIronProduction.traceExpedition(goal, miner, "wood_handoff", receipt.toString());
                        woodDonor = null;
                        return true;
                    }
                    continue;
                }
                if (woodDonor == null) {
                    woodDonor = donor.getUUID();
                    woodHandoffDeadline = now + 160;
                }
                if (now >= woodHandoffDeadline) break;
                if (MaidPicnicMovement.followingMiningLeg(donor, id) || !safe(donor)) return true;
                for (var offset : BlockPos.withinManhattan(miner.blockPosition(), 2, 1, 2)) {
                    if (offset.equals(miner.blockPosition()) || offset.equals(donor.blockPosition())
                            || offset.distSqr(miner.blockPosition()) > 6) continue;
                    var place = new GroupActivity.Place(level.dimension().location().toString(),
                            new GroupActivity.Block(offset.getX(), offset.getY(), offset.getZ()));
                    if (MaidPicnicMovement.walkToHandoff(donor, id, place)) return true;
                }
                break;
            }
            failedWoodDonors.add(donor.getUUID());
            woodDonor = null;
        }
        woodDonor = null;
        return false;
    }

    public static int handoff(MinecraftServer server, GroupActivity activity, GroupActivity.Member sender, Entity from,
                              GroupActivity.Member leader, Entity to, int remaining) {
        var diamond = activity.mining() == null ? null : activity.mining().diamond();
        if (diamond == null || diamond.stage() != GroupActivity.DiamondStage.HANDOFF || remaining != 3 - diamond.handedOver()
                || !activity.plan().organizer().equals(leader.scope()) || sender.equals(leader)
                || !authorized(server, activity, sender, from) || !authorized(server, activity, leader, to)
                || !(from instanceof EntityMaid source) || !(to instanceof EntityMaid target)
                || !sender.scope().owner().equals(leader.scope().owner()) || source.level() != target.level()
                || !canHandoffAtCurrentStands(source, target)
                || count(target, Items.IRON_INGOT) != 3 - remaining
                || count(source, Items.IRON_INGOT) != remaining) return 0;
        return AgentGoalDelivery.handoff(source, target, stack ->
                ItemStack.isSameItemSameComponents(stack, Items.IRON_INGOT.getDefaultInstance()), remaining);
    }

    public static boolean canHandoffAtCurrentStands(EntityMaid source, EntityMaid target) {
        return source.distanceToSqr(target) <= 25 && safeVisibleStands(source, target)
                && (source.distanceToSqr(target) <= 2.25
                    || rendezvousPath(source, target.blockPosition()) != null);
    }

    public static boolean safeVisibleStands(EntityMaid first, EntityMaid second) {
        if (first.level() != second.level() || !safe(first) || !safe(second)
                || !rendezvousStand(first, first.blockPosition()) || !rendezvousStand(second, second.blockPosition())
                || !AgentGoalDelivery.handoffVisible(first, second) || !second.hasLineOfSight(first)) return false;
        return first.level().clip(new net.minecraft.world.level.ClipContext(
                first.position().add(0, first.getBbHeight() / 2, 0),
                second.position().add(0, second.getBbHeight() / 2, 0),
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, first)).getType()
                == net.minecraft.world.phys.HitResult.Type.MISS;
    }

    public static boolean deliverDiamond(MinecraftServer server, GroupActivity activity, GroupActivity.Member leader, Entity entity) {
        var diamond = activity.mining() == null ? null : activity.mining().diamond();
        if (diamond == null || diamond.stage() != GroupActivity.DiamondStage.BRING_BACK
                || !activity.plan().organizer().equals(leader.scope()) || !authorized(server, activity, leader, entity)
                || !(entity instanceof EntityMaid maid)) return false;
        var owner = authorizedOwner(server, maid);
        var backpack = maid.getAvailableBackpackInv();
        return deliveryCamp(leader, owner, maid) && safe(maid) && owner.distanceToSqr(maid) <= 36
                && count(maid, Items.DIAMOND) == 1
                && owner.hasLineOfSight(maid) && backpack != null && AgentGoalDelivery.move(backpack,
                new PlayerMainInvWrapper(owner.getInventory()), stack -> stack.is(Items.DIAMOND), 1).count() == 1;
    }

    public static GroupActivity.Place deliveryApproach(MinecraftServer server, GroupActivity.Member leader, Entity entity) {
        if (!(entity instanceof EntityMaid maid)) return null;
        var owner = authorizedOwner(server, maid);
        return deliveryCamp(leader, owner, maid) ? MaidPicnicMovement.position(owner) : null;
    }

    private static boolean deliveryCamp(GroupActivity.Member leader, ServerPlayer owner, EntityMaid maid) {
        if (owner == null || owner.isSpectator() || owner.level() != maid.level()) return false;
        var camp = leader.original().position();
        var feet = camp.position();
        var start = new BlockPos(feet.x(), feet.y(), feet.z());
        return camp.dimension().equals(maid.level().dimension().location().toString())
                && owner.blockPosition().distSqr(start) <= 144
                && maid.blockPosition().distSqr(start) <= 144;
    }

    public static AgentGroupMining start(MinecraftServer server, GroupActivity activity, GroupActivity.Member member,
                                        Entity entity) {
        if (!authorized(server, activity, member, entity)
                || !(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)) return null;
        return new AgentGroupMining(activity, member, maid, level);
    }

    public Progress tick(MinecraftServer server, GroupActivity activity, GroupActivity.Member member,
                         int remaining, long now) {
        var owner = authorizedOwner(server, miner);
        if (owner == null || remaining <= 0 || !goal.id().equals(activity.plan().id().toString())
                || !authorized(server, activity, member, miner) || miner.level() != level) {
            return new Progress(0, null, "mining_authorization_lost");
        }
        if (!safe(miner)) return new Progress(0, run.confirmedOre(), null);
        int before = rawIron(miner);
        String stopped = run.tickGroupOre(miner, owner, goal, remaining, now);
        if (stopped != null && !run.groupOreRejection().isEmpty()) {
            stopped += "/last_rejection=" + run.groupOreRejection();
        }
        return new Progress(Math.min(remaining, Math.max(0, rawIron(miner) - before)), run.confirmedOre(), stopped);
    }

    public void pauseMovement() {
        if (run.production().expedition()) {
            run.production().expeditionNavigationReady(run, miner, goal,
                    level.getServer().overworld().getGameTime(), false);
        }
        run.resetApproach(miner);
    }

    public void close() { run.close(miner, "group_mining_return"); }

    public static boolean walkable(EntityMaid maid, BlockPos target) {
        return maid.level() instanceof ServerLevel level && AgentMaterialRun.pathTo(maid, level, target, true, true) != null;
    }

    public static boolean rendezvousStand(EntityMaid maid, BlockPos target) {
        if (!(maid.level() instanceof ServerLevel level)) return false;
        var owner = authorizedOwner(level.getServer(), maid);
        return owner != null && maid.isWithinRestriction(target) && level.mayInteract(owner, target)
                && (AgentScoutObservation.isUsableStand(level, target)
                    || target.equals(maid.blockPosition()) && AgentScoutObservation.MaidFooting.isGroundedStand(level, maid));
    }

    public static net.minecraft.world.level.pathfinder.Path rendezvousPath(EntityMaid maid, BlockPos target) {
        if (!rendezvousStand(maid, target) || !(maid.level() instanceof ServerLevel level)) return null;
        var path = AgentMaterialRun.pathTo(maid, level, target, true, true);
        var owner = authorizedOwner(level.getServer(), maid);
        return path != null && owner != null && AgentMaterialRun.reversible(level, path, maid)
                && AgentMaterialRun.interactionPathAllowed(level, maid, owner, path) ? path : null;
    }

    public record HandoffClearance(BlockPos cell, boolean cleared, String reason) {}

    /** Uses the same supported-step repair as the Agent's first-iron return. */
    public static HandoffClearance clearHandoffTread(MinecraftServer server, GroupActivity activity,
                                                   GroupActivity.Member member, Entity entity, List<BlockPos> exits,
                                                   Set<BlockPos> recordedSupports) {
        if (!(entity instanceof EntityMaid maid) || !(maid.level() instanceof ServerLevel level)
                || !movementAuthorized(server, activity, member, maid) || !safe(maid)
                || activity.mining().diamond() == null || exits.isEmpty()) return null;
        boolean active = activity.phase() == GroupActivity.Phase.ACTIVE
                && member.participation() == GroupActivity.Participation.ACTIVE;
        boolean returning = member.participation() == GroupActivity.Participation.RETURNING
                && switch (member.release()) {
                    case MINING_COMPLETE, MINING_STOPPED, EXPIRED, SCHEDULE_ENDED, SERVER_RELOADED -> true;
                    default -> false;
                };
        if (!active && !returning) return null;
        var owner = authorizedOwner(server, maid);
        if (owner == null || !owner.mayBuild() || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                || !level.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) return null;
        var id = activity.plan().id();
        if (MaidPicnicMovement.followingMiningLeg(maid, id)) {
            return new HandoffClearance(maid.blockPosition(), false, "egress_walking");
        }
        if (AgentAutonomousWork.hasActivePath(maid)
                || maid.getBrain().hasMemoryValue(net.minecraft.world.entity.ai.memory.MemoryModuleType.WALK_TARGET)) return null;
        var work = PASSAGES.get(maid);
        var stage = activity.mining().diamond().stage();
        if (work == null || !id.equals(work.activity()) || stage != work.stage()) {
            work = new PassageWork(id, stage, new AgentIronReturnEgress());
            PASSAGES.put(maid, work);
        }
        var egress = work.egress();
        long now = server.overworld().getGameTime();
        egress.settleStep(maid, now);
        var protectedSupports = groupSupports(activity, level);
        var decision = egress.next(exits, null, null, maid, level, owner, newGoal(activity, member, maid, level), now, false,
                pos -> recordedSupports.contains(pos) || protectedSupports.contains(pos));
        if (decision.path() != null) {
            var stand = decision.path().getTarget();
            var place = new GroupActivity.Place(level.dimension().location().toString(),
                    new GroupActivity.Block(stand.getX(), stand.getY(), stand.getZ()));
            if (!MaidPicnicMovement.walkToHandoff(maid, id, place)) {
                egress.settleStep(maid, now);
                return new HandoffClearance(stand, false, "egress_step_not_installed");
            }
            return new HandoffClearance(stand, false, decision.reason());
        }
        var reason = decision.reason();
        boolean edited = reason.equals("egress_cut") || reason.equals("egress_placed_support");
        if (reason.equals("egress_no_supported_route") || reason.equals("egress_edit_budget_exhausted")) {
            reason += "/support_item=" + AgentCraftAction.recoverySupportItem(maid)
                    + "/local_x_y_z=" + passageVoxels(level, maid.blockPosition());
        }
        return new HandoffClearance(maid.blockPosition(), edited, reason);
    }

    private static String passageVoxels(ServerLevel level, BlockPos feet) {
        var sample = new StringBuilder();
        for (int y = -1; y <= 2; y++) {
            if (y > -1) sample.append('/');
            for (int z = -1; z <= 1; z++) {
                if (z > -1) sample.append(',');
                for (int x = -1; x <= 1; x++) {
                    var state = AgentProductionRoute.loaded(level, feet.offset(x, y, z));
                    sample.append(state == null ? '?' : state.isAir() ? '.' : !state.getFluidState().isEmpty() ? '~'
                            : state.getDestroySpeed(level, feet.offset(x, y, z)) < 0 ? 'X' : '#');
                }
            }
        }
        return sample.toString();
    }

    private static Set<BlockPos> groupSupports(GroupActivity activity, ServerLevel level) {
        var supports = new HashSet<BlockPos>();
        for (var member : activity.members()) {
            for (var cell : activity.mining().trails().getOrDefault(member.scope().maidId(), List.of())) {
                supports.add(new BlockPos(cell.x(), cell.y() - 1, cell.z()));
            }
            var peer = level.getEntity(member.original().entity());
            if (peer != null && peer.onGround()) supports.add(peer.blockPosition().below());
        }
        return supports;
    }

    public static int rawIron(Entity entity) {
        return count(entity, Items.RAW_IRON);
    }

    public static int count(Entity entity, Item item) {
        if (!(entity instanceof EntityMaid maid)) return 0;
        var inventory = AgentCraftAction.backpack(maid);
        int count = 0;
        for (int i = 0; inventory != null && i < inventory.getSlots(); i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    private static boolean safe(EntityMaid maid) {
        return maid.onGround() && maid.hurtTime == 0 && !maid.isOnFire() && !maid.isInLiquid();
    }

    private static boolean authorized(MinecraftServer server, GroupActivity activity, GroupActivity.Member member,
                                      Entity entity) {
        return activity.phase() == GroupActivity.Phase.ACTIVE
                && member.participation() == GroupActivity.Participation.ACTIVE
                && entity instanceof EntityMaid maid && movementAuthorized(server, activity, member, maid);
    }

    private static boolean movementAuthorized(MinecraftServer server, GroupActivity activity,
                                              GroupActivity.Member member, EntityMaid maid) {
        return server.isSameThread() && activity.mining() != null && activity.mining().startedAt() >= 0
                && activity.members().contains(member) && maid.isAlive() && !maid.isRemoved()
                && member.original().entity().equals(maid.getUUID()) && maid instanceof StableIdProvider identity
                && member.scope().maidId().equals(identity.getStableId())
                && member.scope().owner().equals(maid.getOwnerUUID()) && authorizedOwner(server, maid) != null
                && PhoneHelper.hasPhone(maid) && activity.plan().id().equals(MaidPicnicMovement.pendingActivity(maid))
                && MaidPicnicMovement.isMining(maid)
                && MaidPicnicMovement.ownsMovement(maid)
                && !MaidPicnicMovement.hasNewPriority(maid, activity.plan().id(), member.original());
    }

    private static ServerPlayer authorizedOwner(MinecraftServer server, EntityMaid maid) {
        if (maid.getOwnerUUID() == null || !(maid.level() instanceof ServerLevel level) || level.getServer() != server) {
            return null;
        }
        var owner = server.getPlayerList().getPlayer(maid.getOwnerUUID());
        return owner != null && owner.isAlive() && maid.isOwnedBy(owner) ? owner : null;
    }

    private static AgentGoal newGoal(GroupActivity activity, GroupActivity.Member member, EntityMaid maid,
                                     ServerLevel level) {
        var start = member.original().position().position();
        boolean expedition = activity.mining().diamond() != null;
        boolean leader = activity.plan().organizer().equals(member.scope());
        String item = expedition ? (leader ? "minecraft:diamond" : "minecraft:iron_ingot") : ITEM;
        int amount = expedition && !leader ? 3 : activity.mining().cap();
        var order = new AgentMaterialRun.Order(item, amount, null);
        return AgentGoal.begin(activity.plan().id().toString(), member.scope().owner(), member.scope().maidId(),
                maid.getUUID(), level.dimension(), "group mining", activity.mining().startedAt(), order.contract(),
                AgentGoalProgress.Baseline.of(java.util.Map.of(item, expedition ? 0 : rawIron(maid))),
                new AgentGoal.Origin(level.dimension(), new BlockPos(start.x(), start.y(), start.z())),
                AgentGoal.PerceptionMode.UNLIMITED);
    }
}
