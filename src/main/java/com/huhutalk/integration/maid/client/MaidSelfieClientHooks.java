package com.huhutalk.integration.maid.client;

import com.huhutalk.client.MaidSelfieClient;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.DeltaTracker;

public final class MaidSelfieClientHooks {
    private MaidSelfieClientHooks() {
    }

    public static boolean isRenderingMaidFeed() {
        return MaidModPresence.isLoaded() && VideoCallView.isRenderingMaidFeed();
    }

    public static void onRenderFramePre(DeltaTracker deltaTracker) {
        if (MaidModPresence.isLoaded()) {
            MaidSelfieClient.onRenderFramePre(deltaTracker);
        }
    }

    public static void onConnectionReset() {
        if (MaidModPresence.isLoaded()) {
            MaidSelfieClient.onConnectionReset();
        }
    }

    public static void onServerUnavailable(String stableId) {
        MaidSelfieClient.onServerUnavailable(stableId);
    }
}
