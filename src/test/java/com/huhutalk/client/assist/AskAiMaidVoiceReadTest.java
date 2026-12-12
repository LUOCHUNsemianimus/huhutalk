package com.huhutalk.client.assist;

import com.huhutalk.client.voice.VoiceSettingsClient;
import com.huhutalk.common.voice.VoiceSettingsProtocol;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class AskAiMaidVoiceReadTest {
    @Test
    public void rejectsPlatformPlaceholder() {
        assertNull(AskAiMaidVoiceRead.project(snapshot(false)));
        assertEquals("live_settings_voice_override", AskAiMaidVoiceRead.project(snapshot(true)).source());
    }

    private static VoiceSettingsClient.Reply snapshot(boolean authorized) {
        return VoiceSettingsClient.Reply.snapshot(new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.values()[0], false, "", "global", "",
                "maid_voice", "maid_voice", "", "", false, authorized, List.of()));
    }
}
