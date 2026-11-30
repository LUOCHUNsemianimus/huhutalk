package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.core.agent.AgentGoalService;
import com.huhutalk.core.move.MaidMoveData;
import com.huhutalk.core.social.WorldFactData;
import com.huhutalk.core.social.WorldFactData.Kind;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Normal gameplay sources for facts about the owner of a maid. */
public final class MaidWorldFactEvents {
    private static final int WITNESS_RADIUS = 24;
    private static final int CLEANUP_INTERVAL = 1200;

    private MaidWorldFactEvents() {}

    static void register(IEventBus bus) {
        bus.addListener(AdvancementEvent.AdvancementEarnEvent.class, MaidWorldFactEvents::advancement);
        bus.addListener(EventPriority.LOWEST, LivingDeathEvent.class, MaidWorldFactEvents::death);
        bus.addListener(LivingDamageEvent.Post.class, MaidWorldFactEvents::damage);
        bus.addListener(EntityLeaveLevelEvent.class, MaidWorldFactEvents::maidLeft);
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, MaidWorldFactEvents::ownerLoggedOut);
        bus.addListener(ServerTickEvent.Post.class, MaidWorldFactEvents::cleanup);
    }

    private static void advancement(AdvancementEvent.AdvancementEarnEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner && event.getAdvancement().value().display().isPresent()) {
            record(owner, Kind.ADVANCEMENT, event.getAdvancement().id());
        }
    }

    private static void death(LivingDeathEvent event) {
        if (!event.isCanceled() && event.getEntity() instanceof ServerPlayer owner) {
            recordDamage(owner, Kind.DEATH, event.getSource());
        }
    }

    private static void damage(LivingDamageEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer owner && event.getNewDamage() > 0) {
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
                        && MaidSpacePublishing.isEligible(maid)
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

    public static void sampleHome(MinecraftServer server, Entity maid, UUID ownerId, ServerPlayer owner,
                                  String observedHome, long now, long sampleInterval) {
        boolean canObserve = observedHome != null && owner != null && owner.isAlive() && !owner.isSpectator();
        WorldFactData.get(server).observeHome(ownerId, maid.getUUID(), maid.level().dimension().location(),
                canObserve ? observedHome : null,
                canObserve && MaidSpacePublishing.isOutsideObservedHome(owner, observedHome), now, sampleInterval);
    }

    private static void maidLeft(EntityLeaveLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && event.getEntity() instanceof EntityMaid maid
                && maid.getOwnerUUID() != null) {
            WorldFactData.get(level.getServer()).forgetHomeObservation(maid.getOwnerUUID(), maid.getUUID());
        }
    }

    private static void ownerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer owner) {
            WorldFactData.get(owner.serverLevel().getServer()).forgetOwnerHomeObservations(owner.getUUID());
        }
    }

    private static void cleanup(ServerTickEvent.Post event) {
        var server = event.getServer();
        long now = server.overworld().getGameTime();
        if (now % CLEANUP_INTERVAL == 0) WorldFactData.get(server).prune(now);
    }
}
