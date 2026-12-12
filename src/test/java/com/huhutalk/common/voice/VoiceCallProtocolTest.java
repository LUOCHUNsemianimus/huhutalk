package com.huhutalk.common.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huhutalk.core.voice.VoiceException;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 纯 JUnit：语音通话请求/响应的 turn、shape、边界与音频分块校验。 */
public class VoiceCallProtocolTest {

    private static final String NONCE = UUID.randomUUID().toString();
    private static final String CALL = UUID.randomUUID().toString();
    private static final String MAID = "maid-stable-1";

    @Test
    public void transcriptAndInterruptCarryInitialTurnZero() {
        VoiceCallProtocol.Request transcript =
                VoiceCallProtocol.Request.transcript(NONCE, CALL, MAID, 0, "你好");
        assertEquals(0, transcript.turn());
        VoiceCallProtocol.Request decodedTranscript =
                VoiceCallProtocol.Request.decodeJson(transcript.toJson());
        assertEquals(VoiceCallProtocol.Operation.TRANSCRIPT, decodedTranscript.op());
        assertEquals(0, decodedTranscript.turn());
        assertEquals("你好", decodedTranscript.text());

        VoiceCallProtocol.Request interrupt =
                VoiceCallProtocol.Request.interrupt(NONCE, CALL, MAID, 0);
        assertEquals(0, interrupt.turn());
        VoiceCallProtocol.Request decodedInterrupt =
                VoiceCallProtocol.Request.decodeJson(interrupt.toJson());
        assertEquals(VoiceCallProtocol.Operation.INTERRUPT, decodedInterrupt.op());
        assertEquals(0, decodedInterrupt.turn());
    }

