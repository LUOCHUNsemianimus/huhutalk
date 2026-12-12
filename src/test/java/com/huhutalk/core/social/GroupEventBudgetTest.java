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
        assertEquals(50, events.balance(0).limit());
        events.setLimit(7);
        assertEquals(7, new SocialPolicyStore(world).groupEvents().balance(0).limit());
        policy.setWorld(SocialPolicyStore.WorldPolicy.DEFAULT.withDailyLimit(4));
        assertEquals(7, events.balance(0).limit());
        events.setLimit(0);
        var reopened = new SocialPolicyStore(world);
        assertEquals(0, reopened.groupEvents().balance(0).remaining());
        assertEquals(4, reopened.world().dailyLimit());
        assertEquals(50, new SocialPolicyStore(temporary.newFolder().toPath()).groupEvents().balance(0).limit());
        assertThrows(IllegalArgumentException.class, () -> events.setLimit(-1));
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
