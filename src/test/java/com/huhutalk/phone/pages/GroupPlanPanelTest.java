package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupPlanPanelTest {
    @Test
    public void acceptsOnlyCurrentGroupRequestBeforeDeadline() {
        UUID group = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        long deadline = 100;

        assertTrue(GroupPlanPanel.matchesRequest(group, request, deadline, group, request, 99));
        assertFalse(GroupPlanPanel.matchesRequest(group, request, deadline, group, request, 100));
        assertFalse(GroupPlanPanel.matchesRequest(group, request, deadline, UUID.randomUUID(), request, 99));
        assertFalse(GroupPlanPanel.matchesRequest(group, request, deadline, group, UUID.randomUUID(), 99));
        assertFalse(GroupPlanPanel.matchesRequest(group, null, deadline, group, request, 99));
    }
}
