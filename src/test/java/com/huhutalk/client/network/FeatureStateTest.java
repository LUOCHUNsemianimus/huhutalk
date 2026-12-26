package com.huhutalk.client.network;

import com.huhutalk.network.ServerFeaturePayloads;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class FeatureStateTest {
    @Test
    public void maidVoiceUploadRequiresNegotiationOnTheCurrentConnection() {
        var state = new ServerFeatureClient.FeatureState();
        int upload = ServerFeaturePayloads.MAID_VOICE_UPLOAD;
        var oldServer = new Object();
        state.useConnection(oldServer);
        UUID oldNonce = state.beginQuery();
        assertFalse(state.supports(upload));
        state.receive(oldServer, oldNonce, upload - 1);
        assertFalse(state.supports(upload));

        var current = new Object();
        state.useConnection(current);
        UUID nonce = state.beginQuery();
        state.receive(current, oldNonce, upload);
        assertFalse(state.supports(upload));
        state.receive(current, nonce, upload);
        assertTrue(state.supports(upload));

        state.useConnection(new Object());
        assertFalse(state.supports(upload));
    }

    @Test
    public void deepSeekRequiresCurrentConnectionAndMatchingFeatureReply() {
        var state = new ServerFeatureClient.FeatureState();
        int deepSeek = ServerFeaturePayloads.GROUP_PAYMENT_DEEPSEEK;
        var oldServer = new Object();
        state.useConnection(oldServer);
        state.receive(oldServer, state.beginQuery(), (1 << 13) - 1);
        assertFalse(state.supports(deepSeek));

        var current = new Object();
        state.useConnection(current);
        UUID nonce = state.beginQuery();
        state.receive(oldServer, nonce, deepSeek);
        state.receive(current, UUID.randomUUID(), deepSeek);
        assertFalse(state.supports(deepSeek));
        state.receive(current, nonce, deepSeek);
        assertTrue(state.supports(deepSeek));

        state.useConnection(new Object());
        assertFalse(state.supports(deepSeek));
    }
}
