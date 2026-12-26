package com.huhutalk.core.social;

import java.time.Duration;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.huhutalk.common.chat.PaceProfile.SAVE;
import static com.huhutalk.common.chat.PaceProfile.DAILY;
import static org.junit.Assert.*;

public class GroupPaceRuntimeTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sharedJudgmentAndRepliesRespectCapsAndSurviveRestart() throws Exception {
        var root = temp.newFolder().toPath();
        var group = UUID.randomUUID();
        var store = new GroupPaceStore(root);
        store.advance(group, 10, 0, true);
        GroupPacePolicy.Progress progress = null;
        for (int tick = 1200; tick <= 48_000; tick += 1200) {
            progress = store.advance(group, 10, tick, true);
        }
        var run = new GroupPaceRuntime(progress.slot(SAVE),
                new GroupPacePolicy.Hint(GroupPacePolicy.Topic.QUIET, 0), 100);
        assertTrue(run.current(10, 100, SAVE));
        assertFalse(run.current(10, 100, DAILY));
        assertFalse(run.current(10, 100, null));
        assertFalse(run.current(11, 100, SAVE));
        assertFalse(run.current(10, 100 + Duration.ofSeconds(SAVE.seconds).toNanos(), SAVE));
        assertTrue(run.charge(store, group, 10, false));
        assertTrue(run.charge(store, group, 10, true));
        assertFalse(run.canRequest(false));
        assertTrue(run.charge(store, group, 10, true));
        assertFalse(run.charge(store, group, 10, true));
        store.flush();
        var restarted = new GroupPaceStore(root).advance(group, 10, 0, false);
        assertEquals(3, restarted.total());
        assertEquals(1, restarted.sessions());
    }

    @Test public void effectiveIntervalSurvivesDebitAndCrossDayRestart() throws Exception {
        var root = temp.newFolder().toPath();
        var group = UUID.randomUUID();
        var store = new GroupPaceStore(root);
        var cadence = new GroupPaceRuntime.Cadence(5, true);
        var progress = store.advance(group, 10, 0, true);
        for (int tick = 1200; tick <= 6000; tick += 1200) {
            progress = store.advance(group, 10, tick, true);
        }
        var hint = progress.select(SAVE, java.util.List.of(), 0, false, false, cadence.bypass(), cadence.minutes());
        assertNotNull(hint);
        assertFalse(progress.due(SAVE));
        var runtime = new GroupPaceRuntime(progress.slot(SAVE), hint, 100, null, cadence);
        assertTrue(runtime.current(10, 100, SAVE, cadence));
        assertFalse(runtime.current(10, 100, SAVE, new GroupPaceRuntime.Cadence(5, false)));
        assertFalse(runtime.current(10, 100, SAVE, new GroupPaceRuntime.Cadence(6, true)));
        assertTrue(runtime.charge(store, group, 10, false));
        assertTrue(runtime.charge(store, group, 10, true));
        store.markReply(group, 10, 6000);

        var restarted = new GroupPaceStore(root);
        assertEquals(2, restarted.advance(group, 10, 0, true).total());
        var nextDay = restarted.advance(group, 11, 0, true);
        assertEquals(0, nextDay.total());
        assertFalse(nextDay.intervalDue(5));
        assertFalse(runtime.charge(restarted, group, 11, false));
        for (int tick = 1200; tick <= 6000; tick += 1200) {
            nextDay = restarted.advance(group, 11, tick, true);
        }
        assertTrue(nextDay.intervalDue(5));
        assertTrue(nextDay.due(SAVE, false, 5));
    }

    @Test public void silenceRequiresAnExactPublicEnvelope() {
        assertTrue(GroupChatScheduler.explicitPlayerSilence("{\"mode\":\"silence\",\"text\":\"\"}"));
        assertFalse(GroupChatScheduler.explicitPlayerSilence("{\"mode\":\"silence\",\"text\":\"\",\"video_owner\":true}"));
        assertFalse(GroupChatScheduler.explicitPlayerSilence("{\"mode\":\"silence\",\"text\":null}"));
        assertFalse(GroupChatScheduler.explicitPlayerSilence(null));
    }
}

