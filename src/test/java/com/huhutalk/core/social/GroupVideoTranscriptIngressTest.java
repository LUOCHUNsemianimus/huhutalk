package com.huhutalk.core.social;

import com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2;
import org.junit.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupVideoTranscriptIngressTest {
    @Test
    public void oldReceiptCannotFollowPlayerIntoNewJoin() {
        Object connection = new Object();
        UUID call = UUID.randomUUID();
        var original = new GroupVideoService.TranscriptIngress(connection, call);
        var receipt = new JoinedTranscriptV2(call, original.join(), 3, 1, "hello", 0);
        assertTrue(original.accept(connection, 3, receipt, 100));
        assertFalse(original.accept(connection, 3, receipt, 300_000_000));
        assertFalse(new GroupVideoService.TranscriptIngress(connection, call)
                .accept(connection, 3, receipt, 300_000_000));
        var fresh = new JoinedTranscriptV2(call, original.join(), 3, 2, "again", 0);
        assertFalse(original.accept(new Object(), 3, fresh, 300_000_000));
        assertFalse(original.accept(connection, 4, fresh, 300_000_000));
    }

    @Test
    public void directorAndQuotesShareJoinVisibilityAndDropUnavailableSpeakers() {
        UUID speaker = UUID.randomUUID();
        UUID listener = UUID.randomUUID();
        UUID speakerJoin = UUID.randomUUID();
        UUID listenerJoin = UUID.randomUUID();
        var window = new GroupVideoService.TranscriptWindow();
        long hidden = window.append(new GroupVideoService.VisibleTranscript(speaker, "earlier", 0, true,
                Set.of(speakerJoin)));
        long privateLine = window.append(new GroupVideoService.VisibleTranscript(speaker, "private", 0, false,
                Set.of(speakerJoin, listenerJoin)));
        long visible = window.append(new GroupVideoService.VisibleTranscript(listener, "heard", hidden, true,
                Set.of(speakerJoin, listenerJoin)));
        assertFalse(window.allowsQuote(hidden, listenerJoin));
        assertFalse(window.allowsQuote(privateLine, listenerJoin));
        assertTrue(window.allowsQuote(visible, listenerJoin));
        var lines = window.directorLines(Map.of(speaker, speakerJoin, listener, listenerJoin));
        assertEquals(Set.of(visible), lines.keySet());
        assertEquals(0, lines.get(visible).quote());
        assertTrue(window.directorLines(Map.of(speaker, speakerJoin, listener, UUID.randomUUID())).isEmpty());
        assertFalse(window.directorLines(Map.of(speaker, speakerJoin)).containsKey(visible));
    }
}
