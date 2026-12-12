package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：采集 token 代次、PREPARING 忙态与旧 token 不可清除新采集。 */
public class VoiceCallCaptureStateTest {

    @Test
    public void beginOnlyWhenIdleAndPrepareRecognizeRequireCurrentToken() {
        VoiceCallCaptureState state = new VoiceCallCaptureState();
        assertEquals(VoiceCallCaptureState.Phase.IDLE, state.phase());
        assertFalse(state.isBusy());

        long token = state.begin();
        assertTrue(token > 0L);
        assertEquals(VoiceCallCaptureState.Phase.CAPTURING, state.phase());
        assertTrue(state.isBusy());
        assertEquals(0L, state.begin());

        assertFalse(state.recognize(token));
        assertTrue(state.prepare(token));
        assertEquals(VoiceCallCaptureState.Phase.PREPARING, state.phase());
        assertFalse(state.prepare(token));
        assertTrue(state.recognize(token));
        assertEquals(VoiceCallCaptureState.Phase.RECOGNIZING, state.phase());
        assertFalse(state.recognize(token));

        assertTrue(state.finish(token));
        assertEquals(VoiceCallCaptureState.Phase.IDLE, state.phase());
        assertFalse(state.isBusy());
        assertFalse(state.finish(token));
    }

    @Test
    public void preparingIsBusyAndOldTokenCannotClearNewCapture() {
        VoiceCallCaptureState state = new VoiceCallCaptureState();
        long oldToken = state.begin();
        assertTrue(state.prepare(oldToken));
        // VAD 完成到 STT 开始之间必须保持 busy。
        assertTrue(state.isBusy());
        assertEquals(VoiceCallCaptureState.Phase.PREPARING, state.phase());

        assertTrue(state.cancel(oldToken));
        long newToken = state.begin();
        assertTrue(newToken > oldToken);

        // 旧 worker/finally/识别回调持旧 token，不能推进或清除新 job。
        assertFalse(state.prepare(oldToken));
        assertFalse(state.recognize(oldToken));
        assertFalse(state.finish(oldToken));
        assertFalse(state.cancel(oldToken));
        assertTrue(state.isCurrent(newToken));
        assertEquals(VoiceCallCaptureState.Phase.CAPTURING, state.phase());

        assertTrue(state.prepare(newToken));
        assertEquals(VoiceCallCaptureState.Phase.PREPARING, state.phase());
    }

    @Test
    public void cancelIsIdempotentAndDoesNotAffectIdle() {
        VoiceCallCaptureState state = new VoiceCallCaptureState();
        assertFalse(state.cancel());
        long token = state.begin();
        assertTrue(state.cancel(token));
        assertFalse(state.cancel(token));
        assertFalse(state.cancel());
        assertFalse(state.isCurrent(token));
        assertEquals(VoiceCallCaptureState.Phase.IDLE, state.phase());
    }
}
