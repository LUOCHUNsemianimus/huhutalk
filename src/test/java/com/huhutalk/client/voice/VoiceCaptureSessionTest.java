package com.huhutalk.client.voice;

import com.huhutalk.phone.voice.VoiceCaptureSession;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 纯 Java 会话票据测试：不启动 Minecraft、不打开真实麦克风。
 */
public class VoiceCaptureSessionTest {

    private static final long NOW = 1_000L;
    private static final long RECORD_MS = 19_000L;
    private static final long RECOGNITION_MS = 30_000L;

    private static VoiceCaptureSession session(long id) {
        return new VoiceCaptureSession(id, NOW, RECORD_MS, RECOGNITION_MS);
    }

    @Test
    public void recordTimeoutMovesToWaitingAndOnlyStopsOnce() {
        VoiceCaptureSession session = session(1L);
        assertTrue(session.isRecording());
        assertFalse(session.autoStop(NOW + RECORD_MS - 1L));
        assertTrue(session.autoStop(NOW + RECORD_MS));
        assertFalse(session.isRecording());
        assertTrue(session.isWaitingRecognition());
        assertFalse(session.autoStop(NOW + RECORD_MS + 1L));
    }

    @Test
    public void capturedWavIsDefensiveCopyAndSharedByRecognitionAndUpload() {
        VoiceCaptureSession session = session(2L);
        session.stop(false, NOW + 1L);
        byte[] original = {1, 2, 3, 4};
        assertTrue(session.acceptWav(original));
        original[0] = 99;

        byte[] forUpload = session.wav();
        byte[] forRecognition = session.wav();
        assertArrayEquals(new byte[]{1, 2, 3, 4}, forUpload);
        assertArrayEquals(forUpload, forRecognition);
        assertTrue(session.beginUpload("up0-1", "msg-1"));
        assertTrue(session.finishRecognition("hello", true));
        assertEquals("hello", session.transcript());
        assertTrue(session.hasWav());
        assertFalse(session.acceptWav(new byte[]{9}));
    }

    @Test
    public void cancelWhileRecordingDiscardsWavAndRejectsLateCallbacks() {
        VoiceCaptureSession session = session(3L);
        assertTrue(session.cancel());
        assertTrue(session.isCancelled());
        assertFalse(session.acceptWav(new byte[]{1}));
        assertFalse(session.finishRecognition("late", true));
        assertNull(session.wav());
    }

    @Test
    public void cancelWhileWaitingPreventsUploadAndRecognition() {
        VoiceCaptureSession session = session(4L);
        session.stop(false, NOW + 1L);
        assertTrue(session.acceptWav(new byte[]{1, 2}));
        assertTrue(session.cancel());
        assertFalse(session.beginUpload("up0-1", "msg"));
        assertFalse(session.finishRecognition("late", true));
        assertNull(session.uploadRequestId());
        assertNull(session.wav());
    }

    @Test
    public void duplicateRecognitionAndLateCallbacksCannotChangeResult() {
        VoiceCaptureSession session = session(5L);
        session.stop(false, NOW + 1L);
        session.acceptWav(new byte[]{1});
        session.beginUpload("up0-1", "msg");
        assertTrue(session.finishRecognition("first", true));
        assertFalse(session.finishRecognition("second", false));
        assertEquals("first", session.transcript());
    }

    @Test
    public void recognitionTimeoutKeepsWavAndUsesEmptyTranscript() {
        VoiceCaptureSession session = session(6L);
        session.stop(false, NOW + 1L);
        long deadline = session.recognitionDeadlineMillis();
        assertEquals(NOW + 1L + RECOGNITION_MS, deadline);
        session.acceptWav(new byte[]{1, 2, 3});
        session.beginUpload("up0-1", "msg");
        // 提前触发不能判失败，也不能丢掉已捕获的 WAV。
        assertFalse(session.timeoutRecognition(deadline - 1L));
        assertTrue(session.hasWav());
        assertFalse(session.recognitionFinished());
        assertTrue(session.timeoutRecognition(deadline));
        assertTrue(session.recognitionFinished());
        assertFalse(session.recognitionSucceeded());
        assertTrue(session.recognitionFailed());
        assertTrue(session.recognitionTimedOut());
        assertEquals("", session.transcript());
        assertTrue(session.hasWav());
    }

    @Test
    public void recognitionTimeoutWithoutWavFailsRecording() {
        VoiceCaptureSession session = session(7L);
        session.stop(false, NOW + 1L);
        long deadline = session.recognitionDeadlineMillis();
        assertFalse(session.timeoutRecognition(deadline - 1L));
        assertFalse(session.recognitionFinished());
        assertFalse(session.timeoutRecognition(deadline));
        assertTrue(session.recognitionFinished());
        assertTrue(session.recognitionFailed());
        assertFalse(session.hasWav());
    }

    @Test
    public void autoStopStartsRecognitionDeadlineAtAutoStopTime() {
        VoiceCaptureSession session = session(10L);
        long autoStopAt = NOW + RECORD_MS;
        assertTrue(session.autoStop(autoStopAt));
        assertEquals(autoStopAt + RECOGNITION_MS, session.recognitionDeadlineMillis());
        assertTrue(session.acceptWav(new byte[]{4, 5}));
        assertFalse(session.timeoutRecognition(autoStopAt + RECOGNITION_MS - 1L));
        assertTrue(session.hasWav());
        assertTrue(session.timeoutRecognition(autoStopAt + RECOGNITION_MS));
        assertTrue(session.hasWav());
    }

    @Test
    public void releaseTimeNotConstructionTimeDefinesRecognitionDeadline() {
        VoiceCaptureSession session = session(11L);
        long releaseAt = NOW + 5_000L;
        session.stop(false, releaseAt);
        assertEquals(releaseAt + RECOGNITION_MS, session.recognitionDeadlineMillis());
        assertTrue(session.acceptWav(new byte[]{6}));
        assertTrue(session.beginUpload("up0-1", "msg"));
        assertFalse(session.timeoutRecognition(releaseAt + RECOGNITION_MS - 1L));
        assertTrue(session.hasWav());
        assertTrue(session.timeoutRecognition(releaseAt + RECOGNITION_MS));
        assertTrue(session.hasWav());
        assertEquals("", session.transcript());
    }

    @Test
    public void uploadFailureEndsTicketButKeepsCapturedAudioForDebugOrFallback() {
        VoiceCaptureSession session = session(8L);
        session.stop(false, NOW + 1L);
        byte[] wav = {1, 2, 3};
        session.acceptWav(wav);
        session.beginUpload("up0-1", "msg");
        session.markUploadFailed();
        assertEquals(VoiceCaptureSession.Phase.FAILED, session.phase());
        assertTrue(session.uploadFailed());
        assertArrayEquals(wav, session.wav());
        assertFalse(session.cancel());
    }

    @Test
    public void deliveredTicketIgnoresLateCancellation() {
        VoiceCaptureSession session = session(9L);
        session.stop(false, NOW + 1L);
        session.acceptWav(new byte[]{1});
        session.beginUpload("up0-1", "msg");
        session.markDelivered();
        assertEquals(VoiceCaptureSession.Phase.DELIVERED, session.phase());
        assertFalse(session.cancel());
    }
}
