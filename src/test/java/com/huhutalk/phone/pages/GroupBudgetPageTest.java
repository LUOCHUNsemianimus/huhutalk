package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.WorldBudgetPreset;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.network.GroupBudgetPayloads.*;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

import static com.huhutalk.network.GroupBudgetPayloads.WORLD_ID;
import static org.junit.Assert.*;

public class GroupBudgetPageTest {
    @Test public void recommendationPreviewAndRequestUseTheSameOptionInBothPages() {
        int[] events = {1, 3, 8};
        int[] calls = {24, 64, 128};
        for (UUID group : List.of(WORLD_ID, UUID.randomUUID())) {
            for (int i = 0; i < events.length; i++) {
                var option = WorldQuotaRecommendation.values()[i];
                assertEquals(events[i], GroupBudgetPage.recommendedLimit(option, Field.EVENTS, 19));
                assertEquals(calls[i], GroupBudgetPage.recommendedLimit(option, Field.CALLS, 200));
                var preset = WorldBudgetPreset.valueOf(option.name());
                var request = new Request(UUID.randomUUID(), group, UUID.randomUUID(), Field.EVENTS, 0);
                assertEquals(new RecommendedPair(new Pair(request.id(), group, request.token(), preset)),
                        GroupBudgetPage.payload(request, preset));
            }
        }
    }

    @Test public void manualChangesKeepTheirFieldAndValue() {
        var world = new Request(UUID.randomUUID(), WORLD_ID, UUID.randomUUID(), Field.CALLS, -1);
        assertEquals(new WorldRequest(world, null), GroupBudgetPage.payload(world, null));
        var group = new Request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Field.GROUP, 37);
        assertSame(group, GroupBudgetPage.payload(group, null));
    }
}
