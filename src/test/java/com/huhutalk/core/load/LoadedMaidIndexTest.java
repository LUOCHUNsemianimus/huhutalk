package com.huhutalk.core.load;

import net.minecraft.world.level.ChunkPos;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LoadedMaidIndexTest {
    @Test
    public void handoffRequiresHiddenMovementToCurrentChunkOutsideTicketChunk() {
        var ticket = new ChunkPos(1, 2);
        var destination = new ChunkPos(2, 2);
        var handoff = new LoadedMaidIndex.Change(null, destination, destination);
        assertTrue(handoff.confirmsHandoff(ticket, destination));
        assertFalse(handoff.confirmsHandoff(ticket, new ChunkPos(3, 2)));
        assertFalse(handoff.confirmsHandoff(destination, destination));
        assertFalse(new LoadedMaidIndex.Change(null, destination, null).confirmsHandoff(ticket, destination));
        assertFalse(new LoadedMaidIndex.Change(null, null, destination).confirmsHandoff(ticket, destination));
    }

    @Test
    public void repeatedTrackingKeepsOrderAndHiddenReentryAppends() {
        var order = new LoadedMaidIndex.VisibleOrder<Object, String>();
        var level = new Object();
        order.update(level, "first", true);
        order.update(level, "second", true);
        order.update(level, "first", true);
        assertEquals(List.of("first", "second"), copy(order.in(level)));

        order.update(level, "first", false);
        assertEquals(List.of("second"), copy(order.in(level)));
        order.update(level, "first", true);
        assertEquals(List.of("second", "first"), copy(order.in(level)));
    }

    @Test
    public void removingOldEntryLeavesReplacementAndOtherLevelUntouched() {
        var order = new LoadedMaidIndex.VisibleOrder<Object, Object>();
        var level = new Object();
        var otherLevel = new Object();
        var old = new Object();
        var replacement = new Object();
        order.update(level, old, true);
        order.update(level, replacement, true);
        order.update(otherLevel, old, true);
        order.update(level, old, false);

        assertEquals(List.of(replacement), copy(order.in(level)));
        assertEquals(List.of(old), copy(order.in(otherLevel)));
    }

    private static <E> List<E> copy(Iterable<E> entries) {
        var result = new ArrayList<E>();
        entries.forEach(result::add);
        return result;
    }
}
