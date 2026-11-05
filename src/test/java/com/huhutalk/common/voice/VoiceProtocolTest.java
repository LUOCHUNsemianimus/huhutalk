package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 语音协议请求/响应、边界与防御复制的纯 JUnit 测试。
 */
public class VoiceProtocolTest {

    private static final String WORLD = "8c7b5a6d-1111-2222-3333-444455556666";
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Test
    public void requestRoundTripsAndCarriesNoIdentityOrPath() {
        VoiceProtocol.Request request = new VoiceProtocol.Request(
                "req-1", "maid_alpha", "msg-1", WORLD,
                VoiceProtocol.Operation.SYNTHESIZE);
        String json = request.toJson();
        VoiceProtocol.Request decoded = VoiceProtocol.Request.decodeJson(json);

        assertEquals("req-1", decoded.requestId());
        assertEquals("maid_alpha", decoded.maidStableId());
        assertEquals("msg-1", decoded.messageId());
        assertEquals(WORLD, decoded.expectedServerWorldId());
        assertEquals(VoiceProtocol.Operation.SYNTHESIZE, decoded.operation());
        assertFalse(json.contains("owner"));
        assertFalse(json.contains("path"));
        assertFalse(json.contains("voiceId"));
    }

    @Test
    public void requestRejectsUnknownFieldsAndEnums() {
        VoiceProtocol.Request request = new VoiceProtocol.Request(
                "req-1", "maid_alpha", "msg-1", WORLD, VoiceProtocol.Operation.READ);
        String json = request.toJson();

        String withOwner = json.substring(0, json.length() - 1)
                + ",\"ownerUuid\":\"" + WORLD + "\"}";
        assertValidation(() -> VoiceProtocol.Request.decodeJson(withOwner));

        String badOperation = json.replace("\"READ\"", "\"DELETE\"");
        assertValidation(() -> VoiceProtocol.Request.decodeJson(badOperation));

        String missingWorld = json.replace("\"expectedServerWorldId\":\"" + WORLD + "\",", "");
        assertValidation(() -> VoiceProtocol.Request.decodeJson(missingWorld));

        assertValidation(() -> VoiceProtocol.Request.decodeJson(
                "{\"schemaVersion\":1,\"requestId\":\"r\",\"maidStableId\":\"m\","
                        + "\"messageId\":\"x\",\"expectedServerWorldId\":\"" + WORLD
                        + "\",\"operation\":\"READ\",\"extra\":1}"));
    }

    @Test
    public void requestRejectsUnsafeIdsAndOversizedJson() {
        assertThrows(IllegalArgumentException.class, () -> new VoiceProtocol.Request(
                "req-1", "../maid", "msg-1", WORLD, VoiceProtocol.Operation.READ));
        assertThrows(IllegalArgumentException.class, () -> new VoiceProtocol.Request(
                "req-1", "maid_alpha", "CON", WORLD, VoiceProtocol.Operation.READ));
        assertThrows(IllegalArgumentException.class, () -> new VoiceProtocol.Request(
                "req-1", "maid_alpha", "msg-1", "", VoiceProtocol.Operation.READ));
        assertValidation(() -> VoiceProtocol.Request.decodeJson(
                "{" + "a".repeat(VoiceProtocol.MAX_REQUEST_BYTES) + "}"));
    }

