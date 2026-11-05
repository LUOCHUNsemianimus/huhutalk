package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceDeviceSlots;
import org.junit.Test;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Control;
import javax.sound.sampled.Line;
import javax.sound.sampled.TargetDataLine;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：不启动 MC/声卡，用 fake TargetDataLine 验证关闭后的槽位归还边界。 */
public class CallSpeechInputDeviceTest {

    @Test
    public void normalCloseReturnsSlotOnlyOnce() {
        VoiceDeviceSlots slots = new VoiceDeviceSlots(2);
        VoiceDeviceSlots.Lease lease = slots.tryAcquireLease();
        AtomicBoolean open = new AtomicBoolean(true);
        CallSpeechInput.DeviceHandle handle =
                new CallSpeechInput.DeviceHandle(fakeLine(open, false), lease);

        handle.close();
        assertFalse(open.get());
        assertEquals(0, slots.inUse());

        handle.close();
        assertEquals(0, slots.inUse());
    }

    @Test
    public void failedCloseLeavesSlotHeld() {
        VoiceDeviceSlots slots = new VoiceDeviceSlots(2);
        VoiceDeviceSlots.Lease lease = slots.tryAcquireLease();
        AtomicBoolean open = new AtomicBoolean(true);
        CallSpeechInput.DeviceHandle handle =
                new CallSpeechInput.DeviceHandle(fakeLine(open, true), lease);

        handle.close();
        assertTrue(open.get());
        // 设备仍 open：不能归还容量，避免继续无限打开坏设备。
        assertEquals(1, slots.inUse());

        handle.close();
        assertEquals(1, slots.inUse());
    }

    private static TargetDataLine fakeLine(AtomicBoolean open, boolean failClose) {
        return (TargetDataLine) Proxy.newProxyInstance(
                CallSpeechInputDeviceTest.class.getClassLoader(),
                new Class<?>[]{TargetDataLine.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "close" -> {
                            if (failClose) {
                                throw new IllegalStateException("fake close failed");
                            }
                            open.set(false);
                            return null;
                        }
                        case "isOpen" -> {
                            return open.get();
                        }
                        case "stop", "start", "flush", "drain" -> {
                            return null;
                        }
                        case "getFormat" -> {
                            return new AudioFormat(16_000.0F, 16, 1, true, false);
                        }
                        case "getLineInfo" -> {
                            return new Line.Info(TargetDataLine.class);
                        }
                        case "getControls" -> {
                            return new Control[0];
                        }
                        case "getParent" -> {
                            return null;
                        }
                        case "getBufferSize", "available" -> {
                            return 0;
                        }
                        case "getFramePosition", "getLongFramePosition",
                                "getMicrosecondPosition" -> {
                            return 0L;
                        }
                        case "getLevel" -> {
                            return 0.0f;
                        }
                        case "isRunning", "isActive", "isControlSupported" -> {
                            return false;
                        }
                        default -> {
                            return defaultValue(method.getReturnType());
                        }
                    }
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
