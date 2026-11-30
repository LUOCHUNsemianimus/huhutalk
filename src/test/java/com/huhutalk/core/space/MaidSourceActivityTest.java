package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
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
import java.util.concurrent.atomic.AtomicReference;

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

    @Test public void acceptedChatPublishesOnlyAllowlistedGameTopicsAndHonorsPrivacy() throws Exception {
        Path world = temporary.newFolder().toPath();
        var activity = new MaidSourceActivity(world);
        var store = store(world);
        var publish = publisher(store);
        SpaceSubject stranger = SpaceSubject.player(UUID.randomUUID());
        SpaceSubject contact = SpaceSubject.player(friend);
        String secret = "Fixture Alice lives at 123 Example Road, call 555-0100";
        activity.ownerMessage(scope, 0, secret, publish);
        assertTrue(posts(store).isEmpty());
        activity.ownerMessage(scope, 0, secret + "; let's try redstone at 123 64 456", publish);
        Post topic = posts(store).getFirst();
        assertTrue(topic.text().contains("红石"));
        assertFalse(topic.text().contains("Alice"));
        assertFalse(topic.text().contains("123"));
        assertTrue(store.detail(contact, topic.id()).isPresent());
        assertTrue(store.detail(stranger, topic.id()).isEmpty());
        store.updatePrivacySettings(owner, old -> new PrivacySettings(MaidTopicVisibility.PUBLIC,
                old.maidFeed(), old.playerFeed()));
        assertTrue(store.detail(stranger, topic.id()).isPresent());
        store.updatePrivacySettings(owner, old -> new PrivacySettings(MaidTopicVisibility.OWNER_ONLY,
                old.maidFeed(), old.playerFeed()));
        assertTrue(store.detail(contact, topic.id()).isEmpty());
        assertTrue(store.detail(SpaceSubject.player(owner), topic.id()).isPresent());
    }

    @Test public void chatCooldownAndTopicDeduplicationSurviveReopen() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = store(world);
        var publish = publisher(store);
        new MaidSourceActivity(world).ownerMessage(scope, 0, "红石", publish);
        var reopened = new MaidSourceActivity(world);
        reopened.ownerMessage(scope, DAY - 1, "nether portal", publish);
        reopened.ownerMessage(scope, DAY, "redstone", publish);
        assertEquals(1, posts(store).size());
        reopened.ownerMessage(scope, DAY, "nether portal", publish);
        assertEquals(2, posts(store).size());
        assertTrue(posts(store).getFirst().text().contains("下界"));
    }

    @Test public void privateTopicStaysBoundToItsOriginalOwnerAndUnboundPostsFailClosed() throws Exception {
        Path world = temporary.newFolder().toPath();
        var actualOwner = new AtomicReference<>(owner);
        var store = new SpaceStore(world, ignored -> actualOwner.get(), (left, right) -> true);
        new MaidSourceActivity(world).ownerMessage(scope, 0, "红石", publisher(store));
        Post topic = posts(store).getFirst();
        var successor = UUID.randomUUID();
        actualOwner.set(successor);
        store.updatePrivacySettings(successor, old -> new PrivacySettings(MaidTopicVisibility.PUBLIC,
                old.maidFeed(), old.playerFeed()));
        assertTrue(store.detail(SpaceSubject.player(successor), topic.id()).isEmpty());
        assertTrue(store.detail(SpaceSubject.player(friend), topic.id()).isEmpty());
        assertTrue(store.detail(maid, topic.id()).isEmpty());

        actualOwner.set(owner);
        assertTrue(store.detail(SpaceSubject.player(owner), topic.id()).isPresent());
        Path metadata = world.resolve("huhutalk_space/space.json");
        Files.writeString(metadata, Files.readString(metadata).replace("\"topicOwner\":\"" + owner + "\",", "")
                .replace(",\"topicOwner\":\"" + owner + "\"", ""));
        assertTrue(store.detail(SpaceSubject.player(owner), topic.id()).isEmpty());
    }

    @Test public void firstHomeObservationIgnoresOldWorldAgeAndRestartsFromCheckpoint() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = store(world);
        var publish = publisher(store);
        store.publishMaid(maid, UUID.randomUUID(), MaidSource.WORLD_NEWS, "Printed fixture", null);
        long oldWorld = 100 * DAY;
        var activity = new MaidSourceActivity(world);
        sample(activity, oldWorld, oldWorld + DAY, HOME, publish);
        assertEquals(1, posts(store).size());
        activity = new MaidSourceActivity(world);
        long reload = oldWorld + 10 * DAY;
        sample(activity, reload, reload + 2 * DAY - POLL_TICKS, HOME, publish);
        assertEquals(1, posts(store).size());
        activity.observeHome(scope, reload + 2 * DAY, HOME, publish);
        assertEquals(2, posts(store).size());
        Post life = posts(store).getFirst();
        assertTrue(life.text().contains("家附近"));
        assertTrue(store.detail(SpaceSubject.player(friend), life.id()).isPresent());
        assertTrue(store.detail(SpaceSubject.player(UUID.randomUUID()), life.id()).isEmpty());
        new MaidSourceActivity(world).observeHome(scope, reload + 3 * DAY, HOME, publish);
        assertEquals(2, posts(store).size());
    }

    @Test public void awayStateRestartsHomeClockAndOnlyLongAgentArrivalsPublish() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = store(world);
        var publish = publisher(store);
        var activity = new MaidSourceActivity(world);
        sample(activity, 0, HOME_THRESHOLD - POLL_TICKS, HOME, publish);
        activity.observeHome(scope, HOME_THRESHOLD, null, publish);
        activity.journeyArrival(scope, HOME_THRESHOLD, "goal-1", 63L * 63, publish);
        assertTrue(posts(store).isEmpty());
        long newHome = HOME_THRESHOLD + POLL_TICKS;
        sample(activity, newHome, newHome + HOME_THRESHOLD - POLL_TICKS, HOME, publish);
        assertTrue(posts(store).isEmpty());
        long arrival = newHome + HOME_THRESHOLD;
        activity.journeyArrival(scope, arrival, "goal-1", 64L * 64, publish);
        activity.observeHome(scope, arrival, HOME, publish);
        var reopened = new MaidSourceActivity(world);
        reopened.journeyArrival(scope, arrival + DAY - 1, "goal-2", 64L * 64, publish);
        reopened.journeyArrival(scope, arrival + DAY, "goal-1", 64L * 64, publish);
        assertEquals(1, posts(store).size());
        Post progress = posts(store).getFirst();
        assertTrue(progress.text().contains("到达"));
        assertTrue(store.detail(SpaceSubject.player(friend), progress.id()).isPresent());
        assertTrue(store.detail(SpaceSubject.player(UUID.randomUUID()), progress.id()).isEmpty());
        reopened.journeyArrival(scope, arrival + DAY, "goal-2", 64L * 64, publish);
        assertEquals(2, posts(store).size());
    }

    @Test public void committedDraftReplaysOnceAfterInterruptedPublishWithoutGazette() throws Exception {
        Path world = temporary.newFolder().toPath();
        var store = store(world);
        var activity = new MaidSourceActivity(world);
        assertThrows(IOException.class, () -> activity.ownerMessage(scope, 0, "红石", (source, id, body) -> {
            publisher(store).publish(source, id, body);
            throw new IOException("fixture interruption after post commit");
        }));
        Post before = posts(store).getFirst();
        var reopened = new MaidSourceActivity(world);
        reopened.observeHome(scope, POLL_TICKS, null, publisher(store));
        assertEquals(List.of(before), posts(store));
        assertFalse(Files.readString(world.resolve("huhutalk_space/maid-activity.json")).contains("pending"));
    }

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

    private void sample(MaidSourceActivity activity, long first, long last, String home,
                        MaidSourceActivity.Publisher publish) throws IOException {
        for (long tick = first; tick <= last; tick += POLL_TICKS) activity.observeHome(scope, tick, home, publish);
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
