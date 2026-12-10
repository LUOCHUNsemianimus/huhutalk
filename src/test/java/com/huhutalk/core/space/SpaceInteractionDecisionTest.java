package com.huhutalk.core.space;

import org.junit.Test;
import java.util.Set;
import java.util.UUID;
import static org.junit.Assert.*;

public class SpaceInteractionDecisionTest {
    @Test
    public void acceptsOwnReplyAndAVisibleNextMaid() {
        var comment = UUID.randomUUID();
        var request = """
                {"action":"reply","text":"我也想试试","replyTo":"%s","nextMaid":"m2"}
                """.formatted(comment);
        var decision = SpaceInteractionDecision.decode(request, null, Set.of(comment), Set.of("m2"));
        assertEquals(comment, decision.replyTo());
        assertEquals("m2", decision.nextMaid());
        assertEquals("我也想试试", decision.text());
        assertNull(SpaceInteractionDecision.decode(request, null, Set.of(), Set.of("m2")));
        assertNull(SpaceInteractionDecision.decode(request, null, Set.of(comment), Set.of()).nextMaid());
    }

    @Test
    public void silenceCannotAccidentallyContinueAndMalformedPlansAreNotComments() {
        var end = SpaceInteractionDecision.decode("{\"action\":\"end\",\"nextMaid\":\"m2\"}", null, Set.of(), Set.of("m2"));
        assertNull(end.text());
        assertNull(end.nextMaid());
        assertNull(SpaceInteractionDecision.decode("{\"action\":\"reply\"}", null, Set.of(), Set.of()));
    }
}
