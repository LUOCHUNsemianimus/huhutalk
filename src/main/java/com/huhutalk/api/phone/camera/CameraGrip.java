package com.huhutalk.api.phone.camera;

import com.huhutalk.client.settings.HuhuTalkClientSettings;

/** Opt-in animated viewfinder. Photo confirmation screens use their normal hold pose. */
public interface CameraGrip extends PhoneCameraHost {
    default boolean gripActive() { return isCameraMode(); }
    float gripProgress();
    float gripShutterPress();

    final class Motion {
        private float start;
        private long transitionAt;
        private long shutterAt;

        public void reset() { transitionAt = shutterAt = 0L; }
        public void turn(PhotoOrientation from) {
            start = progress(from);
            transitionAt = System.nanoTime();
        }
        public float progress(PhotoOrientation orientation) {
            float target = orientation == PhotoOrientation.LANDSCAPE ? 1.0F : 0.0F;
            if (!HuhuTalkClientSettings.isUiAnimationEnabled() || transitionAt == 0L) return target;
            float t = Math.min(1.0F, (System.nanoTime() - transitionAt) / 280_000_000.0F);
            return start + (target - start) * t * t * (3.0F - 2.0F * t);
        }
        public void shutter() { shutterAt = System.nanoTime(); }
        public float press() {
            if (!HuhuTalkClientSettings.isUiAnimationEnabled() || shutterAt == 0L) return 0.0F;
            float t = (System.nanoTime() - shutterAt) / 180_000_000.0F;
            return t >= 1.0F ? 0.0F : (float) Math.sin(Math.PI * Math.max(0.0F, t));
        }
    }
}
