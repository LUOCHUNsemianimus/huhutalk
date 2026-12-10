package com.huhutalk.client.render;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class PlayerCallVideoCaptureCadenceTest {
    @Test public void portraitDoesNotCaptureTheAlreadyShadedMainView() {
        assertTrue(PlayerCallVideoCapture.usesMainView(true, false));
        assertFalse(PlayerCallVideoCapture.usesMainView(false, false));
        assertFalse(PlayerCallVideoCapture.usesMainView(true, true));
        assertFalse(PlayerCallVideoCapture.usesMainView(false, true));
    }

    @Test public void preservesPhaseAtNearMatchingRefresh() {
        for (int fps : new int[] {60, 30, 15}) {
            var cadence = new PlayerCallVideoCadence();
            long refresh = 1_000_000_000L / fps + 1000;
            int captured = 0;
            for (int i = 0; i < 200; i++) {
                long now = i * refresh;
                if (cadence.ready(now, fps)) { cadence.captured(now); captured++; }
            }
            assertEquals(200, captured);
        }
    }

    @Test public void skipsStallsAndResetsOnSettingOrCallChange() {
        var cadence = new PlayerCallVideoCadence();
        assertTrue(cadence.ready(0, 30));
        cadence.captured(0);
        assertFalse(cadence.ready(1, 30));
        assertTrue(cadence.ready(1_000_000_000L, 30));
        cadence.captured(1_000_000_000L);
        assertFalse(cadence.ready(1_000_000_000L, 30));
        assertTrue(cadence.ready(1_000_000_001L, 15));
        cadence.captured(1_000_000_001L);
        cadence.reset();
        assertTrue(cadence.ready(1_000_000_002L, 15));
        assertTrue(cadence.ready(1_000_000_002L, 0));
        cadence.captured(1_000_000_002L);
        assertTrue(cadence.ready(1_000_000_002L, 0));
    }

    @Test public void mapsFpsTiersAndKeepsSendCeilingForUnlimited() {
        assertEquals(15, PlayerCallVideoCapture.sendFps(15));
        assertEquals(30, PlayerCallVideoCapture.sendFps(30));
        assertEquals(60, PlayerCallVideoCapture.sendFps(60));
        // 无限制档仍沿用原 60 FPS 发送上限。
        assertEquals(60, PlayerCallVideoCapture.sendFps(0));
    }

    @Test public void cadenceUsesMappedSendFpsForEveryTier() {
        for (int setting : new int[] {15, 30, 60, 0}) {
            int sendFps = PlayerCallVideoCapture.sendFps(setting);
            var cadence = new PlayerCallVideoCadence();
            int captured = 0;
            for (long now = 0; now < 1_000_000_000L; now += 1_000_000L) {
                if (cadence.ready(now, sendFps)) {
                    cadence.captured(now);
                    captured++;
                }
            }
            // 一秒窗口内按档位恰好出帧，既不超过所选档也不被 60 硬编码覆盖。
            assertEquals("setting=" + setting, sendFps, captured);
        }
    }

    @Test public void groupDefaultRearOnlyAppliesToMatchingGroupCall() {
        UUID group = UUID.randomUUID();
        UUID privateCall = UUID.randomUUID();
        // 开关开启且当前通话 UUID 与群通话 UUID 一致：新群视频默认后摄。
        assertTrue(PlayerCallVideoCapture.defaultRearForNewCall(group, group, true));
        // 开关关闭：即使是群视频也回到既有前摄初始化。
        assertFalse(PlayerCallVideoCapture.defaultRearForNewCall(group, group, false));
        // 私聊 / 无呼叫 / UUID 不匹配：无论开关如何都保持前摄。
        assertFalse(PlayerCallVideoCapture.defaultRearForNewCall(privateCall, group, true));
        assertFalse(PlayerCallVideoCapture.defaultRearForNewCall(null, group, true));
        assertFalse(PlayerCallVideoCapture.defaultRearForNewCall(group, null, true));
    }
}
