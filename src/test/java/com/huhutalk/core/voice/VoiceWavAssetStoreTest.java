package com.huhutalk.core.voice;

import com.huhutalk.common.voice.VoiceMessage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * WAV 原声与既有 MP3 在同一内容寻址库中的兼容、冲突和元数据错配测试。
 */
public class VoiceWavAssetStoreTest {

    private static final String MAID = "maid_alpha";
    private static final String MESSAGE = "wav-0001";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void savesReadsWavAndSurvivesRebuild() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] wav = wav(32_000);

        VoiceMessage saved = store.save(MESSAGE, owner, MAID, "识别出的文字", 1234L, wav);

        assertEquals(VoiceAssetInfo.WAV, new VoiceAssetInfo(saved.codec(), saved.mimeType(),
                saved.sampleRate()));
        assertEquals(wav.length, saved.byteSize());
        assertEquals(VoiceAssetStore.sha256Hex(wav), saved.contentHash());
        assertTrue(Files.isRegularFile(root.resolve("assets")
                .resolve(saved.contentHash() + ".wav")));

        VoiceAssetStore.VoiceAsset first = store.read(owner, MAID, MESSAGE);
        assertEquals(saved, first.message());
        assertArrayEquals(wav, first.audio());

        VoiceAssetStore rebuilt = new VoiceAssetStore(root);
        assertEquals(saved, rebuilt.read(owner, MAID, MESSAGE).message());
        assertArrayEquals(wav, rebuilt.read(owner, MAID, MESSAGE).audio());
    }

    @Test
    public void wavAllowsBlankOrNullTextButMp3StillRequiresText() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);

        VoiceMessage blank = store.save("wav-blank", owner, MAID, "", 1L, wav(320));
        assertEquals("", blank.text());
        assertEquals("", store.read(owner, MAID, "wav-blank").message().text());

        VoiceMessage nullText = store.save("wav-null", owner, MAID, null, 1L, wav(640));
        assertEquals("", nullText.text());

        expectThrows(VoiceException.Code.TEXT_EMPTY,
                () -> store.save("mp3-blank", owner, MAID, "", 1L, mp3()));
    }

    @Test
    public void sameMessageIdConflictAndIdempotencyStillApply() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] wav = wav(3_200);

        store.save(MESSAGE, owner, MAID, "第一句", 10L, wav);
        store.save(MESSAGE, owner, MAID, "第一句", 10L, wav);
        expectThrows(VoiceException.Code.CONFLICT,
                () -> store.save(MESSAGE, owner, MAID, "不同的句子", 10L, wav));
        expectThrows(VoiceException.Code.CONFLICT,
                () -> store.save(MESSAGE, owner, MAID, "第一句", 10L, wav(3_202)));
    }

    @Test
    public void metadataFormatMismatchIsRejectedOnRead() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        VoiceMessage saved = store.save(MESSAGE, owner, MAID, "元数据", 1L, wav(1_600));

        Path metadata = root.resolve("messages").resolve(owner.toString())
                .resolve(MAID).resolve(MESSAGE + ".json");
        String json = Files.readString(metadata, StandardCharsets.UTF_8);
        String tampered = json.replace("\"codec\":\"wav\"", "\"codec\":\"mp3\"");
        assertTrue(tampered.contains("\"codec\":\"mp3\""));
        Files.writeString(metadata, tampered, StandardCharsets.UTF_8);

        expectThrows(VoiceException.Code.CORRUPT, () -> store.read(owner, MAID, MESSAGE));
        assertTrue(Files.isRegularFile(root.resolve("assets")
                .resolve(saved.contentHash() + ".wav")));
    }

    @Test
    public void strictWavValidationRunsBeforeWritingAnything() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);

        byte[] truncated = wav(32_000);
        byte[] bad = new byte[truncated.length - 1];
        System.arraycopy(truncated, 0, bad, 0, bad.length);
        expectThrows(VoiceException.Code.AUDIO_INVALID,
                () -> store.save(MESSAGE, owner, MAID, "坏音频", 1L, bad));
        expectThrows(VoiceException.Code.AUDIO_INVALID,
                () -> store.save(MESSAGE, owner, MAID, "坏音频", 1L, "not-a-wav".getBytes(
                        StandardCharsets.US_ASCII)));
    }

    private static VoiceException expectThrows(VoiceException.Code expected, Runnable action) {
        try {
            action.run();
            fail("expected VoiceException " + expected);
            return null;
        } catch (VoiceException exception) {
            assertEquals("unexpected code: " + exception.getMessage(), expected, exception.code());
            return exception;
        }
    }

    private static byte[] wav(int pcmLength) {
        int evenLength = pcmLength - (pcmLength & 1);
        byte[] out = new byte[44 + evenLength];
        ascii(out, 0, "RIFF");
        writeInt(out, 4, 36 + evenLength);
        ascii(out, 8, "WAVE");
        ascii(out, 12, "fmt ");
        writeInt(out, 16, 16);
        writeShort(out, 20, 1);
        writeShort(out, 22, 1);
        writeInt(out, 24, 16_000);
        writeInt(out, 28, 32_000);
        writeShort(out, 32, 2);
        writeShort(out, 34, 16);
        ascii(out, 36, "data");
        writeInt(out, 40, evenLength);
        return out;
    }

    private static byte[] mp3() {
        byte[] out = new byte[10];
        out[0] = 'I';
        out[1] = 'D';
        out[2] = '3';
        return out;
    }

    /** 小记录只用来断言 WAV 元数据三元组，避免在测试里重复散落字符串。 */
    private record VoiceAssetInfo(String codec, String mimeType, int sampleRate) {
        private static final VoiceAssetInfo WAV =
                new VoiceAssetInfo("wav", "audio/wav", 16_000);
    }

    private static void ascii(byte[] out, int offset, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, out, offset, bytes.length);
    }

    private static void writeShort(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
    }

    private static void writeInt(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
    }
}
