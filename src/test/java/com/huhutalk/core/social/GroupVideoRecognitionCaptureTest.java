package com.huhutalk.core.social;

import com.huhutalk.network.GroupVideoPayloads.JoinedTranscriptV2;
import com.huhutalk.network.GroupVideoPayloads.Transcript;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupVideoRecognitionCaptureTest {
    @Test
    public void localRecognitionRequiresCurrentConnectionCallJoinAndGeneration() {
        var connection = new Object();
        var call = UUID.randomUUID();
        var ingress = new GroupVideoService.TranscriptIngress(connection, call);
        var first = new JoinedTranscriptV2(call, ingress.join(), 4, 1, "hello", 0);

        assertFalse(ingress.accept(new Object(), 4, first, 0));
        assertFalse(ingress.accept(connection, 5, first, 0));
        assertFalse(ingress.accept(connection, 4,
                new JoinedTranscriptV2(UUID.randomUUID(), ingress.join(), 4, 1, "hello", 0), 0));
        assertTrue(ingress.accept(connection, 4, first, 0));

        var replacement = new GroupVideoService.TranscriptIngress(connection, call);
        assertFalse(replacement.accept(connection, 4, first, 0));
        assertTrue(replacement.accept(connection, 4,
                new JoinedTranscriptV2(call, replacement.join(), 4, 1, "hello again", 0), 0));
    }

    @Test
    public void rejectsInvalidFieldsAndConsumesRateLimitedSequences() {
        var connection = new Object();
        var call = UUID.randomUUID();
        var ingress = new GroupVideoService.TranscriptIngress(connection, call);
        var join = ingress.join();

        assertFalse(ingress.accept(connection, 0, new JoinedTranscriptV2(call, join, 0, 0, "first", 0), 0));
        assertFalse(ingress.accept(connection, 0, new JoinedTranscriptV2(call, join, 0, 1, " ", 0), 0));
        assertFalse(ingress.accept(connection, 0,
                new JoinedTranscriptV2(call, join, 0, 1, "a".repeat(Transcript.MAX_TEXT + 1), 0), 0));
        assertFalse(ingress.accept(connection, 0, new JoinedTranscriptV2(call, join, 0, 1, "first", -1), 0));
        assertTrue(ingress.accept(connection, 0, new JoinedTranscriptV2(call, join, 0, 1, "first", 0), 0));

        var early = new JoinedTranscriptV2(call, join, 0, 3, "too soon", 0);
        assertFalse(ingress.accept(connection, 0, early, 249_999_999L));
        assertFalse(ingress.accept(connection, 0, early, 250_000_000L));
        assertFalse(ingress.accept(connection, 0,
                new JoinedTranscriptV2(call, join, 0, 2, "out of order", 0), 250_000_000L));
        assertTrue(ingress.accept(connection, 0,
                new JoinedTranscriptV2(call, join, 0, 4, "next", 0), 250_000_000L));
    }

    @Test
    public void quoteRequiresRetainedPublicLineActuallyVisibleToThisJoin() {
        var window = new GroupVideoService.TranscriptWindow();
        var player = UUID.randomUUID();
        var join = UUID.randomUUID();
        var line = new GroupVideoService.VisibleTranscript(player, "hello", 0, true, Set.of(join));
        long visible = window.append(line);
        long hidden = window.append(new GroupVideoService.VisibleTranscript(player, "private", 0, false, Set.of(join)));
        assertTrue(window.allowsQuote(0, join));
        assertTrue(window.allowsQuote(visible, join));
        assertFalse(window.allowsQuote(visible, UUID.randomUUID()));
        assertFalse(window.allowsQuote(hidden, join));
        assertFalse(new GroupVideoService.TranscriptWindow().allowsQuote(visible, join));

        for (int i = 0; i < 62; i++) window.append(line);
        assertTrue(window.allowsQuote(visible, join));
        window.append(line);
        assertFalse(window.allowsQuote(visible, join));
    }
}
