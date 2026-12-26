package com.huhutalk.core.social;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupEventBudgetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void worldPolicyReopensSavedLimitsAndKeepsWorldsIndependent() throws Exception {
        var world = temporary.newFolder().toPath();
        var policy = new SocialPolicyStore(world);
        var events = policy.groupEvents();
        assertEquals(3, events.balance(0).limit());
        events.setLimit(7);
        assertEquals(7, new SocialPolicyStore(world).groupEvents().balance(0).limit());
        policy.setWorld(SocialPolicyStore.WorldPolicy.DEFAULT.withDailyLimit(4));
        assertEquals(7, events.balance(0).limit());
        events.setLimit(0);
        var reopened = new SocialPolicyStore(world);
        assertEquals(0, reopened.groupEvents().balance(0).remaining());
        assertEquals(4, reopened.world().dailyLimit());
        assertEquals(3, new SocialPolicyStore(temporary.newFolder().toPath()).groupEvents().balance(0).limit());
        assertThrows(IllegalArgumentException.class, () -> events.setLimit(-1));
    }

    @Test public void legacyWorldWithoutPolicyUsesLegacyCallLimit() throws Exception {
        var world = temporary.newFolder().toPath();
        new GroupEventBudget(world).setLimit(50);
        assertTrue(Files.notExists(world.resolve("huhutalk_social/policy.json")));

        var store = new SocialPolicyStore(world);
        assertEquals(SocialPolicyStore.Activity.DAILY, store.world().activity());
        assertEquals(32, store.world().dailyLimit());
        assertEquals(50, store.groupEvents().balance(0).limit());
    }

    @Test public void existingWorldKeepsExplicitLegacyLimits() throws Exception {
        var world = temporary.newFolder().toPath();
        var store = new SocialPolicyStore(world);
        store.setWorld(store.world().withDailyLimit(12));
        Files.writeString(world.resolve("huhutalk-group-event-budget.json"),
                "{\"limit\":50,\"entries\":{}}");

        var reopened = new SocialPolicyStore(world);
        assertEquals(12, reopened.world().dailyLimit());
        assertEquals(50, reopened.groupEvents().balance(0).limit());

        reopened.setWorld(reopened.world().withDailyLimit(0));
        reopened.groupEvents().setLimit(0);
        var disabled = new SocialPolicyStore(world);
        assertEquals(0, disabled.world().dailyLimit());
        assertEquals(0, disabled.groupEvents().balance(0).limit());
    }

    @Test public void legacyMissingLimitIsZeroAndCorruptionSurvivesRejectedWrites() throws Exception {
        var world = temporary.newFolder().toPath();
        var file = world.resolve("huhutalk-group-event-budget.json");
        Files.writeString(file, "{\"entries\":{}}");
        assertEquals(0, new GroupEventBudget(world).balance(0).limit());
        for (String invalid : new String[]{"{", "{\"limit\":50}", "{\"limit\":-1,\"entries\":{}}",
                "{\"entries\":{\"" + UUID.randomUUID() + "\":null}}"}) {
            Files.writeString(file, invalid);
            var budget = new GroupEventBudget(world);
            assertThrows(IOException.class, () -> budget.balance(0));
            assertThrows(IOException.class, () -> budget.setLimit(50));
            assertEquals(invalid, Files.readString(file));
        }
    }
}
