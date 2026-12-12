package com.huhutalk.client.network;

import org.junit.Test;

import java.util.UUID;

import static com.huhutalk.network.ServerFeaturePayloads.GROUP_IMAGE_VISION;
import static com.huhutalk.network.ServerFeaturePayloads.GROUP_QUICK_SETUP;
import static org.junit.Assert.*;

public class ServerFeatureClientTest {
    @Test public void acceptsOnlyOneMatchingReplyPerConnection() {
        var state = new ServerFeatureClient.FeatureState();
        var first = new Object();
        var second = new Object();
        state.useConnection(first);
        var nonce = state.beginQuery();
        assertNotNull(nonce);
        assertNull(state.beginQuery());
        assertFalse(state.receive(second, nonce, GROUP_IMAGE_VISION));
        assertFalse(state.receive(first, UUID.randomUUID(), GROUP_IMAGE_VISION));
        assertFalse(state.imageVision());

        assertTrue(state.receive(first, nonce, GROUP_IMAGE_VISION));
        assertFalse(state.receive(first, nonce, 0));
        assertTrue(state.imageVision());
        assertNull(state.beginQuery());

        state.useConnection(second);
        assertFalse(state.imageVision());
        var next = state.beginQuery();
        assertFalse(state.receive(second, nonce, GROUP_IMAGE_VISION));
        assertFalse(state.receive(second, next, GROUP_QUICK_SETUP));
        assertFalse(state.receive(second, next, GROUP_IMAGE_VISION));
        assertFalse(state.imageVision());
        state.useConnection(null);
        assertNull(state.beginQuery());
    }

    @Test public void cameraRequiresMatchingFeatureReplyOnEachConnection() {
        var state = new ServerFeatureClient.FeatureState();
        var olderServer = new Object();
        var first = new Object();
        var second = new Object();
        int camera = com.huhutalk.network.ServerFeaturePayloads.MAID_VIDEO_CAMERA;

        state.useConnection(olderServer);
        state.receive(olderServer, state.beginQuery(), GROUP_IMAGE_VISION);
        assertFalse(state.supports(camera));

        state.useConnection(first);
        var nonce = state.beginQuery();
        state.receive(first, nonce, camera);
        assertTrue(state.supports(camera));

        state.useConnection(second);
        var next = state.beginQuery();
        state.receive(first, nonce, camera);
        state.receive(second, nonce, camera);
        assertFalse(state.supports(camera));
        state.receive(second, next, camera);
        assertTrue(state.supports(camera));
        state.useConnection(null);
        assertFalse(state.supports(camera));
    }

    @Test public void roundTripsCameraReadinessNonce() {
        var ready = new com.huhutalk.network.ServerFeaturePayloads.VideoCameraReady(UUID.randomUUID());
        var buffer = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            com.huhutalk.network.ServerFeaturePayloads.VideoCameraReady.CODEC.encode(buffer, ready);
            assertEquals(ready, com.huhutalk.network.ServerFeaturePayloads.VideoCameraReady.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
