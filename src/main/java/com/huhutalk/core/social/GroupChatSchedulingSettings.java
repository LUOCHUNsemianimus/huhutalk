package com.huhutalk.core.social;

import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicy;
import com.huhutalk.network.GroupAutonomyPayloads.WaitPolicySnapshot;
import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.network.GroupPlanPayloads.Values;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.AutonomySnapshot;
import com.huhutalk.common.chat.GroupChat.AutonomySource;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;

import com.huhutalk.network.GroupAutonomyPayloads;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;

import com.huhutalk.network.GroupAutonomyPayloads.HistoryProfile;
import com.huhutalk.network.GroupAutonomyPayloads.HistorySnapshot;
import com.huhutalk.network.GroupMediaOutletPayloads.Policy;
import com.huhutalk.network.GroupMediaOutletPayloads.Profile;
import com.huhutalk.network.GroupMediaOutletPayloads.Snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public record GroupChatSchedulingSettings(boolean autonomousEnabled, int playerRounds, int autonomousRounds,
                                   Set<UUID> autonomousGroups, Set<UUID> disabledGroups, Set<UUID> disabledMaids,
                                   Map<UUID, Scheduling> groupOverrides, TextProfile textProfile,
                                   Map<UUID, TextProfile> groupTextOverrides, Integer openingIdleSeconds,
                                   Set<UUID> highBudgetGroups, Integer highBudgetIntervalSeconds,
                                   Map<UUID, AutonomyProfile> groupAutonomyOverrides,
                                   Map<UUID, Boolean> groupGreetingOverrides, Set<UUID> privateOutletGroups,
                                   Map<UUID, TextProfile> groupIdleTextOverrides, Set<UUID> historyRetrievalGroups,
                                   Set<UUID> videoOutletGroups, Map<UUID, OrdinaryScope> idleParticipation,
                                   Map<UUID, Integer> groupHighCadenceOverrides) {
    private static final String FILE = "huhutalk_group_scheduling.json";
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final GroupChatSchedulingSettings DEFAULT =
            new GroupChatSchedulingSettings(false, 2, 2, Set.of(), Set.of(), Set.of(), Map.of());

    GroupChatSchedulingSettings(boolean autonomousEnabled, int playerRounds, int autonomousRounds,
                                Set<UUID> autonomousGroups, Set<UUID> disabledGroups, Set<UUID> disabledMaids,
                                Map<UUID, Scheduling> groupOverrides) {
        this(autonomousEnabled, playerRounds, autonomousRounds, autonomousGroups, disabledGroups, disabledMaids,
                groupOverrides, null, Map.of(), null, Set.of(), null, Map.of(), Map.of(), Set.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of());
    }

    GroupChatSchedulingSettings(boolean autonomousEnabled, int playerRounds, int autonomousRounds,
                                Set<UUID> autonomousGroups, Set<UUID> disabledGroups, Set<UUID> disabledMaids,
                                Map<UUID, Scheduling> groupOverrides, TextProfile textProfile,
                                Map<UUID, TextProfile> groupTextOverrides) {
        this(autonomousEnabled, playerRounds, autonomousRounds, autonomousGroups, disabledGroups, disabledMaids,
                groupOverrides, textProfile, groupTextOverrides, null, Set.of(), null, Map.of(), Map.of(), Set.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of());
    }

    GroupChatSchedulingSettings(boolean autonomousEnabled, int playerRounds, int autonomousRounds,
                                Set<UUID> autonomousGroups, Set<UUID> disabledGroups, Set<UUID> disabledMaids,
                                Map<UUID, Scheduling> groupOverrides, TextProfile textProfile,
                                Map<UUID, TextProfile> groupTextOverrides, Integer openingIdleSeconds) {
        this(autonomousEnabled, playerRounds, autonomousRounds, autonomousGroups, disabledGroups, disabledMaids,
                groupOverrides, textProfile, groupTextOverrides, openingIdleSeconds, Set.of(), null, Map.of(), Map.of(), Set.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of());
    }

    static WaitPolicySnapshot waitPolicy(Path root, UUID group) throws IOException {
        return waitPolicy(read(root.resolve(FILE), false), group);
    }

    private static WaitPolicySnapshot waitPolicy(JsonObject document, UUID group) throws IOException {
        try {
            var rows = document.getAsJsonObject("highWaitPolicies");
            var row = rows == null ? null : rows.getAsJsonObject(group.toString());
            if (row == null) return new WaitPolicySnapshot(0, WaitPolicy.HOLD);
            var version = row.getAsJsonPrimitive("version");
            var policy = row.getAsJsonPrimitive("policy");
            if (!version.isNumber() || !policy.isString()) throw new IllegalArgumentException();
            long value = version.getAsBigDecimal().longValueExact();
            if (value < 1) throw new IllegalArgumentException();
            return new WaitPolicySnapshot(value, WaitPolicy.valueOf(policy.getAsString()));
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid group wait policy", invalid);
        }
    }

    static synchronized WaitPolicySnapshot updateWaitPolicy(Path root, UUID group, long expected, WaitPolicy policy)
            throws IOException {
        var file = root.resolve(FILE);
        var document = read(file, false);
        if (waitPolicy(document, group).version() != expected) throw new IllegalStateException("Group wait policy changed");
        if (parse(document).disabledGroups().contains(group)) throw new SecurityException("Group scheduling is disabled");
        var next = new WaitPolicySnapshot(Math.incrementExact(expected), java.util.Objects.requireNonNull(policy));
        var rows = document.getAsJsonObject("highWaitPolicies");
        if (rows == null) {
            rows = new JsonObject();
            document.add("highWaitPolicies", rows);
        }
        rows.add(group.toString(), JSON.toJsonTree(next));
        save(root, file, document);
        return next;
    }

    boolean historyRetrieval(UUID group) {
        return historyRetrievalGroups.contains(group) && !disabledGroups.contains(group);
    }

    boolean videoOutlet(UUID group) {
        return videoOutletGroups.contains(group) && highBudget(group) && !disabledGroups.contains(group);
    }

    boolean privateOutlet(UUID group) {
        return privateOutletGroups.contains(group);
    }

    boolean highBudget(UUID group) {
        return highBudgetGroups.contains(group) && !disabledGroups.contains(group);
    }

    static OutingSettingsSnapshot outing(Path root, UUID group) throws IOException {
        return outing(read(root.resolve(FILE), false), group);
    }

    private static OutingSettingsSnapshot outing(JsonObject document, UUID group) {
        var rows = document.get("outingSettings");
        var row = rows == null || rows.isJsonNull() ? null : rows.getAsJsonObject().get(group.toString());
        if (row == null) {
            return new OutingSettingsSnapshot(0,
                    new OutingPolicy(false, Set.of(), 0, 24, 120, 0, false));
        }
        if (!row.isJsonObject()) {
            throw new com.google.gson.JsonSyntaxException("Expected a group outing settings object");
        }
        var fields = row.getAsJsonObject();
        var versionField = fields.get("version");
        var policyField = fields.get("policy");
        if (versionField == null || !versionField.isJsonPrimitive() || !versionField.getAsJsonPrimitive().isNumber()
                || policyField == null || !policyField.isJsonObject()) {
            throw new com.google.gson.JsonSyntaxException("Group outing settings require a version and policy");
        }
        long version;
        try {
            version = versionField.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            throw new com.google.gson.JsonSyntaxException("Invalid group outing settings version", failure);
        }
        if (version < 0) {
            throw new com.google.gson.JsonSyntaxException("Invalid group outing settings version");
        }
        return new OutingSettingsSnapshot(version,
                JSON.fromJson(policyField, OutingPolicy.class));
    }

    static synchronized OutingSettingsSnapshot updateOuting(Path root, UUID group, long expected,
                                                                             OutingPolicy policy)
            throws IOException {
        var file = root.resolve(FILE);
        var document = read(file, false);
        if (outing(document, group).version() != expected) {
            throw new IllegalStateException("Group outing settings changed");
        }
        var next = new OutingSettingsSnapshot(Math.incrementExact(expected), policy);
        var rows = document.get("outingSettings");
        if (rows == null || rows.isJsonNull()) {
            rows = new JsonObject();
            document.add("outingSettings", rows);
        }
        rows.getAsJsonObject().add(group.toString(), JSON.toJsonTree(next));
        save(root, file, document);
        return next;
    }

    record HighBudgetSnapshot(boolean enabled, boolean effective, boolean disabled) {}

    HighBudgetSnapshot highBudgetSnapshot(UUID group) {
        return new HighBudgetSnapshot(highBudgetGroups.contains(group), highBudget(group), disabledGroups.contains(group));
    }

    static synchronized HighBudgetSnapshot updateHighBudget(Path root, UUID group, HighBudgetSnapshot expected,
                                                             boolean next) throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        var current = parse(document).highBudgetSnapshot(group);
        if (!current.equals(expected)) throw new IllegalStateException("Group high budget settings changed");
        if (current.disabled()) throw new SecurityException("Group scheduling is disabled");
        if (current.enabled() == next) return current;
        var groups = document.has("highBudgetGroups") && !document.get("highBudgetGroups").isJsonNull()
                ? document.getAsJsonArray("highBudgetGroups") : new com.google.gson.JsonArray();
        for (int i = groups.size() - 1; i >= 0; i--) {
            if (group.equals(UUID.fromString(groups.get(i).getAsString()))) groups.remove(i);
        }
        if (next) groups.add(group.toString());
        document.add("highBudgetGroups", groups);
        save(root, file, document);
        return parse(document).highBudgetSnapshot(group);
    }

    long highBudgetIntervalNanos() {
        return java.time.Duration.ofSeconds(highBudgetIntervalSeconds == null ? 2 : highBudgetIntervalSeconds).toNanos();
    }

    private static final String HIGH_CADENCE = "groupHighCadenceOverrides";

    GroupAutonomyPayloads.CadenceSnapshot cadence(UUID group) {
        Integer override = groupHighCadenceOverrides.get(group);
        if (override != null) {
            return new GroupAutonomyPayloads.CadenceSnapshot(override, GroupAutonomyPayloads.CadenceSource.GROUP);
        }
        return highBudgetIntervalSeconds == null
                ? new GroupAutonomyPayloads.CadenceSnapshot(2, GroupAutonomyPayloads.CadenceSource.DEFAULT)
                : new GroupAutonomyPayloads.CadenceSnapshot(highBudgetIntervalSeconds, GroupAutonomyPayloads.CadenceSource.WORLD);
    }

    long highBudgetIntervalNanos(UUID group) {
        Integer override = groupHighCadenceOverrides.get(group);
        return override == null ? highBudgetIntervalNanos() : java.time.Duration.ofSeconds(override).toNanos();
    }

    static synchronized GroupChatSchedulingSettings updateCadence(Path root, UUID group,
            GroupAutonomyPayloads.CadenceSnapshot expected, Integer seconds) throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        var settings = parse(document);
        if (settings.disabledGroups().contains(group)) throw new SecurityException("Group scheduling is disabled");
        if (!settings.cadence(group).equals(expected)) throw new IllegalStateException("Group cadence changed");
        if (seconds != null && seconds <= 0) throw new IllegalArgumentException("Invalid group cadence");
        if (java.util.Objects.equals(settings.groupHighCadenceOverrides.get(group), seconds)) return settings;
        var rows = document.getAsJsonObject(HIGH_CADENCE);
        if (rows == null) {
            rows = new JsonObject();
            document.add(HIGH_CADENCE, rows);
        }
        if (seconds == null) rows.remove(group.toString());
        else rows.addProperty(group.toString(), seconds);
        var updated = parse(document);
        save(root, file, document);
        return updated;
    }

    long openingIdleNanos() {
        return java.time.Duration.ofSeconds(openingIdleSeconds == null ? 30 : openingIdleSeconds).toNanos();
    }

    public GroupChatSchedulingSettings {
        if (openingIdleSeconds != null && openingIdleSeconds <= 0) {
            throw new IllegalArgumentException("Invalid group opening interval");
        }
        groupHighCadenceOverrides = groupHighCadenceOverrides == null ? Map.of() : Map.copyOf(groupHighCadenceOverrides);
        idleParticipation = idleParticipation == null ? Map.of() : Map.copyOf(idleParticipation);
        groupAutonomyOverrides = groupAutonomyOverrides == null ? Map.of() : Map.copyOf(groupAutonomyOverrides);
        groupGreetingOverrides = groupGreetingOverrides == null ? Map.of() : Map.copyOf(groupGreetingOverrides);
        privateOutletGroups = privateOutletGroups == null ? Set.of() : Set.copyOf(privateOutletGroups);
        highBudgetGroups = highBudgetGroups == null ? Set.of() : Set.copyOf(highBudgetGroups);
        videoOutletGroups = videoOutletGroups == null ? Set.of() : Set.copyOf(videoOutletGroups);
        historyRetrievalGroups = historyRetrievalGroups == null ? Set.of() : Set.copyOf(historyRetrievalGroups);
        new Scheduling(false, playerRounds, autonomousRounds);
        autonomousGroups = Set.copyOf(autonomousGroups);
        disabledGroups = Set.copyOf(disabledGroups);
        disabledMaids = Set.copyOf(disabledMaids);
        groupOverrides = groupOverrides == null ? Map.of() : Map.copyOf(groupOverrides);
        groupIdleTextOverrides = groupIdleTextOverrides == null ? Map.of() : Map.copyOf(groupIdleTextOverrides);
        groupTextOverrides = groupTextOverrides == null ? Map.of() : Map.copyOf(groupTextOverrides);
    }

    Scheduling forGroup(UUID group) {
        var override = groupOverrides.get(group);
        return override != null ? override
                : new Scheduling(autonomousEnabled && autonomousGroups.contains(group), playerRounds, autonomousRounds);
    }

    TextProfile textForGroup(UUID group) {
        var override = groupTextOverrides.get(group);
        if (override != null) return override;
        if (textProfile != null) return textProfile;
        return new TextProfile(forGroup(group).playerRounds(), 1);
    }

    TextProfileSnapshot textSnapshot(UUID group) {
        var source = TextProfileSource.LEGACY_WORLD;
        if (groupTextOverrides.containsKey(group)) source = TextProfileSource.GROUP_OVERRIDE;
        else if (textProfile != null) source = TextProfileSource.WORLD_DEFAULT;
        else if (groupOverrides.containsKey(group)) source = TextProfileSource.LEGACY_GROUP;
        var profile = textForGroup(group);
        return new TextProfileSnapshot(profile, source, disabledGroups.contains(group) || profile.participants() == 0);
    }

    enum IdleTextSource { IDLE_OVERRIDE, TEXT_FALLBACK, LEGACY_SINGLE }

    record IdleTextSnapshot(TextProfile profile, IdleTextSource source, boolean enabled, boolean disabled) {}

    IdleTextSnapshot idleTextSnapshot(UUID group) {
        var override = groupIdleTextOverrides.get(group);
        boolean enabled = allows(group, true);
        boolean disabled = disabledGroups.contains(group);
        if (override != null) {
            return new IdleTextSnapshot(override, IdleTextSource.IDLE_OVERRIDE, enabled, disabled);
        }
        if (groupTextOverrides.containsKey(group) || textProfile != null) {
            return new IdleTextSnapshot(textForGroup(group), IdleTextSource.TEXT_FALLBACK, enabled, disabled);
        }
        return new IdleTextSnapshot(null, IdleTextSource.LEGACY_SINGLE, enabled, disabled);
    }

    TextProfile openingTextProfile(UUID group) {
        return idleTextSnapshot(group).profile();
    }

    static synchronized boolean updateIdleTextOverride(Path root, UUID group, IdleTextSnapshot expected, TextProfile next)
            throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        var settings = parse(document);
        var current = settings.idleTextSnapshot(group);
        if (!current.equals(expected)) throw new IllegalStateException("Group idle text profile changed");
        if (current.disabled()) throw new SecurityException("Group scheduling is disabled");
        if (next != null && next.participants() == 0) {
            throw new IllegalArgumentException("Group idle text override requires positive participants");
        }
        if (java.util.Objects.equals(settings.groupIdleTextOverrides().get(group), next)) return false;
        writeTextOverride(root, file, document, "groupIdleTextOverrides", group, next);
        return !current.profile().equals(parse(document).idleTextSnapshot(group).profile());
    }

    int textParticipantLimit(UUID group) {
        return disabledGroups.contains(group) ? 0 : textForGroup(group).participants();
    }

    boolean allows(UUID group, boolean autonomous) {
        var settings = forGroup(group);
        return !disabledGroups.contains(group) && settings.rounds(autonomous) > 0
                && (!autonomous || settings.opening());
    }

    Set<UUID> openingCandidates() {
        var candidates = new HashSet<>(groupOverrides.keySet());
        if (autonomousEnabled) candidates.addAll(autonomousGroups);
        candidates.removeIf(group -> !openingEnabled(group));
        return candidates;
    }

    boolean openingEnabled(UUID group) {
        return !disabledGroups.contains(group) && forGroup(group).opening();
    }

    boolean admitsOpening(UUID group, OrdinaryMode mode) {
        return mode == OrdinaryMode.SMART ? openingEnabled(group) : allows(group, true);
    }

    boolean sameSmartOpening(UUID group, GroupChatSchedulingSettings current) {
        return openingEnabled(group) && current.openingEnabled(group)
                && idleScope(group).equals(current.idleScope(group))
                && openingIdleNanos(group) == current.openingIdleNanos(group)
                && highBudgetIntervalNanos(group) == current.highBudgetIntervalNanos(group);
    }

    int ordinaryParticipantLimit(UUID group, OrdinaryScope scope) {
        if (disabledGroups.contains(group)) return 0;
        return scope.mode() == OrdinaryMode.ALL
                ? GroupChat.MAX_MEMBERS : textForGroup(group).participants();
    }

    record OrdinaryScope(long version, OrdinaryMode mode, List<UUID> selected) {
        OrdinaryScope {
            selected = List.copyOf(selected);
        }

        boolean includes(UUID maid) {
            return mode != OrdinaryMode.SELECTED || selected.contains(maid);
        }
    }

    static boolean quietDirector(Path root, UUID group) throws IOException {
        return quietDirector(read(root.resolve(FILE), false), group);
    }

    private static boolean quietDirector(JsonObject document, UUID group) {
        var preferences = document.get("quietDirector");
        if (preferences == null || preferences.isJsonNull()) return false;
        var value = preferences.getAsJsonObject().get(group.toString());
        return value != null && !value.isJsonNull() && value.getAsBoolean();
    }

    static synchronized boolean configureQuietDirector(Path root, UUID group, boolean createGreeting) throws IOException {
        var file = root.resolve(FILE);
        var document = read(file, false);
        var settings = parse(document);
        if (settings.disabledGroups().contains(group)) throw new SecurityException("Group scheduling is disabled");
        var scope = ordinaryScope(document, group);
        var scheduling = settings.forGroup(group);
        var profile = settings.autonomySnapshot(group, createGreeting).profile();
        if (scope.mode() == OrdinaryMode.SMART && scheduling.opening()
                && profile.openingIdleSeconds() == 300 && quietDirector(document, group)
                && pace(document, group) == null) return false;

        if (scope.mode() != OrdinaryMode.SMART) {
            setGroupSetting(document, "ordinaryParticipation", group,
                    new OrdinaryScope(Math.incrementExact(scope.version()), OrdinaryMode.SMART, List.of()));
        }
        setGroupSetting(document, "groupOverrides", group,
                new Scheduling(true, scheduling.playerRounds(), scheduling.autonomousRounds()));
        setGroupSetting(document, "groupAutonomyOverrides", group,
                new AutonomyProfile(300, profile.greeting(), profile.existingMembers()));
        clearPace(document, group);
        setGroupSetting(document, "quietDirector", group, true);
        save(root, file, document);
        return true;
    }

    private static void setGroupSetting(JsonObject document, String section, UUID group, Object value) {
        var existing = document.get(section);
        var rows = existing == null || existing.isJsonNull() ? new JsonObject() : existing.getAsJsonObject();
        rows.add(group.toString(), JSON.toJsonTree(value));
        document.add(section, rows);
    }

    static OrdinaryScope ordinaryScope(Path root, UUID group) throws IOException {
        return ordinaryScope(read(root.resolve(FILE), false), group);
    }

    private static OrdinaryScope ordinaryScope(JsonObject document, UUID group) {
        var scopes = document.getAsJsonObject("ordinaryParticipation");
        if (scopes == null || !scopes.has(group.toString())) return new OrdinaryScope(0, null, List.of());
        return JSON.fromJson(scopes.get(group.toString()), OrdinaryScope.class);
    }

    static synchronized void updateOrdinaryScope(Path root, UUID group, long expected,
            OrdinaryMode mode, List<UUID> selected) throws IOException {
        var file = root.resolve(FILE);
        var document = read(file, false);
        if (ordinaryScope(document, group).version() != expected) {
            throw new IllegalStateException("Group participation version changed");
        }
        var scopes = document.getAsJsonObject("ordinaryParticipation");
        if (scopes == null) {
            scopes = new JsonObject();
            document.add("ordinaryParticipation", scopes);
        }
        scopes.add(group.toString(), JSON.toJsonTree(new OrdinaryScope(expected + 1, mode, selected)));
        var quiet = document.get("quietDirector");
        if (quiet != null && !quiet.isJsonNull()) quiet.getAsJsonObject().remove(group.toString());
        save(root, file, document);
    }

    OrdinaryScope idleScope(UUID group) {
        return idleParticipation.getOrDefault(group,
                new OrdinaryScope(0, OrdinaryMode.ALL, List.of()));
    }

    static synchronized void updateIdleScope(Path root, UUID group, long expected,
            OrdinaryMode mode, List<UUID> selected) throws IOException {
        var file = root.resolve(FILE);
        var document = read(file, false);
        if (parse(document).idleScope(group).version() != expected) {
            throw new IllegalStateException("Group idle participation version changed");
        }
        var scopes = document.getAsJsonObject("idleParticipation");
        if (scopes == null) {
            scopes = new JsonObject();
            document.add("idleParticipation", scopes);
        }
        scopes.add(group.toString(), JSON.toJsonTree(new OrdinaryScope(Math.incrementExact(expected), mode, selected)));
        save(root, file, document);
    }

    static GroupChatSchedulingSettings load(Path root, boolean create) throws IOException {
        return parse(read(root.resolve(FILE), create));
    }

    AutonomySnapshot autonomySnapshot(UUID group) {
        return autonomySnapshot(group, false);
    }

    AutonomySnapshot autonomySnapshot(UUID group, boolean createGreeting) {
        var profile = groupAutonomyOverrides.get(group);
        var source = AutonomySource.GROUP_OVERRIDE;
        boolean disabled = disabledGroups.contains(group);
        if (profile == null) {
            source = createGreeting || groupGreetingOverrides.containsKey(group) || groupOverrides.containsKey(group)
                    ? AutonomySource.LEGACY_GROUP : AutonomySource.LEGACY_WORLD;
            profile = new AutonomyProfile(openingIdleSeconds == null ? 30 : openingIdleSeconds,
                    groupGreetingOverrides.getOrDefault(group, createGreeting),
                    allows(group, true) ? Math.min(2, forGroup(group).rounds(true)) : 0);
        }
        if (disabled) profile = new AutonomyProfile(profile.openingIdleSeconds(), false, 0);
        return new AutonomySnapshot(profile, source, disabled);
    }

    boolean sameEnabledOpening(UUID group, GroupChatSchedulingSettings current) {
        return allows(group, true) && current.allows(group, true)
                && idleScope(group).equals(current.idleScope(group))
                && highBudget(group) == current.highBudget(group)
                && openingIdleNanos(group) == current.openingIdleNanos(group)
                && (current.highBudget(group) || idleTextSnapshot(group).equals(current.idleTextSnapshot(group)));
    }

    long openingIdleNanos(UUID group) {
        return java.time.Duration.ofSeconds(autonomySnapshot(group).profile().openingIdleSeconds()).toNanos();
    }

    int greetingFollowups(UUID group) {
        return autonomySnapshot(group).profile().existingMembers();
    }

    Set<UUID> greetingCandidates() {
        var groups = new HashSet<>(groupGreetingOverrides.keySet());
        groups.addAll(groupAutonomyOverrides.keySet());
        groups.removeIf(group -> !autonomySnapshot(group).profile().greeting());
        return groups;
    }

    static boolean greetingEnabled(Path root, UUID group) throws IOException {
        return load(root, false).autonomySnapshot(group).profile().greeting();
    }

    static synchronized void updateAutonomyOverride(Path root, UUID group, AutonomySnapshot expected,
                                                     AutonomyProfile next) throws IOException {
        updateAutonomyOverride(root, group, expected, next, false);
    }

    static synchronized boolean updateAutonomyOverride(Path root, UUID group, AutonomySnapshot expected,
                                                     AutonomyProfile next, boolean createGreeting) throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        var settings = parse(document);
        var current = settings.autonomySnapshot(group, createGreeting);
        if (!current.equals(expected)) throw new IllegalStateException("Group autonomy settings changed");
        if (current.disabled()) throw new SecurityException("Group scheduling is disabled");
        if (next != null) validateAutonomy(next);
        if (java.util.Objects.equals(settings.groupAutonomyOverrides().get(group), next)) return false;
        var overrides = document.has("groupAutonomyOverrides") && !document.get("groupAutonomyOverrides").isJsonNull()
                ? document.getAsJsonObject("groupAutonomyOverrides") : new JsonObject();
        if (next == null) overrides.remove(group.toString());
        else overrides.add(group.toString(), JSON.toJsonTree(next));
        var previousPace = pace(document, group);
        if (next == null || next.openingIdleSeconds() != current.profile().openingIdleSeconds()) clearPace(document, group);
        document.add("groupAutonomyOverrides", overrides);
        save(root, file, document);
        return !current.profile().equals(parse(document).autonomySnapshot(group, createGreeting).profile())
                || previousPace != pace(document, group);
    }

    private static void validateAutonomy(AutonomyProfile profile) {
        if (profile.openingIdleSeconds() <= 0 || profile.existingMembers() < 0
                || profile.existingMembers() > GroupChat.MAX_MEMBERS) {
            throw new IllegalArgumentException("Invalid group autonomy profile");
        }
    }

    private static final String PACES = "groupPaceProfiles";

    static PaceProfile pace(Path root,UUID id) throws IOException {
        return pace(read(root.resolve(FILE),false),id);
    }
    private static PaceProfile pace(JsonObject doc, UUID id) throws IOException {
        if (!doc.has(PACES)) return null;
        try {
            var value=doc.get(PACES).getAsJsonObject().get(id.toString());
            if (value==null) return null;
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
                throw new IOException("Invalid group pace profile");
            return PaceProfile.valueOf(value.getAsString());
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new IOException("Unknown group pace profile",invalid);
        }
    }
    private static void clearPace(JsonObject doc, UUID id) {
        if (doc.has(PACES)) doc.getAsJsonObject(PACES).remove(id.toString());
    }

    private static final String RHYTHMS = "groupRhythms";
    private static final String RHYTHM_HISTORY = "groupRhythmHistory";
    static GroupRhythm rhythm(Path root, UUID group) throws IOException {
        return rhythm(read(root.resolve(FILE), false), group);
    }
    private static GroupRhythm rhythm(JsonObject doc, UUID group) throws IOException {
        try {
            var rows = doc.getAsJsonObject(RHYTHMS);
            var row = rows == null ? null : rows.get(group.toString());
            if (row == null) return null;
            var object = row.getAsJsonObject();
            var minutes = object.get("minutes");
            var custom = object.get("custom");
            if (minutes == null || !minutes.isJsonPrimitive() || !minutes.getAsJsonPrimitive().isNumber()
                    || custom == null || !custom.isJsonPrimitive() || !custom.getAsJsonPrimitive().isBoolean())
                throw new IllegalArgumentException("Invalid group rhythm");
            return new GroupRhythm(minutes.getAsBigDecimal().intValueExact(), custom.getAsBoolean());
        } catch (RuntimeException invalid) { throw new IOException("Invalid group rhythm", invalid); }
    }
    static Integer rememberedMinutes(Path root, UUID group, UUID player) throws IOException {
        try {
            var rows = read(root.resolve(FILE), false).getAsJsonObject(RHYTHM_HISTORY);
            var users = rows == null ? null : rows.getAsJsonObject(group.toString());
            var value = users == null ? null : users.get(player.toString());
            if (value == null) return null;
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException();
            int minutes = value.getAsBigDecimal().intValueExact();
            if (minutes < 5 || minutes > 240) throw new IllegalArgumentException();
            return minutes;
        } catch (RuntimeException invalid) { throw new IOException("Invalid remembered group rhythm", invalid); }
    }

    static final class ScanCache {
        private JsonObject raw;
        GroupRhythm rhythm(UUID group) throws IOException {
            return missing || raw == null ? null : GroupChatSchedulingSettings.rhythm(raw, group);
        }
        PaceProfile pace(UUID group) throws IOException { return missing || raw==null ? null : GroupChatSchedulingSettings.pace(raw,group); }
        private String source;
        private GroupChatSchedulingSettings settings;
        private boolean missing;

        GroupChatSchedulingSettings load(Path root) throws IOException {
            Path file = root.resolve(FILE);
            if (missing && Files.notExists(file)) return DEFAULT;
            String text;
            try {
                text = Files.readString(file);
            } catch (NoSuchFileException deleted) {
                missing = true;
                return DEFAULT;
            }
            missing = false;
            if (text.equals(source)) return settings;
            var doc = document(text);
            settings = parse(doc);
            raw = doc;
            source = text;
            return settings;
        }
    }


    @FunctionalInterface
    interface LimitCommit { boolean commit() throws IOException; }

    // Both scheduling fields share one atomic file replacement. No scheduler tick interleaves
    // with the payer check on the server thread. Restore the exact overrides on a rejected limit.
    static synchronized void applyPlan(Path root, UUID id, Scheduling expected, AutonomySnapshot timing,
                                       boolean greeting, int delay, LimitCommit limit) throws IOException {
        applyPlan(root, id, expected, timing, greeting, true, new Values(delay > 0,
                delay > 0 ? delay : timing.profile().openingIdleSeconds(), 0), null, null, limit);
    }

    static synchronized Values remembered(Path root, UUID group, UUID player) throws IOException {
        var history = read(root.resolve(FILE), false).getAsJsonObject("groupPlanHistory");
        if (history == null) return null;
        var users = history.getAsJsonObject(group.toString());
        if (users == null || !users.has(player.toString())) return null;
        var entry = JSON.fromJson(users.get(player.toString()), Values.class);
        return entry != null && entry.seconds() >= 0 && entry.units() >= -2 ? entry : null;
    }

    static synchronized void applyPlan(Path root, UUID id, Scheduling expected, AutonomySnapshot timing,
                                       boolean greeting, boolean schedule, Values nextValues, UUID player,
                                       Values remember, LimitCommit limit) throws IOException {
        applyPlan(root,id,expected,timing,greeting,schedule,nextValues,player,remember,limit,null);
    }

    static synchronized void applyPlan(Path root, UUID id, Scheduling expected, AutonomySnapshot timing,
                                       boolean greeting, boolean schedule, Values nextValues, UUID player,
                                       Values remember, LimitCommit limit,PaceProfile pace) throws IOException {
        applyPlan(root,id,expected,timing,greeting,schedule,nextValues,player,remember,limit,pace,false);
    }

    static synchronized boolean applyPlan(Path root, UUID id, Scheduling expected, AutonomySnapshot timing,
                                       boolean greeting, boolean schedule, Values nextValues, UUID player,
                                       Values remember, LimitCommit limit, PaceProfile pace, boolean initialize) throws IOException {
        return applyPlan(root, id, expected, timing, greeting, schedule, nextValues, player, remember,
                limit, pace, initialize, null, null);
    }

    /** A null rhythm preserves the existing interval. */
    static synchronized boolean applyPlan(Path root, UUID id, Scheduling expected, AutonomySnapshot timing,
                                       boolean greeting, boolean schedule, Values nextValues, UUID player,
                                       Values remember, LimitCommit limit, PaceProfile pace, boolean initialize,
                                       GroupRhythm rhythm, Integer rememberedMinutes) throws IOException {
        if (rememberedMinutes != null && (player == null || rememberedMinutes < 5 || rememberedMinutes > 240))
            throw new IllegalArgumentException("Invalid remembered interval");
        if (!nextValues.valid()) throw new IllegalArgumentException("Invalid plan");
        Path file = root.resolve(FILE);
        var before = read(file, false);
        var settings = parse(before);
        if (!expected.equals(settings.forGroup(id)) || !timing.equals(settings.autonomySnapshot(id, greeting)))
            throw new IllegalStateException("Group plan changed");
        if (schedule && (timing.disabled() || settings.disabledGroups().contains(id))) throw new SecurityException();
        var document = before.deepCopy();
        if (initialize) {
            // Persist the scope in the same transaction as the preset and its limit.
            if (!schedule || pace == null || !ordinaryScope(before,id).equals(new OrdinaryScope(0,null,List.of())))
                throw new IllegalStateException("Group participation changed");
            setGroupSetting(document, "ordinaryParticipation", id,
                    new OrdinaryScope(1, OrdinaryMode.SMART, List.of()));
        }
        if (schedule) {
            if (rhythm == null || pace != null) clearPace(document,id);
            if (pace!=null) {
                if (!nextValues.opening() || nextValues.seconds()!=pace.quiet) throw new IllegalArgumentException();
                putOverride(document,PACES,id,pace);
            }
        }
        if (schedule && expected.opening() != nextValues.opening()) {
            var next = new Scheduling(nextValues.opening(), expected.playerRounds(), expected.autonomousRounds());
            putOverride(document, "groupOverrides", id, next);
        }
        var profile = timing.profile();
        int delay = nextValues.seconds();
        if (schedule && delay != profile.openingIdleSeconds()) {
            var next = new AutonomyProfile(delay, profile.greeting(), profile.existingMembers());
            validateAutonomy(next);
            putOverride(document, "groupAutonomyOverrides", id, next);
        }
        if (remember != null) {
            var history = document.has("groupPlanHistory") ? document.getAsJsonObject("groupPlanHistory") : new JsonObject();
            var users = history.has(id.toString()) ? history.getAsJsonObject(id.toString()) : new JsonObject();
            users.add(player.toString(), JSON.toJsonTree(remember));
            history.add(id.toString(), users);
            document.add("groupPlanHistory", history);
        }
        if (rhythm != null) putOverride(document, RHYTHMS, id, rhythm);
        if (rememberedMinutes != null) {
            var history = document.has(RHYTHM_HISTORY) ? document.getAsJsonObject(RHYTHM_HISTORY) : new JsonObject();
            var users = history.has(id.toString()) ? history.getAsJsonObject(id.toString()) : new JsonObject();
            users.addProperty(player.toString(), rememberedMinutes);
            history.add(id.toString(), users);
            document.add(RHYTHM_HISTORY, history);
        }
        boolean behaviorChanged = initialize || schedule && (expected.opening() != nextValues.opening()
                || delay != profile.openingIdleSeconds() || pace(before, id) != pace(document, id))
                || !java.util.Objects.equals(rhythm(before, id), rhythm(document, id));
        boolean changed = !before.equals(document);
        if (changed) save(root, file, document);
        boolean committed = false;
        try {
            committed = limit.commit();
            if (!committed) throw new IllegalStateException("Group limit changed");
        } finally {
            if (!committed && changed) save(root, file, before);
        }
        return behaviorChanged;
    }

    private static void putOverride(JsonObject document, String key, UUID group, Object value) {
        var entries = document.has(key) && !document.get(key).isJsonNull()
                ? document.getAsJsonObject(key) : new JsonObject();
        entries.add(group.toString(), JSON.toJsonTree(value));
        document.add(key, entries);
    }

    static synchronized boolean update(Path root, UUID group, Scheduling expected, Scheduling next) throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        Scheduling current = parse(document).forGroup(group);
        if (next.equals(current)) return false;
        if (!current.equals(expected)) throw new IllegalStateException("Group scheduling settings changed");
        JsonObject overrides = document.has("groupOverrides") && !document.get("groupOverrides").isJsonNull()
                ? document.getAsJsonObject("groupOverrides") : new JsonObject();
        overrides.add(group.toString(), JSON.toJsonTree(next));
        if (current.opening() != next.opening()) clearPace(document, group);
        document.add("groupOverrides", overrides);
        save(root, file, document);
        return true;
    }

    static synchronized boolean updateTextOverride(Path root, UUID group, TextProfileSnapshot expected, TextProfile next)
            throws IOException {
        Path file = root.resolve(FILE);
        var document = read(file, false);
        var settings = parse(document);
        if (!settings.textSnapshot(group).equals(expected)) {
            throw new IllegalStateException("Group text profile changed");
        }
        if (next != null && next.participants() == 0) {
            throw new IllegalArgumentException("Group text override requires positive participants");
        }
        if (java.util.Objects.equals(settings.groupTextOverrides().get(group), next)) return false;
        writeTextOverride(root, file, document, "groupTextOverrides", group, next);
        return !settings.textForGroup(group).equals(parse(document).textForGroup(group));
    }

    private static void writeTextOverride(Path root, Path file, JsonObject document, String key, UUID group,
                                          TextProfile next) throws IOException {
        var overrides = document.has(key) && !document.get(key).isJsonNull()
                ? document.getAsJsonObject(key) : new JsonObject();
        if (next == null) overrides.remove(group.toString());
        else overrides.add(group.toString(), JSON.toJsonTree(next));
        document.add(key, overrides);
        save(root, file, document);
    }

    private static final String HISTORY = "groupHistoryOverrides";
    private static final HistorySnapshot DEFAULT_HISTORY = new HistorySnapshot(0, new HistoryProfile(0, 32));

    static HistorySnapshot history(Path worldRoot, UUID group) throws IOException {
        return history(read(worldRoot.resolve(FILE), false), group);
    }

    private static JsonObject historyOverrides(JsonObject document) {
        var section = document.get(HISTORY);
        return section == null || section.isJsonNull() ? new JsonObject() : section.getAsJsonObject();
    }

    private static HistorySnapshot history(JsonObject document, UUID group) throws IOException {
        try {
            var entry = historyOverrides(document).get(group.toString());
            if (entry == null) return DEFAULT_HISTORY;
            var snapshot = entry.getAsJsonObject();
            long version = number(snapshot, "version").longValueExact();
            var profile = snapshot.getAsJsonObject("profile");
            var values = new HistoryProfile(number(profile, "compressionTokens").intValueExact(),
                    number(profile, "recentMessages").intValueExact());
            if (version < 0 || !values.valid()) throw new IllegalArgumentException("Invalid stored history profile");
            return new HistorySnapshot(version, values);
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException
                 | ClassCastException | NullPointerException invalid) {
            throw new IOException("Unreadable group history settings", invalid);
        }
    }

    private static java.math.BigDecimal number(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Invalid numeric field " + key);
        }
        return value.getAsBigDecimal();
    }

    static synchronized HistorySnapshot updateHistory(Path worldRoot, UUID group, long expectedVersion,
                                                       HistoryProfile next) throws IOException {
        if (expectedVersion < 0 || next == null || !next.valid()) {
            throw new IllegalArgumentException("Invalid group history update");
        }
        Path file = worldRoot.resolve(FILE);
        var document = read(file, false);
        if (parse(document).disabledGroups().contains(group)) throw new SecurityException("Group scheduling is disabled");
        var current = history(document, group);
        if (current.version() != expectedVersion) throw new IllegalStateException("Group history settings changed");
        if (next.equals(current.profile())) return current;
        if (current.version() == Long.MAX_VALUE) throw new IOException("Group history version exhausted");
        var updated = new HistorySnapshot(current.version() + 1, next);
        var overrides = historyOverrides(document);
        var entry = overrides.has(group.toString()) ? overrides.getAsJsonObject(group.toString()) : new JsonObject();
        var profile = entry.has("profile") ? entry.getAsJsonObject("profile") : new JsonObject();
        profile.addProperty("compressionTokens", next.compressionTokens());
        profile.addProperty("recentMessages", next.recentMessages());
        entry.addProperty("version", updated.version());
        entry.add("profile", profile);
        overrides.add(group.toString(), entry);
        document.add(HISTORY, overrides);
        save(worldRoot, file, document);
        return updated;
    }

    private static final String MEDIA_OUTLETS = "groupMediaOutletOverrides";

    static Snapshot mediaOutlets(Path root, UUID group) throws IOException {
        var document = read(root.resolve(FILE), false);
        return mediaOutlets(document, group, mediaEntry(mediaOverrides(document), group.toString()));
    }

    private static Snapshot mediaOutlets(JsonObject document, UUID group, JsonObject entry) throws IOException {
        try {
            if (entry == null) {
                return new Snapshot(0, new Profile(
                        new Policy(legacyOutlet(document, "privateOutletGroups", group), 0),
                        new Policy(legacyOutlet(document, "videoOutletGroups", group), 0),
                        new Policy(true, 0)));
            }
            long version = number(entry, "version").longValueExact();
            var profile = entry.getAsJsonObject("profile");
            if (version <= 0) throw new IllegalArgumentException("Invalid outlet version");
            return new Snapshot(version, new Profile(
                    readOutletPolicy(profile, "privateOutlet"),
                    readOutletPolicy(profile, "videoOutlet"),
                    readOutletPolicy(profile, "spaceOutlet")));
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException
                 | ClassCastException | NullPointerException invalid) {
            throw new IOException("Unreadable group media outlet settings", invalid);
        }
    }

    private static boolean legacyOutlet(JsonObject document, String key, UUID group) {
        var members = document.get(key);
        if (members == null || members.isJsonNull()) return false;
        if (!members.isJsonArray()) throw new IllegalArgumentException("Invalid legacy outlet list " + key);
        boolean found = false;
        for (var member : members.getAsJsonArray()) {
            if (!member.isJsonPrimitive() || !member.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Invalid legacy outlet member " + key);
            }
            String value = member.getAsString();
            UUID id = UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException("Invalid legacy outlet UUID " + key);
            }
            found |= id.equals(group);
        }
        return found;
    }

    private static Policy readOutletPolicy(JsonObject profile, String key) {
        var policy = profile.getAsJsonObject(key);
        var enabled = policy.get("enabled");
        if (enabled == null || !enabled.isJsonPrimitive() || !enabled.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Invalid outlet enable flag");
        }
        var value = new Policy(enabled.getAsBoolean(), number(policy, "intervalSeconds").intValueExact());
        if (!value.valid()) throw new IllegalArgumentException("Invalid outlet interval");
        return value;
    }

    private static JsonObject mediaOverrides(JsonObject document) throws IOException {
        var section = document.get(MEDIA_OUTLETS);
        if (section == null) return new JsonObject();
        if (!section.isJsonObject()) throw new IOException("Unreadable group media outlet overrides");
        return section.getAsJsonObject();
    }

    private static JsonObject mediaEntry(JsonObject overrides, String key) throws IOException {
        var entry = overrides.get(key);
        if (entry == null) return null;
        if (!entry.isJsonObject()) throw new IOException("Unreadable group media outlet snapshot");
        return entry.getAsJsonObject();
    }

    static synchronized Snapshot updateMediaOutlets(Path root, UUID group, long expectedVersion, Profile next)
            throws IOException {
        if (expectedVersion < 0 || next == null || !next.valid()) {
            throw new IllegalArgumentException("Invalid group media outlet update");
        }
        Path file = root.resolve(FILE);
        var document = read(file, false);
        if (parse(document).disabledGroups().contains(group)) throw new SecurityException("Group scheduling is disabled");
        var overrides = mediaOverrides(document);
        String key = group.toString();
        var entry = mediaEntry(overrides, key);
        var current = mediaOutlets(document, group, entry);
        if (current.version() != expectedVersion) throw new IllegalStateException("Group media outlet settings changed");
        if (current.version() == Long.MAX_VALUE) throw new IOException("Group media outlet version exhausted");

        if (entry == null) entry = new JsonObject();
        var profile = entry.has("profile") ? entry.getAsJsonObject("profile") : new JsonObject();
        writeOutletPolicy(profile, "privateOutlet", next.privateOutlet());
        writeOutletPolicy(profile, "videoOutlet", next.videoOutlet());
        writeOutletPolicy(profile, "spaceOutlet", next.spaceOutlet());
        var updated = new Snapshot(current.version() + 1, next);
        entry.addProperty("version", updated.version());
        entry.add("profile", profile);
        overrides.add(key, entry);
        document.add(MEDIA_OUTLETS, overrides);
        save(root, file, document);
        return updated;
    }

    private static void writeOutletPolicy(JsonObject profile, String key, Policy value) {
        var policy = profile.has(key) ? profile.getAsJsonObject(key) : new JsonObject();
        policy.addProperty("enabled", value.enabled());
        policy.addProperty("intervalSeconds", value.intervalSeconds());
        profile.add(key, policy);
    }

    private static void save(Path root, Path file, JsonObject document) throws IOException {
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
            return document(Files.readString(file));
        } catch (NoSuchFileException absent) {
            if (create) Files.writeString(file, JSON.toJson(DEFAULT), java.nio.file.StandardOpenOption.CREATE_NEW);
            return JSON.toJsonTree(DEFAULT).getAsJsonObject();
        }
    }

    private static JsonObject document(String text) throws IOException {
        try {
            var document = JsonParser.parseString(text);
            if (!document.isJsonObject()) throw new IOException("Missing group scheduling settings");
            return document.getAsJsonObject();
        } catch (JsonParseException invalid) {
            throw new IOException("Unreadable group scheduling settings", invalid);
        }
    }

    private static GroupChatSchedulingSettings parse(JsonObject document) throws IOException {
        try {
            var defaultProfile = document.get("textProfile");
            if (defaultProfile != null && !defaultProfile.isJsonNull()) validateProfile(defaultProfile.getAsJsonObject());
            validateTextOverrides(document, "groupTextOverrides");
            validateTextOverrides(document, "groupIdleTextOverrides");
            if (document.has("openingIdleSeconds")) positiveInteger(document, "openingIdleSeconds");
            if (document.has("highBudgetIntervalSeconds")) positiveInteger(document, "highBudgetIntervalSeconds");
            if (document.has(HIGH_CADENCE)) {
                var rows = document.getAsJsonObject(HIGH_CADENCE);
                for (var key : rows.keySet()) positiveInteger(rows, key);
            }
            validateIdleScopes(document);
            // Legacy greeting flags only opt in when the stored value is a JSON boolean.
            var legacy = document.get("groupGreetingOverrides");
            var parsed = document.deepCopy();
            normalizeUuidSet(parsed, "autonomousGroups");
            normalizeUuidSet(parsed, "disabledGroups");
            normalizeUuidSet(parsed, "disabledMaids");
            for (String key : List.of("privateOutletGroups", "videoOutletGroups")) {
                var grant = parsed.get(key);
                if (grant != null && !grant.isJsonNull()) normalizeUuidSet(parsed, key);
            }
            if (legacy != null && legacy.isJsonObject()) {
                var flags = parsed.getAsJsonObject("groupGreetingOverrides");
                flags.entrySet().removeIf(entry -> !entry.getValue().isJsonPrimitive()
                        || !entry.getValue().getAsJsonPrimitive().isBoolean()
                        || !entry.getKey().matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"));
            } else {
                parsed.remove("groupGreetingOverrides");
            }
            var settings = JSON.fromJson(parsed, GroupChatSchedulingSettings.class);
            settings.groupAutonomyOverrides().values().forEach(GroupChatSchedulingSettings::validateAutonomy);
            return settings;
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException | ArithmeticException | NullPointerException invalid) {
            throw new IOException("Unreadable group scheduling settings", invalid);
        }
    }

    private static void normalizeUuidSet(JsonObject document, String key) {
        var list = document.get(key);
        if (list == null) {
            document.add(key, new JsonArray());
            return;
        }
        if (!list.isJsonArray()) throw new IllegalArgumentException("Expected UUID array for " + key);
        for (var value : list.getAsJsonArray()) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                    || !UUID.fromString(value.getAsString()).toString().equalsIgnoreCase(value.getAsString())) {
                throw new IllegalArgumentException("Invalid UUID in " + key);
            }
        }
    }

    private static void validateIdleScopes(JsonObject document) {
        if (!document.has("idleParticipation")) return;
        var rows = document.getAsJsonObject("idleParticipation");
        for (var entry : rows.entrySet()) {
            var row = entry.getValue().getAsJsonObject();
            var version = row.get("version");
            if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                    || version.getAsBigDecimal().longValueExact() < 0) {
                throw new IllegalArgumentException("Invalid idle participation version");
            }
            var selected = row.getAsJsonArray("selected");
            for (var value : selected) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                        || !UUID.fromString(value.getAsString()).toString().equalsIgnoreCase(value.getAsString())) {
                    throw new IllegalArgumentException("Invalid idle participant UUID");
                }
            }
            var scope = JSON.fromJson(row, OrdinaryScope.class);
            if ((scope.mode() != OrdinaryMode.ALL && scope.mode() != OrdinaryMode.SELECTED)
                    || new HashSet<>(scope.selected()).size() != scope.selected().size()
                    || (scope.mode() == OrdinaryMode.ALL && !scope.selected().isEmpty())) {
                throw new IllegalArgumentException("Invalid idle participation roster");
            }
        }
    }

    private static void validateTextOverrides(JsonObject document, String key) {
        var overrides = document.get(key);
        if (overrides == null || overrides.isJsonNull()) return;
        for (var profile : overrides.getAsJsonObject().entrySet()) {
            validateProfile(profile.getValue().getAsJsonObject());
        }
    }

    private static void validateProfile(JsonObject profile) {
        if (positiveInteger(profile, "participants") > GroupChat.MAX_MEMBERS) {
            throw new IllegalArgumentException("Too many group text participants");
        }
        positiveInteger(profile, "repliesPerParticipant");
    }

    private static int positiveInteger(JsonObject profile, String key) {
        var field = profile.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Missing or invalid group text profile field " + key);
        }
        int value = field.getAsBigDecimal().intValueExact();
        if (value <= 0) throw new IllegalArgumentException("Non-positive group text profile field " + key);
        return value;
    }

    private static final int MIN_OUTING_PARTICIPANTS = 2;

    public record OutingPolicy(boolean enabled, Set<UUID> maids, int maxParticipants,
                               int maxDistance, int maxSeconds, int intervalSeconds, boolean pauseWork) {
        public OutingPolicy {
            maids = Set.copyOf(maids);
            if (maids.size() >= GroupChat.MAX_MEMBERS || maxParticipants < 0 || maxParticipants > maids.size()
                    || maxDistance < 5 || maxDistance > 24 || maxSeconds < 1 || maxSeconds > 120
                    || intervalSeconds < 0
                    || enabled && (maxParticipants < MIN_OUTING_PARTICIPANTS || intervalSeconds == 0)) {
                throw new IllegalArgumentException("Invalid group outing policy");
            }
        }
    }

    public record OutingSettingsSnapshot(long version, OutingPolicy policy) {}
}
