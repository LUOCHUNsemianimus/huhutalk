package com.huhutalk.client.voice;

import com.huhutalk.common.voice.VoiceDeviceSlots;
import org.junit.Test;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class PlayerCallPcmDeviceTest {
    @Test
    public void boundedCaptureAndLateFailureAreIsolatedAcrossSessions() throws Exception {
        CountDownLatch filled = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch nextRead = new CountDownLatch(1);
        CountDownLatch finishNext = new CountDownLatch(1);
        AtomicInteger opens = new AtomicInteger();
        VoiceDeviceSlots slots = new VoiceDeviceSlots(VoiceDeviceSlots.MAX_DEVICES);
        PlayerCallPcmDevice device = new PlayerCallPcmDevice(new PlayerCallPcmDevice.Provider() {
            public TargetDataLine input() {
                boolean first = opens.getAndIncrement() == 0;
                AtomicInteger reads = new AtomicInteger();
                AtomicBoolean open = new AtomicBoolean();
                return (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TargetDataLine.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "open": open.set(true); return null;
                        case "close": open.set(false); return null;
                        case "isOpen": return open.get();
                        case "read":
                            int count = reads.getAndIncrement();
                            if (first && count < 12) {
                                Arrays.fill((byte[]) a[0], (byte) count);
                                return PlayerCallPcmDevice.FRAME_BYTES;
                            }
                            if (first) { filled.countDown(); release.await(); throw new IllegalStateException("late read"); }
                            nextRead.countDown(); finishNext.await(); throw new IllegalStateException("stopped");
                        default: return null;
                    }
                });
            }
            public javax.sound.sampled.SourceDataLine output() throws LineUnavailableException { throw new LineUnavailableException(); }
        }, slots::tryAcquireLease);
        try {
            assertTrue(device.start());
            assertTrue(filled.await(5, TimeUnit.SECONDS));
            for (int i = 2; i < 11; i++) {
                byte[] frame = device.pollCapturedFrame();
                assertNotNull(frame);
                assertEquals(PlayerCallPcmDevice.FRAME_BYTES, frame.length);
                assertEquals(i, frame[0]);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (device.failure(PlayerCallPcmDevice.Direction.OUTPUT) == null && System.nanoTime() < deadline) Thread.yield();
            assertEquals(PlayerCallPcmDevice.Failure.NO_DEVICE, device.failure(PlayerCallPcmDevice.Direction.OUTPUT));
            assertNull(device.failure(PlayerCallPcmDevice.Direction.INPUT));
            device.stop();
            assertNull(device.pollCapturedFrame());

            // Close returns the slot independently of the first read, which is still blocked.
            long closeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (slots.inUse() != 0 && System.nanoTime() < closeDeadline) Thread.sleep(1);
            assertEquals("First session still holds device slots after stop", 0, slots.inUse());

            assertTrue(device.start());
            release.countDown();
            assertTrue("Second capture did not reach read", nextRead.await(5, TimeUnit.SECONDS));
            assertNull(device.pollCapturedFrame());
            assertNull(device.failure(PlayerCallPcmDevice.Direction.INPUT));
        } finally {
            device.stop(); release.countDown(); finishNext.countDown();
        }
    }
}
