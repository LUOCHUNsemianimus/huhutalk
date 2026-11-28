package com.huhutalk.integration.maid.client;

import com.huhutalk.client.voice.VoiceCallClient;

public final class MaidCallClientHooks {
    private MaidCallClientHooks() {
    }

    public static void onConnectionReset() {
        VoiceCallClient.onConnectionReset();
    }

    public static void tick() {
        VoiceCallClient.tick();
    }
}
