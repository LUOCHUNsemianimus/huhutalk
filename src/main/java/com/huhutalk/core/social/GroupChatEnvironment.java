package com.huhutalk.core.social;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/** Ephemeral actor context only. No coordinates, biome names, history or chunk loads. */
record GroupChatEnvironment(String weather, String daypart, boolean skyVisible, String dimension) {
    static final String NOTE = " Environment is optional local background for that maid only. Respect personality. Do not infer exposure, tasks or player location.";

    static String daypart(long time) {
        int tick = Math.floorMod(time, 24000);
        return tick < 6000 ? "MORNING" : tick < 12000 ? "AFTERNOON" :
                tick < 14000 ? "EVENING" : tick < 23000 ? "NIGHT" : "DAWN";
    }

    static GroupChatEnvironment read(GroupChatWorldSnapshot.ActorState state, Entity entity) {
        if (state == null || state.readiness() == GroupChatWorldSnapshot.Readiness.UNKNOWN
                || entity == null || !(entity instanceof com.huhutalk.common.StableIdProvider stable)
                || !state.actor().id().toString().equals(stable.getStableId())
                || !(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) return null;
        var pos = entity.blockPosition().above();
        if (!level.hasChunkAt(pos)) return null;
        String dimension = level.dimension() == Level.OVERWORLD ? "OVERWORLD"
                : level.dimension() == Level.NETHER ? "NETHER" : level.dimension() == Level.END ? "END" : "OTHER";
        if (level.dimension() != Level.OVERWORLD)
            return new GroupChatEnvironment("UNKNOWN","UNKNOWN",level.dimensionType().hasSkyLight() && level.canSeeSky(pos),dimension);
        // Global conditions, independent of local precipitation or shelter.
        String weather = level.isThundering() ? "THUNDER" : level.isRaining() ? "RAIN" : "CLEAR";
        return new GroupChatEnvironment(weather,daypart(level.getDayTime()),level.canSeeSky(pos),dimension);
    }
}
