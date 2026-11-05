package com.huhutalk.client.voice;

import com.google.gson.Gson;
import com.huhutalk.client.ChatHistoryStorage;
import com.huhutalk.client.ChatHistoryStorage.ChatMessageEntry;
import com.huhutalk.common.voice.VoiceMessageRef;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 旧 client JSON 兼容、voice 字段往返以及 messageId 去重的纯 JUnit 测试。
 */
public class VoiceHistoryCompatibilityTest {

    private static final String WORLD = "8c7b5a6d-1111-2222-3333-444455556666";
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final Gson GSON = new Gson();

    @Test
    public void legacyJsonWithoutVoiceStillLoads() {
        String legacy = "{\"text\":\"旧消息\",\"isPlayer\":false,\"isError\":false,"
                + "\"pending\":false,\"gameTime\":7,\"emote\":null,\"image\":null,"
                + "\"item\":null,\"quote\":null}";

        ChatMessageEntry entry = GSON.fromJson(legacy, ChatMessageEntry.class);

        assertEquals("旧消息", entry.text());
        assertEquals(7L, entry.gameTime());
        assertFalse(entry.isPlayer());
        assertNull(entry.voice());
    }

    @Test
    public void legacyConstructorsDefaultVoiceToNull() {
        ChatMessageEntry seven = new ChatMessageEntry(
                "seven", false, false, false, 1L, null, null);
        ChatMessageEntry eight = new ChatMessageEntry(
                "eight", false, false, false, 2L, null, null, null);
        ChatMessageEntry nine = new ChatMessageEntry(
                "nine", false, false, false, 3L, null, null, null, null);

        assertEquals("seven", seven.text());
        assertEquals("eight", eight.text());
        assertEquals("nine", nine.text());
        assertNull(seven.voice());
        assertNull(eight.voice());
        assertNull(nine.voice());
    }

    @Test
    public void voiceJsonRoundTripsReferenceOnly() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 50_000, 2544L, WORLD);
        ChatMessageEntry entry = new ChatMessageEntry(
                "语音正文", false, false, false, 11L, null, null, null, null, ref);

        String json = GSON.toJson(entry);
        ChatMessageEntry decoded = GSON.fromJson(json, ChatMessageEntry.class);

        assertEquals("语音正文", decoded.text());
        assertFalse(decoded.isPlayer());
        assertEquals(ref, decoded.voice());
        assertNotNull(decoded.voice());
        assertEquals("msg-1", decoded.voice().messageId());
        assertEquals(HASH, decoded.voice().contentHash());
        assertEquals(50_000, decoded.voice().byteSize());
        assertEquals(2544L, decoded.voice().durationMillis());
        assertEquals(WORLD, decoded.voice().serverWorldId());
        // 只保存引用，不保存音频字节/URL/key/进度。
        assertFalse(json.contains("\"data\""));
        assertFalse(json.contains("url"));
        assertFalse(json.contains("http"));
    }

    @Test
    public void listJsonKeepsVoiceOnEveryEntry() {
        VoiceMessageRef first = new VoiceMessageRef("msg-a", HASH, 100, 1000L, WORLD);
        VoiceMessageRef second = new VoiceMessageRef("msg-b", HASH, 200, 2000L, WORLD);
        List<ChatMessageEntry> entries = new ArrayList<>();
        entries.add(new ChatMessageEntry("a", false, false, false, 1L, null, null, null, null, first));
        entries.add(new ChatMessageEntry("plain", true, false, false, 2L, null, null));
        entries.add(new ChatMessageEntry("b", false, false, false, 3L, null, null, null, null, second));

        String json = GSON.toJson(entries);
        ChatMessageEntry[] decoded = GSON.fromJson(json, ChatMessageEntry[].class);

        assertEquals(3, decoded.length);
        assertEquals(first, decoded[0].voice());
        assertNull(decoded[1].voice());
        assertEquals(second, decoded[2].voice());
    }

    @Test
    public void voiceDedupeUsesMessageIdOnly() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-dup", HASH, 100, 1000L, WORLD);
        List<ChatMessageEntry> entries = new ArrayList<>();
        entries.add(new ChatMessageEntry("x", false, false, false, 1L, null, null, null, null, ref));

        assertTrue(ChatHistoryStorage.hasVoiceMessage(entries, "msg-dup"));
        assertFalse(ChatHistoryStorage.hasVoiceMessage(entries, "msg-other"));
        assertFalse(ChatHistoryStorage.hasVoiceMessage(entries, null));
        assertFalse(ChatHistoryStorage.hasVoiceMessage(null, "msg-dup"));
        assertFalse(ChatHistoryStorage.hasVoiceMessage(
                new ArrayList<>(), "msg-dup"));
    }
}
