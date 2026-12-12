package com.huhutalk.integration.maid.client;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.network.AgentTaskSelfiePayloads;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;

public final class MaidSelfieClientHooks {
    private MaidSelfieClientHooks() {}

    public static boolean canPose(Minecraft mc, LivingEntity actor) {
        if (actor == null || mc.player == null || mc.level == null || actor.level() != mc.level
                || !eligible(actor.isAlive(), actor.isRemoved(), actor.isSpectator(),
                        actor.isInvisibleTo(mc.player), actor.isPassenger(), actor.isSleeping())) return false;
        var block = actor.blockPosition();
        return mc.level.hasChunkAt(block)
                && (mc.level.isOutsideBuildHeight(block.getY()) || mc.levelRenderer.isChunkCompiled(block));
    }

    public static boolean eligible(boolean alive, boolean removed, boolean spectator, boolean invisible,
                            boolean passenger, boolean sleeping) {
        return alive && !removed && !spectator && !invisible && !passenger && !sleeping;
    }

    public static java.util.List<EntityMaid> companions(Minecraft mc, LivingEntity subject) {
        LocalPlayer owner = mc.player;
        double ownerRange = com.huhutalk.common.voice.MaidSelfieFraming.GROUP_MAX_DISTANCE;
        double companionRange = 4.0;
        return subject.level().getEntitiesOfClass(EntityMaid.class, subject.getBoundingBox().inflate(companionRange),
                maid -> maid != subject && canPose(mc, maid) && !maid.isHomeModeEnable()
                        && !maid.isOrderedToSit() && !maid.isMaidInSittingPose() && maid.isOwnedBy(owner)
                        && maid.distanceToSqr(subject) <= companionRange * companionRange
                        && maid.distanceToSqr(owner) <= ownerRange * ownerRange).stream()
                .sorted(java.util.Comparator.<EntityMaid>comparingDouble(owner::distanceToSqr)
                        .thenComparingDouble(subject::distanceToSqr)
                        .thenComparing(Entity::getUUID)).limit(2).toList();
    }

    public static boolean matches(Entity entity, LocalPlayer owner, AgentTaskSelfiePayloads.Request request) {
        return matches(entity, owner, request.maid(), request.entityUuid());
    }

    public static boolean matches(Entity entity, LocalPlayer owner, String stableId, java.util.UUID uuid) {
        return entity instanceof EntityMaid maid && maid.isAlive() && !maid.isRemoved()
                && maid.level() == owner.level() && maid.distanceToSqr(owner) <= 64 * 64
                && maid.isOwnedBy(owner) && uuid.equals(maid.getUUID())
                && maid instanceof StableIdProvider provider && stableId.equals(provider.getStableId());
    }
}
