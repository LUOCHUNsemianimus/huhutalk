package com.huhutalk.phone.pages;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.huhutalk.phone.pages.GroupTraceMatcher.*;

public class GroupTraceMatcherTest {
    @Test public void spokenAndQuoted() {
        String q = "我刚才让她们一起去挖矿，怎么没人回应？";
        assertTrue(intent(q,false));
        assertEquals("挖矿",extract(q));
        q = "我刚才说“大家一起去采矿吧”，为什么没人理我？";
        assertTrue(intent(q,false));
        assertEquals("大家一起去采矿吧",extract(q));
        assertEquals("采矿",extract("帮我找群里发的采矿"));
        assertEquals("采矿",extract("帮我找群里关于采矿的消息"));
        assertTrue(intent("帮我找群里关于采矿的消息",false));
        assertEquals("mining",extract("Why did nobody reply when I said mining?"));
        assertEquals("",extract("Why no reply to my last group message?"));
        assertEquals("",extract("刚才发的那条消息为什么没有女仆回复"));
        assertTrue(intent("Why no reply to my last group message?",false));
        assertTrue(intent("请帮我找群里的「野餐」",false));
        assertFalse(intent("私聊刚才说“出发”为什么没人回",true));
        assertFalse(intent("为什么女仆不主动发言",true));
        assertFalse(intent("女仆为什么不回复",true));
    }

    @Test public void stableAndNoFalseFallback() {
        var texts = List.of("明天去山里采矿好吗","大家一起去采矿吧","吃饭吧","挖矿","挖矿");
        assertEquals(List.of(3,4,0,1),rank("挖矿",texts));
        // “去采矿” overlaps more than “采矿”, so the closer paraphrase outranks recency.
        assertEquals(List.of(1,0),rank("出去挖矿",texts.subList(0,3)));
        assertEquals(List.of(0,1),rank("挖矿",texts.subList(0,3)));
        assertEquals(100,score("ＨＥＬＬＯ！","hello"));
        assertTrue(score("河边搭帐篷","河边搭个帐篷")>0);
        assertTrue(rank("回家睡觉",texts).isEmpty());
        assertTrue(rank("？",texts).isEmpty());
    }
}
