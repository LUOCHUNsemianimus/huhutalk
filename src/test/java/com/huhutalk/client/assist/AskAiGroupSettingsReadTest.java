package com.huhutalk.client.assist;

import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

public class AskAiGroupSettingsReadTest {
    @Test
    public void summaryProjectsOnlyTextSchedulingFields() {
        var snapshot = new TextProfileSnapshot(new TextProfile(2, 1), TextProfileSource.WORLD_DEFAULT, true);
        assertArrayEquals(new Object[]{2, 1, "world", "disabled"},
                AskAiGroupSettingsRead.summary(snapshot, "world", "disabled"));
    }
}
