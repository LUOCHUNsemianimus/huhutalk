package com.huhutalk.integration.maid.client;

import com.huhutalk.client.MaidSelfieClient;
import net.minecraft.client.DeltaTracker;

public final class MaidSelfieClientHooks {
    private MaidSelfieClientHooks() {
    }

    public static void onRenderFramePre(DeltaTracker deltaTracker) {
        MaidSelfieClient.onRenderFramePre(deltaTracker);
    }

    public static void onConnectionReset() {
        MaidSelfieClient.onConnectionReset();
    }

    public static void onServerUnavailable(String stableId) {
        MaidSelfieClient.onServerUnavailable(stableId);
    }
}
