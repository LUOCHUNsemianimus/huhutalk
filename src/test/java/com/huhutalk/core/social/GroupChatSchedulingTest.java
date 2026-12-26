package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Scheduling;
import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import java.time.Duration;
import com.huhutalk.common.chat.GroupChat.AutonomyProfile;
import com.huhutalk.common.chat.GroupChat.TextProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GroupChatSchedulingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void editsPreserveLegacySettingsAndRejectStaleValues() throws Exception {
        Path world = temporary.newFolder().toPath();
        UUID group = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        Files.writeString(file, """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":3,
                 "autonomousGroups":["%s","%s"],"disabledGroups":["%s"],"disabledMaids":[],
                 "customSetting":"keep"}
                """.formatted(group, other, other));
        var legacy = new Scheduling(true, 2, 3);
        var next = new Scheduling(false, 0, 1);
        var opening = GroupChatSchedulingSettings.load(world, false);
        assertEquals(legacy, opening.forGroup(group));
        assertEquals(Set.of(group), opening.openingCandidates());
        assertEquals(java.time.Duration.ofSeconds(30).toNanos(), opening.openingIdleNanos());
        Files.writeString(file, Files.readString(file).replace(
                "\"customSetting\"", "\"openingIdleSeconds\":45,\"customSetting\""));

        assertTrue(GroupChatSchedulingSettings.update(world, group, legacy, next));
        assertFalse(GroupChatSchedulingSettings.update(world, group, legacy, next));
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.update(world, group, legacy, new Scheduling(true, 1, 1)));

        var reloaded = GroupChatSchedulingSettings.load(world, false);
        assertEquals(next, reloaded.forGroup(group));
        assertEquals(legacy, reloaded.forGroup(other));
        assertEquals(Set.of(), reloaded.openingCandidates());
        assertEquals(java.time.Duration.ofSeconds(45).toNanos(), reloaded.openingIdleNanos());
        assertFalse(reloaded.allows(group, false));
        assertTrue(Files.readString(file).contains("\"customSetting\": \"keep\""));
    }

    @Test
    public void textProfilesResolveAndPersistIndependentlyOfLegacyEdits() throws Exception {
        Path world = temporary.newFolder().toPath();
        Path file = world.resolve("huhutalk_group_scheduling.json");
        UUID group = UUID.randomUUID();
        UUID disabled = UUID.randomUUID();
        String legacy = """
                {"playerRounds":2,"autonomousRounds":2,"autonomousGroups":[],
                 "disabledGroups":["%s"],"disabledMaids":[],
                 "groupOverrides":{"%s":{"playerRounds":0,"autonomousRounds":1}}%s}
                """;
        Files.writeString(file, legacy.formatted(disabled, group, ""));
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(new com.huhutalk.common.chat.GroupChat.TextProfile(2, 1), settings.textForGroup(UUID.randomUUID()));
        assertEquals(0, settings.textParticipantLimit(group));

        Files.writeString(file, legacy.formatted(disabled, group,
                ",\"textProfile\":{\"participants\":3,\"repliesPerParticipant\":2}"));
        settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(0, settings.textParticipantLimit(disabled));
        var defaults = new com.huhutalk.common.chat.GroupChat.TextProfile(3, 2);
        assertEquals(defaults, settings.textForGroup(group));
        var override = new com.huhutalk.common.chat.GroupChat.TextProfile(5, 3);
        var original = settings.textSnapshot(group);
        GroupChatSchedulingSettings.updateTextOverride(world, group, original, defaults);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.updateTextOverride(world, group, original, null));
        var sameValuesOverride = GroupChatSchedulingSettings.load(world, false).textSnapshot(group);
        GroupChatSchedulingSettings.updateTextOverride(world, group, sameValuesOverride, override);
        assertThrows(IllegalStateException.class, () ->
                GroupChatSchedulingSettings.updateTextOverride(world, group, sameValuesOverride, null));
        var oldPreference = new Scheduling(false, 0, 1);
        var newPreference = new Scheduling(true, 4, 2);
        GroupChatSchedulingSettings.update(world, group, oldPreference, newPreference);
        var reopened = GroupChatSchedulingSettings.load(world, false);
        assertEquals(override, reopened.textForGroup(group));
        assertEquals(newPreference, reopened.forGroup(group));

        GroupChatSchedulingSettings.updateTextOverride(world, group, reopened.textSnapshot(group), null);
        assertEquals(defaults, GroupChatSchedulingSettings.load(world, false).textForGroup(group));
        Files.writeString(file, legacy.formatted(disabled, group, ",\"textProfile\":{\"participants\":5}"));
        assertThrows(java.io.IOException.class, () -> GroupChatSchedulingSettings.load(world, false));
    }

    @Test public void legacySchedulingLoadsWithoutOptionalUuidLists() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var group = UUID.randomUUID();
        var profile = new AutonomyProfile(45, false, 1);
        String legacy = """
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "groupHighCadenceOverrides":{"%s":7},
                 "groupTextOverrides":{"%s":{"participants":1,"repliesPerParticipant":2}}}
                """.formatted(group, group);
        Files.writeString(file, legacy);
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertEquals(Set.of(), settings.autonomousGroups());
        assertEquals(Set.of(), settings.disabledGroups());
        assertEquals(Set.of(), settings.disabledMaids());
        assertFalse(settings.allows(group, true));
        assertTrue(settings.allows(group, false));
        assertEquals(Duration.ofSeconds(7).toNanos(), settings.highBudgetIntervalNanos(group));
        assertEquals(new TextProfile(1, 2), settings.textForGroup(group));
        assertEquals(legacy, Files.readString(file));

        GroupChatSchedulingSettings.updateAutonomyOverride(world, group, settings.autonomySnapshot(group), profile);
        String saved = Files.readString(file);
        var persisted = com.google.gson.JsonParser.parseString(saved).getAsJsonObject();
        for (String key : List.of("autonomousGroups", "disabledGroups", "disabledMaids")) {
            assertFalse(key, persisted.has(key));
        }
        var reloaded = GroupChatSchedulingSettings.load(world, false);
        assertEquals(profile, reloaded.autonomySnapshot(group).profile());
        assertEquals(settings.cadence(group), reloaded.cadence(group));
        assertEquals(settings.textForGroup(group), reloaded.textForGroup(group));
        assertEquals(saved, Files.readString(file));
    }

    @Test public void explicitSchedulingUuidListsKeepDisablesAndRejectMalformedValues() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk_group_scheduling.json");
        var group = UUID.randomUUID();
        var otherGroup = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var document = com.google.gson.JsonParser.parseString("""
                {"autonomousEnabled":true,"playerRounds":2,"autonomousRounds":2,
                 "autonomousGroups":["%s","%s"],"disabledGroups":["%s"],"disabledMaids":["%s"]}
                """.formatted(group, otherGroup, group, maid)).getAsJsonObject();
        Files.writeString(file, document.toString());
        var settings = GroupChatSchedulingSettings.load(world, false);
        assertFalse(settings.allows(group, false));
        assertFalse(settings.allows(group, true));
        assertEquals(Set.of(otherGroup), settings.openingCandidates());
        assertEquals(Set.of(maid), settings.disabledMaids());

        for (String key : List.of("autonomousGroups", "disabledGroups", "disabledMaids")) {
            for (String bad : List.of("null", "{}", "\"text\"", "[null]", "[1]", "[true]", "[{}]",
                    "[\"bad-uuid\"]", "[\"1-1-1-1-1\"]")) {
                var malformed = document.deepCopy();
                malformed.add(key, com.google.gson.JsonParser.parseString(bad));
                String saved = malformed.toString();
                Files.writeString(file, saved);
                assertThrows(key + " = " + bad, java.io.IOException.class,
                        () -> GroupChatSchedulingSettings.load(world, false));
                assertEquals(saved, Files.readString(file));
            }
        }
    }

    @Test
    public void ordinaryScopeIsVersionedIndependentlyOfTextProfile() throws Exception {
        var world = temporary.newFolder().toPath();
        var group = UUID.randomUUID();
        var maid = UUID.randomUUID();
        var profile = GroupChatSchedulingSettings.load(world, false).textForGroup(group);
        var legacy = GroupChatSchedulingSettings.ordinaryScope(world, group);
        assertEquals(0, legacy.version());
        assertNull(legacy.mode());
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 0,
                OrdinaryMode.SELECTED, List.of(maid));
        var selected = GroupChatSchedulingSettings.ordinaryScope(world, group);
        assertEquals(1, selected.version());
        assertTrue(selected.includes(maid));
        assertFalse(selected.includes(UUID.randomUUID()));
        assertThrows(IllegalStateException.class, () -> GroupChatSchedulingSettings.updateOrdinaryScope(
                world, group, 0, OrdinaryMode.ALL, List.of()));
        GroupChatSchedulingSettings.updateOrdinaryScope(world, group, 1,
                OrdinaryMode.ALL, List.of());
        assertTrue(GroupChatSchedulingSettings.ordinaryScope(world, group).includes(UUID.randomUUID()));
        assertEquals(profile, GroupChatSchedulingSettings.load(world, false).textForGroup(group));
    }
}
