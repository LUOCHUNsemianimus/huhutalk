package com.huhutalk.core.agent;

import net.minecraft.world.level.ChunkPos;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AgentMaterialQueryTest {
    @Test
    public void productionSectionsStartNearTheMaidsHeight() {
        assertEquals(List.of(4, 3, 5, 2, 6, 1, 0), AgentMaterialQuery.sectionsNear(7, 4));
    }

    @Test
    public void pagesAreUniqueAndExpandFromTheActualOrigin() {
        ChunkPos origin = new ChunkPos(-47, 31);
        int radius = AgentMaterialQuery.MAX_CHUNK_RADIUS;
        var pages = AgentMaterialQuery.pages(origin, radius);
        assertEquals(origin, pages.getFirst());
        assertEquals((2 * radius + 1) * (2 * radius + 1), pages.size());
        assertEquals(pages.size(), new HashSet<>(pages).size());
        int previous = 0;
        for (ChunkPos page : pages) {
            int dx = page.x - origin.x;
            int dz = page.z - origin.z;
            assertTrue(Math.abs(dx) <= radius && Math.abs(dz) <= radius);
            int distance = dx * dx + dz * dz;
            assertTrue(distance >= previous);
            previous = distance;
        }
    }
}
