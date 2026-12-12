package com.huhutalk.client.assist;

import com.huhutalk.network.SocialSettingsPayloads.Receipt;
import com.huhutalk.network.SocialSettingsPayloads.Status;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class AskAiMaidSettingsReadTest {
    @Test
    public void selectsOnlyExplicitStateAndSeparatesScopes() {
        assertNull(AskAiMaidSettingsRead.topic("How do I enable private chat?", true));
        assertNull(AskAiMaidSettingsRead.topic("What voice is enabled?", true));
        assertEquals(AskAiMaidSettingsRead.Topic.CHAT,
                AskAiMaidSettingsRead.topic("当前私聊是否开启", true));
        assertEquals(AskAiMaidSettingsRead.Topic.WORLD_CHAT,
                AskAiMaidSettingsRead.topic("Is world private chat enabled?", false));
    }

    @Test
    public void deniedReplyCannotProduceFacts() {
        assertEquals("live_settings_forbidden",
                AskAiMaidSettingsRead.failure(new Receipt(UUID.randomUUID(), Status.FORBIDDEN, null)));
    }
}
