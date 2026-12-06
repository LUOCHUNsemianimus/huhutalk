package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.List;

import static com.huhutalk.core.chat.MaidNarrativeBus.Kind.RESCUE;
import static com.huhutalk.core.chat.MaidNarrativeBus.Kind.SUPPLY_MODE_SWITCH;
import static com.huhutalk.core.chat.MaidNarrativeBus.Source.AUTONOMOUS;
import static com.huhutalk.core.chat.MaidNarrativeBus.Source.EXPLICIT;
import static org.junit.Assert.assertEquals;

public class MaidNarrativeBusTest {
    @Test
    public void mixedDueEventsKeepTheirDispatchSourceAndClosing() {
        var manual = new MaidNarrativeBus.Event(SUPPLY_MODE_SWITCH, "manual", "manual closing", 0, EXPLICIT);
        var legacy = new MaidNarrativeBus.Event(SUPPLY_MODE_SWITCH, "legacy", "legacy closing", 0, AUTONOMOUS);
        var rescue = new MaidNarrativeBus.Event(RESCUE, "rescue", "rescue closing", 0, AUTONOMOUS);

        var dispatches = MaidNarrativeBus.planDispatches(List.of(manual, legacy, rescue));
        assertEquals(List.of(
                new MaidNarrativeBus.Dispatch(EXPLICIT, "manual", "manual closing", List.of(SUPPLY_MODE_SWITCH)),
                new MaidNarrativeBus.Dispatch(AUTONOMOUS,
                        "legacy\n\nrescue\n" + MaidNarrativeStyle.TONE_GUIDE + "\n" + MaidNarrativeStyle.BREVITY_LINE,
                        "rescue closing", List.of(SUPPLY_MODE_SWITCH, RESCUE))), dispatches);

        assertEquals(List.of(dispatches.getLast(), dispatches.getFirst()),
                MaidNarrativeBus.planDispatches(List.of(legacy, manual, rescue)));
    }
}
