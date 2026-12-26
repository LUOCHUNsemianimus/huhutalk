package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.PaceProfile;
import com.huhutalk.common.chat.WorldBudgetPreset.Access;
import com.huhutalk.common.chat.WorldBudgetPreset.Quote;
import com.huhutalk.common.chat.WorldQuotaRecommendation;
import com.huhutalk.network.GroupPlanPayloads.Plan;
import com.huhutalk.network.GroupPlanPayloads.Values;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupPlanPreviewTest {
    private static final Quote WORLD = new Quote(1, 24, false, Access.LOCAL);
    private static final Values DAILY = new Values(true, PaceProfile.DAILY.quiet, Plan.DAILY.units);

    @Test
    public void savedDailyWithCustomGroupLimitOnlyOffersIndependentConfirmation() {
        var active = new Values(true, DAILY.seconds(), DAILY.units() + 1);
        var draft = GroupPlanPage.previewChange(Plan.DAILY, DAILY, true, true, active,
                true, PaceProfile.DAILY, false, WORLD);
        assertFalse(draft.schedule());
        assertTrue(draft.limit());
        assertNull(draft.world());
        assertEquals(DAILY, draft.values());
    }

    @Test
    public void matchingOpeningWithoutSavedPaceStillChangesScheduling() {
        var draft = GroupPlanPage.previewChange(Plan.DAILY, DAILY, true, true, DAILY,
                true, null, false, WORLD);
        assertTrue(draft.schedule());
        assertFalse(draft.limit());
        assertEquals(WorldQuotaRecommendation.DAILY, draft.world());
    }

    @Test
    public void changingSavedPaceOffersWorldLinkEvenWhenOpeningMatches() {
        var draft = GroupPlanPage.previewChange(Plan.DAILY, DAILY, true, true, DAILY,
                true, PaceProfile.SAVE, false, WORLD);
        assertTrue(draft.schedule());
        assertEquals(WorldQuotaRecommendation.DAILY, draft.world());
    }

    @Test
    public void matchingSavedPaceAndValuesProduceNoDraft() {
        assertNull(GroupPlanPage.previewChange(Plan.DAILY, DAILY, true, true, DAILY,
                true, PaceProfile.DAILY, false, WORLD));
    }
}
