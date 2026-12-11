package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import org.junit.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;

public class VoiceMessageClientTest {
    @Test
    public void rateLimitedReadStaysPendingAndWrongWorldFailsPromptly() throws Exception {
        var slot = VoiceMessageClient.class.getDeclaredField("read");
        slot.setAccessible(true);
        var constructor = slot.getType().getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var ref = new VoiceMessageRef("private-message", "a".repeat(64), 500, 1000, "saved-world");
        var result = new CompletableFuture<byte[]>();
        Object pending = constructor.newInstance(0L, "read-request", "maid-id", ref,
                new VoiceChunkAssembler(ref), result, Long.MAX_VALUE);
        slot.set(null, pending);
        try {
            VoiceMessageClient.onResponse(error("saved-world", VoiceProtocol.ErrorCode.RATE_LIMITED));
            assertFalse(result.isDone());
            var retry = slot.getType().getDeclaredField("retryAt");
            retry.setAccessible(true);
            assertTrue(retry.getLong(pending) > 0);
            VoiceMessageClient.onResponse(error("saved-world", VoiceProtocol.ErrorCode.RATE_LIMITED));
            assertFalse(result.isDone());
            retry.setLong(pending, 0);

            VoiceMessageClient.onResponse(error("other-world", VoiceProtocol.ErrorCode.NO_PERMISSION));
            assertFalse(result.isDone());
            VoiceMessageClient.onResponse(error("other-world", VoiceProtocol.ErrorCode.STALE_WORLD));
            assertTrue(result.isCompletedExceptionally());
            assertNull(slot.get(null));
        } finally {
            slot.set(null, null);
        }
    }

    private static VoiceProtocol.Response error(String world, VoiceProtocol.ErrorCode code) {
        return VoiceProtocol.Response.error("read-request", "maid-id", "private-message", world, code);
    }
}
