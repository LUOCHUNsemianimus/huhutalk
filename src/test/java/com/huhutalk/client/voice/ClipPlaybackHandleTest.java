package com.huhutalk.client.voice;

import com.huhutalk.common.voice.PcmEnvelope;
import com.huhutalk.common.voice.VoicePlaybackSession;
import org.junit.Test;

import javax.sound.sampled.Clip;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ClipPlaybackHandleTest {
    private static final long TIMEOUT = 3L;

    @Test
    public void closeDuringQueryDoesNotWaitOrPublishOldSample() throws Exception {
        Device device = new Device();
        device.blockQuery = true;
        ClipVoiceBackend.ClipHandle handle = device.handle();
        try {
            assertTrue(device.queryEntered.await(TIMEOUT, TimeUnit.SECONDS));
            CountDownLatch returned = new CountDownLatch(1);
            Thread caller = new Thread(() -> { handle.close(); returned.countDown(); });
            caller.setDaemon(true);
            caller.start();
            assertTrue(returned.await(TIMEOUT, TimeUnit.SECONDS));
            device.queryProceed.countDown();
            assertTrue(device.released.await(TIMEOUT, TimeUnit.SECONDS));
            assertEquals(0L, handle.positionMillis());
            assertEquals(VoicePlaybackSession.SILENCE_DBFS, handle.levelDbfs(), 0.0F);
        } finally {
            device.queryProceed.countDown();
            handle.close();
        }
    }

    @Test
    public void cancelDuringGainPreventsStart() throws Exception {
        Device device = new Device();
        device.blockGain = true;
        ClipVoiceBackend.ClipHandle handle = device.handle();
        try {
            handle.start();
            assertTrue(device.gainEntered.await(TIMEOUT, TimeUnit.SECONDS));
            handle.close();
            device.gainProceed.countDown();
            assertTrue(device.released.await(TIMEOUT, TimeUnit.SECONDS));
            assertEquals(0, device.starts.get());
        } finally {
            device.gainProceed.countDown();
            handle.close();
        }
    }

    @Test
    public void slowCloseDoesNotBlockAnotherHandle() throws Exception {
        Device slow = new Device();
        slow.blockClose = true;
        Device other = new Device();
        ClipVoiceBackend.ClipHandle first = slow.handle();
        ClipVoiceBackend.ClipHandle second = other.handle();
        try {
            first.close();
            assertTrue(slow.closeEntered.await(TIMEOUT, TimeUnit.SECONDS));
            second.start();
            assertTrue(other.started.await(TIMEOUT, TimeUnit.SECONDS));
            second.close();
            assertTrue(other.released.await(TIMEOUT, TimeUnit.SECONDS));
        } finally {
            slow.closeProceed.countDown();
            first.close();
            second.close();
        }
        assertTrue(slow.released.await(TIMEOUT, TimeUnit.SECONDS));
    }

    private static final class Device {
        volatile boolean blockQuery, blockGain, blockClose;
        final CountDownLatch queryEntered = new CountDownLatch(1), queryProceed = new CountDownLatch(1);
        final CountDownLatch gainEntered = new CountDownLatch(1), gainProceed = new CountDownLatch(1);
        final CountDownLatch closeEntered = new CountDownLatch(1), closeProceed = new CountDownLatch(1);
        final CountDownLatch started = new CountDownLatch(1), released = new CountDownLatch(1);
        final AtomicInteger starts = new AtomicInteger();

        ClipVoiceBackend.ClipHandle handle() {
            Clip clip = (Clip) Proxy.newProxyInstance(Clip.class.getClassLoader(), new Class<?>[]{Clip.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getMicrosecondPosition":
                                if (blockQuery) { queryEntered.countDown(); await(queryProceed); }
                                return 500_000L;
                            case "getMicrosecondLength": return 1_000_000L;
                            case "isControlSupported":
                                if (blockGain) { gainEntered.countDown(); await(gainProceed); }
                                return false;
                            case "start": starts.incrementAndGet(); started.countDown(); return null;
                            case "close":
                                if (blockClose) { closeEntered.countDown(); await(closeProceed); }
                                return null;
                            default: return null;
                        }
                    });
            PcmEnvelope envelope = PcmEnvelope.fromPcm(new byte[1600], 8000, 1, false);
            return new ClipVoiceBackend.ClipHandle(clip, envelope, 1.0F, () -> 1.0F, released::countDown);
        }

        private static void await(CountDownLatch latch) throws InterruptedException {
            if (!latch.await(TIMEOUT, TimeUnit.SECONDS)) throw new AssertionError("device latch timed out");
        }
    }
}
