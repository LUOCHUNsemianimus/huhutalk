package com.huhutalk.core.social;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class RhythmTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final long NOW = 1_700_000_000_000L;

    private void stripRhythm(Path root) throws Exception {
        Path file = root.resolve("huhutalk_social/policy.json");
        var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var controls = json.getAsJsonObject("controls");
        for (String key : new String[]{"rhythm", "savedGroup", "savedPrivate", "savedSpace", "hasSavedCustom"}) controls.remove(key);
        Files.writeString(file, json.toString());
    }

    @Test public void legacyMigrationAndRestart() throws Exception {
        Path root = temp.newFolder().toPath();
        var p = new SocialPolicyStore(root);
        p.setWorld(p.world().withBudget(42, false, false));
        stripRhythm(root);
        p = new SocialPolicyStore(root);
        assertNull(p.controls().rhythm());
        assertEquals(0, p.controls().groupMinutes());
        p.setWorld(p.world().withActivity(Activity.QUIET));
        assertNull(p.controls().rhythm());
        p.setIntervals(0, 5, 240);
        stripRhythm(root);
        p = new SocialPolicyStore(root);
        assertEquals(Rhythm.CUSTOM, p.controls().rhythm());
        assertTrue(p.controls().hasSavedCustom());
        assertEquals(0, p.controls().savedGroup());
        assertEquals(5, p.controls().savedPrivate());
        assertEquals(240, p.controls().savedSpace());
        p.setRhythm(Rhythm.SAVE, 0, 0, 0);
        assertEquals(p.controls(), new SocialPolicyStore(root).controls());
    }

    @Test public void modesBoundariesAndSameValues() throws Exception {
        var p = new SocialPolicyStore(temp.newFolder().toPath());
        assertThrows(IllegalArgumentException.class, () -> p.setRhythm(Rhythm.CUSTOM, 4, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> p.setRhythm(Rhythm.CUSTOM, 0, 241, 0));
        assertThrows(IllegalArgumentException.class, () -> p.setRhythm(Rhythm.SAVE, 5, 0, 0));
        p.setRhythm(Rhythm.CUSTOM, 60, 130, 60);
        long generation = p.controls().generation();
        p.setRhythm(Rhythm.SAVE, 0, 0, 0);
        assertEquals(generation + 1, p.controls().generation());
        assertEquals(Rhythm.SAVE, p.controls().rhythm());
        assertEquals(60, p.controls().savedGroup());
        generation = p.controls().generation();
        p.setRhythm(Rhythm.SAVE, 0, 0, 0);
        assertEquals(generation, p.controls().generation());
        p.setRhythm(Rhythm.CUSTOM, 0, 5, 240);
        assertEquals(0, p.controls().groupMinutes());
        p.setRhythm(Rhythm.CUSTOM, 0, 0, 0);
        assertTrue(p.controls().hasSavedCustom());
        assertEquals(Rhythm.CUSTOM, p.controls().rhythm());
    }

    @Test public void worldChangesAndBudgetRemainIndependent() throws Exception {
        Path root = temp.newFolder().toPath();
        var p = new SocialPolicyStore(root);
        p.setWorld(p.world().withBudget(20, false, false));
        p.setRhythm(Rhythm.CUSTOM, 5, 0, 240);
        p.setWorld(p.world().withActivity(Activity.QUIET));
        assertEquals(Rhythm.SAVE, p.controls().rhythm());
        assertEquals(130, p.controls().privateMinutes());
        assertEquals(5, p.controls().savedGroup());
        p.setWorld(p.world().withActivity(Activity.OFF));
        p.setWorld(p.world().withActivity(Activity.ACTIVE));
        assertEquals(Rhythm.SAVE, p.controls().rhythm());
        p.setWorld(p.world().withActivity(Activity.DAILY));
        assertEquals(Rhythm.DAILY, p.controls().rhythm());
        assertEquals(65, p.controls().privateMinutes());
        assertTrue(p.resetToday(NOW));
        assertTrue(p.unlimitedAutomation(true));
        p.setWorld(p.world().withBudget(20, false, true));
        assertEquals(Rhythm.DAILY, p.controls().rhythm());
        assertEquals(240, p.controls().savedSpace());
        assertEquals(p.controls(), new SocialPolicyStore(root).controls());
    }
}
