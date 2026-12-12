package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.api.event.MaidPickupEvent;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.social.MaidLifeProfile;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.social.WorldFactData;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.social.WorldFactData.Kind;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.TickEvent;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Normal gameplay sources for facts about the owner of a maid. */
public final class MaidWorldFactEvents {
    private static final int WITNESS_RADIUS = 24;
    private static final int HOME_SAMPLE_INTERVAL = 200;
    private static final int CLEANUP_INTERVAL = 1200;

    private MaidWorldFactEvents() {}

    static void register(IEventBus bus) {
        bus.addListener(EventPriority.NORMAL, false, MaidPickupEvent.ItemResultPost.class, MaidWorldFactEvents::maidPickedUp);
        bus.addListener(EventPriority.NORMAL, false, AdvancementEvent.AdvancementEarnEvent.class, MaidWorldFactEvents::advancement);
        bus.addListener(EventPriority.LOWEST, false, LivingDeathEvent.class, MaidWorldFactEvents::death);
        bus.addListener(EventPriority.LOWEST, false, LivingDamageEvent.class, MaidWorldFactEvents::damage);
        bus.addListener(EventPriority.NORMAL, false, EntityLeaveLevelEvent.class, MaidWorldFactEvents::maidLeft);
        bus.addListener(EventPriority.NORMAL, false, EntityLeaveLevelEvent.class,
                com.huhutalk.core.social.GroupTeamDelegation::workerLeftLevel);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, MaidWorldFactEvents::ownerLoggedOut);
        bus.addListener(EventPriority.NORMAL, false, TickEvent.ServerTickEvent.class, MaidWorldFactEvents::tick);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerChangedDimensionEvent.class,
                event -> forgetOwner(event.getEntity()));
    }

    private static void maidPickedUp(MaidPickupEvent.ItemResultPost event) {
        var maid = event.getMaid();
        if (event.getPickupItem().isEmpty() || !(maid.level() instanceof ServerLevel level)
                || !(maid instanceof StableIdProvider identity)) return;
        SpaceService.recordMaidLifeEvent(level.getServer(), maid, maid.getOwnerUUID(), identity.getStableId(),
                MaidLifeProfile.Kind.ITEM_PICKED_UP, UUID.randomUUID().toString());
    }

    private static void advancement(AdvancementEvent.AdvancementEarnEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner && event.getAdvancement().getDisplay() != null) {
            record(owner, Kind.ADVANCEMENT, event.getAdvancement().getId());
        }
    }

    private static void death(LivingDeathEvent event) {
        if (!event.isCanceled() && event.getEntity() instanceof ServerPlayer owner) {
            recordDamage(owner, Kind.DEATH, event.getSource());
        }
    }

    private static void damage(LivingDamageEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner && event.getAmount() > 0) {
            recordDamage(owner, Kind.DANGER, event.getSource());
        }
    }

    private static void recordDamage(ServerPlayer owner, Kind kind, DamageSource source) {
        source.typeHolder().unwrapKey().ifPresent(type -> record(owner, kind, type.location()));
    }

    private static void record(ServerPlayer owner, Kind kind, ResourceLocation subject) {
        ServerLevel level = owner.serverLevel();
        MinecraftServer server = level.getServer();
        WorldFactData.get(server).recordIncident(owner.getUUID(), kind, server.overworld().getGameTime(),
                level.dimension().location(), owner.blockPosition(), subject, () -> witnesses(owner, level));
    }

    private static List<UUID> witnesses(ServerPlayer owner, ServerLevel level) {
        if (owner.isSpectator() || owner.isInvisible()) return List.of();
        var maids = level.getEntitiesOfClass(EntityMaid.class, owner.getBoundingBox().inflate(WITNESS_RADIUS),
                maid -> maid.isTame() && owner.getUUID().equals(maid.getOwnerUUID())
                        && MaidGroupChatMembers.isEligibleWorldMaid(maid)
                        && maid.distanceToSqr(owner) <= WITNESS_RADIUS * WITNESS_RADIUS
                        && accompanying(maid) && maid.hasLineOfSight(owner));
        return maids.stream().sorted(Comparator.<EntityMaid>comparingDouble(maid -> maid.distanceToSqr(owner))
                        .thenComparing(EntityMaid::getUUID))
                .limit(WorldFactData.MAX_WITNESSES).map(EntityMaid::getUUID).toList();
    }

    private static boolean accompanying(EntityMaid maid) {
        // TLM can clear WALK_TARGET while standing within following distance.
        return !maid.isHomeModeEnable() && !maid.isOrderedToSit() && !MaidMoveData.hasTarget(maid)
                && (AgentGoalService.isFollowingOwner(maid)
                    || (maid.canBrainMoving() && !AgentGoalService.hasActiveGoal(maid)));
    }

    private static void sampleHome(MinecraftServer server, Entity maid, UUID ownerId, ServerPlayer owner,
                                  String observedHome, long now, long sampleInterval) {
        boolean canObserve = observedHome != null && owner != null && owner.isAlive() && !owner.isSpectator()
                && !owner.isInvisible() && owner.level() == maid.level();
        WorldFactData.get(server).observeHome(ownerId, maid.getUUID(), maid.level().dimension().location(),
                canObserve ? observedHome : null,
                canObserve && MaidActivityObservation.isOutsideObservedHome(owner, observedHome), now, sampleInterval);
    }

    private static void maidLeft(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof EntityMaid maid
                && maid.getOwnerUUID() != null) {
            WorldFactData.get(level.getServer()).forgetHomeObservation(maid.getOwnerUUID(), maid.getUUID());
            SpaceService.forgetMaidLife(level.getServer(), maid);
        }
    }

    private static void ownerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        forgetOwner(event.getEntity());
    }

    private static void forgetOwner(Entity entity) {
        if (entity instanceof ServerPlayer owner) {
            WorldFactData.get(owner.serverLevel().getServer()).forgetOwnerHomeObservations(owner.getUUID());
        }
    }

    private static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var server = event.getServer();
        long now = server.overworld().getGameTime();
        if (now % HOME_SAMPLE_INTERVAL == 0) {
            for (ServerLevel level : server.getAllLevels()) {
                for (Entity entity : level.getAllEntities()) {
                    if (entity instanceof EntityMaid maid && MaidGroupChatMembers.isEligibleWorldMaid(maid)) {
                        UUID ownerId = maid.getOwnerUUID();
                        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
                        sampleHome(server, maid, ownerId, owner, MaidActivityObservation.observedHome(maid),
                                now, HOME_SAMPLE_INTERVAL);
                        SpaceService.observeMaidLife(server, maid);
                    }
                }
            }
        }
        if (now % CLEANUP_INTERVAL == 0) WorldFactData.get(server).prune(now);
    }
}
