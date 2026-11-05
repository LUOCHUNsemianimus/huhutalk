package com.huhutalk.common.voice;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 玩家 WAV 上传协议：严格字段、块 shape、块组装、重复/篡改/取消边界。
 */
public class VoiceUploadProtocolTest {

    private static final String WORLD = "8c7b5a6d-1111-2222-3333-444455556666";
    private static final String REQ = "up-1";
    private static final String MSG = "voice-msg-1";
    private static final String MAID = "maid_alpha";

    @Test
    public void beginRoundTripsWithoutBase64OrClientDirection() {
        byte[] audio = new byte[100];
        String hash = VoiceUploadProtocol.sha256Hex(audio);
        VoiceUploadProtocol.Metadata begin = VoiceUploadProtocol.begin(
                REQ, MSG, MAID, hash, audio.length, 1_000, true, false);
        String json = begin.toJson();
        VoiceUploadProtocol.Metadata decoded = VoiceUploadProtocol.decodeJson(json);

        assertEquals(VoiceUploadProtocol.Operation.BEGIN, decoded.operation());
        assertEquals(REQ, decoded.requestId());
        assertEquals(MSG, decoded.messageId());
        assertEquals(MAID, decoded.maidStableId());
        assertEquals(hash, decoded.contentHash());
        assertEquals(audio.length, decoded.byteSize());
        assertEquals(1_000, decoded.durationMillis());
        assertTrue(decoded.bubbleMute());
        assertFalse(decoded.chatBannerMute());
        assertFalse(json.contains("base64"));
        assertFalse(json.contains("isPlayer"));
        begin.validateData(null);
    }

    @Test
    public void beginRejectsOutOfBoundsAndInvalidShape() {
        String hash = VoiceUploadProtocol.sha256Hex(new byte[1]);
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, MSG, MAID, hash, 0, 1_000,
                false, false));
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, MSG, MAID, hash,
                VoiceUploadProtocol.MAX_AUDIO_BYTES + 1, 1_000, false, false));
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, MSG, MAID, hash, 1, 0,
                false, false));
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, MSG, MAID, hash, 1, 20_001,
                false, false));
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, MSG, MAID,
                hash.toUpperCase(), 1, 1_000, false, false));
        assertRejected(() -> VoiceUploadProtocol.begin("../req", MSG, MAID, hash, 1,
                1_000, false, false));
        assertRejected(() -> VoiceUploadProtocol.begin(REQ, "CON", MAID, hash, 1,
                1_000, false, false));
        VoiceUploadProtocol.Metadata begin = VoiceUploadProtocol.begin(
                REQ, MSG, MAID, hash, 1, 1_000, false, false);
        assertRejected(() -> begin.validateData(new byte[1]));
    }

    @Test
    public void decodeRejectsUnknownEnumIntegerAndExtraFields() {
        String hash = VoiceUploadProtocol.sha256Hex(new byte[1]);
        String json = VoiceUploadProtocol.begin(REQ, MSG, MAID, hash, 1, 1_000,
                false, false).toJson();
        assertRejected(() -> VoiceUploadProtocol.decodeJson(
                json.replace("\"BEGIN\"", "\"DELETE\"")));
        assertRejected(() -> VoiceUploadProtocol.decodeJson(
                json.replace("\"byteSize\":1", "\"byteSize\":\"1\"")));
        assertRejected(() -> VoiceUploadProtocol.decodeJson(
                json.replace("\"durationMillis\":1000", "\"durationMillis\":1.5")));
        assertRejected(() -> VoiceUploadProtocol.decodeJson(
                json.substring(0, json.length() - 1) + ",\"extra\":1}"));
        assertRejected(() -> VoiceUploadProtocol.decodeJson("null"));
        assertRejected(() -> VoiceUploadProtocol.decodeJson(""));
    }

    @Test
    public void chunkAndCommitShapeAreStrict() {
        VoiceUploadProtocol.Metadata chunk = VoiceUploadProtocol.chunk(REQ, MSG, MAID, 0, 2);
        assertEquals(VoiceUploadProtocol.Operation.CHUNK, chunk.operation());
        assertRejected(() -> chunk.validateData(null));
        assertRejected(() -> chunk.validateData(new byte[0]));
        assertRejected(() -> chunk.validateData(
                new byte[VoiceUploadProtocol.MAX_CHUNK_BYTES + 1]));
        chunk.validateData(new byte[1]);

        VoiceUploadProtocol.Metadata commit = VoiceUploadProtocol.commit(REQ, MSG, MAID, "");
        assertEquals("", commit.transcript());
        assertEquals("", VoiceUploadProtocol.decodeJson(commit.toJson()).transcript());
        commit.validateData(null);
        assertRejected(() -> VoiceUploadProtocol.commit(REQ, MSG, MAID,
                "x".repeat(VoiceUploadProtocol.MAX_TRANSCRIPT_CHARS + 1)));
        assertEquals("ok", VoiceUploadProtocol.commit(REQ, MSG, MAID, "ok").transcript());
    }

    @Test
    public void cancelRoundTrips() {
        VoiceUploadProtocol.Metadata cancel = VoiceUploadProtocol.cancel(REQ, MSG, MAID);
        VoiceUploadProtocol.Metadata decoded =
                VoiceUploadProtocol.decodeJson(cancel.toJson());
        assertEquals(VoiceUploadProtocol.Operation.CANCEL, decoded.operation());
        assertRejected(() -> cancel.validateData(new byte[]{1}));
    }

    @Test
    public void assemblerRejectsDifferentDuplicateAndBadHash() {
        byte[] audio = new byte[VoiceUploadProtocol.MAX_CHUNK_BYTES + 100];
        for (int i = 0; i < audio.length; i++) {
            audio[i] = (byte) i;
        }
        String hash = VoiceUploadProtocol.sha256Hex(audio);
        VoiceMessageRef ref = new VoiceMessageRef(MSG, hash, audio.length, 1_000, WORLD);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        int count = VoiceUploadProtocol.chunkCount(audio.length);

        byte[] first = Arrays.copyOfRange(audio, 0, VoiceUploadProtocol.chunkLength(audio.length, 0));
        assertEquals(VoiceChunkAssembler.Result.ACCEPTED,
                assembler.accept(0, count, ref, first));
        assertEquals(VoiceChunkAssembler.Result.DUPLICATE,
                assembler.accept(0, count, ref, first.clone()));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, count, ref, new byte[first.length]));
    }

    @Test
    public void assemblerCompletesOnlyWhenHashMatches() {
        byte[] audio = new byte[50];
        audio[0] = 7;
        String hash = VoiceUploadProtocol.sha256Hex(audio);
        VoiceMessageRef good = new VoiceMessageRef(MSG, hash, audio.length, 100, WORLD);
        VoiceChunkAssembler goodAssembler = new VoiceChunkAssembler(good);
        int count = VoiceUploadProtocol.chunkCount(audio.length);
        assertEquals(VoiceChunkAssembler.Result.COMPLETE,
                goodAssembler.accept(0, count, good, audio));
        assertTrue(goodAssembler.isComplete());

        byte[] other = audio.clone();
        other[0] = 8;
        VoiceMessageRef badHash = new VoiceMessageRef(MSG, hash, other.length, 100, WORLD);
        VoiceChunkAssembler badAssembler = new VoiceChunkAssembler(badHash);
        assertThrows(IllegalArgumentException.class,
                () -> badAssembler.accept(0, count, badHash, other));
    }

    private static void assertRejected(Runnable action) {
        assertThrows(RuntimeException.class, action::run);
    }
}
