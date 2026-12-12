package com.huhutalk.core.agent;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Bounded per-goal, per-station sweep. A sector counts only after the real head arrives. */
final class AgentLookAround {
    static final int SECTORS = 8;
    static final float TOLERANCE = 8.0F;
    static final long TIMEOUT = 120L;
    private AgentScoutObservation.ResourceTarget explicitTarget;
    AgentScoutObservation.ResourceTarget explicitTarget() { return explicitTarget; }
    private boolean explicitStarted;
    private boolean explicitStartEvent;
    void request(AgentScoutObservation.ResourceTarget kind) { explicitTarget = kind; explicitStarted = false; explicitStartEvent = false; }
    boolean markExplicitStart() {
        if (explicitTarget == null || explicitStarted) return false;
        explicitStarted = true;
        explicitStartEvent = true;
        return true;
    }
    boolean consumeExplicitStart() { boolean result = explicitStartEvent; explicitStartEvent = false; return result; }
    void finishExplicit() {
        if (explicitTarget != null && station != null) completedExplicitStation = episodeStation;
        explicitTarget = null;
    }
    private Vec3 completedExplicitStation;

    private Vec3 station;
    private AgentScoutObservation.ResourceTarget target;
    private float startYaw;
    private long started;
    private int sector;
    private boolean done;
    private boolean interrupted;
    private boolean arrivedAtNewStand;
    private Vec3 episodeStation;

    void reset(Vec3 position, AgentScoutObservation.ResourceTarget kind, float yaw, long now) {
        station = position;
        episodeStation = position;
        arrivedAtNewStand = false;
        interrupted = false;
        target = kind;
        startYaw = yaw;
        started = now;
        sector = 0;
        done = false;
    }

    void clear() { station = null; target = null; arrivedAtNewStand = false; }

    void navigationArrived() { arrivedAtNewStand = true; }

    void interrupt() { interrupted = true; }

    void startIfNeeded(Vec3 position, AgentScoutObservation.ResourceTarget kind, float yaw, long now) {
        if (explicitTarget != null && completedExplicitStation != null
                && completedExplicitStation.distanceToSqr(position) < 1.0D) {
            if (station == null) reset(position, kind, yaw, now);
            done = true;
            return;
        }
        if (station == null || target != kind) reset(position, kind, yaw, now);
    }

    void prepare(Vec3 position, AgentScoutObservation.ResourceTarget kind, float yaw, long now) {
        if (station == null) {
            reset(position, kind, yaw, now);
            return;
        }
        if (done(now) && arrivedAtNewStand && episodeStation.distanceToSqr(position) >= 1.0D) {
            reset(position, kind, yaw, now);
            return;
        }
        if (done(now)) return;
        if (target != kind) {
            reset(position, kind, yaw, now);
            return;
        }
        if (interrupted || !matches(position, kind)) {
            station = position;
            startYaw = yaw;
            sector = 0;
            interrupted = false;
        }
    }

    boolean matches(Vec3 position, AgentScoutObservation.ResourceTarget kind) {
        return station != null && station.distanceToSqr(position) <= 0.01D && target == kind;
    }

    boolean done(long now) {
        if (station != null && now - started >= TIMEOUT) done = true;
        return done;
    }

    float yaw() { return startYaw + sector * 45.0F; }

    boolean arrived(float actual) { return Math.abs(wrap(actual - yaw())) <= TOLERANCE; }

    void observed() {
        if (++sector >= SECTORS) done = true;
    }

    static float wrap(float degrees) {
        float result = degrees % 360.0F;
        if (result >= 180.0F) result -= 360.0F;
        if (result < -180.0F) result += 360.0F;
        return result;
    }

    static boolean inSector(Vec3 eye, BlockPos pos, float yaw) {
        double dx = pos.getX() + 0.5D - eye.x;
        double dz = pos.getZ() + 0.5D - eye.z;
        if (dx * dx + dz * dz < 1.0E-8D) return true;
        float bearing = (float) Math.toDegrees(Math.atan2(-dx, dz));
        return Math.abs(wrap(bearing - yaw)) <= 22.5F + TOLERANCE;
    }
}
