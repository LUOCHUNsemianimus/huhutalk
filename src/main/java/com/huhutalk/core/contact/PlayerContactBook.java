package com.huhutalk.core.contact;

import com.huhutalk.common.contact.PlayerIdentity;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Player contacts belonging to one server save. All operations are server-thread only. */
public class PlayerContactBook extends SavedData {
    private static final String DATA_NAME = "huhutalk_player_contacts";
    private final Map<UUID, Map<UUID, String>> contacts = new HashMap<>();

    public static PlayerContactBook get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(PlayerContactBook::new, PlayerContactBook::load), DATA_NAME);
    }

    /** Snapshot mapping contact identities to their last known server profile names. */
    public Map<PlayerIdentity, String> list(PlayerIdentity owner) {
        Objects.requireNonNull(owner, "owner");
        Map<PlayerIdentity, String> result = new HashMap<>();
        contacts.getOrDefault(owner.uuid(), Map.of()).forEach((id, name) -> result.put(new PlayerIdentity(id), name));
        return Map.copyOf(result);
    }

    /** Resolve only an online player or a profile already known to this server. */
    public boolean addOrRefresh(MinecraftServer server, ServerPlayer owner, UUID target) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(target, "target");
        if (owner.getUUID().equals(target)) throw new IllegalArgumentException("Cannot add yourself");
        ServerPlayer online = server.getPlayerList().getPlayer(target);
        GameProfile profile = online != null ? online.getGameProfile() : server.getProfileCache().get(target).orElseThrow(
                () -> new IllegalArgumentException("Unknown player"));
        return putKnownProfile(new PlayerIdentity(owner.getUUID()), profile);
    }

    // Package-private so tests can exercise storage without constructing a server.
    boolean putKnownProfile(PlayerIdentity owner, GameProfile profile) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(profile, "profile");
        UUID id = Objects.requireNonNull(profile.getId(), "profile id");
        String name = Objects.requireNonNull(profile.getName(), "profile name");
        if (name.isBlank()) throw new IllegalArgumentException("Empty profile name");
        if (owner.uuid().equals(id)) throw new IllegalArgumentException("Cannot add yourself");
        Map<UUID, String> entries = contacts.computeIfAbsent(owner.uuid(), ignored -> new HashMap<>());
        if (name.equals(entries.get(id))) return false;
        entries.put(id, name);
        setDirty();
        return true;
    }

    public boolean remove(PlayerIdentity owner, PlayerIdentity contact) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(contact, "contact");
        Map<UUID, String> entries = contacts.get(owner.uuid());
        if (entries == null || entries.remove(contact.uuid()) == null) return false;
        if (entries.isEmpty()) contacts.remove(owner.uuid());
        setDirty();
        return true;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag owners = new CompoundTag();
        contacts.forEach((owner, entries) -> {
            CompoundTag saved = new CompoundTag();
            entries.forEach((id, name) -> saved.putString(id.toString(), name));
            owners.put(owner.toString(), saved);
        });
        tag.put("contacts", owners);
        return tag;
    }

    public static PlayerContactBook load(CompoundTag tag, HolderLookup.Provider registries) {
        PlayerContactBook book = new PlayerContactBook();
        CompoundTag owners = tag.getCompound("contacts");
        for (String owner : owners.getAllKeys()) {
            CompoundTag entries = owners.getCompound(owner);
            for (String id : entries.getAllKeys()) {
                if (entries.contains(id, Tag.TAG_STRING)) {
                    book.contacts.computeIfAbsent(UUID.fromString(owner), ignored -> new HashMap<>())
                            .put(UUID.fromString(id), entries.getString(id));
                }
            }
        }
        return book;
    }
}
