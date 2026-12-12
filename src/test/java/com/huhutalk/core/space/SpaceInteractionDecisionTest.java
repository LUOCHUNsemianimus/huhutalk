package com.huhutalk.core.space;

import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SpaceInteractionDecisionTest {
    @Test public void replyMustReferenceAVisibleCommentAndContinuationMustBeAllowed() {
        UUID reference = UUID.randomUUID();
        String response = """
                {"action":"reply","text":" Reply ","replyTo":"%s","nextMaid":"second"}
                """.formatted(reference);
        assertTrue(SpaceInteractionDecision.decode(response, Set.of(), Set.of("second")).isEmpty());
        assertEquals(new SpaceInteractionDecision("Reply", reference, "second"),
                SpaceInteractionDecision.decode(response, Set.of(reference), Set.of("second")).orElseThrow());
        assertNull(SpaceInteractionDecision.decode(response, Set.of(reference), Set.of()).orElseThrow().nextMaid());
    }

    @Test public void continuationKeepsTheOriginalOpportunityDeadline() {
        var first = new SpaceService.SmartOpportunity(1000L, false);
        var next = first.continueWithinWindow().continueWithinWindow();
        assertTrue(next.continuation());
        assertEquals(first.openedAt(), next.openedAt());
        assertTrue(next.open(120999L));
        org.junit.Assert.assertFalse(next.open(121000L));
    }

    @Test public void silentAndMalformedResponsesCannotPublish() {
        assertNull(SpaceInteractionDecision.decode("SKIP", Set.of(), Set.of()).orElseThrow().text());
        assertTrue(SpaceInteractionDecision.decode("plain text", Set.of(), Set.of()).isEmpty());
        assertTrue(SpaceInteractionDecision.decode(
                "{\"action\":\"comment\",\"text\":12}", Set.of(), Set.of()).isEmpty());
    }
}
