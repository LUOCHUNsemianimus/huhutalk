package com.huhutalk.client.assist;

import com.huhutalk.common.assist.HelpCatalog;
import com.huhutalk.phone.pages.ManualTextSource;
import com.huhutalk.phone.pages.ManualTextSource.Text;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class AskAiManualSourcesTest {
    @Test
    public void matchesLocalOverridesWhileBuildingOnlyShippedContext() {
        Text shipped = ManualTextSource.readShipped("fr_fr").stream()
                .filter(entry -> entry.entryKey().endsWith("items.pro_phone.title")).findFirst().orElseThrow();
        var ui = new Text(shipped.sectionKey(), shipped.entryKey(), "override section",
                "override title", "uniquematch private local binding");
        var unrelated = new Text(shipped.sectionKey(), "unknown entry", "override section",
                "override title", "uniquematch private extension");
        var sources = AskAiManualSources.sourcesFor("uniquematch", "fr_fr", List.of(ui, unrelated));
        assertEquals(1, sources.size());
        assertEquals(shipped.sectionTitle() + " / " + shipped.title(), sources.get(0).title());
        var request = AskAiClient.requestBody("uniquematch", null, sources, "1.2.2", "fr_fr", true, "");
        assertTrue(request.toString().contains(shipped.title()));
        assertFalse(request.toString().contains("override"));
        assertFalse(request.toString().contains("private"));
        assertEquals(ManualTextSource.readShipped("en_us"), ManualTextSource.readShipped("fr_fr"));
    }

    @Test
    public void resolvesEveryCatalogKeyAndBoundsBroadFallback() {
        for (String language : List.of("en_us", "zh_cn")) {
            for (var topic : HelpCatalog.referenceTopics()) {
                assertNotNull(topic.titleKey(), ManualTextSource.shippedText(language, topic.titleKey()));
                assertNotNull(topic.bodyKey(), ManualTextSource.shippedText(language, topic.bodyKey()));
            }
            var sources = AskAiManualSources.sourcesFor("weather forecast", language, List.of());
            assertFalse(sources.isEmpty());
            assertTrue(sources.size() <= AskAiManualSources.MAX_FALLBACK_TOPICS);
            assertTrue(sources.stream().mapToInt(source -> source.title().length() + source.body().length()).sum()
                    <= AskAiManualSources.MAX_FALLBACK_CHARS + 1200 + 480);
        }
    }
}
