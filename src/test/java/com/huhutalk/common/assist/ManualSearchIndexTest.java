package com.huhutalk.common.assist;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class ManualSearchIndexTest {
    @Test
    public void preservesTailMatchesAndDeduplicatesWithinSharedBudget() {
        String body = "x".repeat(600) + " 票据";
        var first = new ManualSearchIndex.Document("s", "章节", "a", "标题", body);
        var second = new ManualSearchIndex.Document("s", "章节", "b", "标题", body);
        var third = new ManualSearchIndex.Document("s", "章节", "c", "标题", body);
        var hits = ManualSearchIndex.search("票据", List.of(first, first, second, third));
        assertEquals(List.of(first, second), hits.stream().map(ManualSearchIndex.Hit::document).toList());
        for (var hit : hits) {
            assertTrue(hit.snippet().contains("票据"));
            assertTrue(hit.snippet().length() <= ManualSearchIndex.MAX_SNIPPET_CHARS);
        }
    }

    @Test
    public void matchesWordsAtBoundaries() {
        var doc = new ManualSearchIndex.Document("s", "Battery", "a", "Emergency Close", "Use the power menu.");
        assertEquals(1, ManualSearchIndex.search("Where is the battery?", List.of(doc)).size());
        assertTrue(ManualSearchIndex.search("overpower", List.of(doc)).isEmpty());
    }
}
