package com.huhutalk.client.voice;

import com.huhutalk.network.GroupVideoPayloads.FloorState;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class GroupVideoSpeechPlaybackTest {
    @Test
    public void simulatedReceiptOnlyMatchesTheOutstandingTranscript() {
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var current = new FloorState(call, join, 4, 0, false, 2, false, 0);
        var receipt = new com.huhutalk.network.GroupVideoPayloads.TranscriptReceipt(call, join, 3, true);
        assertTrue(GroupVideoClient.matchesReceipt(current, 3, receipt));
        assertFalse(GroupVideoClient.matchesReceipt(current, 0, receipt));
        assertFalse(GroupVideoClient.matchesReceipt(current, 4, receipt));
        assertFalse(GroupVideoClient.matchesReceipt(new FloorState(call, UUID.randomUUID(), 4, 0, false, 2, false, 0), 3, receipt));
        assertFalse(GroupVideoClient.matchesReceipt(new FloorState(UUID.randomUUID(), join, 4, 0, false, 2, false, 0), 3, receipt));
    }

    @Test
    public void packetsRequireCurrentCallJoinAndGeneration() {
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var current = new FloorState(call, join, 4, 0, false, 2, false, 0);
        assertTrue(GroupVideoClient.matchesPlayback(current, call, join, 4));
        assertFalse(GroupVideoClient.matchesPlayback(current, call, join, 3));
        assertFalse(GroupVideoClient.matchesPlayback(current, call, UUID.randomUUID(), 4));
        assertFalse(GroupVideoClient.matchesPlayback(current, UUID.randomUUID(), join, 4));
        assertFalse(GroupVideoClient.matchesPlayback(null, call, join, 4));
    }
}
