package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class IronReturnRequestTest {
    @Test
    public void acceptsExplicitRequestsForThisProductAndRecipient() {
        for (String text : List.of("先把东西发给我", "先把铁锭发我", "请在回来的路上，先把这次的产物发给我。",
                "麻烦你把刚炼好的铁锭提前发送给我", "可以先把铁锭发给我吗？")) {
            assertTrue(text, IronReturnRequest.matches(text));
        }
    }

    @Test
    public void rejectsOtherIntentsAndRecipients() {
        for (String text : List.of("铁锭炼好了吗？", "你走到哪里了", "别先把铁锭发我",
                "先把铁锭发给我，还是不要发了", "你说过『先把东西发给我』", "“先把铁锭发我”",
                "> 先把铁锭发我", "先把铁锭发给小明", "先把铁锭发给我朋友", "把铁锭带回来给我",
                "先把钻石发给我", "先把两块铁锭发给我", "发铁锭了吗？")) {
            assertFalse(text, IronReturnRequest.matches(text));
        }
    }
}
