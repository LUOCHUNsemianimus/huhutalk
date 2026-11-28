package com.huhutalk.integration.maid.client;

import com.huhutalk.client.voice.VoiceCallClient;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.common.voice.VoiceCallClientState;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.pages.VideoCallPage;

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

    public static boolean isConnectedVideoPage() {
        return MaidModPresence.isLoaded()
                && PhoneOverlay.getCurrentPage() instanceof VideoCallPage page
                && !page.isPlayerCall()
                && VoiceCallClient.status() == VoiceCallClientState.Status.ACTIVE
                && page.hasActiveVideo();
    }
}
