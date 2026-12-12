package com.huhutalk.core.social;

import com.huhutalk.network.GroupOrdinaryParticipationPayloads.OrdinaryMode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupChatSchedulingSettingsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void openingWithZeroLegacyRoundsAdmitsOnlySmart() throws Exception {
        var root = temporary.getRoot().toPath();
        var group = UUID.randomUUID();
        var disabled = UUID.randomUUID();
        var closed = UUID.randomUUID();
        Files.writeString(root.resolve("huhutalk_group_scheduling.json"), """
                {"disabledGroups":["%s"],"groupOverrides":{
                  "%s":{"opening":true,"playerRounds":2,"autonomousRounds":0},
                  "%s":{"opening":true,"playerRounds":2,"autonomousRounds":0},
                  "%s":{"opening":false,"playerRounds":2,"autonomousRounds":2}
                }}
                """.formatted(disabled, group, disabled, closed));
        var settings = GroupChatSchedulingSettings.load(root, false);
        assertEquals(java.util.Set.of(group), settings.openingCandidates());
        assertTrue(settings.admitsOpening(group, OrdinaryMode.SMART));
        assertFalse(settings.admitsOpening(group, OrdinaryMode.ALL));
        assertTrue(settings.sameSmartOpening(group, settings));
        assertFalse(settings.sameEnabledOpening(group, settings));
        assertFalse(settings.admitsOpening(disabled, OrdinaryMode.SMART));
        assertFalse(settings.admitsOpening(closed, OrdinaryMode.SMART));
    }

    @Test
    public void quietSetupUpdatesOnlyItsGroupAndCanBeRepeated() throws Exception {
        var root = temporary.getRoot().toPath();
        var group = UUID.randomUUID();
        var disabled = UUID.randomUUID();
        var file = root.resolve("huhutalk_group_scheduling.json");
        Files.writeString(file, """
                {"disabledGroups":["%s"],"groupAutonomyOverrides":{
                  "%s":{"openingIdleSeconds":40,"greeting":true,"existingMembers":1}
                }}
                """.formatted(disabled, group));
        assertFalse(GroupChatSchedulingSettings.quietDirector(root, group));
        GroupChatSchedulingSettings.configureQuietDirector(root, group, false);
        var scope = GroupChatSchedulingSettings.ordinaryScope(root, group);
        assertEquals(OrdinaryMode.SMART, scope.mode());
        var settings = GroupChatSchedulingSettings.load(root, false);
        var profile = settings.autonomySnapshot(group).profile();
        assertEquals(300, profile.openingIdleSeconds());
        assertTrue(profile.greeting());
        assertEquals(1, profile.existingMembers());
        assertTrue(settings.forGroup(group).opening());
        assertTrue(GroupChatSchedulingSettings.quietDirector(root, group));
        assertFalse(GroupChatSchedulingSettings.quietDirector(root, disabled));
        var first = Files.readString(file);
        GroupChatSchedulingSettings.configureQuietDirector(root, group, false);
        assertThrows(SecurityException.class, () -> GroupChatSchedulingSettings.configureQuietDirector(root, disabled, false));
        assertEquals(first, Files.readString(file));

        GroupChatSchedulingSettings.updateOrdinaryScope(root, group, scope.version(),
                OrdinaryMode.ALL, List.of());
        assertFalse(GroupChatSchedulingSettings.quietDirector(root, group));
    }
}
