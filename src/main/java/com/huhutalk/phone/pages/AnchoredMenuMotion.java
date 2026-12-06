package com.huhutalk.phone.pages;

import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.settings.HuhuTalkClientSettings;
import com.huhutalk.phone.anim.AnimEasing;
import com.huhutalk.phone.anim.AnimTween;
import net.minecraft.client.gui.GuiGraphics;

final class AnchoredMenuMotion {
    private boolean open;
    private AnimTween tween;
    private float start;
    private float drawn;
    private Layout visible;

    boolean open() { return open; }
    boolean active() { return open || tween != null; }

    void reset() {
        open = false;
        tween = null;
        drawn = 0;
        visible = null;
    }

    void setOpen(boolean target) {
        if (open == target) return;
        open = target;
        start = drawn;
        tween = HuhuTalkClientSettings.isUiAnimationEnabled() && start != (open ? 1f : 0f)
                ? new AnimTween() : null;
        if (tween == null && !open) reset();
        PhoneScreenTarget.markDirty();
    }

    Layout frame(float anchorX, float anchorY, int left, int top, int width, int height, int viewHeight) {
        float target = open ? 1f : 0f;
        float raw = tween == null ? 1f : tween.raw();
        if (raw >= 1f || !HuhuTalkClientSettings.isUiAnimationEnabled()) {
            tween = null;
            drawn = target;
        } else {
            drawn = start + (target - start) * (open ? AnimEasing.easeOut(raw) : AnimEasing.easeIn(raw));
            PhoneScreenTarget.markDirty();
        }
        float fit = Math.min(1f, (float) viewHeight / height);
        visible = drawn <= 0 || fit <= 0 ? null : new Layout(
                anchorX + (left - anchorX) * drawn,
                anchorY + (top - anchorY) * drawn, fit * drawn, width, height);
        return visible;
    }

    int rowAt(double x, double y, int rowHeight, int viewWidth, int viewHeight) {
        if (!open || visible == null || x < 0 || x >= viewWidth || y < 0 || y >= viewHeight) return -1;
        double localX = (x - visible.left) / visible.scale;
        double localY = (y - visible.top) / visible.scale;
        if (localX < 0 || localX >= visible.width || localY < 0 || localY >= visible.height) return -1;
        return (int) (localY / rowHeight);
    }

    record Layout(float left, float top, float scale, int width, int height) {
        void translate(GuiGraphics g, int originX, int originY) {
            g.pose().translate(originX + left, originY + top, 0);
            g.pose().scale(scale, scale, 1);
        }
    }
}
