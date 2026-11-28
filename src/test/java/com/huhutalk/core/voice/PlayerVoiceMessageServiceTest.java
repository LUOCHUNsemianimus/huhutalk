package com.huhutalk.core.voice;

import com.huhutalk.core.chat.PlayerTextMessageStore;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.NoSuchFileException;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PlayerVoiceMessageServiceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    @Test public void persistedLookupIsScopedToConversationAndSender() throws Exception {
        var store = new PlayerTextMessageStore(folder.getRoot().toPath());
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), request = UUID.randomUUID();
        ByteBuffer wav = ByteBuffer.allocate(364).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(new byte[]{'R','I','F','F'}).putInt(356).put(new byte[]{'W','A','V','E','f','m','t',' '});
        wav.putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000);
        wav.putShort((short)2).putShort((short)16).put(new byte[]{'d','a','t','a'}).putInt(320);
        var message = store.sendVoice(a, b, request, wav.array());
        var reopened = new PlayerTextMessageStore(folder.getRoot().toPath());
        assertEquals(message, reopened.voiceMessage(b, a, message.messageId()));
        assertEquals(message, reopened.voiceByRequest(a, b, request));
        assertThrows(NoSuchFileException.class, () -> reopened.voiceByRequest(b, a, request));
        assertThrows(NoSuchFileException.class, () -> reopened.voiceMessage(c, a, message.messageId()));
        assertArrayEquals(wav.array(), reopened.readVoice(b, a, message.messageId()));
    }
}
