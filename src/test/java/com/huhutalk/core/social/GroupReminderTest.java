package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupReminderSource.Reason;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupReminderTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void onlyAuthenticatedReadThroughOrExplicitResolutionClearsUnreadSources() throws Exception {
        var root = temporary.newFolder().toPath();
        var store = new GroupChatStore(root);
        var alice = new Member(Actor.player(UUID.randomUUID()), "Alice", null);
        var bob = new Member(Actor.player(UUID.randomUUID()), "Bob", null);
        var maid = new Member(Actor.maid(UUID.randomUUID()), "Maid", alice.actor().id());
        var members = Map.of(bob.actor(), bob, maid.actor(), maid);
        UUID first = store.create(alice, UUID.randomUUID(), "First", List.of(bob.actor(), maid.actor()), members::get)
                .group().id();
        UUID second = store.create(alice, UUID.randomUUID(), "Second", List.of(maid.actor()), members::get).group().id();
        UUID request = UUID.randomUUID();
        var mention = store.send(first, maid.actor(), maid.owner(), request, "@Alice, can you check this?");
        assertTrue(mention.reminderAdded());
        assertFalse(store.send(first, maid.actor(), maid.owner(), request, mention.message().text()).appended());
        store.send(first, maid.actor(), maid.owner(), UUID.randomUUID(), "Alice, is the chest full?");
        store.send(first, maid.actor(), maid.owner(), UUID.randomUUID(), "Alice, please empty the chest.");
        store.send(first, maid.actor(), maid.owner(), UUID.randomUUID(), "@AliceExtra and the whole group, hello!");
        store.send(second, maid.actor(), maid.owner(), UUID.randomUUID(), "@Alice please read");
        long now = mention.message().timestampMillis();
        var sources = store.reminders(first, now).sources();
        assertEquals(List.of(Reason.MENTION, Reason.QUESTION, Reason.REQUEST),
                sources.stream().map(GroupReminderSource::reason).toList());
        assertFalse(sources.getFirst().due(now));
        assertTrue(sources.getFirst().due(now + Duration.ofMinutes(2).toMillis()));
        assertNull(store.reminders(first, now + Duration.ofDays(2).toMillis()));

        store.history(first, alice.actor(), null, 0);
        assertEquals(3, store.reminders(first, now).sources().size());
        assertThrows(SecurityException.class, () -> store.markRead(second, bob.actor(), 1));
        assertThrows(IllegalArgumentException.class, () -> store.markRead(first, alice.actor(), 100));
        store.send(first, bob.actor(), null, UUID.randomUUID(), "resolved #3");
        assertEquals(3, store.reminders(first, now).sources().size());
        store.send(first, maid.actor(), maid.owner(), UUID.randomUUID(), "已解决 #3");
        store.markRead(first, alice.actor(), 2);
        store.markRead(first, alice.actor(), 1);
        var reopened = new GroupChatStore(root);
        assertNull(reopened.reminders(first, now));
        assertEquals(1, reopened.reminders(second, now).sources().size());
        assertEquals(6, reopened.history(first, alice.actor(), null, 0).messages().size());
    }

    @Test public void budgetCooldownAndAtMostOnceClaimSurviveReopening() throws Exception {
        var root = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var scope = new Scope(player, UUID.randomUUID().toString());
        var nextMaid = new Scope(player, UUID.randomUUID().toString());
        UUID group = UUID.randomUUID();
        long now = Duration.ofDays(100).plusHours(1).toMillis();
        long cooldown = Duration.ofMinutes(5).toMillis();
        assertEquals(Admission.DISABLED, policy.reserveGroupReminder(scope, player, group, 1, now, cooldown).admission());
        policy.setOwnerRestrictions(player, policy.ownerRestrictions(player).withGroupReminder(true));
        policy.setOwnerRestrictions(other, policy.ownerRestrictions(other).withGroupReminder(true));
        policy.setWorld(policy.world().withDailyLimit(2));
        assertEquals(Admission.RESERVED, policy.reserveGroupReminder(scope, player, group, 1, now, cooldown).admission());

        var reopened = new SocialPolicyStore(root);
        assertEquals(Admission.DUPLICATE,
                reopened.reserveGroupReminder(nextMaid, player, group, 1, now + cooldown, cooldown).admission());
        assertEquals(Admission.COOLDOWN,
                reopened.reserveGroupReminder(nextMaid, player, group, 2, now + 1, cooldown).admission());
        assertEquals(Admission.COOLDOWN,
                reopened.reserveGroupReminder(scope, other, group, 2, now + 1, cooldown).admission());
        assertEquals(Admission.RESERVED,
                reopened.reserveGroupReminder(scope, player, group, 2, now + cooldown, cooldown).admission());
        assertEquals(Admission.LIMIT,
                reopened.reserveGroupReminder(nextMaid, other, group, 2, now + cooldown, cooldown).admission());
    }
}
