package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.core.social.HomeOuting.Outlet;
import com.huhutalk.core.social.HomeOuting.Update;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.huhutalk.core.space.MaidSourceActivity.DAY;
import static com.huhutalk.core.space.MaidSourceActivity.HOME_THRESHOLD;
import static com.huhutalk.core.space.MaidSourceActivity.POLL_TICKS;
import static org.junit.Assert.*;

public class HomeOutingTest {
    private static final String HOME = "minecraft:overworld/64";
    private final MaidSourceActivity.Scope scope = new MaidSourceActivity.Scope("fixture-maid", UUID.randomUUID());
    private final MaidSourceActivity.Publisher noPost = (source, id, text) -> fail("Unexpected space post");
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void coldStartAndUnloadAccumulateOnlyObservedTicksAcrossRestart() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new MaidSourceActivity(world);
        long start = 100 * DAY;
        sample(store, scope, start, start + DAY - POLL_TICKS, true);
        store.forgetObservation(scope.maidId());
        store.close();
        long reload = start + 20 * DAY;
        store = new MaidSourceActivity(world);
        assertTrue(store.candidate(scope, reload, HOME).isEmpty());
        sample(store, scope, reload, reload + DAY, true);
        // Missing time and a rewind supply no observed ticks.
        long resumed = reload + 10 * DAY;
        sample(store, scope, resumed, resumed, true);
        sample(store, scope, reload, reload + DAY - POLL_TICKS, true);
        assertTrue(store.candidate(scope, reload + DAY - POLL_TICKS, HOME).isEmpty());
        sample(store, scope, reload + DAY, reload + DAY + POLL_TICKS, true);
        var candidate = store.candidate(scope, reload + DAY + POLL_TICKS, HOME).orElseThrow();
        assertEquals(HOME_THRESHOLD, candidate.observedTicks());
        store = new MaidSourceActivity(world);
        assertTrue(store.candidate(scope, resumed, HOME).isEmpty());
        sample(store, scope, resumed, resumed, false);
        assertEquals(candidate.id(), store.candidate(scope, resumed, HOME).orElseThrow().id());
    }

    @Test public void responseAndDepartureAreIndependentAndOwnerScoped() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = new MaidSourceActivity(world);
        sample(store, scope, 0, HOME_THRESHOLD, true);
        var candidate = store.candidate(scope, HOME_THRESHOLD, HOME).orElseThrow();
        var nextOwner = new MaidSourceActivity.Scope(scope.maidId(), UUID.randomUUID());
        store.forgetObservation(scope.maidId());
        sample(store, nextOwner, HOME_THRESHOLD, HOME_THRESHOLD + POLL_TICKS, true);
        assertTrue(store.latestOuting(nextOwner).isEmpty());
        assertFalse(store.markOuting(nextOwner, candidate.id(), Update.SHARED, HOME_THRESHOLD, HOME));
        assertTrue(store.candidate(scope, HOME_THRESHOLD, HOME).isEmpty());

        long now = HOME_THRESHOLD + 2 * POLL_TICKS;
        store.forgetObservation(scope.maidId());
        sample(store, scope, now, now, true);
        assertFalse(store.markOuting(scope, candidate.id(), Update.RESPONDED, now, HOME));
        assertTrue(store.markOuting(scope, candidate.id(), Update.SHARED, now, HOME));
        assertTrue(store.markOuting(scope, candidate.id(), Update.UNANSWERED, now, HOME));
        store = new MaidSourceActivity(world);
        assertTrue(store.markOuting(scope, candidate.id(), Update.RESPONDED, now, null));
        assertEquals(Long.valueOf(now), store.latestOuting(scope).orElseThrow().unansweredAt());
        assertEquals(Long.valueOf(now), store.latestOuting(scope).orElseThrow().respondedAt());
        assertNull(store.latestOuting(scope).orElseThrow().completedAt());

        // A disabled mode or move target in the home radius only interrupts observation.
        store.observeHome(scope, now + POLL_TICKS, null, key -> false, true, noPost);
        assertNull(store.latestOuting(scope).orElseThrow().completedAt());
        store.observeHome(scope, now + 2 * POLL_TICKS, null, HOME::equals, true, noPost);
        assertEquals(Long.valueOf(now + 2 * POLL_TICKS), store.latestOuting(scope).orElseThrow().completedAt());
        assertTrue(store.candidate(scope, now + 2 * POLL_TICKS, HOME).isEmpty());
    }

    @Test public void oldPostedAndPendingStayWithTheLegacyOutlet() throws Exception {
        for (boolean pending : List.of(false, true)) {
            Path world = temporary.newFolder().toPath();
            UUID episode = UUID.randomUUID();
            UUID request = UUID.randomUUID();
            writeLegacy(world, episode, pending ? request : null);
            var store = new MaidSourceActivity(world);
            assertEquals(pending ? Outlet.LEGACY_PENDING : Outlet.LEGACY_POSTED,
                    store.latestOuting(scope).orElseThrow().outlet());
            List<UUID> posted = new ArrayList<>();
            MaidSourceActivity.Publisher publish = (source, id, body) -> {
                assertEquals(MaidSource.LIFE_STATUS, source);
                posted.add(id);
            };
            var stranger = new MaidSourceActivity.Scope(scope.maidId(), UUID.randomUUID());
            store.observeHome(stranger, HOME_THRESHOLD, HOME, key -> false, true, noPost);
            assertTrue(store.latestOuting(stranger).isEmpty());
            store.observeHome(scope, HOME_THRESHOLD, HOME, key -> false, true, publish);
            assertTrue(store.candidate(scope, HOME_THRESHOLD, HOME).isEmpty());
            assertEquals(episode, store.latestOuting(scope).orElseThrow().id());
            assertTrue(store.latestOuting(scope).orElseThrow().shared());
            new MaidSourceActivity(world).observeHome(scope, HOME_THRESHOLD + POLL_TICKS,
                    HOME, key -> false, true, publish);
            assertEquals(pending ? List.of(request) : List.of(), posted);
        }
    }

    private void sample(MaidSourceActivity store, MaidSourceActivity.Scope subject,
                        long first, long last, boolean privateOutlet) throws IOException {
        for (long tick = first; tick <= last; tick += POLL_TICKS) {
            store.observeHome(subject, tick, HOME, key -> false, privateOutlet, noPost);
        }
    }

    private void writeLegacy(Path root, UUID episode, UUID pending) throws IOException {
        Path file = root.resolve("huhutalk_space/maid-activity.json");
        Files.createDirectories(file.getParent());
        String draft = pending == null ? "" : """
                ,"pending":{"source":"LIFE_STATUS","requestId":"%s","body":"fixture"}
                """.formatted(pending);
        Files.writeString(file, """
                {"schema":1,"entries":{"fixture-maid":{"owner":"%s",
                "home":{"key":"%s","episode":"%s","ticks":72000,"posted":true},"topics":[]%s}}}
                """.formatted(scope.owner(), HOME, episode, draft));
    }
}
