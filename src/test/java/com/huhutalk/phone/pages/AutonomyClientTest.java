package com.huhutalk.phone.pages;

import org.junit.Test;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.UUID;
import static org.junit.Assert.*;
import static com.huhutalk.core.social.AutonomyService.Notice;

public class AutonomyClientTest {
    @Test public void temporarySuppressionDoesNotEraseDismissalsAndRecoveryIsScoped() {
        var group = UUID.randomUUID(); var other = UUID.randomUUID(); var day = LocalDate.of(2026, 12, 24);
        var world = new AutonomyClient.Reminder(group, day, Notice.WORLD_RESERVE);
        var payment = new AutonomyClient.Reminder(group, day, Notice.PAYMENT_MINE);
        var elsewhere = new AutonomyClient.Reminder(other, day, Notice.WORLD_RESERVE);
        var records = new HashSet<AutonomyClient.Reminder>();
        records.add(world); records.add(payment); records.add(elsewhere);
        AutonomyClient.recover(records, group, false, false);
        assertEquals(3, records.size());
        AutonomyClient.recover(records, group, true, false);
        assertFalse(records.contains(world)); assertTrue(records.contains(payment)); assertTrue(records.contains(elsewhere));
        AutonomyClient.recover(records, group, false, true);
        assertFalse(records.contains(payment)); assertTrue(records.contains(elsewhere));
    }
}
