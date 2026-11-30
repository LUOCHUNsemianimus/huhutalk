package com.huhutalk.core.social;

import com.huhutalk.core.social.HomeOuting.Outlet;
import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Event;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeProfile.Sample;
import com.huhutalk.core.social.OutingService.DecisionInput;
import com.huhutalk.core.social.OutingService.Why;
import com.huhutalk.core.social.SocialPolicyStore.Restrictions;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class OutingServiceTest {
    private static final long TICK = 80_000;
    private static final long NOW = 200_000_000;
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");
    private final HomeOuting outing = new HomeOuting(UUID.randomUUID(), "home", 75_000,
            Outlet.PRIVATE, null, null, null, null);
    private final SocialPersona persona = new SocialPersona(0.4, 0.8, 0.6, 0.6, 0.9, 0.3, 0.5);
    private final Sample idle = new Sample(true, "home", false, "idle", false, false, false);

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void audienceAndScopeFilterBeforeEventGrants() throws Exception {
        var life = new MaidLifeStore(temporary.newFolder().toPath());
        life.observe(scope.owner(), scope.maidId(), TICK, idle, 200);
        life.record(scope.owner(), scope.maidId(), new Event(Kind.OWNER_MESSAGE, Audience.OWNER_ONLY, "private", TICK));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.CALL_STARTED, Audience.OWNER_ONLY, "call", TICK));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.SMELT_OUTPUT, Audience.OWNER_ONLY, "stale", 1));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.SMELT_OUTPUT, Audience.OWNER_ONLY, "future", TICK + 1));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.SMELT_OUTPUT, Audience.SPACE_POLICY, "wrong", TICK));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.SPACE_POST, Audience.SPACE_POLICY, "denied", TICK));
        life.record(scope.owner(), scope.maidId(), new Event(Kind.CRAFT_OUTPUT, Audience.OWNER_ONLY, "ok", TICK));
        life.record(UUID.randomUUID(), scope.maidId(),
                new Event(Kind.SMELT_OUTPUT, Audience.OWNER_ONLY, "other-owner", TICK));
        var calls = new AtomicInteger();
        java.util.function.Predicate<Event> grant = event -> {
            calls.incrementAndGet();
            return event.reference().equals("ok");
        };
        assertTrue(life.ownerOutingContext(scope, UUID.randomUUID(), "maid", TICK, 200, outing, persona, grant).isEmpty());
        assertTrue(life.ownerOutingContext(scope, scope.owner(), "other", TICK, 200, outing, persona, grant).isEmpty());
        assertTrue(life.ownerOutingContext(scope, scope.owner(), "maid", TICK + 1, 200, outing, persona, grant).isEmpty());
        assertEquals(0, calls.get());
        assertTrue(life.ownerOutingContext(scope, scope.owner(), "maid", TICK, 200, outing, persona, null)
                .orElseThrow().recentActivities().isEmpty());
        var context = life.ownerOutingContext(scope, scope.owner(), "maid", TICK, 200, outing, persona, grant)
                .orElseThrow();
        assertEquals(java.util.List.of(Kind.CRAFT_OUTPUT), context.recentActivities());
        assertEquals(2, calls.get());
    }

    @Test public void revocationAndDuplicateCallbacksCannotDeliverOrSpendAgain() throws Exception {
        var root = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        var service = new OutingService(policy);
        var response = new CompletableFuture<SocialModel.Reply>();
        var modelCalls = new AtomicInteger();
        var sends = new AtomicInteger();
        SocialModel model = (instruction, data) -> {
            assertFalse(data.contains(scope.owner().toString()));
            assertFalse(data.contains("groupChatActivity"));
            modelCalls.incrementAndGet();
            return response;
        };
        var profile = profile(idle);
        var input = new DecisionInput(policy.effective(scope), profile, outing, persona, false, false);
        var context = OutingMemory.forAudience(scope, scope.owner(), "maid", TICK, profile, outing, persona, null);
        OutingService.Delivery sender = (request, body) -> {
            sends.incrementAndGet();
            return Why.DELIVERED;
        };
        service.consider(scope, NOW, input, () -> context, () -> Optional.of(model), "en_us",
                Runnable::run, () -> true, () -> Why.CHOSEN, sender);
        service.consider(scope, NOW, input, () -> context, () -> Optional.of(model), "en_us",
                Runnable::run, () -> true, () -> Why.CHOSEN, sender);
        policy.setOwnerRestrictions(scope.owner(), new Restrictions(false, true));
        policy.setOwnerRestrictions(scope.owner(), Restrictions.INHERIT);
        response.complete(new SocialModel.Reply(Status.SUCCEEDED, "Shall we go out?", "response", null));
        var restarted = new SocialPolicyStore(root);
        new OutingService(restarted).consider(scope, NOW + 100_000_000, input, () -> context,
                () -> Optional.of(model), "en_us", Runnable::run, () -> true, () -> Why.CHOSEN, sender);
        assertEquals(1, modelCalls.get());
        assertEquals(0, sends.get());
        assertEquals(1, restarted.usedToday(NOW));
        assertEquals("REVOKED", restarted.outingReceipt(scope, outing.id()).orElseThrow().result());
    }

    @Test public void decisionAndSendGateRejectBusyOrUnansweredWithoutSending() throws Exception {
        var policy = new SocialPolicyStore(temporary.newFolder().toPath());
        var effective = policy.effective(scope);
        var profile = profile(idle);
        assertEquals(Why.AWAITING_REPLY, OutingService.decide(new DecisionInput(effective, profile, outing, persona, true, false)));
        assertEquals(Why.BUSY, OutingService.decide(new DecisionInput(effective,
                profile(new Sample(true, "home", false, "craft", false, true, false)), outing, persona, false, false)));
        assertEquals(Why.PREFERS_HOME, OutingService.decide(new DecisionInput(effective, profile, outing,
                new SocialPersona(0.4, 0.8, 0.6, 0.6, 0.3, 0.9, 0.5), false, false)));

        var gate = new AtomicReference<>(Why.PHONE_UNAVAILABLE);
        var response = new CompletableFuture<SocialModel.Reply>();
        var input = new DecisionInput(effective, profile, outing, persona, false, false);
        var service = new OutingService(policy);
        var context = OutingMemory.forAudience(scope, scope.owner(), "maid", TICK, profile, outing, persona, null);
        service.consider(scope, NOW, input, () -> context, () -> { throw new AssertionError("blocked before model"); },
                "en_us", Runnable::run, () -> true, gate::get, (request, body) -> failDelivery());
        assertEquals(0, policy.usedToday(NOW));
        gate.set(Why.CHOSEN);
        service.consider(scope, NOW, input, () -> context, () -> Optional.of((instruction, data) -> response),
                "en_us", Runnable::run, () -> true, gate::get, (request, body) -> failDelivery());
        gate.set(Why.BUSY);
        response.complete(new SocialModel.Reply(Status.SUCCEEDED, "Shall we go out?", "response", null));
        assertEquals("BUSY", policy.outingReceipt(scope, outing.id()).orElseThrow().result());
    }

    @Test public void validReplyDeliversOnceAcrossRepeatedPollsAndRestart() throws Exception {
        var root = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(root);
        var profile = profile(idle);
        var context = OutingMemory.forAudience(scope, scope.owner(), "maid", TICK, profile, outing, persona, null);
        var input = new DecisionInput(policy.effective(scope), profile, outing, persona, false, false);
        var delivered = new AtomicInteger();
        var service = new OutingService(policy);
        SocialModel model = (instruction, data) -> CompletableFuture.completedFuture(
                new SocialModel.Reply(Status.SUCCEEDED, "Shall we go out?", "response", null));
        OutingService.Delivery delivery = (request, body) -> {
            assertEquals("Shall we go out?", body);
            assertEquals(policy.outingReceipt(scope, outing.id()).orElseThrow().id(), request);
            delivered.incrementAndGet();
            return Why.DELIVERED;
        };
        for (OutingService instance : java.util.List.of(service, service, new OutingService(policy))) {
            instance.consider(scope, NOW, input, () -> context, () -> Optional.of(model), "en_us",
                    Runnable::run, () -> true, () -> Why.CHOSEN, delivery);
        }
        var restarted = new SocialPolicyStore(root);
        new OutingService(restarted).consider(scope, NOW, input, () -> context, () -> Optional.of(model), "en_us",
                Runnable::run, () -> true, () -> Why.CHOSEN, delivery);
        assertEquals(1, delivered.get());
        assertEquals(Status.SUCCEEDED, restarted.outingReceipt(scope, outing.id()).orElseThrow().status());
    }

    private static Why failDelivery() {
        throw new AssertionError("delivery must be suppressed");
    }

    private static MaidLifeProfile profile(Sample sample) {
        var observed = new MaidLifeProfile.Observation(TICK, sample, 0);
        return new MaidLifeProfile(observed, observed, null, java.util.List.of(), java.util.List.of());
    }
}
