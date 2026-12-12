package com.huhutalk.core.social;

import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.UUID;

import static org.junit.Assert.*;

public class SocialPolicyStoreTest {
    @Rule
    public TemporaryFolder worlds = new TemporaryFolder();

    @Test
    public void policyReadsPreserveVideoReservationAndActualUsage() throws Exception {
        var root = worlds.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 10));
        long now = System.currentTimeMillis();
        var request = reserve(policy, now);
        var maid = new SocialPolicyStore.Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        policy.effective(maid).allows(SocialPolicyStore.Stage.GROUP_PLAYER);
        policy.effective(maid).spacePost();

        assertTrue(policy.beginGroupModelDispatch(request, now, "provider", "model"));
        policy.observeGroupModelResponse(request, 200, null);
        var usage = new SocialPolicyStore.Usage(17);
        policy.observeGroupModelResponse(request, 200, usage);
        assertTrue(policy.canDeliverGroupModel(request, now));
        GroupVideoService.settleJudgment(policy, request, Outcome.SUCCEEDED);

        var saved = new SocialPolicyStore(root).receipt(request.id()).orElseThrow();
        assertEquals(SocialPolicyStore.Status.SUCCEEDED, saved.status());
        assertEquals(Integer.valueOf(200), saved.dispatch().httpStatus());
        assertEquals(usage, saved.usage());
        assertTrue(new SocialPolicyStore(worlds.newFolder().toPath()).receipt(request.id()).isEmpty());
    }

    @Test
    public void revokedBeforeSendReleasesBudgetAndRestartRecoversInterruptedReservation() throws Exception {
        var root = worlds.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        var enabled = new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 10);
        policy.setWorld(enabled);
        long now = System.currentTimeMillis();
        var revoked = reserve(policy, now);
        policy.setWorld(enabled.withActivity(SocialPolicyStore.Activity.OFF));
        assertFalse(policy.beginGroupModelDispatch(revoked, now, "provider", "model"));
        GroupVideoService.settleJudgment(policy, revoked, Outcome.NOT_SENT);
        assertEquals(0, policy.usedToday(now));

        policy.setWorld(enabled);
        var interrupted = reserve(policy, now);
        var sent = reserve(policy, now);
        assertTrue(policy.beginGroupModelDispatch(sent, now, "provider", "model"));
        var restarted = new SocialPolicyStore(root);
        assertEquals(SocialPolicyStore.Status.UNKNOWN, restarted.receipt(interrupted.id()).orElseThrow().status());
        assertEquals(SocialPolicyStore.Status.UNKNOWN, restarted.receipt(sent.id()).orElseThrow().status());
        assertEquals(1, restarted.usedToday(now));
    }

    @Test
    public void groupReminderReceiptSurvivesRestartAndSharesWorldContactCooldown() throws Exception {
        var root = worlds.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 10));
        var recipient = UUID.randomUUID();
        var speaker = new SocialPolicyStore.Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        var worldSpeaker = new SocialPolicyStore.Scope(recipient, UUID.randomUUID().toString());
        var group = UUID.randomUUID();
        long now = System.currentTimeMillis();
        long cooldown = 300_000L;

        policy.setOwnerRestrictions(recipient, policy.ownerRestrictions(recipient).withGroupReminder(false));
        assertEquals(SocialPolicyStore.Admission.DISABLED,
                policy.reserveGroupReminder(speaker, recipient, group, 1, now, cooldown).admission());
        policy.setOwnerRestrictions(recipient, policy.ownerRestrictions(recipient).withGroupReminder(true)
                .withWorldContact(SocialPolicyStore.WorldContact.GREETING, true));

        var reminder = policy.reserveGroupReminder(speaker, recipient, group, 1, now, cooldown);
        assertEquals(SocialPolicyStore.Admission.RESERVED, reminder.admission());
        assertFalse(policy.groupReminderDelivered(recipient, group, 1));
        assertTrue(policy.settle(reminder.request().id(), SocialPolicyStore.Status.SUCCEEDED,
                "in_person_reminder", null, null));

        var reopened = new SocialPolicyStore(root);
        assertEquals(SocialPolicyStore.Status.SUCCEEDED, reopened.receipt(reminder.request().id()).orElseThrow().status());
        assertTrue(reopened.groupReminderDelivered(recipient, group, 1));
        assertFalse(reopened.groupReminderDelivered(recipient, group, 2));
        assertFalse(reopened.groupReminderDelivered(UUID.randomUUID(), group, 1));
        assertEquals(0, reopened.usedToday(now));
        assertEquals(SocialPolicyStore.Admission.DUPLICATE,
                reopened.reserveGroupReminder(speaker, recipient, group, 1, now + cooldown, cooldown).admission());
        var fact = UUID.randomUUID();
        assertEquals(SocialPolicyStore.Admission.COOLDOWN,
                reopened.reserveWorldEvent(worldSpeaker, fact, now + 1, null, false).admission());
        assertEquals(SocialPolicyStore.Admission.RESERVED,
                reopened.reserveWorldEvent(worldSpeaker, fact, now + cooldown, null, false).admission());
        assertEquals(SocialPolicyStore.Admission.COOLDOWN,
                reopened.reserveGroupReminder(speaker, recipient, group, 2, now + cooldown + 1, cooldown).admission());
    }

    private static SocialPolicyStore.Request reserve(SocialPolicyStore policy, long now) throws Exception {
        var scope = new SocialPolicyStore.GroupScope(UUID.randomUUID(), UUID.randomUUID());
        return policy.reserveGroupModel(scope, SocialPolicyStore.Stage.GROUP_JUDGMENT,
                UUID.randomUUID(), UUID.randomUUID(), now).request();
    }

    @Test
    public void groupVideoReplyRemainsDeliverableThroughSynthesisUntilPlaybackCompletes() throws Exception {
        var policy = new SocialPolicyStore(worlds.newFolder().toPath());
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 10));
        var actor = new SocialPolicyStore.Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        long now = System.currentTimeMillis();
        var receipt = policy.reserveVideoReply(actor, SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                UUID.randomUUID(), UUID.randomUUID(), now, UUID.randomUUID()).request();
        assertNotNull(receipt);
        assertFalse(policy.canDeliverVideoReply(receipt, now));
        assertTrue(policy.beginVideoReply(receipt, now, "provider", "model"));
        var usage = new SocialPolicyStore.Usage(12);
        policy.observeVideoReply(receipt, 200, usage);

        assertTrue(policy.canDeliverVideoReply(receipt, now));
        GroupVideoService.settlePaidReply(policy, receipt, true);
        GroupVideoService.settlePaidReply(policy, receipt, false);

        assertFalse(policy.canDeliverVideoReply(receipt, now));
        var saved = policy.receipt(receipt.id()).orElseThrow();
        assertEquals(SocialPolicyStore.Status.SUCCEEDED, saved.status());
        assertEquals(usage, saved.usage());
    }

    @Test
    public void canceledVideoReplyReleasesOnlyRequestsThatDidNotReachTheModel() throws Exception {
        var policy = new SocialPolicyStore(worlds.newFolder().toPath());
        policy.setWorld(new SocialPolicyStore.WorldPolicy(SocialPolicyStore.Activity.ACTIVE, 10));
        var actor = new SocialPolicyStore.Scope(UUID.randomUUID(), UUID.randomUUID().toString());
        long now = System.currentTimeMillis();
        var waiting = policy.reserveVideoReply(actor, SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                UUID.randomUUID(), UUID.randomUUID(), now, UUID.randomUUID()).request();
        var sent = policy.reserveVideoReply(actor, SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY,
                UUID.randomUUID(), UUID.randomUUID(), now, UUID.randomUUID()).request();
        assertNotNull(waiting);
        assertNotNull(sent);
        assertTrue(policy.beginVideoReply(sent, now, "provider", "model"));

        GroupVideoService.settlePaidReply(policy, waiting, false);
        GroupVideoService.settlePaidReply(policy, sent, false);
        var usage = new SocialPolicyStore.Usage(9);
        policy.observeVideoReply(sent, 200, usage);

        assertEquals(1, policy.usedToday(now));
        assertFalse(policy.canDeliverVideoReply(sent, now));
        assertEquals(usage, policy.receipt(sent.id()).orElseThrow().usage());
    }
}
