package com.huhutalk.core.social;

import org.junit.Test;
import java.util.UUID;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class PrivateMemoryTest {
    @Test public void mixedPrivateFactsAndPhotosNeverProduceTopics() {
        var output = new MaidLifeFacts.Output(MaidLifeProfile.Kind.HARVEST_OUTPUT,
                new MaidLifeFacts.ItemCount("minecraft:wheat", 1), 0, 1);
        var photo = new MaidLifeFacts.Photo(MaidLifeProfile.Source.SPACE, MaidLifeProfile.Audience.SPACE_POLICY,
                "post", "a".repeat(64), 1);
        for (var reasons : List.of(Set.of(MaidLifeFacts.Reason.VERIFIED_OUTPUT, MaidLifeFacts.Reason.RELATIONSHIP),
                Set.of(MaidLifeFacts.Reason.VERIFIED_OUTPUT, MaidLifeFacts.Reason.STORAGE))) {
            var batch = new MaidLifeFacts.Batch(UUID.randomUUID(), 1, 1, reasons, null, List.of(output), false,
                    null, null, null, null, List.of(), List.of(), null, null);
            assertNull(PrivateMemory.topic(batch));
        }
        var photographed = new MaidLifeFacts.Batch(UUID.randomUUID(), 1, 1,
                Set.of(MaidLifeFacts.Reason.VERIFIED_OUTPUT), null, List.of(output), false,
                null, null, null, null, List.of(photo), List.of(), null, null);
        assertNull(PrivateMemory.topic(photographed));
        var publicBatch = new MaidLifeFacts.Batch(UUID.randomUUID(), 1, 1,
                Set.of(MaidLifeFacts.Reason.VERIFIED_OUTPUT), null, List.of(output), false,
                null, null, null, null, List.of(), List.of(), null, null);
        assertEquals("harvest_output|minecraft:wheat", PrivateMemory.topic(publicBatch));
    }
    @Test public void topicsExpireAndAreIsolatedAndUnknownBreaksRuns() {
        var memory = new PrivateMemory();
        var scope = new SocialPolicyStore.Scope(UUID.randomUUID(), "maid");
        var permission = new SocialPolicyStore.OutingPermission(1, 2, 3);
        var key = new PrivateMemory.Key(scope, permission, "persona", "provider", "model");
        var other = new PrivateMemory.Key(scope, new SocialPolicyStore.OutingPermission(1, 2, 4), "persona", "provider", "model");
        for (int i = 0; i < 3; i++) memory.delivered(key, "harvest_output|minecraft:wheat", i, false);
        assertTrue(PrivateMemory.repeat(memory.recent(key, 3), "harvest_output|minecraft:wheat", 3));
        assertTrue(memory.recent(other, 3).isEmpty());
        memory.delivered(key, null, 4, false);
        assertFalse(PrivateMemory.repeat(memory.recent(key, 4), "harvest_output|minecraft:wheat", 3));
        assertTrue(memory.recent(key, 86400004L).isEmpty());
        memory.delivered(key, "harvest_output|minecraft:wheat", 86400005L, true);
        assertTrue(memory.recent(key, 86400005L).isEmpty());
    }
}
