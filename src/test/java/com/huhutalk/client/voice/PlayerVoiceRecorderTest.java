package com.huhutalk.client.voice;

import com.huhutalk.core.voice.VoiceAudioInfo;
import org.junit.Test;
import javax.sound.sampled.TargetDataLine;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class PlayerVoiceRecorderTest {
    @Test public void wavBoundaries() throws Exception {
        byte[] pcm = new byte[PlayerVoiceRecorder.MAX_PCM_BYTES];
        pcm[0] = 42;
        byte[] wav = PlayerVoiceRecorder.wav(pcm);
        VoiceAudioInfo info = VoiceAudioInfo.parseWav(wav);
        assertEquals(19_000, info.durationMillis());
        assertEquals(42, wav[info.pcmOffset()]);
        assertThrows(IllegalArgumentException.class, () -> PlayerVoiceRecorder.wav(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> PlayerVoiceRecorder.wav(new byte[3]));
        assertThrows(IllegalArgumentException.class, () -> PlayerVoiceRecorder.wav(new byte[PlayerVoiceRecorder.MAX_PCM_BYTES + 2]));
    }
    @Test public void cancelBeforeOpenSuppressesCallbackAndStart() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), unblock = new CountDownLatch(1), closed = new CountDownLatch(1);
        AtomicBoolean started = new AtomicBoolean(), callback = new AtomicBoolean(), open = new AtomicBoolean();
        TargetDataLine line = (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TargetDataLine.class}, (p, m, a) -> {
            switch (m.getName()) {
                case "open": open.set(true); return null;
                case "start": started.set(true); return null;
                case "stop": return null;
                case "close": open.set(false); closed.countDown(); return null;
                case "isOpen": return open.get();
                default: throw new AssertionError(m.getName());
            }
        });
        PlayerVoiceRecorder recorder = new PlayerVoiceRecorder(() -> {
            entered.countDown();
            try { if (!unblock.await(3, TimeUnit.SECONDS)) throw new IllegalStateException(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            return line;
        }, Runnable::run);
        assertTrue(recorder.start(new PlayerVoiceRecorder.Listener() {
            public void onAudio(byte[] wav) { callback.set(true); }
            public void onFailure(PlayerVoiceRecorder.Failure failure) { callback.set(true); }
        }));
        try { assertTrue(entered.await(3, TimeUnit.SECONDS)); recorder.cancel(); }
        finally { unblock.countDown(); }
        assertTrue(closed.await(3, TimeUnit.SECONDS));
        assertFalse(started.get());
        assertFalse(callback.get());
    }
}
