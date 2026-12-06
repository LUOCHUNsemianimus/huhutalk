package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpaceParticipationSettingsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void randomLikeSettingsAreIndependentAndUseExclusiveProbabilityBoundary() throws Exception {
        var world = folder.getRoot().toPath();
        var owner = UUID.randomUUID();
        var settings = new SpaceParticipationSettings.RandomLike(true, 51, 60);
        assertFalse(SpaceParticipationSettings.readRandomLike(world, owner).enabled());
        SpaceParticipationSettings.writeTiming(world, owner, new SpaceParticipationSettings.Timing(1, 2));
        SpaceParticipationSettings.writeRandomLike(world, owner, settings);
        assertEquals(settings, SpaceParticipationSettings.readRandomLike(world, owner));
        assertEquals(new SpaceParticipationSettings.Timing(1, 2), SpaceParticipationSettings.readTiming(world, owner));
        assertFalse(SpaceParticipationSettings.readRandomLike(world, UUID.randomUUID()).enabled());
        assertTrue(settings.includesRoll(50));
        assertFalse(settings.includesRoll(51));
        assertTrue(new SpaceParticipationSettings.RandomLike(true, 100, 0).includesRoll(99));
        assertFalse(new SpaceParticipationSettings.RandomLike(true, 0, 0).includesRoll(0));
        assertFalse(new SpaceParticipationSettings.RandomLike(false, 100, 0).includesRoll(0));
    }

    @Test public void randomLikeRangeReadsLegacySettingsAndFollowsCurrentSelection() throws Exception {
        var world = folder.getRoot().toPath();
        var owner = UUID.randomUUID();
        var directory = Files.createDirectories(world.resolve("huhutalk_space"));
        Files.writeString(directory.resolve("space-participation.properties"), "randomLike." + owner + "=true:50:4");
        var legacy = SpaceParticipationSettings.readRandomLike(world, owner);
        var smart = new Participation(ParticipationMode.SMART, List.of());
        assertEquals(new SpaceParticipationSettings.RandomLike(true, 50, 4), legacy);
        assertTrue(legacy.includesContact(smart, "maid-a"));

        var scoped = new SpaceParticipationSettings.RandomLike(true, 50, 4,
                SpaceParticipationSettings.RandomLikeScope.SELECTED);
        SpaceParticipationSettings.writeRandomLike(world, owner, scoped);
        var selected = new Participation(ParticipationMode.SELECTED, List.of("maid-a"));
        SpaceParticipationSettings.write(world, owner, selected);
        var reopened = SpaceParticipationSettings.readRandomLike(world, owner);
        assertEquals(scoped, reopened);
        assertTrue(reopened.includesContact(SpaceParticipationSettings.read(world, owner), "maid-a"));
        assertFalse(reopened.includesContact(selected, "maid-b"));
        assertFalse(reopened.includesContact(smart, "maid-a"));
    }

    @Test public void timingDefaultsRoundTripsAndPreservesModes() throws Exception {
        var world = folder.getRoot().toPath();
        var author = UUID.randomUUID();
        var other = UUID.randomUUID();
        assertEquals(new SpaceParticipationSettings.Timing(4, 2), SpaceParticipationSettings.readTiming(world, author));
        SpaceParticipationSettings.write(world, author, new Participation(ParticipationMode.ALL, List.of()));
        SpaceParticipationSettings.writeTiming(world, author, new SpaceParticipationSettings.Timing(0, 60));
        assertEquals(new SpaceParticipationSettings.Timing(0, 60), SpaceParticipationSettings.readTiming(world, author));
        assertEquals(new SpaceParticipationSettings.Timing(4, 2), SpaceParticipationSettings.readTiming(world, other));
        assertEquals(ParticipationMode.ALL, SpaceParticipationSettings.read(world, author).mode());
        SpaceParticipationSettings.write(world, author, null);
        assertEquals(new SpaceParticipationSettings.Timing(0, 60), SpaceParticipationSettings.readTiming(world, author));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> new SpaceParticipationSettings.Timing(-1, 2));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> new SpaceParticipationSettings.Timing(4, 61));
    }

    @Test public void retainsOnlyPreviouslySelectedOwnedContactsWhenUnavailable() throws Exception {
        var world = folder.getRoot().toPath();
        var author = UUID.randomUUID();
        var other = UUID.randomUUID();
        var dir = Files.createDirectory(world.resolve("huhutalk_space"));
        var path = dir.resolve("space-participation.properties");
        String original = author + "=SELECTED:maid-a,maid-b\n" + other + "=SELECTED:maid-d\n";
        Files.writeString(path, original);
        var previous = SpaceParticipationSettings.read(world, author);
        assertEquals(original, Files.readString(path));
        var eligible = Set.of("maid-a", "maid-c");
        var owned = Set.of("maid-a", "maid-b", "maid-c", "maid-d");
        var next = new Participation(ParticipationMode.SELECTED, List.of("maid-a", "maid-b", "maid-c"));
        assertTrue(SpaceParticipationSettings.validSelection(next, previous, eligible, owned::contains));
        assertFalse(SpaceParticipationSettings.validSelection(next, previous, eligible, eligible::contains));
        var otherSelection = SpaceParticipationSettings.read(world, other);
        assertFalse(SpaceParticipationSettings.validSelection(otherSelection, previous, eligible, owned::contains));
        SpaceParticipationSettings.write(world, author, next);
        var saved = SpaceParticipationSettings.read(world, author);
        assertEquals(next, saved);
        assertEquals(otherSelection, SpaceParticipationSettings.read(world, other));
        assertEquals(List.of("maid-a", "maid-c"),
                SpaceParticipationSettings.automaticTargets(saved, List.of("maid-a", "maid-c")));
        assertEquals(List.of("maid-a", "maid-b", "maid-c"),
                SpaceParticipationSettings.automaticTargets(saved, List.of("maid-a", "maid-b", "maid-c")));
        var removed = new Participation(ParticipationMode.SELECTED, List.of("maid-a", "maid-c"));
        assertTrue(SpaceParticipationSettings.validSelection(removed, saved, eligible, owned::contains));
        SpaceParticipationSettings.write(world, author, removed);
        assertEquals(removed, SpaceParticipationSettings.read(world, author));
    }

    @Test public void readsWorldLocalAuthorModesAndDefaultsToSmart() throws Exception {
        var world = folder.getRoot().toPath();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        assertEquals(ParticipationMode.SMART, SpaceParticipationSettings.read(world, first).mode());
        var dir = Files.createDirectory(world.resolve("huhutalk_space"));
        Files.writeString(dir.resolve("space-participation.properties"), first + "=ALL\n" + second + "=OFF\n");
        assertEquals(ParticipationMode.ALL, SpaceParticipationSettings.read(world, first).mode());
        assertEquals(ParticipationMode.OFF, SpaceParticipationSettings.read(world, second).mode());
        assertEquals(ParticipationMode.SMART, SpaceParticipationSettings.read(world, UUID.randomUUID()).mode());
    }

    @Test public void repairsOneAuthorAndRestoresWithoutChangingOtherAuthors() throws Exception {
        var world = folder.getRoot().toPath();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var dir = Files.createDirectory(world.resolve("huhutalk_space"));
        Files.writeString(dir.resolve("space-participation.properties"), first + "=BROKEN\n" + second + "=ALL\n");
        org.junit.Assert.assertThrows(java.io.IOException.class, () -> SpaceParticipationSettings.read(world, first));
        var selected = new Participation(ParticipationMode.SELECTED, List.of("maid-a", "maid-b"));
        SpaceParticipationSettings.write(world, first, selected);
        assertEquals(selected, SpaceParticipationSettings.read(world, first));
        var empty = new Participation(ParticipationMode.SELECTED, List.of());
        SpaceParticipationSettings.write(world, first, empty);
        assertEquals(empty, SpaceParticipationSettings.read(world, first));
        SpaceParticipationSettings.write(world, first, null);
        assertEquals(ParticipationMode.SMART, SpaceParticipationSettings.read(world, first).mode());
        assertEquals(ParticipationMode.ALL, SpaceParticipationSettings.read(world, second).mode());
    }
}
