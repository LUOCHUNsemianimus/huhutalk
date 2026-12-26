package com.huhutalk.client.render;

import java.util.Objects;

/** Chooses and smooths a bounded look offset while the first-person eye stays fixed. */
final class MaidRearCameraAvoidance {
    static final double PROBE_DISTANCE = 0.85;
    private static final double ENTER_DISTANCE = 0.35;
    private static final double EXIT_DISTANCE = 0.52;
    private static final double MIN_GAIN = 0.10;
    private static final Offset STRAIGHT = new Offset(0, 0);
    private static final Offset[] CANDIDATES = {
            new Offset(24, 0), new Offset(-24, 0),
            new Offset(0, -24), new Offset(0, 24),
            new Offset(24, -24), new Offset(-24, -24),
            new Offset(24, 24), new Offset(-24, 24),
            new Offset(45, 0), new Offset(-45, 0),
            new Offset(0, -40), new Offset(0, 40),
            new Offset(45, -30), new Offset(-45, -30),
            new Offset(45, 30), new Offset(-45, 30)
    };

    private Object world, subject;
    private String call;
    private long lastFrame;
    private Offset target = STRAIGHT;
    private Offset current = STRAIGHT;

    Offset update(Object world, Object subject, String call, long now, Clearance clearance) {
        if (this.world != world || this.subject != subject || !Objects.equals(this.call, call)) {
            reset();
            this.world = world;
            this.subject = subject;
            this.call = call;
        }
        double elapsed = lastFrame == 0 ? 1.0 / 30.0 : Math.max(0.0, Math.min(0.10, (now - lastFrame) * 1.0E-9));
        lastFrame = now;

        double straight = clearance.distance(STRAIGHT);
        target = straight >= (target == STRAIGHT ? ENTER_DISTANCE : EXIT_DISTANCE)
                ? STRAIGHT : selectOffset(straight, clearance);
        if (current == target) return current;

        float blend = (float) -Math.expm1(-elapsed * (target == STRAIGHT ? 7.0 : 13.0));
        float yaw = current.yaw + (target.yaw - current.yaw) * blend;
        float pitch = current.pitch + (target.pitch - current.pitch) * blend;
        current = Math.abs(target.yaw - yaw) < 0.05F && Math.abs(target.pitch - pitch) < 0.05F
                ? target : new Offset(yaw, pitch);
        return current;
    }

    private Offset selectOffset(double straight, Clearance clearance) {
        double minimum = Math.max(ENTER_DISTANCE, straight + MIN_GAIN);
        double held = target == STRAIGHT ? 0.0 : clearance.distance(target);
        if (held >= Math.max(EXIT_DISTANCE, minimum)) {
            return target;
        }
        Offset best = held >= minimum ? target : STRAIGHT;
        double bestDistance = best == STRAIGHT ? minimum : held + MIN_GAIN;
        for (Offset candidate : CANDIDATES) {
            if (candidate == target) continue;
            double distance = clearance.distance(candidate);
            if (distance >= bestDistance) {
                best = candidate;
                if (distance >= EXIT_DISTANCE) break;
                bestDistance = distance + 0.01;
            }
        }
        return best;
    }

    void reset() {
        world = null;
        subject = null;
        call = null;
        lastFrame = 0;
        target = STRAIGHT;
        current = STRAIGHT;
    }

    @FunctionalInterface
    interface Clearance {
        double distance(Offset offset);
    }

    record Offset(float yaw, float pitch) {}
}
