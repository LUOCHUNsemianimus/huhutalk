package com.huhutalk.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.storage.EntityStorage;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

public final class IronTransferStorageAccess {
    private IronTransferStorageAccess() {}

    @Mixin(ServerLevel.class)
    public interface Level {
        @Accessor("entityManager")
        PersistentEntitySectionManager<Entity> huhutalk$entityManager();
    }

    @Mixin(PersistentEntitySectionManager.class)
    public interface Sections {
        @Accessor("permanentStorage")
        EntityPersistentStorage<?> huhutalk$permanentStorage();
    }

    @Mixin(EntityStorage.class)
    public interface Storage {
        @Accessor("simpleRegionStorage")
        SimpleRegionStorage huhutalk$regionStorage();
    }
}
