package com.huhutalk.phone.pages;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupDiagnosticPayloads;
import com.huhutalk.network.GroupPlanPayloads.*;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PlanStatusTest {
    private Snapshot plan(Funding funding, TextState state, int used) {
        return new Snapshot(UUID.randomUUID(), Plan.SAVE, false, false, false, funding, state, false, 20, used);
    }

    private GroupDiagnosticPayloads.Snapshot facts(boolean opening, boolean world, boolean events) {
        return new GroupDiagnosticPayloads.Snapshot(1, Funding.SOLE, TextState.READY, false,
                1, opening, 1, world, events, 0);
    }

    @Test public void missingOrConflictingFactsCannotReportReady() {
        var d = facts(true,true,true);
        assertEquals(PlanStatus.UNKNOWN, PlanStatus.resolve(plan(Funding.SOLE,TextState.READY,0),null));
        assertEquals(PlanStatus.UNKNOWN, PlanStatus.resolve(plan(Funding.SHARED,TextState.READY,0),d));
        assertEquals(PlanStatus.MODEL, PlanStatus.resolve(plan(Funding.SOLE,TextState.MISSING_CREDENTIAL,0),d));
        assertEquals(PlanStatus.SPONSOR, PlanStatus.resolve(plan(Funding.REQUIRED,TextState.SPONSOR_DISABLED,0),d));
        assertEquals(PlanStatus.PAUSED, PlanStatus.resolve(plan(Funding.PAUSED,TextState.SPONSOR_DISABLED,0),d));
        assertEquals(PlanStatus.REVOKED, PlanStatus.resolve(plan(Funding.SELF,TextState.SPONSOR_REVOKED,0),d));
        assertEquals(PlanStatus.LIMIT, PlanStatus.resolve(plan(Funding.SOLE,TextState.READY,20),d));
    }

    @Test public void automaticBudgetsOnlyAffectOpening() {
        var s = plan(Funding.SOLE,TextState.READY,0);
        assertEquals(PlanStatus.REPLY_ONLY, PlanStatus.resolve(s,facts(false,false,false)));
        assertEquals(PlanStatus.WORLD, PlanStatus.resolve(s,facts(true,false,true)));
        assertEquals(PlanStatus.EVENTS, PlanStatus.resolve(s,facts(true,true,false)));
        assertEquals(PlanStatus.READY, PlanStatus.resolve(s,facts(true,true,true)));
    }
}
