package com.huhutalk.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.huhutalk.client.ChatHistoryStorage.ChatMessageEntry;
import com.huhutalk.common.voice.VoiceMessageRef;
import java.util.List;
import org.junit.Test;

public class MaidVoiceHistoryTest {
    @Test
    public void preservesOldChatRowsAndRoundTripsVoiceReferences() {
        var gson = new Gson();
        var text = gson.fromJson("{\"text\":\"hi\",\"isPlayer\":true}", ChatMessageEntry.class);
        var ref = new VoiceMessageRef("voice-1", "a".repeat(64), 100, 1000, "world");
        var voice = new ChatMessageEntry("Hello", false, false, false, 100, null, null, null, null, ref);
        var restored = gson.fromJson(gson.toJson(voice), ChatMessageEntry.class);

        assertNull(text.voice());
        assertEquals(voice, restored);
        assertTrue(ChatHistoryStorage.hasVoiceMessage(List.of(text, restored), "voice-1"));
        assertFalse(ChatHistoryStorage.hasVoiceMessage(List.of(text, restored), "voice-2"));
    }
}
