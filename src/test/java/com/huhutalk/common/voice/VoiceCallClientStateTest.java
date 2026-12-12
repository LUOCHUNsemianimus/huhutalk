package com.huhutalk.common.voice;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：客户端 call epoch、turn/part、重复块与取消后不复活。 */
public class VoiceCallClientStateTest {

    private static final String NONCE = UUID.randomUUID().toString();
    private static final String CALL = UUID.randomUUID().toString();
    private static final String MAID = "maid-stable-1";

    @Test
    public void firstStateBindsCallIdAndRepeatedStateIsDuplicate() {
        VoiceCallClientState state = new VoiceCallClientState();
        assertTrue(state.begin(7L, NONCE, MAID));
        assertEquals(VoiceCallClientState.Accept.ACCEPTED, state.acceptState(
                7L, NONCE, CALL, MAID, 0, 0, VoiceCallState.Phase.LISTENING, false));
        assertEquals(VoiceCallClientState.Status.ACTIVE, state.status());
        assertEquals(CALL, state.callId());
        assertEquals(VoiceCallClientState.Accept.DUPLICATE, state.acceptState(
                7L, NONCE, CALL, MAID, 0, 0, VoiceCallState.Phase.LISTENING, false));
    }

    @Test
    public void lateEpochTurnAndPartAreStale() {
        VoiceCallClientState state = new VoiceCallClientState();
        state.begin(1L, NONCE, MAID);
        assertEquals(VoiceCallClientState.Accept.ACCEPTED, state.acceptState(
                1L, NONCE, CALL, MAID, 1, 0, VoiceCallState.Phase.SPEAKING, false));
        assertEquals(VoiceCallClientState.Accept.ACCEPTED, state.acceptState(
                1L, NONCE, CALL, MAID, 1, 1, VoiceCallState.Phase.SPEAKING, false));
        assertEquals(VoiceCallClientState.Accept.STALE, state.acceptState(
                1L, NONCE, CALL, MAID, 1, 0, VoiceCallState.Phase.SPEAKING, false));
        assertEquals(VoiceCallClientState.Accept.STALE, state.acceptState(
                1L, NONCE, CALL, MAID, 0, 0, VoiceCallState.Phase.LISTENING, false));
        assertEquals(VoiceCallClientState.Accept.STALE, state.acceptState(
                2L, NONCE, CALL, MAID, 1, 1, VoiceCallState.Phase.SPEAKING, false));
    }

    @Test
    public void duplicateChunksAndAlreadyPlayedPieceAreRejected() {
        VoiceCallClientState state = new VoiceCallClientState();
        state.begin(3L, NONCE, MAID);
        state.acceptState(3L, NONCE, CALL, MAID, 1, 0,
                VoiceCallState.Phase.SPEAKING, false);
        VoiceMessageRef ref = new VoiceMessageRef("call-1-1-0", "a".repeat(64),
                4, 1000L, CALL);
        assertTrue(state.acceptAudio(3L, NONCE, CALL, MAID, 1, 0, ref));
        assertTrue(state.canPlay(1, 0));
        assertTrue(state.markPlayed(1, 0));
        assertFalse(state.canPlay(1, 0));
        assertFalse(state.acceptAudio(3L, NONCE, CALL, MAID, 1, 0, ref));
        assertFalse(state.markPlayed(1, 0));
    }

    @Test
    public void resetAndNewNonceCannotBeRevivedByOldPackets() {
        VoiceCallClientState state = new VoiceCallClientState();
        state.begin(4L, NONCE, MAID);
        state.acceptState(4L, NONCE, CALL, MAID, 0, 0,
                VoiceCallState.Phase.LISTENING, false);
        state.reset();
        assertEquals(VoiceCallClientState.Accept.STALE, state.acceptState(
                4L, NONCE, CALL, MAID, 0, 0, VoiceCallState.Phase.LISTENING, false));

        String nextNonce = UUID.randomUUID().toString();
        state.begin(4L, nextNonce, MAID);
        assertEquals(VoiceCallClientState.Accept.STALE, state.acceptState(
                4L, NONCE, CALL, MAID, 0, 0, VoiceCallState.Phase.LISTENING, false));
    }

    @Test
    public void muteStateUpdateOfPlayedPieceCannotAllowReplay() {
        VoiceCallClientState state = new VoiceCallClientState();
        state.begin(5L, NONCE, MAID);
        assertEquals(VoiceCallClientState.Accept.ACCEPTED, state.acceptState(
                5L, NONCE, CALL, MAID, 2, 0, VoiceCallState.Phase.SPEAKING, false));
        VoiceMessageRef ref = new VoiceMessageRef("call-2-0", "b".repeat(64),
                3, 1200L, CALL);
        assertTrue(state.acceptAudio(5L, NONCE, CALL, MAID, 2, 0, ref));
        assertTrue(state.canPlay(2, 0));
        assertTrue(state.markPlayed(2, 0));

        // 同 turn/part 的 mute STATE 更新不是 duplicate，但已播放 piece 仍不能重开播放。
        assertEquals(VoiceCallClientState.Accept.ACCEPTED, state.acceptState(
                5L, NONCE, CALL, MAID, 2, 0, VoiceCallState.Phase.SPEAKING, true));
        assertEquals(VoiceCallClientState.Status.ACTIVE, state.status());
        assertTrue(state.muted());
        assertFalse(state.canPlay(2, 0));
        assertFalse(state.acceptAudio(5L, NONCE, CALL, MAID, 2, 0, ref));
        assertFalse(state.markPlayed(2, 0));
    }
}
