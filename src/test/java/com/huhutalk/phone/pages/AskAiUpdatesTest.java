package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class AskAiUpdatesTest {
    @Test public void releaseMarkerTracksThisUpdate() {
        assertEquals("1.2.4-ui-social-1", AskAiUpdates.REVISION);
    }

    @Test public void recognizesShortUpdateQuestions() {
        for (String question : new String[]{"本次更新有什么变化", "这次更新了什么", "新版有什么变化",
                "这次更新互动有什么变化", "更新说明", "What's new?", "Explain the interaction changes", "release notes"}) {
            assertTrue(question, AskAiUpdates.intent(question));
        }
        assertTrue(AskAiUpdates.socialIntent("这次更新互动有什么变化"));
        assertFalse(AskAiUpdates.socialIntent("这次更新了什么"));
    }

    @Test public void doesNotInterceptActionsOrDiagnostics() {
        for (String question : new String[]{"帮我把互动调整为活跃", "这次更新后群聊不回了", "这次更新后怎么设置",
                "本次更新怎么设置群活跃", "how to change settings after this update", "群活跃怎么调整",
                "why does group chat not reply after this update?"}) {
            assertFalse(question, AskAiUpdates.intent(question));
        }
    }
}
