package com.huhutalk.phone.pages;

import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.PhoneOverlay;
import net.minecraft.client.gui.GuiGraphics;

/** Per-page tail observation. Opening a page or replacing history only establishes a baseline. */
public final class ChatPop {
    private static final long DURATION = 180_000_000L;
    private static long redrawUntil;
    private int size = -1;
    private Object last;
    private long until;

    public static boolean active() {
        return HuhuTalkClientSettings.isModernChat() && System.nanoTime() < redrawUntil;
    }

    void reset() {
        last = null;
        size = -1;
        until = 0;
    }

    void observe(int count, Object key, boolean follow) {
        if (!follow || !HuhuTalkClientSettings.isModernChat()
                || !HuhuTalkClientSettings.isUiAnimationEnabled()
                || !HuhuTalkClientSettings.isMessageAnimationEnabled()) {
            reset();
            return;
        }
        if (size >= 0 && count > size && key != null && !key.equals(last)) {
            redrawUntil = until = System.nanoTime() + DURATION;
            PhoneOverlay.requestRedraw();
        } else if (count < size || !java.util.Objects.equals(last, key)) {
            until = 0;
        }
        last = key;
        size = count;
    }

    boolean begin(GuiGraphics g, Object key, boolean own, int x, int y, int width, int height) {
        if (until == 0 || key == null || !key.equals(last)) return false;
        long remaining = until - System.nanoTime();
        if (remaining <= 0) {
            until = 0;
            return false;
        }
        float t = remaining / (float) DURATION;
        float k = t * t * t;
        float scale = 1 - 0.18f * k;
        int pivot = own ? x + width : x;
        var pose = g.pose();
        pose.pushPose();
        pose.translate(pivot, y + height + 3 * k, 0);
        pose.scale(scale, scale, 1);
        pose.translate(-pivot, -y - height, 0);
        return true;
    }
}
