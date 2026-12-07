package com.huhutalk.client.render;

import com.huhutalk.network.GroupVideoPayloads.MaidCamera;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GroupMaidFrameScheduleTest {
    @Test
    public void threeCamerasFollowSixtyFpsIndependently() {
        var cameras = List.of(camera(1), camera(2), camera(3));
        var schedule = new GroupMaidFrameSchedule();
        var frames = new HashMap<MaidCamera, Integer>();
        for (int render = 0; render < 120; render++) {
            schedule.beginFrame(cameras, TimeUnit.SECONDS.toNanos(1) * render / 120, 60);
            MaidCamera selected;
            while ((selected = schedule.next()) != null) {
                frames.merge(selected, 1, Integer::sum);
                schedule.captured(selected);
            }
        }
        for (var camera : cameras) assertEquals(Integer.valueOf(60), frames.get(camera));
    }

    @Test
    public void oneCameraFailureDoesNotDelayAnotherCamera() {
        var first = camera(1);
        var second = camera(2);
        var cameras = List.of(first, second);
        var schedule = new GroupMaidFrameSchedule();
        schedule.beginFrame(cameras, 0, 15);
        assertEquals(first, schedule.next());
        schedule.backOff(first, 1000);
        assertEquals(second, schedule.next());
        schedule.captured(second);
        assertNull(schedule.next());
        schedule.beginFrame(cameras, 109, 0);
        assertEquals(second, schedule.next());
        schedule.captured(second);
        assertNull(schedule.next());
        schedule.beginFrame(List.of(), 110, 0);
        assertNull(schedule.next());
        schedule.beginFrame(List.of(first), 111, 0);
        assertEquals(first, schedule.next());
    }

    @Test
    public void unlimitedAllowsEachCameraOnEveryRenderFrame() {
        var cameras = List.of(camera(1), camera(2));
        var schedule = new GroupMaidFrameSchedule();
        for (long render = 0; render < 4; render++) {
            schedule.beginFrame(cameras, render, 0);
            for (var camera : cameras) {
                assertEquals(camera, schedule.next());
                schedule.captured(camera);
            }
            assertNull(schedule.next());
        }
    }

    private static MaidCamera camera(int id) {
        return new MaidCamera(new UUID(0, id), id, new UUID(1, id));
    }
}
