package com.huhutalk.core.social;

import com.huhutalk.core.social.MaidAgreementStore.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class MaidAgreementTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void boundProgressRequiresAnIncreaseAndSurvivesReopen() throws Exception {
        var root = folder.getRoot().toPath();
        var store = new MaidAgreementStore(root);
        UUID owner = UUID.randomUUID();
        UUID maid = UUID.randomUUID();
        var binding = new Binding("overworld", 20, UUID.randomUUID());
        var draft = store.designate(owner, maid, "maid", new Source("world", "setup", "1"),
                binding, "minecraft:wheat", "pantry");
        assertFalse(draft.confirmed());
        assertSame(draft, store.sample(draft, 10, 2));
        var source = new Source("world", "agreement", "2");
        var agreed = store.confirm(owner, maid, "maid", source, Metric.BOUND_ITEM_COUNT, binding,
                "minecraft:wheat", "pantry", 10, "bake bread", 9, 3);
        assertEquals(draft.id(), agreed.id());
        assertNull(agreed.milestone(9));
        assertNull(store.current(UUID.randomUUID(), maid, "maid"));
        assertNull(store.current(owner, maid, "other maid"));
        assertNull(store.designate(owner, maid, "maid", source,
                new Binding("overworld", 20, UUID.randomUUID()), "minecraft:wheat", "pantry"));
        assertSame(agreed, store.confirm(owner, maid, "maid", source, Metric.BOUND_ITEM_COUNT, binding,
                "minecraft:wheat", "pantry", 11, "new terms", 10, 4));
        agreed = store.sample(agreed, 6, 5);
        agreed = store.sample(agreed, 7, 6);
        assertEquals(Milestone.NEAR, agreed.milestone(7));
        agreed = store.sample(agreed, 10, 7);
        assertEquals(Milestone.COMPLETE, agreed.milestone(10));
        var reloaded = new MaidAgreementStore(root).current(owner, maid, "maid");
        assertEquals(agreed, reloaded);
        assertNull(reloaded.milestone(7));
    }

    @Test
    public void verifiedOutputUsesMatchingItemsAndDeduplicatesAcrossReopen() throws Exception {
        var root = folder.getRoot().toPath();
        var store = new MaidAgreementStore(root);
        UUID owner = UUID.randomUUID();
        UUID maid = UUID.randomUUID();
        store.confirm(owner, maid, "maid", new Source("world", "work", "1"), Metric.VERIFIED_WORK_OUTPUT,
                null, "minecraft:wheat", "harvest", 4, "bake bread", 0, 1);
        var outputs = List.of(new MaidLifeFacts.ItemCount("minecraft:wheat", 2),
                new MaidLifeFacts.ItemCount("minecraft:wheat_seeds", 4));
        store.recordWork(UUID.randomUUID(), maid, "maid", "wrong-owner", outputs, 2);
        store.recordWork(owner, maid, "maid", "harvest-1", outputs, 3);
        store = new MaidAgreementStore(root);
        store.recordWork(owner, maid, "maid", "harvest-1", outputs, 4);
        var progress = store.current(owner, maid, "maid");
        assertEquals(Long.valueOf(2), progress.count());
        assertEquals(Milestone.NEAR, progress.milestone(2));
        store.recordWork(owner, maid, "maid", "harvest-2", outputs, 5);
        assertEquals(Milestone.COMPLETE, store.current(owner, maid, "maid").milestone(4));
    }
}
