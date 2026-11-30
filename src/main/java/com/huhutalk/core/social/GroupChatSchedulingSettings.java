package com.huhutalk.core.social;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat.Scheduling;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

record GroupChatSchedulingSettings(boolean autonomousEnabled, int playerRounds, int autonomousRounds,
                                   Set<UUID> autonomousGroups, Set<UUID> disabledGroups, Set<UUID> disabledMaids,
                                   Map<UUID, Scheduling> groupOverrides) {
    private static final String FILE = "huhutalk_group_scheduling.json";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final GroupChatSchedulingSettings DEFAULT =
            new GroupChatSchedulingSettings(false, 2, 2, Set.of(), Set.of(), Set.of(), Map.of());

    GroupChatSchedulingSettings {
        new Scheduling(false, playerRounds, autonomousRounds);
        autonomousGroups = Set.copyOf(autonomousGroups);
        disabledGroups = Set.copyOf(disabledGroups);
        disabledMaids = Set.copyOf(disabledMaids);
        groupOverrides = groupOverrides == null ? Map.of() : Map.copyOf(groupOverrides);
    }

    Scheduling forGroup(UUID group) {
        var override = groupOverrides.get(group);
        return override != null ? override
                : new Scheduling(autonomousEnabled && autonomousGroups.contains(group), playerRounds, autonomousRounds);
    }

    boolean allows(UUID group, boolean autonomous) {
        var settings = forGroup(group);
        return !disabledGroups.contains(group) && settings.rounds(autonomous) > 0
                && (!autonomous || settings.opening());
    }

    Set<UUID> openingCandidates() {
        var candidates = new HashSet<>(groupOverrides.keySet());
        if (autonomousEnabled) candidates.addAll(autonomousGroups);
        candidates.removeIf(group -> !allows(group, true));
        return candidates;
    }

    static GroupChatSchedulingSettings load(Path root, boolean create) throws IOException {
        return parse(read(root.resolve(FILE), create));
    }

    static void update(Path root, UUID group, Scheduling expected, Scheduling next) throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        Scheduling current = parse(document).forGroup(group);
        if (next.equals(current)) return;
        if (!current.equals(expected)) throw new IllegalStateException("Group scheduling settings changed");
        JsonObject overrides = document.has("groupOverrides") && !document.get("groupOverrides").isJsonNull()
                ? document.getAsJsonObject("groupOverrides") : new JsonObject();
        overrides.add(group.toString(), JSON.toJsonTree(next));
        document.add("groupOverrides", overrides);
        Path temp = Files.createTempFile(root, ".group-scheduling-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(document));
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static JsonObject read(Path file, boolean create) throws IOException {
        try {
            var document = JsonParser.parseString(Files.readString(file));
            if (!document.isJsonObject()) throw new IOException("Missing group scheduling settings");
            return document.getAsJsonObject();
        } catch (NoSuchFileException absent) {
            if (create) Files.writeString(file, JSON.toJson(DEFAULT), java.nio.file.StandardOpenOption.CREATE_NEW);
            return JSON.toJsonTree(DEFAULT).getAsJsonObject();
        } catch (JsonParseException invalid) {
            throw new IOException("Unreadable group scheduling settings", invalid);
        }
    }

    private static GroupChatSchedulingSettings parse(JsonObject document) throws IOException {
        try {
            return JSON.fromJson(document, GroupChatSchedulingSettings.class);
        } catch (JsonParseException | IllegalArgumentException | NullPointerException invalid) {
            throw new IOException("Unreadable group scheduling settings", invalid);
        }
    }
}
