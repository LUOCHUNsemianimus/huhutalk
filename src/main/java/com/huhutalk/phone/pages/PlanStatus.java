package com.huhutalk.phone.pages;

import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Funding;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.TextState;
import com.huhutalk.network.GroupDiagnosticPayloads;
import com.huhutalk.network.GroupPlanPayloads.Snapshot;

/** Only server observations of the applied plan. Never consult a draft or authorize an action here. */
enum PlanStatus {
    UNKNOWN, DISABLED, PAUSED, OFFLINE, REVOKED, SPONSOR, MODEL, LIMIT, WORLD, EVENTS,
    NO_REPLY, NO_START, COOLDOWN, REPLY_ONLY, READY;

    static PlanStatus resolve(Snapshot s, GroupDiagnosticPayloads.Snapshot d) {
        if (s.disabled()) return DISABLED;
        if (s.paused() || s.funding() == Funding.PAUSED) return PAUSED;
        if (s.funding() == Funding.UNAVAILABLE) return OFFLINE;
        if (s.source() == TextState.SPONSOR_REVOKED) return REVOKED;
        if (s.funding() == Funding.REQUIRED || s.source() == TextState.SPONSOR_DISABLED) return SPONSOR;
        if (s.source() == TextState.MISSING_CREDENTIAL) return MODEL;
        if (s.source() == TextState.DAILY_LIMIT || s.cap() >= 0 && s.used() >= s.cap()) return LIMIT;
        if (d == null || d.funding() != s.funding() || d.source() != s.source()) return UNKNOWN;
        if (d.disabled()) return DISABLED;
        if (d.replies() == 0) return NO_REPLY;
        if (!d.opening()) return REPLY_ONLY;
        if (!d.worldBudget()) return WORLD;
        if (!d.events()) return EVENTS;
        if (d.starters() == 0) return NO_START;
        return d.seconds() > 0 ? COOLDOWN : READY;
    }
}
