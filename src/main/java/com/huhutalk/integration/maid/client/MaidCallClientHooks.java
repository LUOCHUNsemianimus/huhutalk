package com.huhutalk.integration.maid.client;

import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.integration.maid.MaidModPresence;

public final class MaidCallClientHooks {
    private MaidCallClientHooks() {
    }

    public static void onConnectionReset() {
        if (MaidModPresence.isLoaded()) {
            VoiceCallClient.onConnectionReset();
        }
    }

    public static void tick() {
        if (MaidModPresence.isLoaded()) {
            VoiceCallClient.tick();
        }
    }
}
