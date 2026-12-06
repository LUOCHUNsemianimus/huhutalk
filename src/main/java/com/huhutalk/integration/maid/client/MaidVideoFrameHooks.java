package com.huhutalk.integration.maid.client;

import com.huhutalk.client.render.VideoCallMetrics;
import com.huhutalk.client.render.VideoCallView;
import com.huhutalk.integration.maid.MaidModPresence;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;

public final class MaidVideoFrameHooks {
    private MaidVideoFrameHooks() {
    }

    public static void onMainFrame(Minecraft minecraft) {
        if (MaidModPresence.isLoaded()) {
            VideoCallMetrics.onMainFrame(minecraft);
        }
    }

    public static void updateView(DeltaTracker deltaTracker) {
        if (MaidModPresence.isLoaded()) {
            VideoCallView.update(deltaTracker);
            VideoCallView.updateGroupMaidCameras(deltaTracker);
        }
    }
}
