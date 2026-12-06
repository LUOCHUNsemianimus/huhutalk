package com.huhutalk.core.social;

import com.huhutalk.core.social.SocialPolicyStore.Activity;
import com.huhutalk.core.social.SocialPolicyStore.DispatchState;
import com.huhutalk.core.social.SocialPolicyStore.Scope;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.Usage;
import com.huhutalk.core.social.SocialPolicyStore.WorldPolicy;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class PersonaDispatchAccountingTest {
    private static final long NOW = 86_400_000L;
    private final Scope scope = new Scope(UUID.randomUUID(), "maid");

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void observerDenialReleasesQuotaAndKeepsRetryDelay() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        policy.setWorld(new WorldPolicy(Activity.DAILY, 1));
        var service = new SocialPersonaService(policy);
        var current = new AtomicBoolean(false);
        var calls = new AtomicInteger();
        SocialModel.Tracked model = (prompt, template, observer) -> {
            calls.incrementAndGet();
            try {
                assertEquals(current.get(), observer.beforeSend("provider", "model"));
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
            return CompletableFuture.completedFuture(new SocialModel.Reply(Status.UNKNOWN, null, "no_callback", null));
        };
        service.consider(scope, "role", NOW, () -> Optional.of(model), Runnable::run,
                () -> true, current::get, () -> NOW);
        assertEquals(0, policy.usedToday(NOW));
        service.consider(scope, "role", NOW + SocialPolicyStore.RETRY_DELAY - 1, () -> Optional.of(model),
                Runnable::run, () -> true, current::get, () -> NOW + SocialPolicyStore.RETRY_DELAY - 1);
        assertEquals(1, calls.get());

        current.set(true);
        long retry = NOW + SocialPolicyStore.RETRY_DELAY;
        service.consider(scope, "role", retry, () -> Optional.of(model), Runnable::run,
                () -> true, current::get, () -> retry);
        assertEquals(2, calls.get());
        assertEquals(1, policy.usedToday(retry));
    }

    @Test public void reopenKeepsStartedChargeAndAcceptsLateUsageOnce() throws Exception {
        var world = temp.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        var unsent = policy.reservePersona(scope, SocialPersona.fingerprint("first"), NOW, true).request();
        var started = policy.reservePersona(scope, SocialPersona.fingerprint("second"), NOW, true).request();
        var legacy = policy.reservePersona(scope, SocialPersona.fingerprint("legacy"), NOW).request();
        assertTrue(policy.beginLifeDispatch(started, NOW, "provider", "actual-model"));
        assertFalse(policy.beginLifeDispatch(started, NOW, "provider", "actual-model"));

        var reopened = new SocialPolicyStore(world);
        assertEquals("not_dispatched", reopened.receipt(unsent.id()).orElseThrow().result());
        assertNull(reopened.receipt(legacy.id()).orElseThrow().dispatch());
        reopened.observeLifeResponse(started, 200, null);
        reopened.observeLifeResponse(started, 200, new Usage(12));
        reopened.observeLifeResponse(started, 200, new Usage(24));
        var receipt = reopened.receipt(started.id()).orElseThrow();
        assertEquals(Status.UNKNOWN, receipt.status());
        assertEquals(DispatchState.RESPONDED, receipt.dispatch().state());
        assertEquals("actual-model", receipt.dispatch().model());
        assertEquals(new Usage(12), receipt.usage());
        assertEquals(2, reopened.usedToday(NOW));
    }

    @Test public void legacyCallbackUsesOriginalPersonaSettlement() throws Exception {
        var policy = new SocialPolicyStore(temp.newFolder().toPath());
        var service = new SocialPersonaService(policy);
        SocialModel legacy = (prompt, template) -> CompletableFuture.completedFuture(new SocialModel.Reply(
                Status.SUCCEEDED, """
                {"groupChatActivity":0,"contactInitiative":0,"lifeSharing":0,"playerCare":0,
                "adventureInclination":0,"homeInclination":0,"groupParticipation":0}
                """, "response", new Usage(5)));
        service.consider(scope, "role", NOW, () -> Optional.of(legacy), Runnable::run,
                () -> true, () -> true, () -> NOW);
        assertTrue(policy.persona(scope, SocialPersona.fingerprint("role")).isPresent());
        assertEquals(1, policy.usedToday(NOW));
    }
}
