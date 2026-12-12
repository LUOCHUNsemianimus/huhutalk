package com.huhutalk.client.voice;

import com.huhutalk.network.GroupVideoPayloads.VisibleLine;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupVideoClientRecognitionTest {
    @Test
    public void delayedResultsAreDiscardedAfterInvalidation() {
        var gate = new GroupVideoClient.RecognitionEpoch();
        var events = new ArrayList<String>();
        var input = new CallSpeechInput.Listener() {
            @Override public void onTranscript(String text, int turn, long epoch) { events.add(text); }
            @Override public void onFailure(String reason, int turn, long epoch) { events.add(reason); }
        };
        var oldCapture = gate.guard(input);
        oldCapture.onTranscript("first", 0, 0);
        gate.invalidate();
        var newCapture = gate.guard(input);
        oldCapture.onTranscript("late", 0, 0);
        oldCapture.onFailure("late error", 0, 0);
        newCapture.onTranscript("current", 0, 0);
        assertEquals(List.of("first", "current"), events);
    }

    @Test
    public void historyRejectsOldMembershipAndConsumesOnlyCurrentQuotes() {
        var history = new GroupVideoClient.TranscriptHistory();
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var nextJoin = UUID.randomUUID();
        var nextCall = UUID.randomUUID();
        var line = new VisibleLine(call, join, 1, "current");
        assertFalse(history.receive(nextCall, join, line));
        assertFalse(history.receive(call, nextJoin, line));
        assertTrue(history.receive(call, join, line));
        assertFalse(history.receive(call, join, line));
        assertTrue(history.toggle(line));
        assertEquals(0, history.takeQuote(nextCall, join));
        assertEquals(0, history.takeQuote(call, nextJoin));
        assertEquals(1, history.takeQuote(call, join));
        assertEquals(0, history.takeQuote(call, join));

        assertTrue(history.toggle(line));
        history.clear();
        assertTrue(history.lines().isEmpty());
        assertFalse(history.toggle(line));
        assertEquals(0, history.takeQuote(call, join));
        assertTrue(history.receive(call, nextJoin, new VisibleLine(call, nextJoin, 1, "rejoined")));
    }

    @Test
    public void evictingTheOldestLineAlsoClearsItsQuote() {
        var history = new GroupVideoClient.TranscriptHistory();
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var oldest = new VisibleLine(call, join, 1, "oldest");
        assertTrue(history.receive(call, join, oldest));
        assertTrue(history.toggle(oldest));
        for (long sequence = 2; sequence <= 65; sequence++) {
            assertTrue(history.receive(call, join, new VisibleLine(call, join, sequence, "line")));
        }
        assertEquals(64, history.lines().size());
        assertEquals(65, history.lines().get(0).sequence());
        assertFalse(history.toggle(oldest));
        assertEquals(0, history.takeQuote(call, join));
    }
}
