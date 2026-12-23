package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.SocialPolicyStore.*;

public class LifeSharingScheduleTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void boundsAndDeterminism() {
        var scope = new Scope(UUID.randomUUID(), "maid");
        for (var activity : new Activity[]{Activity.QUIET, Activity.DAILY, Activity.ACTIVE}) {
            long min = activity == Activity.QUIET ? 90 : activity == Activity.DAILY ? 45 : 15;
            long max = activity == Activity.QUIET ? 120 : activity == Activity.DAILY ? 60 : 30;
            for (long previous = 0; previous < 1000; previous++) {
                long interval = LifeSharingSchedule.interval(activity, scope, previous);
                assertTrue(interval >= min * 60_000 && interval <= max * 60_000);
                assertEquals(interval, LifeSharingSchedule.interval(activity, scope, previous));
            }
        }
    }

    @Test public void admissionPersistsAndKeepsPrivateBudgetAndDeduplication() throws Exception {
        var world = temporary.newFolder().toPath();
        var scope = new Scope(UUID.randomUUID(), "maid");
        var store = new SocialPolicyStore(world);
        store.setWorld(new WorldPolicy(Activity.DAILY, 2));
        long now = 1_000_000L;
        var first = UUID.randomUUID();
        assertEquals(Admission.RESERVED, store.reserveLifeFacts(scope, first, now, false, true).admission());
        long due = now + LifeSharingSchedule.interval(Activity.DAILY, scope, now);
        var second = UUID.randomUUID();
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, second, due - 1, true));
        store = new SocialPolicyStore(world);
        assertEquals(Admission.DUPLICATE, store.reserveLifeFacts(scope, first, due, false, true).admission());
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, second, due, false));
        store.setWorld(store.world().withChannels(false, true, Interaction.COMMENT_AND_REPLY));
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, second, due, true));
        store.setWorld(new WorldPolicy(Activity.DAILY, 2));
        assertEquals(Admission.RESERVED, store.reserveLifeFacts(scope, second, due, false, true).admission());
        assertEquals(Admission.LIMIT, store.lifeFactsAdmission(scope, UUID.randomUUID(), due + 1, true));
        store.setWorld(new WorldPolicy(Activity.OFF, 2));
        assertEquals(Admission.DISABLED, store.lifeFactsAdmission(scope, UUID.randomUUID(), due + 1, true));
    }

    @Test public void accelerationBacksOffAtTargetIncludingPendingReplies() throws Exception {
        var store = new SocialPolicyStore(temporary.newFolder().toPath());
        store.setWorld(new WorldPolicy(Activity.ACTIVE, 20));
        var scope = new Scope(UUID.randomUUID(), "maid");
        long now = 1_000_000L;
        assertEquals(Admission.RESERVED, store.reserveLifeFacts(scope, UUID.randomUUID(), now, false, true).admission());
        for (int i = 1; i < 14; i++) {
            assertEquals(Admission.RESERVED, store.reserveLifeFacts(new Scope(UUID.randomUUID(), "maid"),
                    UUID.randomUUID(), now, false, true).admission());
        }
        long due = now + LifeSharingSchedule.interval(Activity.ACTIVE, scope, now);
        assertEquals(14, store.usedToday(due));
        assertEquals(Admission.RESERVED, store.lifeFactsAdmission(scope, UUID.randomUUID(), due, true));
        UUID hold = UUID.randomUUID();
        store.holdReply(hold, due);
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, UUID.randomUUID(), due, true));
        store.releaseReply(hold);
        assertEquals(Admission.RESERVED, store.lifeFactsAdmission(scope, UUID.randomUUID(), due, true));
        assertEquals(Admission.RESERVED, store.reserveLifeFacts(new Scope(UUID.randomUUID(), "maid"),
                UUID.randomUUID(), due, false, true).admission());
        assertEquals(15, store.usedToday(due));
        assertEquals(Admission.COOLDOWN, store.lifeFactsAdmission(scope, UUID.randomUUID(), due, true));
        assertEquals(Admission.RESERVED, store.lifeFactsAdmission(new Scope(UUID.randomUUID(), "maid"),
                UUID.randomUUID(), due, true));
        assertEquals(Admission.RESERVED, store.lifeFactsAdmission(scope, UUID.randomUUID(), now + 6 * 60 * 60_000L, true));
        store.setWorld(store.world().withBudget(20, true, false));
        assertEquals(Admission.RESERVED, store.lifeFactsAdmission(scope, UUID.randomUUID(), due, true));
    }
}
