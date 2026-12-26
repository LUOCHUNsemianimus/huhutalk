package com.huhutalk.core.social.groupdialogue;

import com.huhutalk.core.social.GroupDialogueScheduler.Event;
import com.huhutalk.core.social.GroupDialogueScheduler.Request;
import com.huhutalk.core.social.GroupDialogueScheduler.Scope;
import com.huhutalk.core.social.GroupDialogueScheduler.Source;
import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huhutalk.core.social.groupdialogue.GroupPaymentService.*;
import static org.junit.Assert.*;

public class GroupPaymentServiceTest {
    @Test public void productionRoutesEachCredentialOnlyToItsProvider() throws Exception {
        try (var service = open(path())) {
            var transport = new GroupProviderTransport(service, entry -> Optional.empty());
            var route = GroupProviderTransport.class.getDeclaredMethod("llmEndpointFor", Provider.class);
            route.setAccessible(true);
            assertEquals("https://api.deepseek.com/chat/completions",
                    route.invoke(transport, Provider.DEEPSEEK_LLM).toString());
            assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
                    route.invoke(transport, Provider.DASHSCOPE_LLM).toString());
        }
    }

    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID MAID = UUID.randomUUID();
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final String FAKE = "fake-payment-credential-for-tests";
    private final Object alice = new Object();
    private final Object bob = new Object();
    private UUID groupOwner = ALICE;
    private boolean held = true;
    private String inheritedLlm;
    private String inheritedTts;
    private boolean requiresDeepSeek;
    private Instant time = Instant.parse("2026-12-02T23:59:59Z");

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void renewalSurvivesRestartAndPreservesLedgerAndDay() throws Exception {
        var world = path();
        try (var service = open(world)) {
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 1);
            var op = service.reserve(request(301, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            var pending = service.inspectLimit(alice, GROUP, true);
            assertFalse(service.renewLimit(alice, GROUP, true, pending.key(), pending.used(), service.quotaDay(), false));
            assertTrue(service.send(op, (provider, secret) -> {}));
            assertTrue(service.settle(op.operationId(), Status.SUCCEEDED, null));
            var view = service.inspectLimit(alice, GROUP, true);
            assertFalse(service.renewLimit(alice, GROUP, true, view.key(), 0, service.quotaDay(), false));
            assertThrows(SecurityException.class, () -> service.renewLimit(bob, GROUP, true, view.key(), view.used(), service.quotaDay(), false));
            assertTrue(service.renewLimit(alice, GROUP, true, view.key(), view.used(), service.quotaDay(), false));
            assertEquals(0, service.inspectLimit(alice, GROUP, true).used());
            assertEquals(1, service.ledger().size());
        }
        try (var service = open(world)) {
            assertEquals(TextState.READY, service.sponsoredTextState(GROUP));
            assertEquals(0, service.inspectLimit(alice, GROUP, true).used());
            var view = service.inspectLimit(alice, GROUP, true);
            String oldDay = service.quotaDay();
            time = time.plusSeconds(2);
            assertFalse(service.renewLimit(alice, GROUP, true, view.key(), view.used(), oldDay, false));
            assertEquals(0, service.inspectLimit(alice, GROUP, true).used());
            assertEquals(1, service.ledger().size());
        }
    }

    @Test public void unlimitedRestoresSavedLimitAcrossRestartAndRejectsStaleCredentials() throws Exception {
        var world = path();
        try (var service = open(world)) {
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 7);
            var view = service.inspectLimit(alice, GROUP, true);
            assertTrue(service.renewLimit(alice, GROUP, true, view.key(), view.used(), service.quotaDay(), true));
            assertFalse(service.renewLimit(alice, GROUP, true, view.key(), view.used(), service.quotaDay(), true));
        }
        time = time.plusSeconds(2);
        try (var service = open(world)) {
            var view = service.inspectLimit(alice, GROUP, true);
            assertEquals(-1, view.key().limit());
            assertTrue(service.restoreLimit(alice, GROUP, true, view.key(), view.used(), service.quotaDay()));
            assertEquals(7, service.inspectLimit(alice, GROUP, true).key().limit());
            var stale = service.inspectLimit(alice, GROUP, true);
            service.set(alice, Slot.LLM, Provider.DASHSCOPE_LLM.id(), FAKE + "-changed");
            assertThrows(SecurityException.class, () -> service.renewLimit(alice, GROUP, true, stale.key(), stale.used(), service.quotaDay(), false));
        }
    }

    @Test
    public void managementTransportRequiresOnlineEncryptionOrIntegratedOwnerMemory() {
        assertTrue(trustedManagementTransport(false, true, false, false, true, true));
        assertTrue(trustedManagementTransport(true, false, true, true, false, false));
        assertFalse(trustedManagementTransport(false, true, false, false, false, true));
        assertFalse(trustedManagementTransport(false, true, false, false, true, false));
        assertFalse(trustedManagementTransport(false, true, true, true, false, true));
        assertFalse(trustedManagementTransport(true, false, true, false, true, true));
        assertFalse(trustedManagementTransport(true, false, false, true, false, false));
    }

    @Test
    public void schedulingStateMatchesSponsorStatusWithoutGrantingManagementAccess() throws Exception {
        var untrusted = new Object();
        try (var service = open(path())) {
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 1));
            assertSponsorTextState(service, TextState.READY);
            assertThrows(IllegalStateException.class, () -> service.sponsorStatus(untrusted, GROUP, true));
            assertThrows(IllegalStateException.class, () -> service.changeSponsor(untrusted, GROUP, true, 1, 0));
            assertThrows(IllegalStateException.class, () -> service.status(untrusted, Slot.LLM));
            var reply = service.reserve(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertSponsorTextState(service, TextState.DAILY_LIMIT);
            groupOwner = BOB;
            assertSponsorTextState(service, TextState.SPONSOR_REVOKED);
        }
    }

    @Test
    public void starterSponsorWaitsForFirstKeyAndThenUsesNormalVersionChecks() throws Exception {
        var world = path();
        requiresDeepSeek = true;
        try (var service = open(world)) {
            assertEquals(StarterSponsor.NEEDS_KEY, service.prepareStarterSponsor(alice, GROUP, 50));
            var pending = service.sponsorStatus(alice, GROUP, true);
            assertFalse(pending.enabled());
            assertEquals(50, pending.dailyLimit());
            assertEquals(TextState.MISSING_CREDENTIAL, pending.textSource().state());
            assertEquals(StarterSponsor.NEEDS_KEY, service.prepareStarterSponsor(alice, GROUP, 50));
            assertEquals(pending.version(), service.sponsorStatus(alice, GROUP, true).version());
            assertThrows(SecurityException.class, () -> service.prepareStarterSponsor(bob, GROUP, 50));
        }
        try (var service = open(world)) {
            inheritedLlm = FAKE;
            assertEquals(TextState.READY, service.sponsoredTextState(GROUP));
            assertTrue(service.sponsorStatus(alice, GROUP, true).enabled());
            inheritedLlm = FAKE + "-rotated";
            assertEquals(TextState.SPONSOR_REVOKED, service.sponsoredTextState(GROUP));
        }
    }

    @Test
    public void readSponsorStatusLeavesPreparedSponsorUntouchedWhenCredentialArrives() throws Exception {
        var world = path();
        requiresDeepSeek = true;
        try (var service = open(world)) {
            assertEquals(StarterSponsor.NEEDS_KEY, service.prepareStarterSponsor(alice, GROUP, 50));
            var pending = service.readSponsorStatus(alice, GROUP, true);
            var state = world.resolve("state.json");
            byte[] before = java.nio.file.Files.readAllBytes(state);
            inheritedLlm = FAKE;
            var available = service.readSponsorStatus(alice, GROUP, false);
            assertTrue(available.mayEnable());
            assertFalse(available.enabled());
            assertEquals(pending.version(), available.version());
            assertThrows(SecurityException.class, () -> service.readSponsorStatus(bob, GROUP, false));
            assertArrayEquals(before, java.nio.file.Files.readAllBytes(state));

            assertTrue(service.sponsorStatus(alice, GROUP, true).enabled());
        }
    }

    @Test
    public void inheritedDeepSeekRotationRejectsOldSponsorBindingAndKeepsTtsSeparate() throws Exception {
        inheritedLlm = "fake-inherited-deepseek-platform-key";
        inheritedTts = "fake-inherited-tts-platform-key";
        requiresDeepSeek = true;
        try (var service = open(path())) {
            var llm = service.status(alice, Slot.LLM);
            var tts = service.status(alice, Slot.TTS);
            assertTrue(llm.inherited());
            assertTrue(tts.inherited());
            assertEquals(Provider.DEEPSEEK_LLM.id(), llm.provider());
            assertEquals(Provider.DASHSCOPE_TTS.id(), tts.provider());

            assertTrue(service.changeSponsor(alice, GROUP, true, 0, 3));
            var enabled = service.sponsorStatus(alice, GROUP, true);
            assertTrue(enabled.enabled());
            assertEquals(3, enabled.dailyLimit());
            assertEquals(TextState.READY, enabled.textSource().state());
            assertEquals(Provider.DEEPSEEK_LLM.id(), enabled.textSource().provider());
            assertEquals(Provider.DEEPSEEK_LLM.model(), enabled.textSource().model());

            // Update and clear the source while the inherited binding is current.
            assertTrue(service.changeSponsor(alice, GROUP, true, enabled.version(), 5));
            var updated = service.sponsorStatus(alice, GROUP, true);
            assertEquals(5, updated.dailyLimit());
            assertTrue(service.changeSponsor(alice, GROUP, true, updated.version(), 0));
            var cleared = service.sponsorStatus(alice, GROUP, true);
            assertFalse(cleared.enabled());
            assertEquals(TextState.SPONSOR_DISABLED, cleared.textSource().state());

            assertTrue(service.changeSponsor(alice, GROUP, true, cleared.version(), 3));
            assertTrue(service.sponsorStatus(alice, GROUP, true).enabled());
            long boundLlmVersion = service.status(alice, Slot.LLM).version();
            inheritedLlm = "fake-rotated-deepseek-platform-key";
            assertNotEquals(boundLlmVersion, service.status(alice, Slot.LLM).version());
            var revoked = service.sponsorStatus(alice, GROUP, true);
            assertFalse(revoked.enabled());
            assertEquals(TextState.SPONSOR_REVOKED, revoked.textSource().state());

            // The unchanged inherited TTS key stays a separate, still valid credential.
            assertTrue(service.status(alice, Slot.TTS).inherited());
            var manual = service.set(alice, Slot.LLM, Provider.DEEPSEEK_LLM.id(), "fake-manual-deepseek");
            assertFalse(manual.inherited());
            assertEquals(Provider.DEEPSEEK_LLM.id(), manual.provider());
            assertTrue(service.status(alice, Slot.TTS).inherited());
            service.clear(alice, Slot.LLM);
            assertTrue(service.status(alice, Slot.LLM).inherited());
        }
    }

    private void assertSponsorTextState(GroupPaymentService service, TextState expected) throws IOException {
        assertEquals(expected, service.sponsoredTextState(GROUP));
        assertEquals(expected, service.sponsorStatus(alice, GROUP, true).textSource().state());
    }

    @Test
    public void managementVersionsPermissionsAndUsageSurviveSponsorChanges() throws Exception {
        var location = path();
        try (var service = open(location)) {
            assertTrue(service.changeCredential(alice, Slot.LLM, 0, Provider.DASHSCOPE_LLM.id(), FAKE));
            assertFalse(service.changeCredential(alice, Slot.LLM, 0, Provider.DASHSCOPE_LLM.id(), null));
            assertFalse(service.status(bob, Slot.LLM).present());
            assertFalse(service.status(alice, Slot.LLM).toString().contains(FAKE));
            configure(service, bob);
            assertThrows(SecurityException.class, () -> service.changeSponsor(bob, GROUP, true, 0, 4));
            assertTrue(service.changeSponsor(alice, GROUP, true, 0, 4));
            assertFalse(service.changeSponsor(alice, GROUP, true, 0, 1));
            var request = request(10, Trigger.CONTEXT, BOB);
            var reply = service.reserve(request, Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertEquals(1, service.sponsorStatus(alice, GROUP, true).used());
            groupOwner = BOB;
            assertFalse(service.sponsorStatus(alice, GROUP, false).mayEnable());
            assertTrue(service.changeSponsor(alice, GROUP, false, 1, 0));
            assertTrue(service.changeSponsor(bob, GROUP, true, 2, 1));
        }
        try (var service = open(location)) {
            var status = service.sponsorStatus(bob, GROUP, true);
            assertTrue(status.enabled());
            assertEquals(1, status.dailyLimit());
            assertEquals(1, status.used());
            assertTrue(service.reserve(request(11, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).isEmpty());
        }
    }

    @Test
    public void finiteZeroAndUnlimitedUseTheSameDurableSendBoundary() throws Exception {
        var location = path();
        try (var service = open(location)) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 0));
            assertEquals(TextState.DAILY_LIMIT, service.sponsorStatus(alice, GROUP, true).textSource().state());
            assertTrue(service.reserve(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
            assertTrue(service.configureSponsor(alice, GROUP, true, 1, 13));
            for (int event = 1; event <= 13; event++) {
                var reply = service.reserve(request(event, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
                assertTrue(service.send(reply, (provider, secret) -> assertEquals(FAKE, secret)));
                assertTrue(service.settle(reply.operationId(), Status.FAILED, null));
                assertFalse(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            }
            assertTrue(service.reserve(request(14, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
            assertTrue(service.configureSponsor(alice, GROUP, true, 2, -1));
            var pending = service.reserve(request(14, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            var unknown = service.reserve(request(15, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(unknown, (provider, secret) -> assertEquals(FAKE, secret)));
            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(status.unlimited());
            assertEquals(13, status.confirmed());
            assertEquals(1, status.unknown());
            assertEquals(1, status.reserved());
            assertTrue(service.changeSponsor(alice, GROUP, true, 3, 0));
            assertFalse(service.send(pending, (provider, secret) -> fail()));
            assertTrue(service.reserve(request(16, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
        }
        try (var service = open(location)) {
            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(status.paused());
            assertTrue(status.unlimited());
            assertEquals(13, status.confirmed());
            assertEquals(1, status.unknown());
            assertEquals(0, status.reserved());
            assertTrue(service.resumeSponsor(alice, GROUP, true, 4));
            assertTrue(service.reserve(request(15, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
            assertTrue(service.reserve(request(16, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isPresent());
        }
    }

    @Test
    public void legacyWritesCannotReplaceExtensionOnlyConfigurations() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertTrue(service.changeLegacySponsor(alice, GROUP, true, 0, 13));
            assertEquals(13, service.legacySponsorStatus(alice, GROUP, true).dailyLimit());
            assertTrue(service.changeLegacySponsor(alice, GROUP, true, 1, 0));
            assertEquals(0, service.legacySponsorStatus(alice, GROUP, true).dailyLimit());
            assertTrue(service.configureSponsor(alice, GROUP, true, 2, 0));
            assertNull(service.legacySponsorStatus(alice, GROUP, true));
            assertFalse(service.changeLegacySponsor(alice, GROUP, true, 3, 3));
            assertFalse(service.configureSponsor(alice, GROUP, true, 2, 3));
            assertTrue(service.configureSponsor(alice, GROUP, true, 3, -1));
            assertNull(service.legacySponsorStatus(alice, GROUP, true));
            assertFalse(service.changeLegacySponsor(alice, GROUP, true, 4, 3));
            assertTrue(service.configureSponsor(alice, GROUP, true, 4, 7));
            assertTrue(service.changeSponsor(alice, GROUP, true, 5, 0));
            assertNull(service.legacySponsorStatus(alice, GROUP, true));
            assertFalse(service.changeLegacySponsor(alice, GROUP, true, 6, 3));
            assertTrue(service.resumeSponsor(alice, GROUP, true, 6));
            assertEquals(7, service.legacySponsorStatus(alice, GROUP, true).dailyLimit());
        }
    }

    @Test
    public void legacyPositiveAndDisabledLimitsKeepTheirMeaning() throws Exception {
        for (int legacyLimit : new int[] {0, 37}) {
            var location = path();
            try (var service = open(location)) {
                configure(service, alice);
                service.enableSponsor(alice, GROUP, 37);
            }
            var file = location.resolve("state.json");
            var state = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            var sponsor = state.getAsJsonObject("sponsors").getAsJsonObject(GROUP.toString());
            sponsor.remove("enabled");
            sponsor.remove("unlimited");
            sponsor.addProperty("dailyLimit", legacyLimit);
            Files.writeString(file, state.toString());
            try (var service = open(location)) {
                var status = service.sponsorStatus(alice, GROUP, true);
                assertEquals(legacyLimit, status.dailyLimit());
                assertFalse(status.paused());
                assertFalse(status.unlimited());
                assertEquals(legacyLimit > 0, status.enabled());
                assertEquals(legacyLimit > 0, service.reserve(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isPresent());
            }
        }
    }

    @Test
    public void settledReceiptRequiresOriginalLivePaymentAuthority() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            configure(service, bob);
            service.enableSponsor(alice, GROUP, 4);
            var request = request(1, Trigger.CONTEXT, BOB);
            var reply = service.reserve(request, Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> {}));
            assertFalse(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
            held = false;
            assertFalse(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
            held = true;
            groupOwner = BOB;
            assertFalse(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
            service.enableSponsor(bob, GROUP, 4);
            assertFalse(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
            var personal = request(2, Trigger.EXPLICIT, ALICE);
            var ownReply = service.reserve(personal, Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(ownReply, (provider, secret) -> {}));
            assertTrue(service.settle(ownReply.operationId(), Status.SUCCEEDED, null));
            service.clear(alice, Slot.LLM);
            assertFalse(service.mayDeliver(ownReply.operationId(), personal, Stage.REPLY, MAID));
            assertEquals(2, service.ledger().stream().filter(row -> row.status() == Status.SUCCEEDED).count());
        }
    }

    @Test
    public void closingStorageRevokesDeliveryAndPreservesSettledReceipt() throws Exception {
        var location = path();
        var request = request(1, Trigger.EXPLICIT, ALICE);
        Reservation reply;
        var service = open(location);
        try (service) {
            configure(service, alice);
            reply = service.reserve(request, Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> {}));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
        }
        assertFalse(service.mayDeliver(reply.operationId(), request, Stage.REPLY, MAID));
        try (var reopened = open(location)) {
            assertTrue(reopened.ledger().stream().anyMatch(row ->
                    row.operationId().equals(reply.operationId()) && row.status() == Status.SUCCEEDED));
        }
    }

    @Test
    public void sameEventTargetsAreBilledOnceToTheOriginalPlayer() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            configure(service, bob);
            var first = request(1, Trigger.EXPLICIT, ALICE);
            var otherMaid = UUID.randomUUID();
            var second = new Request(UUID.randomUUID(), first.scope(), ALICE, first.event(),
                    Trigger.EXPLICIT, Optional.of(otherMaid));
            var otherPlayer = request(2, Trigger.EXPLICIT, BOB);
            for (var target : java.util.List.of(first, otherPlayer, second)) {
                var maid = target.targetMaid().orElseThrow();
                var reservation = service.reserve(target, Stage.REPLY, maid).orElseThrow();
                assertTrue(service.send(reservation, (provider, secret) -> assertEquals(FAKE, secret)));
                assertTrue(service.settle(reservation.operationId(), Status.SUCCEEDED, null));
                assertTrue(service.reserve(target, Stage.REPLY, maid).isEmpty());
            }
            var ledger = service.ledger();
            assertEquals(3, ledger.size());
            for (var entry : ledger) {
                assertEquals(PayerType.PERSONAL, entry.payerType());
                assertEquals(entry.requestId().equals(otherPlayer.id()) ? BOB : ALICE, entry.payer());
                assertEquals(entry.requestId().equals(second.id()) ? otherMaid : MAID, entry.maid());
            }
        }
    }

    @Test
    public void authenticatedSlotsAndLiveExecutionAreIndependent() throws Exception {
        Path path = path();
        try (var service = open(path)) {
            assertThrows(IllegalStateException.class, () -> service.status(ALICE, Slot.LLM));
            assertThrows(IllegalArgumentException.class, () -> service.set(alice, Slot.LLM, "https://invalid", FAKE));
            configure(service, alice);
            assertTrue(service.status(alice, Slot.LLM).present());
            assertTrue(service.status(alice, Slot.TTS).present());
            assertFalse(service.status(bob, Slot.LLM).present());
            assertTrue(service.hasPersonalDialoguePath(alice, ALICE));
            assertFalse(service.hasPersonalDialoguePath(null, ALICE));
            assertFalse(service.hasPersonalDialoguePath(ALICE, ALICE));
            assertFalse(service.hasPersonalDialoguePath(alice, BOB));
            assertFalse(service.hasPersonalDialoguePath(bob, BOB));
            assertTrue(service.reserve(request(1, Trigger.EXPLICIT, BOB), Stage.REPLY, MAID).isEmpty());
            var explicit = request(2, Trigger.EXPLICIT, ALICE);
            held = false;
            assertTrue(service.reserve(explicit, Stage.REPLY, MAID).isEmpty());
            held = true;
            var reservation = service.reserve(explicit, Stage.REPLY, MAID).orElseThrow();
            held = false;
            assertFalse(service.send(reservation, (provider, secret) -> fail()));
            assertEquals(Status.RELEASED, service.ledger().get(0).status());
            held = true;
            var synthesis = request(3, Trigger.EXPLICIT, ALICE);
            assertTrue(service.reserve(synthesis, Stage.SYNTHESIS, MAID).isEmpty());
            var reply = service.reserve(synthesis, Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> {}));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            var later = service.reserve(synthesis, Stage.SYNTHESIS, MAID).orElseThrow();
            assertEquals(2L, service.clear(alice, Slot.LLM).version());
            assertFalse(service.send(later, (provider, secret) -> fail()));
            assertTrue(service.status(alice, Slot.TTS).present());
        }
        try (var restored = open(path)) {
            assertFalse(restored.status(alice, Slot.LLM).present());
            assertEquals(2L, restored.status(alice, Slot.LLM).version());
            assertFalse(restored.status(bob, Slot.TTS).present());
        }
    }

    @Test
    public void sponsorReplacementRevocationAndRestartPreserveUnknownDailyCharge() throws Exception {
        var path = path();
        var judgment = request(1, Trigger.CONTEXT, BOB);
        UUID unknown;
        try (var service = open(path)) {
            configure(service, alice);
            configure(service, bob);
            assertTrue(service.reserve(judgment, Stage.JUDGMENT, null).isEmpty());
            assertThrows(IllegalStateException.class, () -> service.enableSponsor(bob, GROUP, 1));
            service.enableSponsor(alice, GROUP, 2);
            var old = service.reserve(judgment, Stage.JUDGMENT, null).orElseThrow();
            var interrupted = service.reserve(request(2, Trigger.CONTEXT, BOB), Stage.JUDGMENT, null).orElseThrow();
            unknown = interrupted.operationId();
            var failure = assertThrows(IOException.class, () -> service.send(interrupted, (provider, secret) -> {
                assertEquals(FAKE, secret);
                throw new IOException(secret);
            }));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains(FAKE));
            assertFalse(service.revoke(interrupted));
            groupOwner = BOB;
            service.enableSponsor(bob, GROUP, 1);
            assertFalse(service.send(old, (provider, secret) -> fail()));
            service.disableSponsor(bob, GROUP);
        }
        try (var service = open(path)) {
            var entry = service.ledger().stream().filter(row -> row.operationId().equals(unknown)).findFirst().orElseThrow();
            assertEquals(Status.UNKNOWN, entry.status());
            assertEquals(1, entry.units());
            assertNull(entry.maid());
            assertNull(entry.usage());
            assertEquals(ALICE, entry.payer());
            service.enableSponsor(bob, GROUP, 1);
            assertTrue(service.reserve(request(3, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
            time = time.plusSeconds(1);
            var next = service.reserve(request(3, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(next, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(next.operationId(), Status.SUCCEEDED, new Usage(0L, null, null, null, null, null)));
            assertFalse(service.settle(next.operationId(), Status.FAILED, null));
            var settled = service.ledger().stream().filter(row -> row.operationId().equals(next.operationId()))
                    .findFirst().orElseThrow();
            assertEquals("2026-12-03", settled.utcDay());
            assertEquals(Long.valueOf(0), settled.usage().inputTokens());
            assertNull(settled.usage().outputTokens());
            assertFalse(service.ledger().toString().contains(FAKE));
            assertFalse(service.status(bob, Slot.LLM).toString().contains(FAKE));
            assertFalse(Files.readString(path.resolve("state.json")).contains(FAKE));
        }
    }

    @Test
    public void concurrentDuplicateReservationSendAndSettlementHaveOneWinner() throws Exception {
        try (var service = open(path())) {
            var workers = Executors.newFixedThreadPool(2);
            try {
                configure(service, alice);
                service.enableSponsor(alice, GROUP, 1);
                var request = request(1, Trigger.CONTEXT, BOB);
                var ready = new CountDownLatch(1);
                var first = workers.submit(() -> {
                    ready.await();
                    return service.reserve(request, Stage.REPLY, MAID);
                });
                var second = workers.submit(() -> {
                    ready.await();
                    return service.reserve(request, Stage.REPLY, MAID);
                });
                ready.countDown();
                var a = first.get();
                var b = second.get();
                assertNotEquals(a.isPresent(), b.isPresent());
                var reservation = a.or(() -> b).orElseThrow();
                var sends = new AtomicInteger();
                Transport transport = (provider, secret) -> sends.incrementAndGet();
                var sendA = workers.submit(() -> service.send(reservation, transport));
                var sendB = workers.submit(() -> service.send(reservation, transport));
                assertNotEquals(sendA.get(), sendB.get());
                var settleA = workers.submit(() -> service.settle(reservation.operationId(), Status.SUCCEEDED, null));
                var settleB = workers.submit(() -> service.settle(reservation.operationId(), Status.SUCCEEDED, null));
                assertNotEquals(settleA.get(), settleB.get());
                assertEquals(1, sends.get());
                assertEquals(1, service.ledger().get(0).units());
            } finally {
                workers.shutdownNow();
            }
        }
    }

    @Test
    public void stagesUseTheirOwnUtcDayAndRestartReleasesOnlyUnsentReservation() throws Exception {
        Path path = path();
        var request = request(1, Trigger.CONTEXT, BOB);
        var unsent = request(2, Trigger.CONTEXT, BOB);
        try (var service = open(path)) {
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 1);
            var first = service.reserve(request, Stage.JUDGMENT, null).orElseThrow();
            service.send(first, (provider, secret) -> {});
            assertTrue(service.reserve(request, Stage.REPLY, MAID).isEmpty());
            time = time.plusSeconds(1);
            service.reserve(unsent, Stage.JUDGMENT, null).orElseThrow();
        }
        try (var service = open(path)) {
            assertTrue(service.ledger().stream().anyMatch(row ->
                    row.requestId().equals(unsent.id()) && row.status() == Status.RELEASED && row.units() == 0));
            assertTrue(service.reserve(request, Stage.REPLY, MAID).isEmpty());
            var judgment = service.ledger().stream().filter(row -> row.requestId().equals(request.id()))
                    .findFirst().orElseThrow();
            assertTrue(service.settle(judgment.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserve(request, Stage.REPLY, MAID).isPresent());
            assertTrue(service.reserve(request, Stage.JUDGMENT, null).isEmpty());
        }
    }

    @Test
    public void midnightSubmissionTransfersOrReleasesAgainstTargetDay() throws Exception {
        Path path = path();
        UUID movedId;
        UUID rejectedId;
        try (var service = open(path)) {
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 2);
            var moved = service.reserve(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            var rejected = service.reserve(request(2, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            movedId = moved.operationId();
            rejectedId = rejected.operationId();
            time = time.plusSeconds(1);
            var today = service.reserve(request(3, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(today, (provider, key) -> {}));
            assertTrue(service.send(moved, (provider, key) -> {}));
            assertFalse(service.send(rejected, (provider, key) -> fail()));
            assertFalse(service.send(rejected, (provider, key) -> fail()));
            assertTrue(service.settle(movedId, Status.SUCCEEDED, null));
            assertFalse(service.settle(movedId, Status.SUCCEEDED, null));
        }
        try (var service = open(path)) {
            var moved = service.ledger().stream().filter(row -> row.operationId().equals(movedId)).findFirst().orElseThrow();
            var rejected = service.ledger().stream().filter(row -> row.operationId().equals(rejectedId)).findFirst().orElseThrow();
            assertEquals("2026-12-03", moved.utcDay());
            assertEquals(Status.SUCCEEDED, moved.status());
            assertEquals("2026-12-03", rejected.utcDay());
            assertEquals(Status.RELEASED, rejected.status());
            assertEquals(Failure.DAILY_LIMIT, rejected.failure());
            assertEquals(0, rejected.units());
            assertNull(rejected.submittedAt());
            assertTrue(service.reserve(request(4, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
        }
    }

    @Test
    public void personalRecognitionUsesOnlyConfirmedCredentialsAndSettlesAudioUsage() throws Exception {
        Path directory = path();
        UUID call = UUID.randomUUID();
        var observed = new java.util.concurrent.LinkedBlockingQueue<String>();
        var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var respondNow = new java.util.concurrent.CountDownLatch(1);
        http.createContext("/asr", exchange -> {
            observed.add(exchange.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            try {
                if (respondNow.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    respond(exchange, "{\"choices\":[{\"message\":{\"content\":\"transcribed\"}}],"
                            + "\"usage\":{\"prompt_tokens\":4,\"total_tokens\":7}}");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        http.start();
        try {
            try (var service = open(directory, "test-workspace")) {
                configure(service, alice);
                service.set(bob, Slot.LLM, "dashscope-llm", "other-fake-key");
            }
            // The previous file format has no recognition member.
            var file = directory.resolve("state.json");
            var stored = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
            stored.remove("recognition");
            java.nio.file.Files.writeString(file, stored.toString());
            try (var service = open(directory, "test-workspace")) {
                var uri = java.net.URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/asr");
                var transport = new GroupProviderTransport(service, entry -> Optional.empty(), uri, null, uri);
                byte[] audio = new byte[8_000];
                assertFalse(service.recognitionStatus(alice).enabled());
                assertEquals(Outcome.NOT_SENT, await(transport.recognize(alice, GROUP, call, 1, 0, audio)).outcome());
                assertTrue(service.changeRecognition(alice, 0, true));
                assertEquals(Outcome.NOT_SENT, await(transport.recognize(bob, GROUP, call, 1, 1, audio)).outcome());
                assertEquals(Outcome.NOT_SENT, await(transport.recognize(null, GROUP, call, 1, 1, audio)).outcome());
                var pending = transport.recognize(alice, GROUP, call, 1, 1, audio);
                String request = observed.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(request);
                assertTrue(request.startsWith("Bearer " + FAKE + " "));
                assertTrue(request.contains("qwen3-asr-flash"));
                assertTrue(request.contains("data:audio/wav;base64,UklGR"));
                var submitted = service.ledger().get(0);
                assertEquals(Status.UNKNOWN, submitted.status());
                assertEquals(Outcome.NOT_SENT, await(transport.recognize(alice, GROUP, call, 2, 1, audio)).outcome());
                respondNow.countDown();
                assertEquals("transcribed", await(pending).value());
                var settled = service.ledger().get(0);
                assertEquals(Stage.RECOGNITION, settled.stage());
                assertEquals("dashscope-asr", settled.provider());
                assertEquals(ALICE, settled.payer());
                assertEquals(ALICE, settled.requester());
                assertEquals(GROUP, settled.group());
                assertEquals(call, settled.call());
                assertNull(settled.maid());
                assertEquals(Status.SUCCEEDED, settled.status());
                assertEquals(Long.valueOf(7), settled.usage().totalTokens());
                assertEquals(Long.valueOf(8_000), settled.usage().audioBytes());
                assertEquals(Long.valueOf(250), settled.usage().audioMillis());
                assertEquals(Outcome.NOT_SENT, await(transport.recognize(alice, GROUP, call, 1, 1, audio)).outcome());
                assertTrue(observed.isEmpty());
            }
            try (var service = open(directory, "other-workspace")) {
                assertFalse(service.recognitionStatus(alice).enabled());
            }
            try (var service = open(directory, "test-workspace")) {
                assertTrue(service.recognitionStatus(alice).enabled());
                service.set(alice, Slot.LLM, "dashscope-llm", "replacement-fake-key");
                assertFalse(service.recognitionStatus(alice).enabled());
                assertTrue(service.changeRecognition(alice, 1, true));
                assertTrue(service.changeRecognition(alice, 2, false));
                assertFalse(service.recognitionStatus(alice).enabled());
            }
        } finally {
            respondNow.countDown();
            http.stop(0);
        }
    }

    @Test
    public void observedVideoReplyRejectsBeforeHttpAndObservesOneActualRequest() throws Exception {
        var hits = new AtomicInteger();
        var before = new AtomicInteger();
        var headers = new AtomicInteger();
        var usageReports = new ArrayList<Map.Entry<Integer, SocialPolicyStore.Usage>>();
        var throwBefore = new java.util.concurrent.atomic.AtomicBoolean();
        var allow = new java.util.concurrent.atomic.AtomicBoolean();
        var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/reply", exchange -> {
            int hit = hits.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if (hit == 3) {
                exchange.sendResponseHeaders(200, 100);
                exchange.close();
                return;
            }
            respond(exchange, "{\"choices\":[{\"message\":{\"content\":\"hello\"}}],\"usage\":{\"total_tokens\":"
                    + (hit == 1 ? 7 : 0) + "}}");
        });
        http.start();
        try (var service = open(path())) {
            configure(service, alice);
            var endpoint = java.net.URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/reply");
            var transport = new GroupProviderTransport(service, entry -> Optional.empty(), endpoint, null);
            var observer = new com.huhutalk.core.social.SocialModel.DispatchObserver() {
                @Override public boolean beforeSend(String provider, String model) throws java.io.IOException {
                    before.incrementAndGet();
                    if (throwBefore.get()) throw new java.io.IOException("before HTTP");
                    return allow.get();
                }
                @Override public void response(int status, com.huhutalk.core.social.SocialPolicyStore.Usage usage) {
                    if (status == 200 && usage == null) headers.incrementAndGet();
                    if (usage != null) usageReports.add(Map.entry(status, usage));
                }
            };
            var rejected = service.reserve(request(1, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID).orElseThrow();
            assertEquals(Outcome.NOT_SENT, await(transport.reply(rejected, "role", "prompt", observer)).outcome());
            assertEquals(0, hits.get());
            var row = service.ledger().get(0);
            assertEquals(Status.RELEASED, row.status());
            assertEquals(0, row.units());
            assertNull(row.submittedAt());

            throwBefore.set(true);
            var preflight = service.reserve(request(3, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID).orElseThrow();
            assertEquals(Outcome.NOT_SENT, await(transport.reply(preflight, "role", "prompt", observer)).outcome());
            throwBefore.set(false);
            var badEndpoint = new GroupProviderTransport(service, entry -> Optional.empty(),
                    java.net.URI.create("ftp://127.0.0.1/reply"), null);
            var construction = service.reserve(request(4, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID).orElseThrow();
            assertEquals(Outcome.NOT_SENT, await(badEndpoint.reply(construction, "role", "prompt", observer)).outcome());
            for (var operation : java.util.List.of(preflight.operationId(), construction.operationId())) {
                var released = service.ledger().stream().filter(e -> e.operationId().equals(operation)).findFirst().orElseThrow();
                assertEquals(Status.RELEASED, released.status());
                assertEquals(Failure.NOT_SENT, released.failure());
                assertEquals(0, released.units());
                assertNull(released.submittedAt());
            }
            assertEquals(0, hits.get());

            var call = new Scope(GROUP, Optional.of(UUID.randomUUID()));
            var video = new Request(UUID.randomUUID(), call, ALICE,
                    new Event(Source.VIDEO_TRANSCRIPT, 2), Trigger.CONTEXT, Optional.empty());
            var operation = UUID.randomUUID();
            service.enableSponsor(alice, GROUP, 10);
            assertThrows(IllegalArgumentException.class,
                    () -> service.reserveVideoReply(request(2, Trigger.EXPLICIT, ALICE), MAID, operation));
            int entries = service.ledger().size();
            held = false;
            assertTrue(service.reserveVideoReply(video, MAID, operation).isEmpty());
            assertEquals(entries, service.ledger().size());

            var policy = new com.huhutalk.core.social.SocialPolicyStore(path().getParent());
            policy.setWorld(new com.huhutalk.core.social.SocialPolicyStore.WorldPolicy(
                    com.huhutalk.core.social.SocialPolicyStore.Activity.DAILY, 1));
            var scope = new com.huhutalk.core.social.SocialPolicyStore.Scope(ALICE, "maid");
            var stage = com.huhutalk.core.social.SocialPolicyStore.Stage.GROUP_AUTONOMOUS_REPLY;
            // The production video hold lives in the parent package.
            var reserveWorld = policy.getClass().getDeclaredMethod("reserveVideoReply",
                    scope.getClass(), stage.getClass(), UUID.class, UUID.class, long.class, UUID.class);
            reserveWorld.setAccessible(true);
            long now = time.toEpochMilli();
            reserveWorld.invoke(policy, scope, stage, GROUP, video.id(), now, operation);
            var world = policy.receipt(operation).orElseThrow();
            assertEquals(1, policy.usedToday(now));
            held = world.dispatch().state()
                    == com.huhutalk.core.social.SocialPolicyStore.DispatchState.NOT_ATTEMPTED;
            assertTrue(held);

            var accepted = service.reserveVideoReply(video, MAID, operation).orElseThrow();
            assertEquals(operation, accepted.operationId());
            assertTrue(service.reserveVideoReply(video, MAID, UUID.randomUUID()).isEmpty());
            var other = new Request(UUID.randomUUID(), call, ALICE,
                    new Event(Source.VIDEO_TRANSCRIPT, 3), Trigger.CONTEXT, Optional.empty());
            assertTrue(service.reserveVideoReply(other, MAID, operation).isEmpty());
            assertEquals(entries + 1, service.ledger().size());
            allow.set(true);
            assertEquals(Outcome.SUCCEEDED, await(transport.reply(accepted, "role", "prompt", observer)).outcome());
            assertEquals(Outcome.NOT_SENT, await(transport.reply(accepted, "role", "prompt", observer)).outcome());
            assertEquals(1, hits.get());
            assertEquals(3, before.get());
            assertEquals(1, headers.get());
            assertEquals(List.of(Map.entry(200, new SocialPolicyStore.Usage(7))), usageReports);
            var zero = service.reserve(request(5, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID).orElseThrow();
            var result = await(transport.reply(zero, "role", "prompt", observer));
            assertEquals(Outcome.SUCCEEDED, result.outcome());
            assertEquals("hello", result.value());
            assertEquals(Long.valueOf(0), service.ledger().stream().filter(e -> e.operationId().equals(zero.operationId()))
                    .findFirst().orElseThrow().usage().totalTokens());
            assertEquals(List.of(Map.entry(200, new SocialPolicyStore.Usage(7))), usageReports);

            var interrupted = service.reserve(request(6, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID).orElseThrow();
            assertEquals(Outcome.UNKNOWN, await(transport.reply(interrupted, "role", "prompt", observer)).outcome());
            assertEquals(Outcome.NOT_SENT, await(transport.reply(interrupted, "role", "prompt", observer)).outcome());
            var unknown = service.ledger().stream().filter(e -> e.operationId().equals(interrupted.operationId()))
                    .findFirst().orElseThrow();
            assertEquals(Status.UNKNOWN, unknown.status());
            assertNotNull(unknown.submittedAt());
            assertEquals(3, hits.get());
        } finally {
            http.stop(0);
        }
    }

    @Test
    public void loopbackProvidersReceiveOnlyBoundCredentialAndReturnUsage() throws Exception {
        var targetHits = new AtomicInteger();
        var llm = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var tts = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        String llmOrigin = "http://127.0.0.1:" + llm.getAddress().getPort();
        String ttsOrigin = "http://127.0.0.1:" + tts.getAddress().getPort();
        var observed = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        llm.createContext("/llm", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            observed.add(exchange.getRequestHeaders().getFirst("Authorization") + " " + body);
            if (body.contains("redirect")) {
                exchange.getResponseHeaders().set("Location", ttsOrigin + "/redirect-target");
                exchange.sendResponseHeaders(307, -1);
                exchange.close();
            } else if (body.contains("unknown")) {
                exchange.sendResponseHeaders(200, 100);
                exchange.close();
            } else {
                String content = body.contains("summary-success") ? "{}" : "hello";
                respond(exchange, "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}],"
                        + "\"usage\":{\"prompt_tokens\":4,\"total_tokens\":7}}");
            }
        });
        tts.createContext("/redirect-target", exchange -> {
            targetHits.incrementAndGet();
            exchange.close();
        });
        tts.createContext("/tts", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            observed.add(exchange.getRequestHeaders().getFirst("Authorization") + " " + body);
            if (body.contains("missing-audio")) {
                respond(exchange, "{}");
                return;
            }
            respond(exchange, "{\"output\":{\"audio\":{\"url\":\"" + ttsOrigin
                    + "/audio\"}},\"usage\":{\"characters\":9}}");
        });
        tts.createContext("/audio", exchange -> {
            observed.add("audio " + exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] audio = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};
            exchange.sendResponseHeaders(200, audio.length);
            try (var output = exchange.getResponseBody()) { output.write(audio); }
        });
        llm.start();
        tts.start();
        try (var service = open(path())) {
            configure(service, alice);
            service.set(bob, Slot.LLM, Provider.DASHSCOPE_LLM.id(), "fake-bob-llm");
            service.set(alice, Slot.TTS, Provider.DASHSCOPE_TTS.id(), "fake-alice-tts");
            service.enableSponsor(alice, GROUP, 5);
            String voice = com.huhutalk.common.voice.VoiceIds.DEFAULT_VOICE;
            var client = new com.huhutalk.core.voice.QwenTtsClient(java.net.http.HttpClient.newHttpClient(),
                    java.net.URI.create(ttsOrigin + "/tts"), uri -> {
                        if (!uri.toString().equals(ttsOrigin + "/audio")) throw new IllegalArgumentException();
                    }, () -> { throw new AssertionError("unexpected shared credential lookup"); });
            var transport = new GroupProviderTransport(service, entry ->
                    MAID.equals(entry.maid()) && ALICE.equals(entry.payer()) ? Optional.of(voice) : Optional.empty(),
                    java.net.URI.create(llmOrigin + "/llm"), client);
            var context = request(1, Trigger.CONTEXT, BOB);
            var judge = service.reserve(context, Stage.JUDGMENT, null).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.SUCCEEDED,
                    await(transport.judgment(judge, "judge", "context", "hello"::equals)).outcome());
            var reply = service.reserve(context, Stage.REPLY, MAID).orElseThrow();
            var answer = await(transport.reply(reply, "reply", "sponsored"));
            assertEquals("hello", answer.value());
            var synthesis = service.reserve(context, Stage.SYNTHESIS, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.SUCCEEDED,
                    await(transport.synthesize(synthesis, answer.value())).outcome());
            var ttsUnknownRequest = request(6, Trigger.EXPLICIT, ALICE);
            var ttsUnknownReply = service.reserve(ttsUnknownRequest, Stage.REPLY, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.SUCCEEDED,
                    await(transport.reply(ttsUnknownReply, "reply", "personal")).outcome());
            var ttsUnknown = service.reserve(ttsUnknownRequest, Stage.SYNTHESIS, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.UNKNOWN,
                    await(transport.synthesize(ttsUnknown, "missing-audio")).outcome());
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(ttsUnknown.operationId())
                    && e.status() == Status.UNKNOWN
                    && new Usage(null, null, null, null, 13L, null).equals(e.usage())));
            var explicit = service.reserve(request(2, Trigger.EXPLICIT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.FAILED,
                    await(transport.reply(explicit, "reply", "redirect")).outcome());
            var unknown = service.reserve(request(3, Trigger.EXPLICIT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.UNKNOWN,
                    await(transport.reply(unknown, "reply", "unknown")).outcome());
            var invalid = service.reserve(request(4, Trigger.EXPLICIT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.NOT_SENT,
                    await(transport.reply(invalid, "reply", null)).outcome());
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(invalid.operationId())
                    && e.status() == Status.RELEASED && e.failure() == Failure.NOT_SENT));
            var revoked = service.reserve(request(5, Trigger.EXPLICIT, BOB), Stage.REPLY, MAID).orElseThrow();
            held = false;
            assertEquals(GroupProviderTransport.Outcome.NOT_SENT,
                    await(transport.reply(revoked, "reply", "revoked")).outcome());
            held = true;
            var summaryRequest = request(7, Trigger.CONTEXT, BOB);
            assertTrue(service.reserve(summaryRequest, Stage.SUMMARY, MAID).isEmpty());
            assertTrue(service.reserveText(summaryRequest, Stage.SUMMARY, null, bob, state -> {}).isEmpty());
            var callRequest = new Request(UUID.randomUUID(), new Scope(GROUP, Optional.of(UUID.randomUUID())),
                    BOB, new Event(Source.VIDEO_TRANSCRIPT, 7), Trigger.CONTEXT, Optional.empty());
            assertTrue(service.reserve(callRequest, Stage.SUMMARY, MAID).isEmpty());
            assertThrows(IllegalArgumentException.class,
                    () -> service.reserveText(callRequest, Stage.SUMMARY, MAID, bob, state -> {}));
            var summary = service.reserveText(summaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.SUCCEEDED,
                    await(transport.summary(summary, "summarize", "summary-success", "{}"::equals)).outcome());
            var summaryReply = service.reserveText(summaryRequest, Stage.REPLY, MAID, bob, state -> {}).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.SUCCEEDED,
                    await(transport.reply(summaryReply, "reply", "after-summary")).outcome());
            assertTrue(service.reserveText(summaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).isEmpty());
            assertTrue(service.reserveText(request(8, Trigger.CONTEXT, BOB), Stage.SUMMARY, MAID,
                    bob, state -> {}).isEmpty());
            assertTrue(service.ledger().stream().anyMatch(e -> e.requestId().equals(summaryRequest.id())
                    && e.stage() == Stage.SUMMARY && e.status() == Status.SUCCEEDED
                    && e.payer().equals(ALICE) && e.units() == 1
                    && new Usage(4L, null, 7L, null, null, null).equals(e.usage())));

            var personalSummary = request(9, Trigger.EXPLICIT, BOB);
            assertTrue(service.reserveText(personalSummary, Stage.SUMMARY, MAID, alice, state -> {}).isEmpty());
            assertTrue(service.reserveText(personalSummary, Stage.SUMMARY, ALICE, bob, state -> {}).isEmpty());
            var invalidSummary = service.reserveText(personalSummary, Stage.SUMMARY, MAID, bob, state -> {}).orElseThrow();
            var failedSummary = await(transport.summary(invalidSummary, "summarize", "summary-invalid", "{}"::equals));
            assertEquals(GroupProviderTransport.Outcome.FAILED, failedSummary.outcome());
            assertNull(failedSummary.value());
            assertTrue(service.ledger().stream().anyMatch(e -> e.requestId().equals(personalSummary.id())
                    && e.stage() == Stage.SUMMARY && e.status() == Status.FAILED
                    && e.payer().equals(BOB) && e.units() == 0 && e.usage().totalTokens().equals(7L)));

            var revokedSummaryRequest = request(10, Trigger.EXPLICIT, BOB);
            var revokedSummary = service.reserveText(revokedSummaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).orElseThrow();
            held = false;
            assertEquals(GroupProviderTransport.Outcome.NOT_SENT,
                    await(transport.summary(revokedSummary, "summarize", "revoked-summary", "{}"::equals)).outcome());
            held = true;
            assertTrue(service.reserveText(revokedSummaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).isEmpty());
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(revokedSummary.operationId())
                    && e.status() == Status.RELEASED && e.failure() == Failure.REVOKED));

            var unknownSummaryRequest = request(11, Trigger.EXPLICIT, BOB);
            var unknownSummary = service.reserveText(unknownSummaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).orElseThrow();
            assertEquals(GroupProviderTransport.Outcome.UNKNOWN,
                    await(transport.summary(unknownSummary, "summarize", "unknown", "{}"::equals)).outcome());
            assertTrue(service.reserveText(unknownSummaryRequest, Stage.SUMMARY, MAID, bob, state -> {}).isEmpty());
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(unknownSummary.operationId())
                    && e.status() == Status.UNKNOWN));
            assertTrue(observed.stream().anyMatch(value -> value.startsWith("Bearer " + FAKE)
                    && value.contains("summary-success") && value.contains("json_object") && value.contains("JSON object")));
            assertEquals(0, targetHits.get());
            assertEquals(12, observed.size());
            assertTrue(observed.stream().anyMatch(value -> value.startsWith("Bearer " + FAKE)
                    && value.contains("judge") && value.contains(Provider.DASHSCOPE_LLM.model())));
            assertTrue(observed.stream().anyMatch(value -> value.startsWith("Bearer fake-bob-llm")
                    && value.contains("redirect")));
            assertTrue(observed.stream().anyMatch(value -> value.startsWith("Bearer fake-alice-tts")
                    && value.contains(voice) && value.contains(com.huhutalk.common.voice.VoiceIds.MODEL)));
            assertTrue(observed.contains("audio null"));
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(reply.operationId())
                    && new Usage(4L, null, 7L, null, null, null).equals(e.usage())));
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(synthesis.operationId())
                    && new Usage(null, null, null, 9L, 5L, 10L).equals(e.usage())));
            assertTrue(service.ledger().stream().anyMatch(e -> e.operationId().equals(unknown.operationId())
                    && e.status() == Status.UNKNOWN));
        } finally {
            llm.stop(0);
            tts.stop(0);
        }
    }

    @Test
    public void retrievalReplyUsesExactlyTwoSponsoredSubmissions() throws Exception {
        var location = path();
        Reservation first;
        var usage = new Usage(4L, 3L, 7L, null, null, null);
        try (var service = open(location)) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 2));
            first = service.reserveText(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID, null,
                    state -> fail()).orElseThrow();
            assertTrue(service.canReserveRetrievalReply(first, null));
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            assertEquals(1, service.ledger().size());
            assertTrue(service.send(first, (provider, secret) -> assertEquals(FAKE, secret)));
            assertFalse(service.canReserveRetrievalReply(first, null));
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            assertTrue(service.settle(first.operationId(), Status.SUCCEEDED, usage));
            var second = service.reserveRetrievalReply(first, null).orElseThrow();
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            assertTrue(service.reserveRetrievalReply(second, null).isEmpty());
            assertTrue(service.reserve(request(2, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).isEmpty());
            assertEquals(1, service.ledger().stream().filter(e -> e.submittedAt() != null).count());
            assertTrue(service.send(second, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(second.operationId(), Status.SUCCEEDED, usage));
        }
        try (var service = open(location)) {
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            assertEquals(2, service.ledger().size());
            assertEquals(2, service.ledger().stream().map(Entry::requestId).distinct().count());
            for (Entry entry : service.ledger()) {
                assertEquals(ALICE, entry.payer());
                assertEquals(Stage.REPLY, entry.stage());
                assertEquals(Status.SUCCEEDED, entry.status());
                assertNotNull(entry.submittedAt());
                assertEquals(usage, entry.usage());
            }
        }
    }

    @Test
    public void retrievalBudgetRechecksCompetingReservationsAndUtcSubmissionDay() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 1));
            var first = service.reserveText(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID, null,
                    state -> fail()).orElseThrow();
            assertFalse(service.canReserveRetrievalReply(first, null));
            assertTrue(service.send(first, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(first.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            time = time.plusSeconds(1);
            assertTrue(service.canReserveRetrievalReply(first, null));
            var competing = service.reserve(request(2, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertFalse(service.canReserveRetrievalReply(first, null));
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            assertTrue(service.send(competing, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.reserveRetrievalReply(first, null).isEmpty());
            time = time.plusSeconds(86400);
            var second = service.reserveRetrievalReply(first, null).orElseThrow();
            time = time.plusSeconds(86400);
            service.reserve(request(3, Trigger.CONTEXT, BOB), Stage.REPLY, MAID).orElseThrow();
            assertFalse(service.send(second, (provider, secret) -> fail()));
        }
    }

    @Test
    public void retrievalReplyRechecksPersonalConnectionCredentialsAndSendAuthority() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            var first = service.reserveText(request(1, Trigger.EXPLICIT, ALICE), Stage.REPLY, MAID, alice,
                    state -> fail()).orElseThrow();
            assertFalse(service.canReserveRetrievalReply(first, bob));
            assertTrue(service.canReserveRetrievalReply(first, alice));
            assertTrue(service.send(first, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(first.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserveRetrievalReply(first, bob).isEmpty());
            held = false;
            assertTrue(service.reserveRetrievalReply(first, alice).isEmpty());
            held = true;
            var second = service.reserveRetrievalReply(first, alice).orElseThrow();
            configure(service, alice);
            assertFalse(service.send(second, (provider, secret) -> fail()));
            assertTrue(service.reserveRetrievalReply(first, alice).isEmpty());
            assertEquals(1, service.ledger().stream().filter(e -> e.submittedAt() != null).count());
        }
    }

    @Test
    public void retrievalReplyAllowsOneConcurrentReservationAndRejectsSponsorTransfer() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            configure(service, bob);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 2));
            var first = service.reserveText(request(1, Trigger.CONTEXT, BOB), Stage.REPLY, MAID, null,
                    state -> fail()).orElseThrow();
            assertTrue(service.send(first, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(first.operationId(), Status.SUCCEEDED, null));
            var executor = Executors.newFixedThreadPool(2);
            try {
                var start = new CountDownLatch(1);
                java.util.concurrent.Callable<Optional<Reservation>> reserve = () -> {
                    start.await();
                    return service.reserveRetrievalReply(first, null);
                };
                var left = executor.submit(reserve);
                var right = executor.submit(reserve);
                start.countDown();
                var a = left.get(5, java.util.concurrent.TimeUnit.SECONDS);
                var b = right.get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotEquals(a.isPresent(), b.isPresent());
                var second = a.or(() -> b).orElseThrow();
                groupOwner = BOB;
                assertTrue(service.changeSponsor(alice, GROUP, false, 1, 0));
                assertTrue(service.changeSponsor(bob, GROUP, true, 2, 2));
                assertFalse(service.send(second, (provider, secret) -> fail()));
                assertEquals(1, service.ledger().stream().filter(e -> e.submittedAt() != null).count());
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private static <T> T await(java.util.concurrent.CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }

    @Test public void rejoiningSameAudienceCannotReviveReservedCharges() throws Exception {
        privateSession = true;
        try (var service = open(path())) {
            configure(service, alice);
            var reply = service.reserve(request(1, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).orElseThrow();
            privateSession = false;
            service.membershipChanged(GROUP);
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
            assertTrue(service.reserve(request(2, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).isEmpty());
            privateSession = true;
            service.membershipChanged(GROUP);
            assertFalse(service.send(reply, (provider, secret) -> fail("stale grant")));
            assertEquals(0, service.sponsorStatus(alice, GROUP, true).used());
            assertSponsorTextState(service, TextState.READY);
        }
    }

    @Test public void onlyPersistedPlayersCountAndForeignMaidsRequireTheirOwner() {
        var actor = com.huhutalk.common.chat.GroupChat.Actor.player(ALICE);
        var aliceMember = new com.huhutalk.common.chat.GroupChat.Member(actor, "Alice", null);
        var bobMember = new com.huhutalk.common.chat.GroupChat.Member(
                com.huhutalk.common.chat.GroupChat.Actor.player(BOB), "Bob", null);
        var maid = new com.huhutalk.common.chat.GroupChat.Member(
                com.huhutalk.common.chat.GroupChat.Actor.maid(MAID), "Maid", ALICE);
        var solo = new com.huhutalk.common.chat.GroupChat.Group(GROUP, "local", java.util.List.of(aliceMember, maid));
        assertEquals(Optional.of(ALICE), solo.solePlayer());
        var shared = new com.huhutalk.common.chat.GroupChat.Group(GROUP, "shared", java.util.List.of(aliceMember, maid, bobMember));
        assertEquals(2, shared.playerCount());
        assertTrue(shared.solePlayer().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new com.huhutalk.common.chat.GroupChat.Group(
                GROUP, "foreign", java.util.List.of(bobMember, maid)));
    }

    @Test public void soloCapSurvivesRestartWithoutCreatingASponsor() throws Exception {
        var world = path();
        privateSession = true;
        try (var m = open(world)) {
            configure(m, alice);
            var key = m.inspectLimit(alice, GROUP, true).key();
            assertEquals(50, key.limit());
            assertThrows(SecurityException.class, () -> m.inspectLimit(alice, GROUP, false));
            assertThrows(SecurityException.class, () -> m.updateLimit(bob, GROUP, true, key, 99));
            assertTrue(m.updateLimit(alice, GROUP, true, key, 0));
            assertFalse(m.updateLimit(alice, GROUP, true, key, 99));
            assertSponsorTextState(m, TextState.DAILY_LIMIT);
            assertTrue(m.reserve(request(1, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).isEmpty());
        }
        try (var m = open(world)) {
            var key = m.inspectLimit(alice, GROUP, true).key();
            assertEquals(0, key.limit());
            privateSession = false;
            assertNull(m.inspectLimit(alice, GROUP, true).key());
            assertThrows(SecurityException.class, () -> m.updateLimit(alice, GROUP, true, key, -1));
            assertTrue(m.ledger().isEmpty());
        }
    }

    @Test public void limitEditDoesNotResumeOrTransferSponsorship() throws Exception {
        try (var m = open(path())) {
            configure(m, alice);
            m.enableSponsor(alice, GROUP, 10);
            m.disableSponsor(alice, GROUP);
            var key = m.inspectLimit(alice, GROUP, true).key();
            assertTrue(key.paused());
            groupOwner = BOB;
            assertThrows(SecurityException.class, () -> m.updateLimit(bob, GROUP, true, key, 20));
            assertThrows(SecurityException.class, () -> m.updateLimit(alice, GROUP, true, key, 20));
            groupOwner = ALICE;
            assertTrue(m.updateLimit(alice, GROUP, true, key, -1));
            var after = m.inspectLimit(alice, GROUP, true).key();
            assertEquals(-1, after.limit());
            assertTrue(after.paused());
            assertEquals(ALICE, after.owner());
            assertTrue(m.ledger().isEmpty());
        }
    }

    private boolean privateSession;

    @Test public void localAuthorizationIsTransientAndRecheckedAtSend() throws Exception {
        var world = path();
        privateSession = true;
        try (var service = open(world)) {
            assertSponsorTextState(service, TextState.MISSING_CREDENTIAL);
            configure(service, alice);
            assertSponsorTextState(service, TextState.READY);
            assertEquals(50, service.sponsorStatus(alice, GROUP, true).dailyLimit());
            assertEquals(StarterSponsor.READY, service.prepareStarterSponsor(alice, GROUP, 50));
            var reply = service.reserve(request(1, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).orElseThrow();
            privateSession = false;
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
            assertFalse(service.send(reply, (provider, secret) -> fail("session changed")));
        }
        try (var service = open(world)) {
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
        }
    }

    private static Request idle(long sequence) {
        return new Request(new UUID(0,sequence),new Scope(GROUP,Optional.empty()),GROUP,
                new Event(Source.IDLE_EPOCH,sequence),Trigger.IDLE,Optional.empty());
    }

    @Test public void exhaustedImplicitAllowanceDoesNotSilencePersonalText() throws Exception {
        privateSession=true;
        try(var service=open(path())) {
            configure(service,alice);
            assertTrue(service.updateLimit(alice,GROUP,true,service.inspectLimit(alice,GROUP,true).key(),1));
            assertTrue(service.reserve(request(9,Trigger.CONTEXT,BOB),Stage.REPLY,MAID).isEmpty());
            var auto=service.reserve(idle(1),Stage.JUDGMENT,null).orElseThrow();
            assertTrue(service.send(auto,(provider,secret)->assertEquals(FAKE,secret)));
            assertTrue(service.settle(auto.operationId(),Status.SUCCEEDED,null));
            assertEquals(TextState.DAILY_LIMIT,service.sponsoredTextState(GROUP));
            assertEquals(TextState.READY,service.ordinaryTextState(GROUP));
            assertEquals(TextState.READY,service.playerDirectorState(GROUP));
            for (int i=2;i<=3;i++) {
                var op=service.reserveText(request(i,Trigger.CONTEXT,ALICE),i==2?Stage.JUDGMENT:Stage.REPLY,
                        i==2?null:MAID,alice,state->fail(state.name())).orElseThrow();
                assertTrue(service.send(op,(provider,secret)->assertEquals(FAKE,secret)));
                assertTrue(service.settle(op.operationId(),Status.SUCCEEDED,null));
            }
            assertEquals(1,service.inspectLimit(alice,GROUP,true).used());
            assertTrue(service.reserve(request(4,Trigger.CONTEXT,BOB),Stage.REPLY,MAID).isEmpty());
            assertTrue(service.reserve(idle(5),Stage.REPLY,MAID).isEmpty());
            var pending=service.reserve(request(6,Trigger.CONTEXT,ALICE),Stage.REPLY,MAID).orElseThrow();
            assertTrue(service.updateLimit(alice,GROUP,true,service.inspectLimit(alice,GROUP,true).key(),0));
            assertFalse(service.send(pending,(provider,secret)->fail("zero limit")));
        }
    }

    @Test public void ordinaryMemberCanChatButCannotManageOrRedirectSponsor() throws Exception {
        Object guest = new Object();
        try (var service = open(path())) {
            configure(service, alice);
            configure(service, bob);
            service.enableSponsor(alice, GROUP, 2);
            assertThrows(IllegalStateException.class, () -> service.sponsorStatus(guest, GROUP, true));
            assertThrows(IllegalStateException.class, () -> service.disableSponsor(guest, GROUP));
            assertFalse(service.inspectLimit(bob, GROUP, true).editable());
            assertEquals(TextState.READY, service.ordinaryTextState(GROUP));
            assertTrue(service.ledger().isEmpty());
            for (var stage : java.util.List.of(Stage.JUDGMENT, Stage.REPLY)) {
                var op = service.reserveText(request(100 + stage.ordinal(), Trigger.CONTEXT, BOB),
                        stage, stage == Stage.REPLY ? MAID : null, guest, state -> fail(state.name())).orElseThrow();
                assertTrue(service.send(op, (provider, secret) -> assertEquals(FAKE, secret)));
                assertTrue(service.settle(op.operationId(), Status.SUCCEEDED, null));
            }
            assertEquals(2, service.ledger().size());
            assertTrue(service.ledger().stream().allMatch(e -> e.payer().equals(ALICE)
                    && e.requester().equals(BOB) && e.units() == 1 && e.payerType() == PayerType.SPONSOR));
            assertEquals(TextState.DAILY_LIMIT, service.ordinaryTextState(GROUP));
            assertTrue(service.reserveText(request(103, Trigger.CONTEXT, BOB), Stage.JUDGMENT, null,
                    guest, state -> assertEquals(TextState.DAILY_LIMIT, state)).isEmpty());
            assertEquals(2, service.ledger().size());
        }
    }

    @Test public void sponsorPauseOrLostPlatformAccessStopsPendingMemberChat() throws Exception {
        for (boolean pause : new boolean[]{true,false}) {
            inheritedLlm = FAKE;
            try (var service = open(path())) {
                configure(service, bob);
                service.enableSponsor(alice, GROUP, 5);
                var guest = new Object();
                var op = service.reserveText(request(11, Trigger.CONTEXT, BOB), Stage.JUDGMENT,
                        null, guest, state -> fail(state.name())).orElseThrow();
                if (pause) service.disableSponsor(alice, GROUP);
                else inheritedLlm = null; // integrated owner went offline, inherited key unavailable
                assertFalse(service.send(op, (provider, secret) -> fail("authorization changed")));
                assertEquals(pause ? TextState.SPONSOR_DISABLED : TextState.MISSING_CREDENTIAL,
                        service.ordinaryTextState(GROUP));
                assertTrue(service.reserveText(request(12, Trigger.CONTEXT, BOB), Stage.REPLY,
                        MAID, guest, state -> assertNotEquals(TextState.READY, state)).isEmpty());
                assertEquals(1, service.ledger().size());
                assertTrue(service.ledger().stream().allMatch(e -> e.status() == Status.RELEASED
                        && e.units() == 0 && e.submittedAt() == null));
            }
        }
    }

    @Test public void lastUnitIsForTheActorNotAnotherDirectorDecision() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertEquals(TextState.SPONSOR_DISABLED, service.playerDirectorState(GROUP));
            service.enableSponsor(alice, GROUP, 2);
            assertEquals(TextState.READY, service.playerDirectorState(GROUP));
            Object member = new Object();
            var op = service.reserveText(request(31, Trigger.CONTEXT, BOB), Stage.JUDGMENT,
                    null, member, state -> fail(state.name())).orElseThrow();
            assertEquals(TextState.DAILY_LIMIT, service.playerDirectorState(GROUP));
            assertTrue(service.send(op, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(op.operationId(), Status.SUCCEEDED, null));
            assertEquals(TextState.DAILY_LIMIT, service.playerDirectorState(GROUP));
            assertEquals(TextState.READY, service.ordinaryTextState(GROUP));
            assertEquals(1, service.ledger().size());
            var reply = service.reserveText(request(32, Trigger.CONTEXT, BOB), Stage.REPLY,
                    MAID, member, state -> fail(state.name())).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertEquals(2, service.inspectLimit(alice, GROUP, true).used());
            assertEquals(TextState.DAILY_LIMIT, service.ordinaryTextState(GROUP));
            assertEquals(TextState.DAILY_LIMIT, service.playerDirectorState(GROUP));
            assertTrue(service.updateLimit(alice, GROUP, true, service.inspectLimit(alice, GROUP, true).key(), -1));
            assertEquals(TextState.READY, service.playerDirectorState(GROUP));
            service.disableSponsor(alice, GROUP);
            assertEquals(TextState.SPONSOR_DISABLED, service.playerDirectorState(GROUP));
        }
    }

    @Test public void sharedSponsorNeverBorrowsForPlayerText() throws Exception {
        try(var service=open(path())) {
            configure(service,alice);
            service.enableSponsor(alice,GROUP,1);
            assertFalse(service.canJudgeAutonomously(GROUP,true));
            var op=service.reserve(request(1,Trigger.CONTEXT,BOB),Stage.REPLY,MAID).orElseThrow();
            assertTrue(service.send(op,(provider,secret)->assertEquals(FAKE,secret)));
            assertTrue(service.settle(op.operationId(),Status.SUCCEEDED,null));
            assertEquals(1,service.inspectLimit(alice,GROUP,true).used());
            assertEquals(TextState.DAILY_LIMIT,service.ordinaryTextState(GROUP));
            assertTrue(service.reserve(request(2,Trigger.CONTEXT,ALICE),Stage.REPLY,MAID).isEmpty());
        }
    }

    @Test public void localAuthorizationHonorsPauseAndExplicitLimits() throws Exception {
        privateSession = true;
        var world = path();
        try (var service = open(world)) {
            configure(service, alice);
            assertTrue(service.changeSponsor(alice, GROUP, true, 0, 0));
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
        }
        try (var service = open(world)) {
            assertTrue(service.sponsorStatus(alice, GROUP, true).paused());
            assertTrue(service.configureSponsor(alice, GROUP, true, 1, 1));
            assertSponsorTextState(service, TextState.SPONSOR_DISABLED);
            assertTrue(service.resumeSponsor(alice, GROUP, true, 2));
            var reply = service.reserve(request(1, Trigger.CONTEXT, ALICE), Stage.REPLY, MAID).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertSponsorTextState(service, TextState.DAILY_LIMIT);
        }
    }

    private Path path() throws IOException {
        return temporary.newFolder().toPath().toRealPath().resolve("payments");
    }

    private GroupPaymentService open(Path path) throws IOException {
        return open(path, null);
    }

    private GroupPaymentService open(Path path, String workspace) throws IOException {
        return GroupPaymentService.open(path, new Authority() {
            @Override public Optional<UUID> credentialOwner(Object connection) {
                if (connection == alice) return Optional.of(ALICE);
                return connection == bob ? Optional.of(BOB) : Optional.empty();
            }

            @Override public Optional<UUID> soleGroupPayer(UUID group) {
                return privateSession && GROUP.equals(group) ? Optional.of(ALICE) : Optional.empty();
            }

            @Override public boolean maySponsor(UUID group, UUID player) {
                return GROUP.equals(group) && groupOwner.equals(player);
            }

            @Override public boolean maySend(Request request, Stage stage, UUID maid) {
                return held && request.scope().group().equals(GROUP);
            }

            @Override public boolean requiresDeepSeekText() {
                return requiresDeepSeek;
            }

            @Override public String inheritedGroupKey(UUID identity, Slot slot) {
                return ALICE.equals(identity) ? slot == Slot.LLM ? inheritedLlm : inheritedTts : null;
            }
        }, new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
            @Override public Instant instant() { return time; }
        }, workspace);
    }

    private static void configure(GroupPaymentService service, Object player) throws IOException {
        service.set(player, Slot.LLM, Provider.DASHSCOPE_LLM.id(), FAKE);
        service.set(player, Slot.TTS, Provider.DASHSCOPE_TTS.id(), FAKE);
    }

    private static Request request(long sequence, Trigger trigger, UUID player) {
        return new Request(new UUID(0, sequence), new Scope(GROUP, Optional.empty()), player,
                new Event(Source.GROUP_MESSAGE, sequence), trigger,
                trigger == Trigger.EXPLICIT ? Optional.of(MAID) : Optional.empty());
    }
    @Test
    public void followupUsesFirstReplySponsorAndRejectsChangedAuthorization() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 10));
            var first = request(1, Trigger.CONTEXT, BOB);
            var parent = service.reserveText(first, Stage.REPLY, MAID, bob, ignored -> {}, first.id()).orElseThrow();
            assertTrue(service.send(parent, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(parent.operationId(), Status.SUCCEEDED, null));

            var second = new Request(UUID.randomUUID(), first.scope(), first.player(), first.event(),
                    first.trigger(), Optional.empty());
            var nextMaid = UUID.randomUUID();
            var next = service.reserveTextFollowup(second, nextMaid, bob, parent.operationId()).orElseThrow();
            assertTrue(service.send(next, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(next.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserveTextFollowup(second, nextMaid, bob, parent.operationId()).isEmpty());

            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(service.configureSponsor(alice, GROUP, true, status.version(), 11));
            var third = new Request(UUID.randomUUID(), first.scope(), first.player(), first.event(),
                    first.trigger(), Optional.empty());
            assertTrue(service.reserveTextFollowup(third, MAID, bob, parent.operationId()).isEmpty());
            assertEquals(Status.RELEASED, service.ledger().stream()
                    .filter(entry -> entry.operationId().equals(third.id())).findFirst().orElseThrow().status());
        }
    }

    @Test
    public void idleFollowupUsesSponsorWithoutPlayerAndRejectsChangedAuthorization() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 10));
            var first = new Request(UUID.randomUUID(), new Scope(GROUP, Optional.empty()), GROUP,
                    new Event(Source.IDLE_EPOCH, 1), Trigger.IDLE, Optional.empty());
            var parent = service.reserveText(first, Stage.REPLY, MAID, null, ignored -> {}, first.id()).orElseThrow();
            assertTrue(service.send(parent, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(parent.operationId(), Status.SUCCEEDED, null));

            var second = new Request(UUID.randomUUID(), first.scope(), first.player(), first.event(),
                    first.trigger(), Optional.empty());
            var nextMaid = UUID.randomUUID();
            var next = service.reserveIdleTextFollowup(second, nextMaid, parent.operationId()).orElseThrow();
            assertTrue(service.send(next, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(next.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserveIdleTextFollowup(second, nextMaid, parent.operationId()).isEmpty());

            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(service.configureSponsor(alice, GROUP, true, status.version(), 11));
            var third = new Request(UUID.randomUUID(), first.scope(), first.player(), first.event(),
                    first.trigger(), Optional.empty());
            assertTrue(service.reserveIdleTextFollowup(third, MAID, parent.operationId()).isEmpty());
            assertEquals(Status.RELEASED, service.ledger().stream()
                    .filter(entry -> entry.operationId().equals(third.id())).findFirst().orElseThrow().status());
        }
    }

    @Test
    public void idleJudgmentAndReplyUseTheSameSponsorAndRejectReceiptReuse() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 10));
            var judgment = new Request(UUID.randomUUID(), new Scope(GROUP, Optional.empty()), GROUP,
                    new Event(Source.IDLE_EPOCH, 1), Trigger.IDLE, Optional.empty());
            var parent = service.reserveText(judgment, Stage.JUDGMENT, null, null,
                    ignored -> {}, judgment.id()).orElseThrow();
            assertTrue(service.send(parent, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(parent.operationId(), Status.SUCCEEDED, null));
            var reply = new Request(UUID.randomUUID(), judgment.scope(), judgment.player(), judgment.event(),
                    Trigger.IDLE, Optional.empty());
            var reserved = service.reserveIdleTextFollowup(reply, MAID, parent.operationId()).orElseThrow();
            assertTrue(service.send(reserved, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(reserved.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.reserveIdleTextFollowup(reply, MAID, parent.operationId()).isEmpty());
            var entries = service.ledger();
            assertEquals(2, entries.size());
            assertEquals(entries.get(0).payer(), entries.get(1).payer());
            assertTrue(entries.stream().allMatch(entry -> entry.payerType() == GroupPaymentService.PayerType.SPONSOR));
        }
    }

    @Test
    public void starterWaitsAcrossReloadAndRequiresCurrentSponsorAuthority() throws Exception {
        var location = path();
        try (var service = open(location)) {
            assertEquals(StarterSponsor.NEEDS_KEY, service.prepareStarterSponsor(alice, GROUP));
            var waiting = service.sponsorStatus(alice, GROUP, true);
            assertEquals(50, waiting.dailyLimit());
            assertFalse(waiting.enabled());
            assertEquals(StarterSponsor.NEEDS_KEY, service.prepareStarterSponsor(alice, GROUP));
            assertEquals(waiting.version(), service.sponsorStatus(alice, GROUP, true).version());
        }
        try (var service = open(location)) {
            groupOwner = BOB;
            configure(service, bob);
            assertEquals(StarterSponsor.OTHER_SPONSOR, service.prepareStarterSponsor(bob, GROUP));
            assertThrows(SecurityException.class, () -> service.prepareStarterSponsor(alice, GROUP));
            configure(service, alice);
            assertEquals(TextState.SPONSOR_REVOKED, service.sponsoredTextState(GROUP));
            groupOwner = ALICE;
            assertEquals(TextState.READY, service.sponsoredTextState(GROUP));
            var active = service.sponsorStatus(alice, GROUP, true);
            assertEquals(50, active.dailyLimit());
            assertEquals(StarterSponsor.READY, service.prepareStarterSponsor(alice, GROUP));
            assertEquals(active.version(), service.sponsorStatus(alice, GROUP, true).version());
        }
    }

    @Test
    public void starterPreservesManualLimitAndPause() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            long version = service.enableSponsor(alice, GROUP, 17);
            assertEquals(StarterSponsor.READY, service.prepareStarterSponsor(alice, GROUP));
            assertEquals(version, service.sponsorStatus(alice, GROUP, true).version());
            long paused = service.disableSponsor(alice, GROUP);
            assertEquals(StarterSponsor.UNAVAILABLE, service.prepareStarterSponsor(alice, GROUP));
            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(status.paused());
            assertEquals(17, status.dailyLimit());
            assertEquals(paused, status.version());
        }
    }

    @Test
    public void judgmentReceiptRequiresCurrentAuthorityAndSponsorVersion() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            var context = request(1, Trigger.CONTEXT, BOB);
            assertTrue(service.reserve(context, Stage.JUDGMENT, null).isEmpty());
            service.enableSponsor(alice, GROUP, 4);
            var judgment = service.reserve(context, Stage.JUDGMENT, null).orElseThrow();
            assertTrue(service.send(judgment, (provider, secret) -> {}));
            assertTrue(service.settle(judgment.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.mayDeliver(judgment.operationId(), context, Stage.JUDGMENT, null));
            held = false;
            assertFalse(service.mayDeliver(judgment.operationId(), context, Stage.JUDGMENT, null));
            held = true;
            service.disableSponsor(alice, GROUP);
            assertFalse(service.mayDeliver(judgment.operationId(), context, Stage.JUDGMENT, null));
            service.enableSponsor(alice, GROUP, 4);
            assertFalse(service.mayDeliver(judgment.operationId(), context, Stage.JUDGMENT, null));
        }
    }

    @Test
    public void sponsoredReplyKeepsJudgmentPayerAndRejectsRotatedReceipts() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 4);
            var context = request(1, Trigger.CONTEXT, BOB);
            var judgment = service.reserveText(context, Stage.JUDGMENT, null, bob, ignored -> {}).orElseThrow();
            assertTrue(service.send(judgment, (provider, secret) -> {}));
            assertTrue(service.settle(judgment.operationId(), Status.SUCCEEDED, null));
            var reply = service.reserveText(context, Stage.REPLY, MAID, bob, ignored -> {}).orElseThrow();
            assertTrue(service.send(reply, (provider, secret) -> {}));
            assertTrue(service.settle(reply.operationId(), Status.SUCCEEDED, null));
            assertTrue(service.mayDeliver(reply.operationId(), context, Stage.REPLY, MAID));
            assertTrue(service.ledger().stream().allMatch(row -> row.payer().equals(ALICE)));
            configure(service, alice);
            service.enableSponsor(alice, GROUP, 4);
            assertFalse(service.mayDeliver(reply.operationId(), context, Stage.REPLY, MAID));
            assertEquals(2, service.ledger().stream().filter(row -> row.status() == Status.SUCCEEDED).count());

            var next = request(2, Trigger.CONTEXT, BOB);
            var old = service.reserveText(next, Stage.JUDGMENT, null, bob, ignored -> {}).orElseThrow();
            assertTrue(service.send(old, (provider, secret) -> {}));
            assertTrue(service.settle(old.operationId(), Status.SUCCEEDED, null));
            configure(service, bob);
            groupOwner = BOB;
            service.enableSponsor(bob, GROUP, 4);
            assertTrue(service.reserveText(next, Stage.REPLY, MAID, bob, ignored -> {}).isEmpty());
        }
    }

    @Test
    public void idleVideoJudgmentPinsTheCurrentCallAndSponsor() throws Exception {
        try (var service = open(path())) {
            configure(service, alice);
            configure(service, bob);
            assertTrue(service.configureSponsor(alice, GROUP, true, 0, 10));
            var call = new Scope(GROUP, Optional.of(UUID.randomUUID()));
            var request = new Request(UUID.randomUUID(), call, BOB,
                    new Event(Source.IDLE_EPOCH, 1), Trigger.IDLE, Optional.empty());
            UUID operation = UUID.randomUUID();
            var judgment = service.reserveVideoJudgment(request, operation).orElseThrow();
            assertFalse(service.currentVideoIdleSponsor(request, operation));
            assertTrue(service.send(judgment, (provider, secret) -> assertEquals(FAKE, secret)));
            assertTrue(service.settle(operation, Status.SUCCEEDED, null));
            assertEquals(ALICE, service.ledger().get(0).payer());
            assertTrue(service.currentVideoIdleSponsor(request, operation));
            var otherCall = new Request(request.id(), new Scope(GROUP, Optional.of(UUID.randomUUID())),
                    BOB, request.event(), Trigger.IDLE, Optional.empty());
            assertFalse(service.currentVideoIdleSponsor(otherCall, operation));
            var otherEpoch = new Request(request.id(), call, BOB,
                    new Event(Source.IDLE_EPOCH, 2), Trigger.IDLE, Optional.empty());
            assertFalse(service.currentVideoIdleSponsor(otherEpoch, operation));
            var status = service.sponsorStatus(alice, GROUP, true);
            assertTrue(service.configureSponsor(alice, GROUP, true, status.version(), 11));
            assertFalse(service.currentVideoIdleSponsor(request, operation));
        }
    }

}
