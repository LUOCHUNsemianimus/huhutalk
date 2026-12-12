package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class SocialPersonaServiceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void templateChangeInvalidatesInflightPersona() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var service = new SocialPersonaService(policy);
        var template = new AtomicReference<>("Quiet");
        String original = template.get();
        var pending = new CompletableFuture<SocialModel.Reply>();
        service.consider(scope, original, 1, () -> Optional.of((instruction, input) -> {
            assertEquals(original, input);
            return pending;
        }), Runnable::run, () -> true, () -> original.equals(template.get()));
        template.set("Outgoing");
        var reply = new SocialModel.Reply(SocialPolicyStore.Status.SUCCEEDED, """
                {"groupChatActivity":1,"contactInitiative":1,"lifeSharing":0.5,"playerCare":0.5,
                 "adventureInclination":0.5,"homeInclination":0.5,"groupParticipation":1}
                """, "response", new SocialPolicyStore.Usage(23));
        assertTrue(pending.complete(reply));
        assertTrue(policy.persona(scope, SocialPersona.fingerprint(original)).isEmpty());
        service.consider(scope, template.get(), 2, () -> Optional.of((instruction, input) -> {
            assertEquals(template.get(), input);
            return CompletableFuture.completedFuture(reply);
        }), Runnable::run, () -> true, () -> true);
        var reopened = new SocialPolicyStore(world);
        assertTrue(reopened.persona(scope, SocialPersona.fingerprint(original)).isEmpty());
        assertEquals(SocialPersona.parse(reply.text()),
                reopened.persona(scope, SocialPersona.fingerprint(template.get())).orElseThrow());
    }

    @Test public void observedStorageFailureOnlyOffersPrivateDelivery() throws Exception {
        for (String outlet : List.of("space", "private")) {
            var world = temporary.newFolder().toPath();
            var policy = new SocialPolicyStore(world);
            var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
            var archive = new MaidLifeStore(world);
            var target = new MaidStorageTasks.Target("minecraft:overworld", 1, 2, 3);
            archive.observeStorage(scope, target, Map.of("minecraft:wheat", new MaidStorageTasks.Transfer(0, 4)), 1);
            var todo = archive.storageTodos(scope, 1).get(0);
            var delivered = new AtomicReference<MaidLifeDecision.Outlet>();
            new MaidLifeDecision(policy).considerStorage(archive, scope, todo, "Quiet", "en_us",
                    (instruction, input) -> {
                        assertTrue(input.contains("blocked_storage"));
                        assertTrue(input.contains("minecraft:wheat"));
                        return CompletableFuture.completedFuture(new SocialModel.Reply(
                                SocialPolicyStore.Status.SUCCEEDED,
                                "{\"outlet\":\"%s\",\"body\":\"Could you check the storage?\"}".formatted(outlet),
                                "response", new SocialPolicyStore.Usage(17)));
                    }, Runnable::run, () -> true, () -> 1, () -> true, (id, decision) -> {
                        assertEquals(todo.id(), id);
                        delivered.set(decision.outlet());
                        return new MaidLifeDecision.Delivery(UUID.randomUUID(), "owner_storage_notice");
                    });
            boolean privateOutlet = outlet.equals("private");
            assertEquals(privateOutlet ? MaidLifeDecision.Outlet.PRIVATE : null, delivered.get());
            assertEquals(privateOutlet, archive.storageTodos(scope, 1).isEmpty());
            assertEquals(1, new SocialPolicyStore(world).usedToday(SocialPolicyStore.Stage.STORAGE_NOTICE, 1));
        }
    }
}
