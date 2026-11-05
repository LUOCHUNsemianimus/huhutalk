package com.huhutalk.common.voice;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：通话阶段与 expectedTurn 的过期判定。 */
public class VoiceCallStateTest {

    @Test
    public void expectedTurnMatchesOnlyExactNonNegativeTurn() {
        assertTrue(VoiceCallState.expectedTurnMatches(0, 0));
        assertTrue(VoiceCallState.expectedTurnMatches(3, 3));
        assertFalse(VoiceCallState.expectedTurnMatches(3, 2));
        assertFalse(VoiceCallState.expectedTurnMatches(0, 1));
        assertFalse(VoiceCallState.expectedTurnMatches(-1, -1));
        assertFalse(VoiceCallState.expectedTurnMatches(1, -1));
    }

    @Test
    public void onlyListeningAcceptsTranscript() {
        assertTrue(VoiceCallState.acceptsTranscript(VoiceCallState.Phase.LISTENING));
        assertFalse(VoiceCallState.acceptsTranscript(VoiceCallState.Phase.THINKING));
        assertFalse(VoiceCallState.acceptsTranscript(VoiceCallState.Phase.SYNTHESIZING));
        assertFalse(VoiceCallState.acceptsTranscript(VoiceCallState.Phase.SPEAKING));
        assertFalse(VoiceCallState.acceptsTranscript(null));
    }

    @Test
    public void transitionsStayWithinHalfDuplexRound() {
        assertTrue(VoiceCallState.canTransition(
                VoiceCallState.Phase.LISTENING, VoiceCallState.Phase.THINKING));
        assertTrue(VoiceCallState.canTransition(
                VoiceCallState.Phase.THINKING, VoiceCallState.Phase.SYNTHESIZING));
        assertTrue(VoiceCallState.canTransition(
                VoiceCallState.Phase.SYNTHESIZING, VoiceCallState.Phase.SPEAKING));
        assertTrue(VoiceCallState.canTransition(
                VoiceCallState.Phase.SPEAKING, VoiceCallState.Phase.LISTENING));
        assertFalse(VoiceCallState.canTransition(
                VoiceCallState.Phase.LISTENING, VoiceCallState.Phase.SPEAKING));
        assertFalse(VoiceCallState.canTransition(null, VoiceCallState.Phase.LISTENING));
    }
}
