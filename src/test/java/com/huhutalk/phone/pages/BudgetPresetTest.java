package com.huhutalk.phone.pages;

import com.huhutalk.network.GroupBudgetPayloads.Field;
import org.junit.Test;
import static org.junit.Assert.*;

public class BudgetPresetTest {
    @Test public void openingRecommendationsMatchTheFourPlans() {
        assertEquals(0, BudgetPreset.SAVE.idleSeconds(75));
        assertEquals(120, BudgetPreset.DAILY.idleSeconds(75));
        assertEquals(30, BudgetPreset.ACTIVE.idleSeconds(75));
        assertEquals(75, BudgetPreset.CUSTOM.idleSeconds(75));
    }

    @Test public void plansAreSingleFieldAndCannotResume() {
        int[][] expected = {{1,24,20},{3,64,50},{8,128,100},{79,79,79}};
        for (var p : BudgetPreset.values()) {
            assertArrayEquals(expected[p.ordinal()], new int[]{p.limit(Field.EVENTS,79),
                    p.limit(Field.CALLS,79),p.limit(Field.GROUP,79)});
            assertThrows(IllegalArgumentException.class, () -> p.limit(Field.PAUSE, 1));
            assertThrows(IllegalArgumentException.class, () -> p.limit(Field.READ, 0));
        }
        assertEquals(-1, BudgetPreset.CUSTOM.limit(Field.GROUP,-1));
        assertEquals(0, BudgetPreset.CUSTOM.limit(Field.CALLS,0));
    }

    @Test public void worldMatchingUsesTheConnectedProtocol() {
        assertEquals(BudgetPreset.SAVE, WorldQuotaBar.match(1, 24, true));
        assertEquals(BudgetPreset.CUSTOM, WorldQuotaBar.match(4, 32, true));
        assertEquals(BudgetPreset.SAVE, WorldQuotaBar.match(4, 32, false));
        assertEquals(BudgetPreset.CUSTOM, WorldQuotaBar.match(1, 24, false));
        assertEquals(BudgetPreset.CUSTOM, WorldQuotaBar.match(3, 128, true));
    }

    @Test public void estimatesNeverWrapOrGoNegative() {
        assertEquals(0, BudgetPreset.remaining(0, 0));
        assertEquals(0, BudgetPreset.remaining(20, 20));
        assertEquals(0, BudgetPreset.remaining(50, Long.MAX_VALUE));
        assertEquals(41, BudgetPreset.remaining(50, 9));
        assertEquals(-1, BudgetPreset.remaining(-1, 9));
        assertThrows(IllegalArgumentException.class, () -> BudgetPreset.remaining(-2, 0));
        assertThrows(IllegalArgumentException.class, () -> BudgetPreset.remaining(10, -1));
    }
}
