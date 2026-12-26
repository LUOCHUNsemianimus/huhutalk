package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class RhythmLinkTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void unifiedPreservesBudgetAndHistory() throws Exception {
        var root = temp.newFolder().toPath();
        var store = new SocialPolicyStore(root);
        store.setWorld(store.world().withBudget(42, false, false));
        store.setIntervals(50, 7, 80);
        var before = store.controls();
        assertTrue(store.setUnifiedRhythm(Rhythm.ACTIVE));
        assertEquals(Activity.ACTIVE, store.world().activity());
        assertEquals(15, store.controls().groupMinutes());
        assertEquals(40, store.controls().privateMinutes());
        assertEquals(15, store.controls().spaceMinutes());
        assertEquals(before.savedPrivate(), store.controls().savedPrivate());
        assertEquals(42, store.world().dailyLimit());
        assertEquals(store.controls(), new SocialPolicyStore(root).controls());
        assertThrows(IllegalArgumentException.class, () -> store.setUnifiedRhythm(Rhythm.CUSTOM));
        store.setWorld(store.world().withActivity(Activity.OFF));
        var off = store.controls();
        assertFalse(store.setUnifiedRhythm(Rhythm.DAILY));
        assertEquals(off, store.controls());
    }

    @Test public void raiseChecksAndPreservesCustom() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        assertEquals(30, effectiveWorldGroupMinutes(store.controls(), store.world().activity()));
        assertFalse(store.raiseGroupRhythm(30, Rhythm.DAILY));
        assertThrows(IllegalArgumentException.class, () -> store.raiseGroupRhythm(4, Rhythm.CUSTOM));
        assertThrows(IllegalArgumentException.class, () -> store.raiseGroupRhythm(241, Rhythm.CUSTOM));
        assertThrows(IllegalArgumentException.class, () -> store.raiseGroupRhythm(29, Rhythm.DAILY));
        store.setIntervals(60, 7, 80);
        var saved = store.controls();
        assertTrue(store.raiseGroupRhythm(15, Rhythm.ACTIVE));
        assertEquals(Rhythm.CUSTOM, store.controls().rhythm());
        assertEquals(7, store.controls().privateMinutes());
        assertEquals(80, store.controls().spaceMinutes());
        assertEquals(saved.savedGroup(), store.controls().savedGroup());
        assertEquals(Activity.ACTIVE, store.world().activity());
        store.setIntervals(0, 7, 80);
        assertFalse(store.raiseGroupRhythm(5, Rhythm.CUSTOM));
        store.setIntervals(60, 7, 80);
        store.setWorld(store.world().withBudget(42, false, true));
        assertFalse(store.raiseGroupRhythm(5, Rhythm.CUSTOM));
        store.setWorld(store.world().withBudget(42, false, false).withActivity(Activity.OFF));
        assertFalse(store.raiseGroupRhythm(5, Rhythm.CUSTOM));
    }

    @Test public void presetRaiseNeverSlowsChannelsOrActivity() throws Exception {
        var store = new SocialPolicyStore(temp.newFolder().toPath());
        store.setUnifiedRhythm(Rhythm.SAVE);
        assertTrue(store.raiseGroupRhythm(30, Rhythm.DAILY));
        assertEquals(Rhythm.DAILY, store.controls().rhythm());
        assertEquals(Activity.DAILY, store.world().activity());
        assertEquals(65, store.controls().privateMinutes());
        assertTrue(store.raiseGroupRhythm(15, Rhythm.ACTIVE));
        assertEquals(Activity.ACTIVE, store.world().activity());
        assertEquals(Rhythm.ACTIVE, store.controls().rhythm());
    }
}
