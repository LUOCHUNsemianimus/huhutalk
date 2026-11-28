package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class AgentSearchProgressTest {
    @Test public void confirmedProgressPrefersFrontierAndKeepsSafeFallback() {
        BlockPos start = new BlockPos(0, 64, 0);
        AgentSearchProgress progress = new AgentSearchProgress(start, 8);
        for (int x = 8; x <= 80; x += 8) {
            BlockPos actual = new BlockPos(x, 64, 0);
            progress.observe(actual);
            BlockPos forward = actual.offset(8, 0, 0);
            BlockPos back = actual.offset(-8, 0, 0);
            assertEquals(forward, progress.rank(List.of(back, forward), p -> true).getFirst());
            assertEquals(List.of(back), progress.rank(List.of(back, forward), p -> !p.equals(forward)));
        }
    }
}
