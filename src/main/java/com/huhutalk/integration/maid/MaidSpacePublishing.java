package com.huhutalk.integration.maid;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.network.S2CMaidFramedSelfiePacket;
import com.huhutalk.network.ServerFeaturePayloads;
import com.huhutalk.network.transport.PacketDistributor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

public final class MaidSpacePublishing {
    private MaidSpacePublishing() {}

    public static boolean canCapture(ServerPlayer owner, Entity entity, String stableId,
                                     MaidSelfieFraming framing, boolean farm) {
        if (owner == null || owner.getServer() == null || !owner.isAlive()
                || owner.getServer().getPlayerList().getPlayer(owner.getUUID()) != owner
                || !ServerFeaturePayloads.supportsFramedSelfie(owner)
                || !(entity instanceof EntityMaid maid) || !maid.isAlive() || maid.isRemoved()
                || maid.level() != owner.level() || owner.level().getEntity(maid.getId()) != maid
                || !maid.isOwnedBy(owner) || !(maid instanceof StableIdProvider provider)
                || !stableId.equals(provider.getStableId())) return false;
        double range = framing.isGroupPhoto() ? MaidSelfieFraming.GROUP_MAX_DISTANCE : 64.0;
        return maid.distanceToSqr(owner) <= range * range
                && (!farm || framing == MaidSelfieFraming.GROUP && MaidSelfieFraming.nearFarmland(maid));
    }

    public static boolean request(ServerPlayer owner, Entity entity, String stableId,
                                  MaidSelfieFraming framing, int roll, boolean farm) {
        if (!canCapture(owner, entity, stableId, framing, farm)) return false;
        PacketDistributor.sendToPlayer(owner, new S2CMaidFramedSelfiePacket(stableId, entity.getId(),
                entity.getUUID(), owner.getUUID(), framing.id(), MaidSelfieFraming.clampRoll(roll), farm));
        return true;
    }
}
