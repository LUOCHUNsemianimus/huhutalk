package com.huhutalk.common.voice;

import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.network.C2SPlayerVoiceMessagePacket;
import com.huhutalk.network.S2CPlayerVoiceMessagePacket;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerVoiceMessageProtocolTest {
    private static final String HASH = "a".repeat(64);
    private static PlayerVoiceMessage message(long sequence, int bytes) { return new PlayerVoiceMessage(UUID.randomUUID(), sequence, UUID.randomUUID(), 0, bytes, 1, HASH); }
    @Test public void requestShapesAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> new C2SPlayerVoiceMessagePacket.Begin(0, HASH));
        assertThrows(IllegalArgumentException.class, () -> new C2SPlayerVoiceMessagePacket.Begin(1, "invalid"));
        assertThrows(IllegalArgumentException.class, () -> new C2SPlayerVoiceMessagePacket.History(-1, 40));
        assertThrows(IllegalArgumentException.class, () -> new C2SPlayerVoiceMessagePacket.History(0, 41));
        assertThrows(IllegalArgumentException.class, () -> new C2SPlayerVoiceMessagePacket.Chunk(0, new byte[VoiceProtocol.MAX_CHUNK_BYTES + 1]));
        byte[] bytes = {1}; var chunk = new C2SPlayerVoiceMessagePacket.Chunk(0, bytes); bytes[0] = 2; chunk.data()[0] = 3; assertEquals(1, chunk.data()[0]);
    }
    @Test public void responseShapesAndCopies() {
        var m = message(1, 1); byte[] bytes = {1}; var chunk = new S2CPlayerVoiceMessagePacket.PlaybackChunk(m, 0, 1, bytes);
        bytes[0] = 2; chunk.data()[0] = 3; assertEquals(1, chunk.data()[0]);
        assertThrows(IllegalArgumentException.class, () -> new S2CPlayerVoiceMessagePacket.PlaybackChunk(m, 0, 2, new byte[1]));
        assertThrows(IllegalArgumentException.class, () -> new S2CPlayerVoiceMessagePacket.UploadReceipt(PlayerVoiceMessageProtocol.UploadStage.COMMIT, null));
        assertThrows(IllegalArgumentException.class, () -> new S2CPlayerVoiceMessagePacket.HistoryPage(List.of(message(2, 1), m)));
        assertEquals(1, new S2CPlayerVoiceMessagePacket.HistoryPage(List.of(m)).messages().size());
    }
}
