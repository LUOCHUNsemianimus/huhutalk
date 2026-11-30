package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.Assert.*;

public class MaidLifeStoreTest {
    private static final int POLL = 200;
    private static final String MAID = "fixture-maid";
    private static final Sample WORK = new Sample(true, "home", false, "fixture:task", true, true, true);
    private final UUID owner = UUID.randomUUID();
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void currentObservationNeverSpansUnloadRestartOrAnUnobservedOwner() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        assertTrue(store.profile(owner, MAID, 100_000, POLL).isEmpty());
        store.observe(owner, MAID, 100_000, WORK, POLL);
        store.observe(owner, MAID, 100_200, WORK, POLL);
        var active = store.profile(owner, MAID, 100_200, POLL).orElseThrow();
        assertEquals(POLL, active.current().observedTaskTicks());
        assertEquals(POLL, active.lastMeeting().observedTogetherTicks());
        assertTrue(active.recentWorkOutputs().isEmpty());
        store.forget(MAID);
        assertNull(store.profile(owner, MAID, 100_200, POLL).orElseThrow().current());
        store.observe(owner, MAID, 100_400, WORK, POLL);
        assertEquals(0, store.profile(owner, MAID, 100_400, POLL).orElseThrow().current().observedTaskTicks());
        store.flush();

        store = new MaidLifeStore(world);
        var restored = store.profile(owner, MAID, 100_600, POLL).orElseThrow();
        assertNull(restored.current());
        assertEquals(100_400, restored.lastObserved().at());
        assertEquals(2, restored.recentWorkModes().size());
        store.observe(owner, MAID, 100_600, WORK, POLL);
        assertEquals(0, store.profile(owner, MAID, 100_600, POLL).orElseThrow().lastMeeting().observedTogetherTicks());

        UUID successor = UUID.randomUUID();
        assertTrue(store.profile(successor, MAID, 100_600, POLL).isEmpty());
        store.observe(successor, MAID, 100_800, WORK, POLL);
        assertNull(store.profile(owner, MAID, 100_800, POLL).orElseThrow().current());
        assertEquals(0, store.profile(successor, MAID, 100_800, POLL).orElseThrow().current().observedTaskTicks());
        assertTrue(new MaidLifeStore(temporary.newFolder().toPath()).profile(owner, MAID, 100_800, POLL).isEmpty());
    }

    @Test public void modesAndMetadataAreBoundedAndOutputsRequireEvents() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new MaidLifeStore(world);
        for (int index = 0; index < 40; index++) {
            store.observe(owner, MAID, index * POLL,
                    new Sample(false, null, false, "fixture:task_" + index, true, false, false), POLL);
            store.record(owner, MAID, new Event(Kind.OWNER_MESSAGE, Audience.OWNER_ONLY, "message-" + index, index));
        }
        var craft = new Event(Kind.CRAFT_OUTPUT, Audience.OWNER_ONLY, "fixture-craft", 10_000);
        store.record(owner, MAID, craft);
        store.record(owner, MAID, craft);
        store.flush();
        var view = new MaidLifeStore(world).profile(owner, MAID, 10_000, POLL).orElseThrow();
        assertEquals(16, view.recentWorkModes().size());
        assertEquals(32, view.recentEvents().size());
        assertEquals(craft, view.recentWorkOutputs().getFirst());
        assertEquals(1, view.recentWorkOutputs().size());
    }
}