    @Test
    public void readyRoundTripsWithExactRef() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 50971, 2544L, WORLD);
        VoiceProtocol.Response response = VoiceProtocol.Response.ready(
                "req-1", "maid_alpha", WORLD, "主人，语音消息已经准备好了。", ref);

        VoiceProtocol.Response decoded =
                VoiceProtocol.Response.decodeJson(response.toJson());

        assertEquals(VoiceProtocol.Status.READY, decoded.status());
        assertEquals("主人，语音消息已经准备好了。", decoded.text());
        assertNotNull(decoded.ref());
        assertEquals("msg-1", decoded.ref().messageId());
        assertEquals(HASH, decoded.ref().contentHash());
        assertEquals(50971, decoded.ref().byteSize());
        assertEquals(2544L, decoded.ref().durationMillis());
        assertEquals(WORLD, decoded.ref().serverWorldId());
        assertEquals(0, decoded.data().length);
    }

    @Test
    public void chunkBoundaryRoundTripsWithoutBase64InJson() {
        int total = VoiceProtocol.MAX_AUDIO_BYTES;
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, total, 120_000L, WORLD);
        int lastIndex = VoiceProtocol.MAX_CHUNKS - 1;
        int lastLength = VoiceProtocol.chunkLength(total, lastIndex);
        assertEquals(8192, lastLength);
        assertEquals(86, VoiceProtocol.MAX_CHUNKS);

        byte[] data = new byte[lastLength];
        data[0] = 42;
        VoiceProtocol.Response chunk = VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, lastIndex, VoiceProtocol.MAX_CHUNKS, data);
        String metadata = chunk.toJson();

        assertFalse(metadata.contains("\"data\":"));
        assertTrue(metadata.contains("\"dataLength\":" + lastLength));
        assertTrue(metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= VoiceProtocol.MAX_RESPONSE_METADATA_BYTES);

        byte[] packetData = chunk.data();
        VoiceProtocol.Response decoded = VoiceProtocol.Response.decodeJson(metadata, packetData);
        assertEquals(VoiceProtocol.Status.CHUNK, decoded.status());
        assertEquals(lastIndex, decoded.chunkIndex());
        assertEquals(VoiceProtocol.MAX_CHUNKS, decoded.chunkCount());
        assertArrayEquals(data, decoded.data());
    }

    @Test
    public void chunkRejectsBadIndexCountAndLength() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 50_000, 1000L, WORLD);
        int count = VoiceProtocol.chunkCount(50_000);
        byte[] correct = new byte[VoiceProtocol.chunkLength(50_000, 0)];

        assertValidation(() -> VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, -1, count, correct));
        assertValidation(() -> VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, count, count, correct));
        assertValidation(() -> VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, VoiceProtocol.MAX_CHUNKS + 1, correct));
        assertValidation(() -> VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, count, new byte[correct.length - 1]));
        assertValidation(() -> VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, count,
                new byte[VoiceProtocol.MAX_CHUNK_BYTES + 1]));
    }

    @Test
    public void chunkDecodeRejectsDeclaredLengthMismatch() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 1000, 100L, WORLD);
        byte[] data = new byte[1000];
        VoiceProtocol.Response chunk = VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, 1, data);

        assertValidation(() -> VoiceProtocol.Response.decodeJson(chunk.toJson(), new byte[999]));
        assertEquals(1000, VoiceProtocol.Response.decodeJson(chunk.toJson(), new byte[1000]).data().length);
        com.google.gson.JsonObject malformed = com.google.gson.JsonParser.parseString(chunk.toJson()).getAsJsonObject();
        malformed.addProperty("dataLength", 999);
        assertValidation(() -> VoiceProtocol.Response.decodeJson(malformed.toString(), new byte[1000]));
    }

    @Test
    public void chunkAccessorReturnsDefensiveCopies() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 100, 10L, WORLD);
        byte[] data = new byte[100];
        data[0] = 7;
        VoiceProtocol.Response chunk = VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, 1, data);

        data[0] = 9;
        assertEquals(7, chunk.data()[0]);

        byte[] returned = chunk.data();
        returned[0] = 11;
        assertEquals(7, chunk.data()[0]);
    }

    @Test
    public void readyAllowsEmptyTextButNotNullOrOversized() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 100, 1000L, WORLD);
        VoiceProtocol.Response empty = VoiceProtocol.Response.ready(
                "req-1", "maid_alpha", WORLD, "", ref);
        VoiceProtocol.Response decoded = VoiceProtocol.Response.decodeJson(empty.toJson());
        assertEquals(VoiceProtocol.Status.READY, decoded.status());
        assertEquals("", decoded.text());
        assertEquals(ref, decoded.ref());
        assertEquals(0, decoded.data().length);

        assertValidation(() -> new VoiceProtocol.Response(
                "req-1", "maid_alpha", "msg-1", WORLD, VoiceProtocol.Status.READY,
                null, null, ref, -1, 0, null));
        assertValidation(() -> VoiceProtocol.Response.ready(
                "req-1", "maid_alpha", WORLD, "x".repeat(VoiceProtocol.MAX_TEXT_CHARS + 1), ref));
    }

    @Test
    public void errorUsesFixedCodesOnly() {
        VoiceProtocol.Response error = VoiceProtocol.Response.error(
                "req-1", "maid_alpha", "msg-1", WORLD,
                VoiceProtocol.ErrorCode.NO_PERMISSION);
        VoiceProtocol.Response decoded = VoiceProtocol.Response.decodeJson(error.toJson());
        assertEquals(VoiceProtocol.Status.ERROR, decoded.status());
        assertEquals(VoiceProtocol.ErrorCode.NO_PERMISSION, decoded.error());

        String json = error.toJson().replace("\"NO_PERMISSION\"", "\"LEAKED_KEY\"");
        assertValidation(() -> VoiceProtocol.Response.decodeJson(json));
    }

    @Test
    public void responseRejectsInconsistentStatusFields() {
        VoiceMessageRef ref = new VoiceMessageRef("msg-1", HASH, 100, 10L, WORLD);

        assertValidation(() -> new VoiceProtocol.Response(
                "req-1", "maid_alpha", "msg-1", WORLD, VoiceProtocol.Status.READY,
                null, "text", null, -1, 0, null));
        assertValidation(() -> new VoiceProtocol.Response(
                "req-1", "maid_alpha", "msg-1", WORLD, VoiceProtocol.Status.GENERATING,
                null, "text", null, -1, 0, null));
        assertValidation(() -> new VoiceProtocol.Response(
                "req-1", "maid_alpha", "msg-1", WORLD, VoiceProtocol.Status.ERROR,
                null, null, null, -1, 0, null));

        VoiceProtocol.Response chunk = VoiceProtocol.Response.chunk(
                "req-1", "maid_alpha", WORLD, ref, 0, 1, new byte[100]);
        String withChunkField = chunk.toJson().replace("\"status\":\"CHUNK\"",
                "\"status\":\"READY\"");
        assertValidation(() -> VoiceProtocol.Response.decodeJson(withChunkField));
    }

    @Test
    public void voiceRefRejectsOutOfBoundsValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("msg-1", HASH, 0, 10L, WORLD));
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("msg-1", HASH, VoiceMessageRef.MAX_AUDIO_BYTES + 1,
                        10L, WORLD));
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("msg-1", HASH, 100, 0L, WORLD));
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("msg-1", HASH, 100,
                        VoiceMessageRef.MAX_DURATION_MILLIS + 1L, WORLD));
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("msg-1", HASH.toUpperCase(), 100, 10L, WORLD));
        assertThrows(IllegalArgumentException.class,
                () -> new VoiceMessageRef("../msg", HASH, 100, 10L, WORLD));
    }

    @Test
    public void chunkHelpersCoverOneByteAndMaximumAudio() {
        assertEquals(1, VoiceProtocol.chunkCount(1));
        assertEquals(1, VoiceProtocol.chunkLength(1, 0));
        assertEquals(1, VoiceProtocol.chunkCount(VoiceProtocol.MAX_CHUNK_BYTES));
        assertEquals(2, VoiceProtocol.chunkCount(VoiceProtocol.MAX_CHUNK_BYTES + 1));
        assertEquals(VoiceProtocol.MAX_CHUNKS, VoiceProtocol.chunkCount(VoiceProtocol.MAX_AUDIO_BYTES));
        assertValidation(() -> VoiceProtocol.chunkCount(0));
        assertValidation(() -> VoiceProtocol.chunkCount(VoiceProtocol.MAX_AUDIO_BYTES + 1));
        assertValidation(() -> VoiceProtocol.chunkLength(100, 1));
    }

    private static void assertValidation(Runnable action) {
        VoiceException exception = assertThrows(VoiceException.class, action::run);
        assertEquals(VoiceException.Code.VALIDATION, exception.code());
    }
}
