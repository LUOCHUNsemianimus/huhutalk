// Adapted for Forge from HuhuTalk v1.2.2 (57cad05a3006612f51f9fc778e9b88cb1482deef).
// https://github.com/LUOCHUNsemianimus/huhutalk — Apache-2.0, see LICENSES/Apache-2.0.txt.
package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.social.HomeOuting;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static com.huhutalk.core.space.MaidSourceActivity.DAY;
import static com.huhutalk.core.space.MaidSourceActivity.HOME_THRESHOLD;
import static com.huhutalk.core.space.MaidSourceActivity.POLL_TICKS;
import static org.junit.Assert.*;

public class MaidSourceActivityTest {
    private static final String HOME = "fixture-home";
    private final UUID owner = UUID.randomUUID();
    private final UUID friend = UUID.randomUUID();
    private final SpaceSubject maid = SpaceSubject.maid("fixture-maid");
    private final MaidSourceActivity.Scope scope = new MaidSourceActivity.Scope(maid.id(), owner);
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void privateOutingSurvivesRestartAndDoesNotRepostWhenMaidLeaves() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = store(world);
        var publish = publisher(store);
        var activity = new MaidSourceActivity(world);
        for (long tick = 0; tick <= HOME_THRESHOLD; tick += POLL_TICKS) {
            activity.observeHome(scope, tick, HOME, key -> false, true, publish);
        }
        UUID episode = activity.candidate(scope, HOME_THRESHOLD, HOME).orElseThrow().id();
        assertTrue(activity.markOuting(scope, episode, HomeOuting.Update.SHARED, HOME_THRESHOLD, HOME));
        assertTrue(posts(store).isEmpty());
        var reopened = new MaidSourceActivity(world);
        assertEquals(episode, reopened.awaitingReply(scope).orElseThrow().id());
        var other = new MaidSourceActivity.Scope(scope.maidId(), friend);
        assertTrue(reopened.recordOwnerReply(other, episode, HOME_THRESHOLD + 1).isEmpty());
        assertTrue(reopened.recordOwnerReply(scope, UUID.randomUUID(), HOME_THRESHOLD + 1).isEmpty());
        assertTrue(reopened.recordOwnerReply(scope, episode, HOME_THRESHOLD + 1).isPresent());
        assertTrue(reopened.recordOwnerReply(scope, episode, HOME_THRESHOLD + 2).isEmpty());
        assertNull(reopened.latestOuting(scope).orElseThrow().completedAt());
        reopened.observeHome(scope, HOME_THRESHOLD + POLL_TICKS, null, HOME::equals, true, publish);
        reopened.journeyArrival(scope, HOME_THRESHOLD + 2 * POLL_TICKS, "outing-goal", 64L * 64, HOME::equals, publish);
        var completed = new MaidSourceActivity(world).latestOuting(scope).orElseThrow();
        assertEquals(Long.valueOf(HOME_THRESHOLD + 1), completed.respondedAt());
        assertEquals(Long.valueOf(HOME_THRESHOLD + POLL_TICKS), completed.completedAt());
        assertTrue(posts(store).isEmpty());
    }

    @Test public void savedInvitationExpiresAfterDepartureAndKeepsPreviousCompletion() throws Exception {
        Path world = temporary.newFolder().toPath();
        Path saved = world.resolve("huhutalk_space/maid-activity.json");
        Files.createDirectories(saved.getParent());
        UUID episode = UUID.randomUUID();
        UUID previous = UUID.randomUUID();
        Files.writeString(saved, """
                {"schema":1,"entries":{"%s":{"owner":"%s",
                  "home":{"key":"fixture-home","episode":"%s","ticks":48000,"posted":true},
                  "outing":{"id":"%s","homeKey":"fixture-home","observedTicks":48000,
                            "outlet":"PRIVATE","sharedAt":50000},
                  "previousOutings":[{"id":"%s","homeKey":"fixture-home","observedTicks":49000,
                                      "outlet":"PRIVATE","sharedAt":20000,"completedAt":30000}]}}}
                """.formatted(scope.maidId(), owner, episode, episode, previous));

        var activity = new MaidSourceActivity(world);
        var other = new MaidSourceActivity.Scope(scope.maidId(), friend);
        assertTrue(activity.replyTarget(other, 50001).isEmpty());
        assertEquals(episode, activity.replyTarget(scope, 50001).orElseThrow().id());
        activity.observeLegacyDeparture(scope, 50002, HOME::equals);
        var reopened = new MaidSourceActivity(world);
        assertEquals(48000L, reopened.latestOuting(scope).orElseThrow().observedTicks());
        assertEquals(Long.valueOf(50002), reopened.latestOuting(scope).orElseThrow().completedAt());
        assertEquals(Long.valueOf(30000), reopened.recentOutings(scope).stream()
                .filter(outing -> outing.id().equals(previous)).findFirst().orElseThrow().completedAt());
        assertTrue(reopened.recordOwnerReply(scope, episode, 50002 + DAY).isEmpty());
        assertNull(new MaidSourceActivity(world).latestOuting(scope).orElseThrow().respondedAt());
    }

    private SpaceStore store(Path world) {
        return new SpaceStore(world, ignored -> owner,
                (left, right) -> (left.equals(owner) && right.equals(friend))
                        || (left.equals(friend) && right.equals(owner)));
    }

    private MaidSourceActivity.Publisher publisher(SpaceStore store) {
        return (source, request, body) -> store.publishMaid(maid, request, source, body, null);
    }

    private List<Post> posts(SpaceStore store) throws IOException {
        return store.authorSpace(SpaceSubject.player(owner), maid, 0, 10).entries().stream()
                .map(view -> view.post()).toList();
    }
}
