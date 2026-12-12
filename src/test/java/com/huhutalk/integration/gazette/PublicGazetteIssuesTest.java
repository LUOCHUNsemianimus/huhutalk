package com.huhutalk.integration.gazette;

import net.minecraft.server.MinecraftServer;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class PublicGazetteIssuesTest {
    @Test public void readsOnlyThePublishedLookupResponse() throws Exception {
        assertEquals(List.of(new PublicGazetteIssues.Issue("Published edition", "A fact. (fact #1)")),
                PublicGazetteIssues.readBound(lookup(PublishedGazette.class), null));
        assertEquals(List.of(), PublicGazetteIssues.readBound(lookup(NoVisibleEditions.class), null));
        assertThrows(IOException.class, () -> PublicGazetteIssues.readBound(lookup(InvalidEdition.class), null));
    }

    private static Method lookup(Class<?> fixture) throws NoSuchMethodException {
        return fixture.getMethod("lookupPublishedV1", MinecraftServer.class, String.class, boolean.class);
    }

    public static class PublishedGazette {
        public static String lookupPublishedV1(MinecraftServer server, String keyword, boolean breakingOnly) {
            assertEquals("", keyword);
            assertFalse(breakingOnly);
            return """
                    {"schema":"villagegazette.published.lookup/v1","status":"ok",
                     "issues":[{"title":"Published edition","excerpt":"A fact. (fact #1)"}],
                     "drafts":[{"title":"Unpublished edition","excerpt":"Private text"}]}
                    """;
        }
    }

    public static class NoVisibleEditions {
        public static String lookupPublishedV1(MinecraftServer server, String keyword, boolean breakingOnly) {
            return """
                    {"schema":"villagegazette.published.lookup/v1","status":"no_matching_issues","issues":[]}
                    """;
        }
    }

    public static class InvalidEdition {
        public static String lookupPublishedV1(MinecraftServer server, String keyword, boolean breakingOnly) {
            return """
                    {"schema":"villagegazette.published.lookup/v1","status":"ok",
                     "issues":[{"title":"Incomplete edition"}]}
                    """;
        }
    }
}
