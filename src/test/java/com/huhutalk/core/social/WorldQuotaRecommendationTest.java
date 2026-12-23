package com.huhutalk.core.social;

import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.common.chat.WorldBudgetPreset;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class WorldQuotaRecommendationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void recommendationsRecognizeOnlyKnownPositiveUnpausedPairs() {
        assertEquals(WorldQuotaRecommendation.SAVE, WorldQuotaRecommendation.match(1, 24));
        assertEquals(WorldQuotaRecommendation.DAILY, WorldQuotaRecommendation.match(3, 64));
        assertEquals(WorldQuotaRecommendation.ACTIVE, WorldQuotaRecommendation.match(8, 128));
        assertEquals(17, WorldQuotaRecommendation.CUSTOM.calls(17));
        assertEquals(19, WorldQuotaRecommendation.CUSTOM.events(19));
        assertTrue(WorldQuotaRecommendation.DAILY.higherThan(new Quote(3, 32, false, Access.ADMIN)));
        assertTrue(WorldQuotaRecommendation.ACTIVE.higherThan(new Quote(3, 64, false, Access.ADMIN)));
        for (var q : new Quote[]{new Quote(3, 64, true, Access.ADMIN), new Quote(0, 0, false, Access.ADMIN),
                new Quote(3, -1, false, Access.ADMIN), new Quote(2, 24, false, Access.ADMIN),
                new Quote(8, 128, false, Access.ADMIN)})
            assertFalse(WorldQuotaRecommendation.ACTIVE.higherThan(q));
        assertFalse(WorldQuotaRecommendation.CUSTOM.higherThan(new Quote(3, 32, false, Access.ADMIN)));
        assertEquals(32, WorldBudgetPreset.DAILY.calls(0));
        assertTrue(WorldQuotaRecommendation.ACTIVE.higherThan(new Quote(4, 32, false, Access.LOCAL)));
        assertFalse(WorldQuotaRecommendation.DAILY.higherThan(new Quote(4, 32, false, Access.LOCAL)));
        assertTrue(WorldQuotaRecommendation.ACTIVE.higherThan(new Quote(8, 80, false, Access.LOCAL)));
        assertFalse(WorldQuotaRecommendation.ACTIVE.higherThan(new Quote(8, 160, false, Access.LOCAL)));
    }

    @Test public void newAndExistingWorldsKeepTheirOwnDefaults() throws Exception {
        var fresh = temp.newFolder().toPath();
        assertEquals(64, new SocialPolicyStore(fresh).world().dailyLimit());
        var legacy = temp.newFolder().toPath();
        Files.createDirectories(legacy.resolve("huhutalk_space"));
        Files.writeString(legacy.resolve("huhutalk_space/old.json"), "{}");
        assertEquals(32, new SocialPolicyStore(legacy).world().dailyLimit());
        var store = new SocialPolicyStore(legacy);
        for (var policy : new SocialPolicyStore.WorldPolicy[]{store.world().withBudget(32, false, false),
                store.world().withBudget(17, false, true), store.world().withBudget(9, true, false)}) {
            store.setWorld(policy);
            assertEquals(policy, new SocialPolicyStore(legacy).world());
        }
    }
}
