package com.huhutalk.common.chat;

import org.junit.Test;
import static org.junit.Assert.*;

public class PrivateReplyTest {
    private static final String MSG = "{\"messages\":[{\"type\":\"text\",\"text\":\"早安\"},{\"type\":\"sticker\",\"id\":\"hi\"}]}";
    @Test public void preservesOrderAndOnlyApprovedStickers() {
        var r = PrivateReply.parse(MSG+"\n\n出门了", id -> "hi".equals(id) ? "ok" : null);
        assertEquals("早安\n出门了",r.text());
        assertEquals(3,r.units().size());
        assertEquals(ChatReplyUnits.Unit.sticker("ok"),r.units().get(1));
        assertEquals(2,PrivateReply.parse(MSG+"\n出门了",id->null).units().size());
        assertEquals(r.text(),PrivateReply.history(MSG+"\n出门了"));
    }
    @Test public void quotedBracesAndFences() {
        assertEquals("a\"}b\n后文",PrivateReply.history("{\"text\":\"a\\\"}b\"}\n后文"));
        assertEquals("早安\n后文",PrivateReply.history("```json\n"+MSG+"\n```\n后文"));
    }
    @Test public void duplicatesAndMetadata() {
        for (String tail : new String[]{"早安",MSG,"<think>hidden","{\"tool\":\"x\"}","a".repeat(16384)})
            assertEquals("早安",PrivateReply.history(MSG+"\n"+tail));
        assertEquals("…",PrivateReply.history("{\"messages\":["));
    }
    @Test public void replayRequiresMatchingTextAndKnownStickerPath() {
        var sticker = ChatReplyUnits.Unit.sticker("touhou_little_maid:textures/chat_bubble/maid_emoji/emoji_07.png");
        var units = java.util.List.of(ChatReplyUnits.Unit.text("早安"),sticker,ChatReplyUnits.Unit.text("晚安"));
        assertTrue(ChatReplyUnits.matchesStickerReply(units,"早安\n晚安"));
        assertFalse(ChatReplyUnits.matchesStickerReply(units,"早安"));
        assertFalse(ChatReplyUnits.matchesStickerReply(java.util.List.of(ChatReplyUnits.Unit.sticker("other:path")),"[Sticker]"));
        assertTrue(ChatReplyUnits.matchesStickerReply(java.util.List.of(sticker),"[Sticker]"));
        assertFalse(ChatReplyUnits.matchesStickerReply(java.util.Collections.nCopies(25, sticker),"[Sticker]"));
    }
    @Test public void ordinaryAndLegacy() {
        assertEquals("hello",PrivateReply.history("hello"));
        assertEquals("hello",PrivateReply.history("{\"text\":\"hello\"}"));
        assertEquals("{\"other\":4}",PrivateReply.history("{\"other\":4}"));
    }
}
