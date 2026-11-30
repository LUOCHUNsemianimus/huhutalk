package com.huhutalk.core.chat;

import com.huhutalk.mixin.IronTransferStorageAccess;
import com.huhutalk.mixin.PlayerListSaveAccessor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.function.Predicate;

/** Verifies a receipt stored in the same NBT record as the credited or debited inventory. */
public final class InventorySaveReceipt {
    private InventorySaveReceipt() {}

    public static boolean playerHasSaved(ServerPlayer player, Predicate<CompoundTag> receipt) throws IOException {
        var server = player.getServer();
        boolean host = server.isSingleplayerOwner(player.getGameProfile());
        var path = host ? server.getWorldPath(LevelResource.LEVEL_DATA_FILE)
                : server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player.getUUID() + ".dat");
        if (Files.notExists(path)) return false;
        CompoundTag saved = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        if (host) saved = saved.getCompound("Data").getCompound("Player");
        return receipt.test(saved.getCompound("NeoForgeData"));
    }

    public static boolean offlinePlayerHasSaved(MinecraftServer server, UUID player, Predicate<CompoundTag> receipt)
            throws IOException {
        if (!server.isDedicatedServer()) {
            var path = server.getWorldPath(LevelResource.LEVEL_DATA_FILE);
            if (!Files.notExists(path)) {
                var host = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()).getCompound("Data").getCompound("Player");
                if (host.hasUUID("UUID") && host.getUUID("UUID").equals(player)) {
                    return receipt.test(host.getCompound("NeoForgeData"));
                }
            }
        }
        var path = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(player + ".dat");
        if (Files.notExists(path)) return false;
        return receipt.test(NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()).getCompound("NeoForgeData"));
    }

    public static void savePlayer(ServerPlayer player, Predicate<CompoundTag> receipt) throws IOException {
        var server = player.getServer();
        if (server.isSingleplayerOwner(player.getGameProfile())) server.saveEverything(true, false, false);
        else ((PlayerListSaveAccessor) server.getPlayerList()).huhutalk$savePlayer(player);
        if (!playerHasSaved(player, receipt)) throw new IOException("Player inventory receipt was not found on disk");
    }

    public static boolean canSaveEntity(Entity entity) {
        return entity.level() instanceof ServerLevel level && !entity.isPassenger() && !level.noSave;
    }

    public static void saveEntity(Entity entity, Predicate<CompoundTag> receipt) throws IOException {
        if (!(entity.level() instanceof ServerLevel level) || !canSaveEntity(entity)) {
            throw new IOException("Entity cannot be saved in its own entity chunk");
        }
        var manager = ((IronTransferStorageAccess.Level) level).huhutalk$entityManager();
        var storage = ((IronTransferStorageAccess.Sections) manager).huhutalk$permanentStorage();
        if (!(storage instanceof IronTransferStorageAccess.Storage access)) {
            throw new IOException("Entity storage is unavailable");
        }
        manager.saveAll();
        var chunk = access.huhutalk$regionStorage().read(entity.chunkPosition()).join();
        if (chunk.isPresent()) {
            var entities = chunk.get().getList("Entities", Tag.TAG_COMPOUND);
            for (int i = 0; i < entities.size(); i++) {
                var tag = entities.getCompound(i);
                if (tag.hasUUID("UUID") && entity.getUUID().equals(tag.getUUID("UUID"))
                        && receipt.test(tag.getCompound("NeoForgeData"))) return;
            }
        }
        throw new IOException("Entity inventory receipt was not found on disk");
    }
}
