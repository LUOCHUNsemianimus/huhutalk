package com.huhutalk.common.voice;

/** Integer offsets from the accepted default video composition, in degrees. */
public record VideoCameraAngles(int pitch, int yaw, int roll) {
    public static final int LIMIT = 30;
    public static final VideoCameraAngles ZERO = new VideoCameraAngles(0, 0, 0);

    public VideoCameraAngles {
        if (!valid(pitch) || !valid(yaw) || !valid(roll)) {
            throw new IllegalArgumentException("Video camera offsets must be within +/-30 degrees");
        }
    }

    public VideoCameraAngles add(int pitchDelta, int yawDelta, int rollDelta) {
        return new VideoCameraAngles(clamp((long) pitch + pitchDelta),
                clamp((long) yaw + yawDelta), clamp((long) roll + rollDelta));
    }

    private static boolean valid(int value) {
        return value >= -LIMIT && value <= LIMIT;
    }

    private static int clamp(long value) {
        return (int) Math.max(-LIMIT, Math.min(LIMIT, value));
    }
}
