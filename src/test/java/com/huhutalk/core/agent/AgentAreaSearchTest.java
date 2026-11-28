package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class AgentAreaSearchTest {
    private static final BlockPos A = new BlockPos(0, 64, 0);
    private static final BlockPos B = new BlockPos(1, 64, 0);
    private static final BlockPos C = new BlockPos(2, 64, 0);
    private static final BlockPos D = new BlockPos(1, 64, 1);
    private static final BlockPos OUT = new BlockPos(-1, 64, 0);

    @Test public void orderAndSafety() {
        AgentAreaSearch search = new AgentAreaSearch(A, 20);
        Set<BlockPos> allowed = Set.of(B, A.offset(-1, 0, 0), A.offset(1, 1, 0));
        assertEquals(A.offset(-1, 0, 0), search.next(A, List.of(A), null, allowed::contains, p -> true).target());
        assertEquals(A.offset(-1, 0, 0), search.next(A, List.of(A), null, allowed::contains, p -> !p.equals(B)).target());
        assertEquals(A.offset(1, 1, 0), search.next(A, List.of(A), null, allowed::contains, p -> p.getY() == 65).target());
    }

    @Test public void branchesAndRetreatIgnoreFailedEdgesButRevalidateSafety() {
        AgentAreaSearch search = new AgentAreaSearch(A, 20);
        Set<BlockPos> area = Set.of(A, B, C, D);
        assertTrue(search.observe(A, B, B, true));
        assertTrue(search.observe(B, C, C, true));
        search.failed(C, B);
        assertEquals(new AgentAreaSearch.Choice(AgentAreaSearch.Kind.RETREAT, B),
                search.next(C, List.of(A, B, C), null, area::contains, p -> true));
        assertEquals(AgentAreaSearch.Kind.EXHAUSTED, search.next(C, List.of(A, B, C), null, area::contains, p -> false).kind());
        assertTrue(search.observe(C, B, B, true));
        assertEquals(D, search.next(B, List.of(A, B), null, area::contains, p -> true).target());
        assertTrue(search.observe(B, D, D, true));
        assertEquals(B, search.next(D, List.of(A, B, D), null, area::contains, p -> true).target());
        assertEquals(AgentAreaSearch.Kind.EXHAUSTED, search.next(A, List.of(A), null, area::contains, p -> true).kind());
        assertEquals(OUT, search.next(A, List.of(A), OUT, area::contains, p -> true).target());
    }

    @Test public void exactLandingAndDirectedFailuresRemainSeparate() {
        AgentAreaSearch search = new AgentAreaSearch(A, 10);
        Set<BlockPos> area = Set.of(A, B);
        search.failed(A, B);
        assertFalse(search.observe(A, B, A, true));
        assertFalse(search.observe(A, B, B, false));
        assertEquals(AgentAreaSearch.Kind.EXHAUSTED, search.next(A, List.of(A), null, area::contains, p -> true).kind());
        assertTrue(search.observe(A, B, B, true));
        assertEquals(AgentAreaSearch.Kind.EXHAUSTED, search.next(A, List.of(A), null, area::contains, p -> true).kind());
        assertEquals(A, search.next(B, List.of(A, B), null, area::contains, p -> true).target());
    }

    @Test public void memoryLimitStopsExplorationButPermitsReturn() {
        AgentAreaSearch search = new AgentAreaSearch(A, 2);
        assertTrue(search.observe(A, B, B, true));
        assertFalse(search.observe(B, C, C, true));
        assertEquals(new AgentAreaSearch.Choice(AgentAreaSearch.Kind.RETREAT, A),
                search.next(B, List.of(A, B), null, p -> true, p -> true));
    }
}
