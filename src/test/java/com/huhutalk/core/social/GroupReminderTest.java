package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupReminderSource.Reason;
import com.huhutalk.core.social.SocialPolicyStore.Admission;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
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

    @Test public void localClaimsSurviveReopeningWithoutSpendingModelBudget() throws Exception {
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
        policy.setWorld(policy.world().withDailyLimit(1));
        var modelStage = SocialPolicyStore.Stage.GROUP_OPENING;
        var reminderStage = SocialPolicyStore.Stage.GROUP_REMINDER;
        assertEquals(Admission.RESERVED, policy.reserveGroup(scope, modelStage, group, UUID.randomUUID(), now).admission());
        assertFalse(policy.hasBudgetForNewRequest(now));
        var delivered = policy.reserveGroupReminder(scope, player, group, 1, now, cooldown);
        assertEquals(Admission.RESERVED, delivered.admission());
        assertEquals(1, policy.usedToday(now));
        assertTrue(policy.settle(delivered.request().id(), SocialPolicyStore.Status.SUCCEEDED, "in_person_reminder", null, null));
        var pending = policy.reserveGroupReminder(nextMaid, other, group, 2, now, cooldown);
        assertEquals(Admission.RESERVED, pending.admission());
        assertEquals(1, policy.usedToday(now));
        assertEquals(2, policy.usedToday(reminderStage, now));
        assertEquals(1, policy.usedToday(modelStage, now));

        // Simulate the prior writer charging both the successful and pending reminder.
        var file = root.resolve("huhutalk_social/policy.json");
        var legacy = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        legacy.addProperty("used", 3);
        Files.writeString(file, legacy.toString());

        var reopened = new SocialPolicyStore(root);
        assertEquals(3, reopened.usedToday(now));
        assertEquals(2, reopened.usedToday(reminderStage, now));
        assertEquals(1, reopened.usedToday(modelStage, now));
        assertEquals(SocialPolicyStore.Status.SUCCEEDED, reopened.receipt(delivered.request().id()).orElseThrow().status());
        assertEquals(SocialPolicyStore.Status.UNKNOWN, reopened.receipt(pending.request().id()).orElseThrow().status());
        assertTrue(reopened.groupReminderDelivered(player, group, 1));
        assertFalse(reopened.groupReminderDelivered(other, group, 1));
        assertFalse(reopened.groupReminderDelivered(player, UUID.randomUUID(), 1));
        assertFalse(reopened.groupReminderDelivered(player, group, 2));
        assertFalse(reopened.groupReminderDelivered(other, group, 2));
        assertEquals(Admission.DUPLICATE,
                reopened.reserveGroupReminder(scope, other, group, 2, now + cooldown, cooldown).admission());
        assertEquals(Admission.DUPLICATE,
                reopened.reserveGroupReminder(nextMaid, player, group, 1, now + cooldown, cooldown).admission());
        assertEquals(Admission.COOLDOWN,
                reopened.reserveGroupReminder(nextMaid, player, group, 2, now + 1, cooldown).admission());
        assertEquals(Admission.COOLDOWN,
                reopened.reserveGroupReminder(scope, other, group, 3, now + 1, cooldown).admission());
        reopened.setWorld(reopened.world().withBudget(0, false, false));
        var zeroLimit = reopened.reserveGroupReminder(scope, player, group, 3, now + cooldown, cooldown);
        assertEquals(Admission.RESERVED, zeroLimit.admission());
        assertTrue(reopened.settle(zeroLimit.request().id(), SocialPolicyStore.Status.SUCCEEDED, "in_person_reminder", null, null));

        reopened.setWorld(reopened.world().withBudget(10, false, true));
        var paused = reopened.reserveGroupReminder(nextMaid, other, group, 3, now + cooldown, cooldown);
        assertEquals(Admission.RESERVED, paused.admission());
        assertTrue(reopened.settle(paused.request().id(), SocialPolicyStore.Status.SUCCEEDED, "in_person_reminder", null, null));
        long later = now + 2 * cooldown;
        var revoked = reopened.reserveGroupReminder(nextMaid, other, group, 4, later, cooldown);
        assertEquals(Admission.RESERVED, revoked.admission());
        reopened.setOwnerRestrictions(other, reopened.ownerRestrictions(other).withGroupReminder(false));
        assertFalse(reopened.settle(revoked.request().id(), SocialPolicyStore.Status.SUCCEEDED, "in_person_reminder", null, null));
        assertEquals(Admission.DISABLED,
                reopened.reserveGroupReminder(nextMaid, other, group, 5, later, cooldown).admission());
        reopened.setWorld(reopened.world().withActivity(SocialPolicyStore.Activity.OFF));
        assertEquals(Admission.DISABLED,
                reopened.reserveGroupReminder(scope, player, group, 5, later, cooldown).admission());
        assertEquals(3, new SocialPolicyStore(root).usedToday(now));
    }

    @Test public void groupReminderAndWorldContactShareRecipientAdmission() throws Exception {
        var root = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        UUID player = UUID.randomUUID();
        UUID another = UUID.randomUUID();
        var scope = new Scope(player, UUID.randomUUID().toString());
        var otherScope = new Scope(another, UUID.randomUUID().toString());
        var rules = new SocialPolicyStore.Restrictions(false, false, false, false, true, true, true, true);
        policy.setOwnerRestrictions(player, rules);
        policy.setOwnerRestrictions(another, rules);
        UUID group = UUID.randomUUID();
        long now = Duration.ofDays(100).plusHours(1).toMillis();
        long cooldown = Duration.ofMinutes(5).toMillis();
        var reminder = policy.reserveGroupReminder(scope, player, group, 1, now, cooldown);
        assertEquals(Admission.RESERVED, reminder.admission());
        assertEquals(Admission.COOLDOWN,
                policy.reserveWorldEvent(scope, UUID.randomUUID(), now, null, false).admission());
        assertTrue(policy.settle(reminder.request().id(), SocialPolicyStore.Status.SUCCEEDED, "in_person_reminder", null, null));
        var reopened = new SocialPolicyStore(root);
        assertEquals(Admission.COOLDOWN,
                reopened.reserveWorldEvent(scope, UUID.randomUUID(), now + 1, null, false).admission());
        var world = reopened.reserveWorldEvent(otherScope, UUID.randomUUID(), now, null, false);
        assertEquals(Admission.RESERVED, world.admission());
        assertEquals(Admission.COOLDOWN,
                reopened.reserveGroupReminder(otherScope, another, group, 2, now, cooldown).admission());
        assertTrue(reopened.settle(world.request().id(), SocialPolicyStore.Status.SUCCEEDED, "silent", null, null));
        assertEquals(Admission.RESERVED,
                reopened.reserveGroupReminder(otherScope, another, group, 2, now, cooldown).admission());
        assertEquals(Admission.RESERVED,
                reopened.reserveWorldEvent(scope, UUID.randomUUID(), now + cooldown, null, false).admission());
    }
}
