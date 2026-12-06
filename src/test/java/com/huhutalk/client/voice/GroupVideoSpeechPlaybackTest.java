package com.huhutalk.client.voice;

import java.lang.reflect.Proxy;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import javax.sound.sampled.Clip;
import org.junit.Test;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.*;

public class GroupVideoSpeechPlaybackTest {
    @Test public void crossRoomWaitsForEveryCompatibilityDevice() {
        Object legacy = new Object(), modern = new Object();
        var one = new CompletableFuture<ClipVoiceBackend.Terminal>();
        var two = new CompletableFuture<ClipVoiceBackend.Terminal>();
        var devices = new java.util.ArrayList<CallAudioPlayer.DeviceClosure>();
        devices.add(new CallAudioPlayer.DeviceClosure(legacy, null, one));
        devices.add(new CallAudioPlayer.DeviceClosure(legacy, null, two));
        assertFalse(CallAudioPlayer.barrierReady(devices, modern, null, true));
        one.complete(ClipVoiceBackend.Terminal.FAILED);
        assertFalse(CallAudioPlayer.barrierReady(devices, modern, null, true));
        two.complete(ClipVoiceBackend.Terminal.FAILED);
        assertTrue(CallAudioPlayer.barrierReady(devices, modern, null, true));
        var failedClose = CompletableFuture.completedFuture(ClipVoiceBackend.Terminal.UNCONFIRMED);
        devices.add(new CallAudioPlayer.DeviceClosure(modern, null, failedClose));
        assertFalse(CallAudioPlayer.barrierReady(devices, legacy, null, false));
    }

    @Test public void naturalStopWaitsForDeviceClosure() throws Exception {
        verifyClosure(false, false, ClipVoiceBackend.Terminal.PLAYED);
    }

    @Test public void cancellationDuringClosureCannotProvePlayback() throws Exception {
        verifyClosure(true, false, ClipVoiceBackend.Terminal.FAILED);
    }

    @Test public void failedClosureRetainsUnconfirmedResult() throws Exception {
        verifyClosure(false, true, ClipVoiceBackend.Terminal.UNCONFIRMED);
    }

    private void verifyClosure(boolean cancel, boolean fail, ClipVoiceBackend.Terminal expected) throws Exception {
        var closing = new CountDownLatch(1);
        var allowClose = new CountDownLatch(1);
        var terminal = new CompletableFuture<ClipVoiceBackend.Terminal>();
        var clip = (Clip) Proxy.newProxyInstance(Clip.class.getClassLoader(), new Class<?>[]{Clip.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "isOpen", "isRunning", "isControlSupported" -> false;
                    case "getMicrosecondPosition", "getMicrosecondLength", "getLongFramePosition" -> 42L;
                    case "getFrameLength" -> 42;
                    case "start" -> null;
                    case "close" -> {
                        closing.countDown();
                        allowClose.await();
                        if (fail) throw new IllegalStateException("device close failed");
                        yield null;
                    }
                    default -> throw new AssertionError(method.getName());
                });
        var handle = new ClipVoiceBackend.ClipHandle(clip, com.huhutalk.common.voice.PcmEnvelope.fromPcm(new byte[320], 0, 320, 16000, 1, false), 1.0F, () -> 1.0F, () -> {}, () -> false, terminal);
        try {
            handle.start();
            assertTrue(closing.await(5, SECONDS));
            assertFalse(terminal.isDone());
            if (cancel) handle.close();
        } finally {
            allowClose.countDown();
        }
        assertEquals(expected, terminal.get(5, SECONDS));
    }
}
