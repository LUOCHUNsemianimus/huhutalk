package com.huhutalk.core.agent;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Timing and native reel observations shared by server-side fishing activity adapters. */
final class FishingActivitySession {
    record ExperienceSpawn(UUID entity, int value) {}
    record Retrieval(UUID hook, long effectiveWaterTicks, List<ItemEntity> drops, List<ExperienceSpawn> experience) {}

    private long castAt;
    private long effectiveWaterTicks;
    private UUID reeledHook;
    private long reeledAt;
    private final List<ItemEntity> drops = new ArrayList<>();
    private final List<ExperienceSpawn> experience = new ArrayList<>();

    void cast(long tick) {
        castAt = tick;
        effectiveWaterTicks = 0;
    }

    long castAt() {
        return castAt;
    }

    long effectiveWaterTicks() {
        return effectiveWaterTicks;
    }

    void observedFishingTick() {
        effectiveWaterTicks++;
    }

    void reeled(UUID hook, long tick) {
        reeledHook = hook;
        reeledAt = tick;
    }

    void observeSpawn(UUID hook, long tick, Entity entity) {
        if (!isRetrieval(hook, tick)) return;
        if (entity instanceof ItemEntity drop) drops.add(drop);
        if (entity instanceof ExperienceOrb orb) experience.add(new ExperienceSpawn(orb.getUUID(), orb.getValue()));
    }

    boolean isRetrieval(UUID hook, long tick) {
        return hook.equals(reeledHook) && tick == reeledAt;
    }

    Retrieval takeRetrieval() {
        if (reeledHook == null) return null;
        var result = new Retrieval(reeledHook, effectiveWaterTicks, List.copyOf(drops), List.copyOf(experience));
        reeledHook = null;
        drops.clear();
        experience.clear();
        return result;
    }
}