    @Test
    public void transcriptAndInterruptWithoutExpectedTurnAreRejected() {
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.transcript(NONCE, CALL, MAID, -1, "你好"));
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.interrupt(NONCE, CALL, MAID, -1));

        // 线上旧包没有 turn 字段时同样必须拒绝，而不是默认成当前轮。
        JsonObject missingTurn = JsonParser.parseString(
                VoiceCallProtocol.Request.transcript(NONCE, CALL, MAID, 0, "你好").toJson())
                .getAsJsonObject();
        missingTurn.remove("turn");
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.decodeJson(missingTurn.toString()));
    }

    @Test
    public void playedStillRequiresPositiveTurnAndDialHasNoTurn() {
        assertEquals(-1, VoiceCallProtocol.Request.dial(NONCE, MAID).turn());
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.played(NONCE, CALL, MAID, 0, 0));
        assertEquals(1, VoiceCallProtocol.Request.played(NONCE, CALL, MAID, 1, 0).turn());
    }

    @Test
    public void invalidNonceAndCallIdShapesAreRejected() {
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.heartbeat("not-a-uuid", CALL, MAID));
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.heartbeat(NONCE, "not-a-uuid", MAID));
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.dial(NONCE, "bad id with spaces"));
    }

    @Test
    public void unknownFieldAndOversizedTranscriptAreRejected() {
        JsonObject extra = JsonParser.parseString(
                VoiceCallProtocol.Request.transcript(NONCE, CALL, MAID, 0, "你好").toJson())
                .getAsJsonObject();
        extra.addProperty("owner", "someone");
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Request.decodeJson(extra.toString()));
        assertThrows(VoiceException.class, () -> VoiceCallProtocol.Request.transcript(
                NONCE, CALL, MAID, 0, "x".repeat(
                        VoiceCallProtocol.MAX_TRANSCRIPT_CHARS + 1)));
    }

    @Test
    public void stateAndAudioChunkRoundTripWithStrictShape() {
        VoiceMessageRef ref = new VoiceMessageRef("call-1-1-0",
                "a".repeat(64), 4, 1000L, CALL);
        VoiceCallProtocol.Response state = VoiceCallProtocol.Response.state(
                NONCE, CALL, MAID, VoiceCallState.Phase.SPEAKING, false, 1, 0, null, ref);
        VoiceCallProtocol.Response decodedState =
                VoiceCallProtocol.Response.decodeJson(state.toJson(), null);
        assertEquals(VoiceCallProtocol.Type.STATE, decodedState.type());
        assertEquals(VoiceCallState.Phase.SPEAKING, decodedState.phase());
        assertEquals(ref, decodedState.ref());
        assertArrayEquals(new byte[0], decodedState.data());

        byte[] audio = {1, 2, 3, 4};
        VoiceCallProtocol.Response chunk = VoiceCallProtocol.Response.audioChunk(
                NONCE, CALL, MAID, ref, 1, 0, 0, 1, audio);
        VoiceCallProtocol.Response decodedChunk =
                VoiceCallProtocol.Response.decodeJson(chunk.toJson(), chunk.data());
        assertEquals(VoiceCallProtocol.Type.AUDIO_CHUNK, decodedChunk.type());
        assertEquals(0, decodedChunk.index());
        assertEquals(1, decodedChunk.count());
        assertArrayEquals(audio, decodedChunk.data());

        // 非音频响应不得携带 binary。
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Response.decodeJson(state.toJson(), audio));
    }

    @Test
    public void gestureExpressionRoundTripsOnSpeakingStateWithRef() {
        VoiceMessageRef ref = new VoiceMessageRef("call-1-1-0",
                "b".repeat(64), 4, 1000L, CALL);
        for (VoiceExpression.Visual gesture : new VoiceExpression.Visual[] {
                VoiceExpression.Visual.NOD, VoiceExpression.Visual.SHAKE,
                VoiceExpression.Visual.WAVE, VoiceExpression.Visual.SHRUG,
                VoiceExpression.Visual.POINT, VoiceExpression.Visual.YAWN,
                VoiceExpression.Visual.SQUINT_LEAN, VoiceExpression.Visual.WINK, VoiceExpression.Visual.KISS}) {
            VoiceCallProtocol.Response state = VoiceCallProtocol.Response.state(
                    NONCE, CALL, MAID, VoiceCallState.Phase.SPEAKING, false, 1, 0,
                    null, ref, gesture);
            VoiceCallProtocol.Response decoded =
                    VoiceCallProtocol.Response.decodeJson(state.toJson(), null);
            assertEquals(gesture, decoded.expression());
            assertEquals(VoiceCallState.Phase.SPEAKING, decoded.phase());
        }

        // 手势 ID 仍占用同一个 wire 字符串通道；未知值按无表情回退，不改变旧包。
        VoiceCallProtocol.Response unknown = VoiceCallProtocol.Response.state(
                NONCE, CALL, MAID, VoiceCallState.Phase.SPEAKING, false, 1, 0,
                null, ref);
        JsonObject json = JsonParser.parseString(unknown.toJson()).getAsJsonObject();
        json.addProperty("expression", "future_gesture");
        VoiceCallProtocol.Response decodedUnknown =
                VoiceCallProtocol.Response.decodeJson(json.toString(), null);
        assertNull(decodedUnknown.expression());

        // 非 SPEAKING 状态仍不得携带任何表情/手势。
        assertThrows(VoiceException.class,
                () -> VoiceCallProtocol.Response.state(NONCE, CALL, MAID,
                        VoiceCallState.Phase.LISTENING, false, 1, 0, null, null,
                        VoiceExpression.Visual.WAVE));
    }

    @Test
    public void errorCarriesOnlyFixedCodeAndNoText() {
        VoiceCallProtocol.Response error = VoiceCallProtocol.Response.error(
                NONCE, CALL, MAID, VoiceCallProtocol.ErrorCode.STALE_TURN);
        VoiceCallProtocol.Response decoded =
                VoiceCallProtocol.Response.decodeJson(error.toJson(), null);
        assertEquals(VoiceCallProtocol.Type.ERROR, decoded.type());
        assertEquals(VoiceCallProtocol.ErrorCode.STALE_TURN, decoded.errorCode());
        assertNull(decoded.text());
        assertTrue(decoded.toString().contains("STALE_TURN"));
    }
}
