package com.huhutalk.phone.pages;

import com.huhutalk.client.assist.AskAiClient.Turn;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AskAiSessionTest {
    @Test
    public void clearingContextKeepsTheVisibleTranscript() {
        var turn = new Turn("question", "answer");
        var session = new AskAiSession(List.of(turn), true);
        session.reset(false);
        assertTrue(session.context().isEmpty());
        assertEquals(List.of(turn), session.display());
    }

    @Test
    public void newConversationDoesNotRestorePriorTurnsFromStorage() {
        var original = new Turn("old question", "old answer");
        var next = new Turn("next question", "next answer");
        var session = new AskAiSession(List.of(original), true);
        session.reset(true);
        session.completed(next, List.of(original, next), true);
        assertEquals(List.of(next), session.display());
        assertEquals(List.of(next), session.context());
    }

    @Test
    public void keepsOnlyFourReusableTurns() {
        var session = new AskAiSession(List.of(), false);
        for (int i = 0; i < 6; i++) session.completed(new Turn("question " + i, "answer"), null, true);
        assertEquals(4, session.context().size());
        assertEquals(6, session.display().size());
        session.completed(new Turn("live settings question", "live settings answer"), null, false);
        assertEquals("question 5", session.context().get(3).question());
    }
}
