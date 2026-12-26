package com.huhutalk.phone.pages;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AskAiUpdatesTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void selectsInteractionNotesOnlyForLocalInteractionUpdateQuestions() {
        assertTrue(AskAiUpdates.socialIntent("这次更新互动有什么变化？"));
        assertTrue(AskAiUpdates.socialIntent("Explain the interaction changes"));
        assertFalse(AskAiUpdates.socialIntent("What's new?"));
        assertFalse(AskAiUpdates.socialIntent("帮我把互动调整为活跃"));
    }

    @Test
    public void readMarkerIsScopedToAccountAndRevision() throws Exception {
        var directory = folder.getRoot().toPath();
        var first = AskAiUpdates.marker(directory, UUID.randomUUID());
        var second = AskAiUpdates.marker(directory, UUID.randomUUID());
        assertTrue(AskAiUpdates.unread(first));
        AskAiUpdates.markRead(first);
        assertFalse(AskAiUpdates.unread(first));
        assertTrue(AskAiUpdates.unread(second));
        Files.writeString(first, "previous-revision");
        assertTrue(AskAiUpdates.unread(first));
    }

    @Test
    public void recognizesLocalReleaseQuestionsWithoutInterceptingGeneralQuestions() {
        for (String question : new String[]{
                "更新了什么？", "本次更新有什么变化", "这次更新了什么？", "新版有什么变化",
                "这次更新互动有什么变化", "此次更新有哪些变化", "请看此次更新说明", "互动调整",
                "What's new?", "What's new in this update?", "Explain the interaction changes",
                "What has changed in the update?", "release notes"
        }) {
            assertTrue(question, AskAiUpdates.matches(question));
        }
        for (String question : new String[]{
                "How do I update my API key?", "怎么更新群预算？", "帮我把互动调整为活跃",
                "这次更新后群聊不回了", "这次更新后怎么设置", "本次更新怎么设置群活跃",
                "how to change settings after this update", "群活跃怎么调整",
                "why does group chat not reply after this update?", "更新了什么，帮我关掉免打扰"
        }) {
            assertFalse(question, AskAiUpdates.matches(question));
        }
    }
}
