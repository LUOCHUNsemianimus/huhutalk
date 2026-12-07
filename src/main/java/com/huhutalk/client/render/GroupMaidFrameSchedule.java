package com.huhutalk.client.render;

import com.huhutalk.network.GroupVideoPayloads.MaidCamera;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Tracks each camera's cadence and visits each subscribed camera at most once per render frame. */
final class GroupMaidFrameSchedule {
    private final Map<MaidCamera, CameraState> states = new HashMap<>();
    private List<MaidCamera> cameras = List.of();
    private int nextIndex;
    private int remaining;
    private int fps;
    private long frameStart;

    void beginFrame(List<MaidCamera> cameras, long now, int fps) {
        states.keySet().retainAll(cameras);
        this.cameras = cameras;
        this.remaining = cameras.size();
        this.fps = fps;
        this.frameStart = now;
    }

    MaidCamera next() {
        int size = cameras.size();
        while (remaining > 0) {
            remaining--;
            int index = nextIndex % size;
            nextIndex = (index + 1) % size;
            MaidCamera camera = cameras.get(index);
            var state = states.computeIfAbsent(camera, ignored -> new CameraState());
            if ((state.retryAt == null || frameStart - state.retryAt >= 0)
                    && state.cadence.ready(frameStart, fps)) {
                return camera;
            }
        }
        return null;
    }

    void captured(MaidCamera camera) {
        var state = states.get(camera);
        state.retryAt = null;
        state.cadence.captured(frameStart);
    }

    void backOff(MaidCamera camera, long delay) {
        states.get(camera).retryAt = frameStart + delay;
    }

    void clear() {
        states.clear();
        cameras = List.of();
        remaining = 0;
        nextIndex = 0;
    }

    private static final class CameraState {
        final PlayerCallVideoCadence cadence = new PlayerCallVideoCadence();
        Long retryAt;
    }
}
