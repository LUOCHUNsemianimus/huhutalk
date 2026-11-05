package com.huhutalk.common.voice;

import com.huhutalk.core.voice.VoiceException;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 语音设置协议：逐 op 白名单、类型/长度/整数边界、未知字段、安全快照和 key 不泄漏。
 */
public class VoiceSettingsProtocolTest {

    private static final String REQ = "set-1";
    private static final String MAID = "maid_alpha";
    private static final String HASH = VoiceUploadProtocol.sha256Hex(new byte[]{1, 2, 3});
    private static final String WORLD = "8c7b5a6d-1111-2222-3333-444455556666";
    private static final String SECRET = "sk-super-secret-value-1234567890";

    @Test
    public void requestIdNonceIsRandomAndSafe() {
        String first = VoiceSettingsProtocol.newRequestId();
        String second = VoiceSettingsProtocol.newRequestId();
        assertNotEquals(first, second);
        assertEquals(32, first.length());
        assertTrue(VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.cancel(first).toJson()).requestId().equals(first));
    }

    @Test
    public void snapshotAndPreviewAllowNullMaidAndRoundTrip() {
        String snapshotJson = VoiceSettingsProtocol.snapshot(REQ, null).toJson();
        VoiceSettingsProtocol.Request snapshot =
                VoiceSettingsProtocol.Request.decodeJson(snapshotJson);
        assertEquals(VoiceSettingsProtocol.Operation.SNAPSHOT, snapshot.operation());
        assertNull(snapshot.maidId());
        assertNull(snapshot.voiceId());

        VoiceSettingsProtocol.Request withMaid =
                VoiceSettingsProtocol.Request.decodeJson(
                        VoiceSettingsProtocol.snapshot(REQ, MAID).toJson());
        assertEquals(MAID, withMaid.maidId());

        VoiceSettingsProtocol.Request preview = VoiceSettingsProtocol.preview(
                REQ, null, "voice-1", "hello preview text");
        VoiceSettingsProtocol.Request decoded =
                VoiceSettingsProtocol.Request.decodeJson(preview.toJson());
        assertEquals(VoiceSettingsProtocol.Operation.PREVIEW, decoded.operation());
        assertNull(decoded.maidId());
        assertEquals("voice-1", decoded.voiceId());
        assertEquals("hello preview text", decoded.text());
    }

    @Test
    public void requestJsonIsDefensiveAndAllOperationsRoundTrip() {
        VoiceSettingsProtocol.Request setMaid =
                VoiceSettingsProtocol.Request.decodeJson(
                        VoiceSettingsProtocol.setMaid(REQ, MAID, "voice-1").toJson());
        assertEquals(MAID, setMaid.maidId());
        assertEquals("voice-1", setMaid.voiceId());
        setMaid.json().addProperty("extra", "x");
        assertFalse(setMaid.toJson().contains("extra"));

        VoiceSettingsProtocol.Request chunk = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.cloneChunk(REQ, 1, 3).toJson());
        assertEquals(1, chunk.chunkIndex());
        assertEquals(3, chunk.chunkCount());
        chunk.validateData(new byte[1]);

        assertEquals(VoiceSettingsProtocol.Operation.CLONE_COMMIT,
                VoiceSettingsProtocol.Request.decodeJson(
                        VoiceSettingsProtocol.cloneCommit(REQ).toJson()).operation());
        assertEquals(VoiceSettingsProtocol.Operation.CANCEL,
                VoiceSettingsProtocol.Request.decodeJson(
                        VoiceSettingsProtocol.cancel(REQ).toJson()).operation());
        assertEquals(VoiceSettingsProtocol.Operation.CLONE_URL,
                VoiceSettingsProtocol.Request.decodeJson(VoiceSettingsProtocol.cloneUrl(
                        REQ, "abc1", "https://example.com/sample.mp3").toJson()).operation());
    }

    @Test
    public void editPlatformIsNullableAndKeyNeverLeaksInToString() {
        VoiceSettingsProtocol.Request request = VoiceSettingsProtocol.editPlatform(
                REQ, VoiceSettingsProtocol.CredentialMode.INDEPENDENT, SECRET, "ws-1", "");
        VoiceSettingsProtocol.Request decoded =
                VoiceSettingsProtocol.Request.decodeJson(request.toJson());
        assertEquals("INDEPENDENT", decoded.mode());
        assertEquals(SECRET, decoded.independentApiKey());
        assertEquals("ws-1", decoded.workspaceId());
        assertEquals("", decoded.defaultVoiceId());
        assertFalse(decoded.toString().contains(SECRET));
        assertFalse(decoded.toString().contains("sk-"));
        assertFalse(request.toString().contains(SECRET));

        VoiceSettingsProtocol.Request keep = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.editPlatform(REQ,
                        VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN,
                        null, null, null).toJson());
        assertNull(keep.independentApiKey());
        assertNull(keep.workspaceId());
        assertNull(keep.defaultVoiceId());
        assertFalse(keep.toJson().contains("independentApiKey"));

        assertRejected(() -> VoiceSettingsProtocol.editPlatform(REQ,
                VoiceSettingsProtocol.CredentialMode.INDEPENDENT, "bad\nkey", null, null));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                request.toJson().replace("\"INDEPENDENT\"", "\"UNKNOWN\"")));
    }

    @Test
    public void designFieldsAreStrict() {
        VoiceSettingsProtocol.Request valid = VoiceSettingsProtocol.design(
                REQ, "voice1", "p", "x".repeat(15));
        assertEquals("voice1", VoiceSettingsProtocol.Request.decodeJson(valid.toJson()).prefix());
        assertEquals(15, VoiceSettingsProtocol.Request.decodeJson(valid.toJson()).previewText().length());

        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "", "p", "x".repeat(15)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "abcdefghijk", "p",
                "x".repeat(15)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "voice_1", "p",
                "x".repeat(15)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "voice1", "", "x".repeat(15)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "voice1",
                "p".repeat(501), "x".repeat(15)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "voice1", "p",
                "x".repeat(14)));
        assertRejected(() -> VoiceSettingsProtocol.design(REQ, "voice1", "p",
                "x".repeat(201)));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                valid.toJson().replace("\"previewText\"", "\"preview\"")));
    }

    @Test
    public void cloneBeginBoundsAndRefForAssembler() {
        VoiceSettingsProtocol.Request begin = VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 50, "mp3", 5_000, 44_100);
        VoiceSettingsProtocol.Request decoded =
                VoiceSettingsProtocol.Request.decodeJson(begin.toJson());
        assertEquals(HASH, decoded.contentHash());
        assertEquals(50, decoded.byteSize());
        assertEquals("mp3", decoded.format());
        assertEquals(5_000, decoded.durationMillis());
        assertEquals(44_100, decoded.sampleRate());
        begin.validateData(null);

        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH.toUpperCase(), 50, "mp3", 5_000, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 0, "mp3", 5_000, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(REQ, "voice1", HASH,
                VoiceSettingsProtocol.MAX_CLONE_AUDIO_BYTES + 1, "mp3", 5_000, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 50, "ogg", 5_000, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 50, "mp3", 4_999, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 50, "mp3", 60_001, 44_100));
        assertRejected(() -> VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", HASH, 50, "mp3", 5_000, 0));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                begin.toJson().replace("\"byteSize\":50", "\"byteSize\":\"50\"")));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                begin.toJson().replace("\"durationMillis\":5000",
                        "\"durationMillis\":5000.5")));

        byte[] audio = new byte[50];
        for (int i = 0; i < audio.length; i++) {
            audio[i] = (byte) i;
        }
        VoiceSettingsProtocol.Request actual = VoiceSettingsProtocol.cloneBegin(
                REQ, "voice1", VoiceUploadProtocol.sha256Hex(audio), audio.length,
                "wav", 10_000, 16_000);
        VoiceMessageRef ref = actual.cloneRef("upload-1", WORLD);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        assertEquals(VoiceChunkAssembler.Result.COMPLETE,
                assembler.accept(0, 1, ref, audio));
        assertTrue(assembler.isComplete());
        assertRejected(() -> VoiceSettingsProtocol.cancel(REQ).cloneRef("upload-1", WORLD));
    }

    @Test
    public void cloneChunkAndBinaryAreBounded() {
        VoiceSettingsProtocol.Request last = VoiceSettingsProtocol.cloneChunk(
                REQ, VoiceSettingsProtocol.MAX_CHUNKS - 1,
                VoiceSettingsProtocol.MAX_CHUNKS);
        last.validateData(new byte[VoiceSettingsProtocol.MAX_BINARY_BYTES]);

        assertRejected(() -> VoiceSettingsProtocol.cloneChunk(
                REQ, 0, 0));
        assertRejected(() -> VoiceSettingsProtocol.cloneChunk(
                REQ, 0, VoiceSettingsProtocol.MAX_CHUNKS + 1));
        assertRejected(() -> VoiceSettingsProtocol.cloneChunk(
                REQ, 1, 1));
        assertRejected(() -> VoiceSettingsProtocol.cloneChunk(
                REQ, -1, 1));
        assertRejected(() -> last.validateData(null));
        assertRejected(() -> last.validateData(new byte[0]));
        assertRejected(() -> last.validateData(
                new byte[VoiceSettingsProtocol.MAX_BINARY_BYTES + 1]));
        assertRejected(() -> VoiceSettingsProtocol.cancel(REQ).validateData(new byte[1]));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                last.toJson().replace("\"chunkIndex\":", "\"chunkIndex\":true,")));
    }

    @Test
    public void cloneUrlRequiresHttpsWithoutUserInfoOrFragment() {
        VoiceSettingsProtocol.Request valid = VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "https://example.com/a.mp3");
        assertEquals("https://example.com/a.mp3",
                VoiceSettingsProtocol.Request.decodeJson(valid.toJson()).url());
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "http://example.com/a.mp3"));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "https://user:pass@example.com/a.mp3"));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "https://example.com/a.mp3#fragment"));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "https://example.com:8443/a.mp3"));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(REQ, "voice1", "not a url"));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice1", "https://example.com/" + "a".repeat(2_048)));
        assertRejected(() -> VoiceSettingsProtocol.cloneUrl(
                REQ, "voice_10", "https://example.com/a.mp3"));
    }

    @Test
    public void unknownFieldsWrongTypesAndOversizeMetadataAreRejected() {
        String json = VoiceSettingsProtocol.snapshot(REQ, MAID).toJson();
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                json.substring(0, json.length() - 1) + ",\"extra\":1}"));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                json.replace("\"SNAPSHOT\"", "\"DELETE\"")));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                json.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\"")));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson("null"));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(""));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                "{\"schemaVersion\":1,\"requestId\":\"r1\",\"operation\":\"CANCEL\""
                        + " ".repeat(VoiceSettingsProtocol.MAX_REQUEST_BYTES) + "}"));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                json.replace("\"maidStableId\"", "\"maidStableId2\"")));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                json.replace("\"maidStableId\":\"maid_alpha\"",
                        "\"maidStableId\":\"../maid\"")));
    }

    @Test
    public void setMaidNeedsMaidAndVoiceIdTypeIsStrict() {
        VoiceSettingsProtocol.Request clear = VoiceSettingsProtocol.setMaid(REQ, MAID, "");
        assertEquals("", VoiceSettingsProtocol.Request.decodeJson(clear.toJson()).voiceId());
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, null, "v"));
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, "../x", "v"));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                clear.toJson().replace("\"voiceId\":\"\"", "\"voiceId\":3")));
    }

    @Test
    public void previewResponseCarriesOnlyBoundedMp3Chunks() {
        byte[] audio = new byte[30_000];
        for (int i = 0; i < audio.length; i++) {
            audio[i] = (byte) (i * 31);
        }
        VoiceMessageRef ref = new VoiceMessageRef("upload-1",
                VoiceUploadProtocol.sha256Hex(audio), audio.length, 10_000, WORLD);
        int count = VoiceProtocol.chunkCount(audio.length);
        int firstLength = VoiceProtocol.chunkLength(audio.length, 0);
        byte[] first = Arrays.copyOfRange(audio, 0, firstLength);

        VoiceSettingsProtocol.Response response = VoiceSettingsProtocol.Response.preview(
                REQ, ref, 0, count, first);
        String metadata = response.toJson();
        assertFalse(metadata.contains("base64"));
        assertTrue(metadata.contains("\"dataLength\":" + firstLength));
        assertFalse(response.toString().contains("upload-1"));
        assertFalse(response.toString().contains("sk-"));

        VoiceSettingsProtocol.Response decoded =
                VoiceSettingsProtocol.Response.decodeJson(metadata, first);
        assertEquals(VoiceSettingsProtocol.Status.PREVIEW, decoded.status());
        assertEquals(count, decoded.chunkCount());
        assertTrue(Arrays.equals(first, decoded.data()));
        decoded.data()[0] = 0;
        assertTrue(Arrays.equals(first, decoded.data()));

        assertRejected(() -> VoiceSettingsProtocol.Response.preview(
                REQ, ref, 0, count, new byte[firstLength + 1]));
        assertRejected(() -> VoiceSettingsProtocol.Response.preview(
                REQ, ref, -1, count, first));
        assertRejected(() -> VoiceSettingsProtocol.Response.decodeJson(metadata,
                new byte[firstLength + 1]));
        assertRejected(() -> VoiceSettingsProtocol.Response.decodeJson(
                metadata.replace("\"chunkCount\":" + count, "\"chunkCount\":-1"), first));
    }

    @Test
    public void errorResponseOnlyCarriesFixedCode() {
        VoiceSettingsProtocol.Response error = VoiceSettingsProtocol.Response.error(
                REQ, VoiceSettingsProtocol.Operation.CLONE_URL, VoiceException.Code.IO);
        String json = error.toJson();
        assertTrue(json.contains("\"error\":\"IO\""));
        assertFalse(json.contains("HTTP"));
        assertFalse(error.toString().contains(SECRET));
        assertEquals(VoiceException.Code.IO,
                VoiceSettingsProtocol.Response.decodeJson(json).error());
        assertEquals(VoiceSettingsProtocol.Status.ERROR,
                VoiceSettingsProtocol.Response.decodeJson(json).status());
        assertRejected(() -> VoiceSettingsProtocol.Response.decodeJson(
                json.replace("\"IO\"", "\"HTTP 500 secret\"")));
    }

    @Test
    public void snapshotSupportsHundredEntriesAndNeverContainsKey() {
        List<VoiceSettingsProtocol.Entry> entries = new ArrayList<>();
        for (int i = 0; i < VoiceSettingsProtocol.MAX_LIBRARY_ENTRIES; i++) {
            entries.add(new VoiceSettingsProtocol.Entry(
                    String.format("voice-%04d", i) + "v".repeat(64),
                    "model-" + "m".repeat(96),
                    "pfx" + i,
                    i % 2 == 0 ? VoiceSettingsProtocol.VoiceKind.DESIGNED
                            : VoiceSettingsProtocol.VoiceKind.CLONED,
                    1_700_000_000_000L + i));
        }
        VoiceSettingsProtocol.Snapshot snapshot = new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.INDEPENDENT, true, "ws-1",
                "voice-0000", "voice-0001", "voice-0002", true, false, entries);
        String snapshotJson = snapshot.toJson();
        assertTrue(snapshotJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= VoiceSettingsProtocol.MAX_RESPONSE_METADATA_BYTES);
        assertFalse(snapshotJson.contains("apiKey"));
        assertFalse(snapshotJson.contains(SECRET));
        assertFalse(snapshot.toString().contains("independentApiKey"));

        VoiceSettingsProtocol.Snapshot decoded =
                VoiceSettingsProtocol.Snapshot.decodeJson(snapshotJson);
        assertEquals(entries.size(), decoded.library().size());
        assertEquals(VoiceSettingsProtocol.CredentialMode.INDEPENDENT,
                decoded.credentialMode());
        assertEquals("voice-0002", decoded.effectiveVoiceId());
        assertEquals(entries.get(99).voiceId(), decoded.library().get(99).voiceId());

        VoiceSettingsProtocol.Response response = VoiceSettingsProtocol.Response.snapshot(
                REQ, snapshot);
        String responseJson = response.toJson();
        assertFalse(responseJson.contains("apiKey"));
        assertFalse(responseJson.contains(SECRET));
        assertFalse(response.toString().contains("library"));
        VoiceSettingsProtocol.Response responseDecoded =
                VoiceSettingsProtocol.Response.decodeJson(responseJson);
        assertEquals(VoiceSettingsProtocol.Status.SNAPSHOT, responseDecoded.status());
        assertEquals(100, responseDecoded.snapshot().library().size());

        assertRejected(() -> VoiceSettingsProtocol.Snapshot.decodeJson(
                snapshotJson.replace("\"credentialMode\":\"INDEPENDENT\"",
                        "\"credentialMode\":\"INDEPENDENT\",\"apiKey\":\"" + SECRET + "\"")));
        assertRejected(() -> VoiceSettingsProtocol.Snapshot.decodeJson(
                snapshotJson.replace("\"canEditMaid\":false", "\"canEditMaid\":\"no\"")));
        List<VoiceSettingsProtocol.Entry> tooMany = new ArrayList<>(entries);
        tooMany.add(entries.get(0));
        assertRejected(() -> new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, false, "", "", "",
                "", false, false, tooMany));
    }

    @Test
    public void ackAndCreatedWithStorageErrorRoundTrip() {
        VoiceSettingsProtocol.Response ack = VoiceSettingsProtocol.Response.ack(
                REQ, VoiceSettingsProtocol.Operation.CLONE_BEGIN);
        String ackJson = ack.toJson();
        VoiceSettingsProtocol.Response decodedAck =
                VoiceSettingsProtocol.Response.decodeJson(ackJson);
        assertEquals(VoiceSettingsProtocol.Status.ACK, decodedAck.status());
        assertFalse(ackJson.contains("\"error\""));
        assertTrue(decodedAck.data().length == 0);
        assertRejected(() -> VoiceSettingsProtocol.Response.decodeJson(
                ackJson.replace("\"status\":\"ACK\"",
                        "\"status\":\"ACK\",\"error\":\"IO\"")));

        VoiceSettingsProtocol.Response created = VoiceSettingsProtocol.Response.created(
                REQ, VoiceSettingsProtocol.Operation.CLONE_COMMIT, "voice-1",
                VoiceException.Code.IO);
        String createdJson = created.toJson();
        assertTrue(createdJson.contains("\"createdId\":\"voice-1\""));
        assertTrue(createdJson.contains("\"error\":\"IO\""));
        VoiceSettingsProtocol.Response decoded = VoiceSettingsProtocol.Response.decodeJson(
                createdJson);
        assertEquals(VoiceSettingsProtocol.Status.CREATED, decoded.status());
        assertEquals("voice-1", decoded.createdId());
        assertEquals(VoiceException.Code.IO, decoded.error());
        assertEquals(VoiceSettingsProtocol.Status.CREATED,
                VoiceSettingsProtocol.Response.decodeJson(
                        VoiceSettingsProtocol.Response.created(REQ,
                                VoiceSettingsProtocol.Operation.DESIGN, "voice-2").toJson())
                        .status());
    }

    @Test
    public void voiceIdUsesSharedVoiceIdsValidationAndWorkspaceIs64() {
        String longest = "v".repeat(VoiceIds.MAX_LENGTH);
        VoiceSettingsProtocol.Request valid = VoiceSettingsProtocol.setMaid(REQ, MAID, longest);
        assertEquals(longest, VoiceSettingsProtocol.Request.decodeJson(valid.toJson()).voiceId());
        assertEquals(longest, VoiceIds.validate(longest));
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, MAID,
                "v".repeat(VoiceIds.MAX_LENGTH + 1)));
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, MAID, "bad id"));
        assertRejected(() -> VoiceSettingsProtocol.preview(REQ, null, "bad/id", "text"));
        assertRejected(() -> VoiceSettingsProtocol.Response.created(REQ,
                VoiceSettingsProtocol.Operation.DESIGN, "bad id"));

        String workspace = "w".repeat(64);
        VoiceSettingsProtocol.Request edit = VoiceSettingsProtocol.editPlatform(REQ,
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, null, workspace, null);
        assertEquals(workspace, VoiceSettingsProtocol.Request.decodeJson(edit.toJson())
                .workspaceId());
        assertRejected(() -> VoiceSettingsProtocol.editPlatform(REQ,
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, null,
                "w".repeat(65), null));
    }

    @Test
    public void instructionFieldsRoundTripAcrossEditSetAndPreview() {
        VoiceSettingsProtocol.Request edit = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.editPlatform(REQ,
                        VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN,
                        null, null, null, "默认温柔\n语速稍慢").toJson());
        assertEquals("默认温柔\n语速稍慢", edit.defaultInstruction());

        VoiceSettingsProtocol.Request oldEdit = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.editPlatform(REQ,
                        VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN,
                        null, null, null).toJson());
        assertNull(oldEdit.defaultInstruction());
        assertFalse(oldEdit.toJson().contains("defaultInstruction"));

        VoiceSettingsProtocol.Request voiceOnly = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.setMaid(REQ, MAID, "voice-1").toJson());
        assertNull(voiceOnly.instruction());
        assertEquals("voice-1", voiceOnly.voiceId());

        VoiceSettingsProtocol.Request instructionOnly = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.setMaid(REQ, MAID, null, "轻声").toJson());
        assertNull(instructionOnly.voiceId());
        assertEquals("轻声", instructionOnly.instruction());

        VoiceSettingsProtocol.Request both = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.setMaid(REQ, MAID, "", "轻声").toJson());
        assertEquals("", both.voiceId());
        assertEquals("轻声", both.instruction());

        VoiceSettingsProtocol.Request preview = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.preview(REQ, MAID, "voice-1", "文本", "试听指令").toJson());
        assertEquals("试听指令", preview.instruction());
        VoiceSettingsProtocol.Request oldPreview = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.preview(REQ, MAID, "voice-1", "文本").toJson());
        assertNull(oldPreview.instruction());
        VoiceSettingsProtocol.Request emptyPreview = VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.preview(REQ, MAID, "voice-1", "文本", "").toJson());
        assertEquals("", emptyPreview.instruction());
    }

    @Test
    public void instructionFieldsEnforceTypeBoundsAndControlChars() {
        String max = "x".repeat(VoiceSettingsProtocol.MAX_INSTRUCTION_CHARS);
        assertEquals(max, VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.editPlatform(REQ,
                        VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN,
                        null, null, null, max).toJson()).defaultInstruction());
        assertRejected(() -> VoiceSettingsProtocol.editPlatform(REQ,
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN,
                null, null, null, max + "x"));
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, MAID, null,
                "bad\u0001instruction"));
        assertRejected(() -> VoiceSettingsProtocol.setMaid(REQ, MAID, null, null));
        assertRejected(() -> VoiceSettingsProtocol.preview(REQ, MAID, "voice-1",
                "文本", "bad\u0000instruction"));
        assertRejected(() -> VoiceSettingsProtocol.Request.decodeJson(
                VoiceSettingsProtocol.setMaid(REQ, MAID, null, "轻声").toJson()
                        .replace("\"instruction\":\"轻声\"", "\"instruction\":3")));
    }

    @Test
    public void snapshotNewInstructionFieldsAreStrictAndBackwardCompatible() {
        List<VoiceSettingsProtocol.Entry> entries = List.of();
        VoiceSettingsProtocol.Snapshot snapshot = new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, false, "",
                "voice-1", "默认温柔", "voice-2", "voice-2", "个人轻声", "个人轻声",
                true, true, entries);
        String json = snapshot.toJson();
        assertFalse(json.contains("apiKey"));
        VoiceSettingsProtocol.Snapshot decoded =
                VoiceSettingsProtocol.Snapshot.decodeJson(json);
        assertEquals("默认温柔", decoded.defaultInstruction());
        assertEquals("个人轻声", decoded.maidInstruction());
        assertEquals("个人轻声", decoded.effectiveInstruction());

        // 旧快照 JSON 缺少三个新字段时按空串解码。
        String oldJson = json.replace(",\"defaultInstruction\":\"默认温柔\"", "")
                .replace(",\"maidInstruction\":\"个人轻声\"", "")
                .replace(",\"effectiveInstruction\":\"个人轻声\"", "");
        VoiceSettingsProtocol.Snapshot old = VoiceSettingsProtocol.Snapshot.decodeJson(oldJson);
        assertEquals("", old.defaultInstruction());
        assertEquals("", old.maidInstruction());
        assertEquals("", old.effectiveInstruction());

        VoiceSettingsProtocol.Snapshot legacyConstructor =
                new VoiceSettingsProtocol.Snapshot(
                        VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, false, "",
                        "voice-1", "voice-2", "voice-2", true, true, entries);
        assertEquals("", legacyConstructor.defaultInstruction());
        assertEquals("", legacyConstructor.maidInstruction());
        assertEquals("", legacyConstructor.effectiveInstruction());

        assertRejected(() -> VoiceSettingsProtocol.Snapshot.decodeJson(
                json.replace("\"defaultInstruction\":\"默认温柔\"",
                        "\"defaultInstruction\":3")));
        assertRejected(() -> VoiceSettingsProtocol.Snapshot.decodeJson(
                json.replace("\"maidInstruction\":\"个人轻声\"",
                        "\"maidInstruction\":\"bad\\u0001\"")));
        assertRejected(() -> new VoiceSettingsProtocol.Snapshot(
                VoiceSettingsProtocol.CredentialMode.LEGACY_ALIYUN, false, "",
                "voice-1", "x".repeat(VoiceSettingsProtocol.MAX_INSTRUCTION_CHARS + 1),
                "voice-2", "voice-2", "", "", true, true, entries));
    }

    private static void assertRejected(Runnable action) {
        assertThrows(RuntimeException.class, action::run);
    }
}
