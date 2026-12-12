package com.huhutalk.core.voice;

import com.huhutalk.common.voice.VoiceMessage;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 音频内容寻址库的落盘、重建读取、IDs/归属校验与有界性测试。
 */
public class VoiceAssetStoreTest {

    private static final String MAID = "maid_alpha";
    private static final String MESSAGE = "msg-0001";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static byte[] mp3(int length, byte fill) {
        byte[] out = new byte[Math.max(10, length)];
        out[0] = 'I';
        out[1] = 'D';
        out[2] = '3';
        for (int i = 3; i < out.length; i++) {
            out[i] = fill;
        }
        return out;
    }

    @Test
    public void savesReadsAndSurvivesStoreRebuild() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        byte[] audio = mp3(64, (byte) 7);
        VoiceAssetStore store = new VoiceAssetStore(root);

        VoiceMessage saved = store.save(MESSAGE, owner, MAID, "主人，今天也辛苦了。", 1234L, audio);

        assertEquals(MESSAGE, saved.messageId());
        assertEquals(owner, saved.ownerUuid());
        assertEquals(MAID, saved.maidStableId());
        assertEquals("主人，今天也辛苦了。", saved.text());
        assertEquals(1234L, saved.createdAtEpochMillis());
        assertEquals(VoiceAssetStore.sha256Hex(audio), saved.contentHash());
        assertEquals("audio/mpeg", saved.mimeType());
        assertEquals("mp3", saved.codec());
        assertEquals(24000, saved.sampleRate());
        assertEquals(audio.length, saved.byteSize());

        VoiceAssetStore.VoiceAsset first = store.read(owner, MAID, MESSAGE);
        assertEquals(saved, first.message());
        assertArrayEquals(audio, first.audio());

        // 模拟服务器重启：新 store 实例仍能读到同一消息与音频。
        VoiceAssetStore rebuilt = new VoiceAssetStore(root);
        VoiceAssetStore.VoiceAsset second = rebuilt.read(owner, MAID, MESSAGE);
        assertEquals(saved, second.message());
        assertArrayEquals(audio, second.audio());
    }

    @Test
    public void sameMessageIdDoesNotCreateDuplicates() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] audio = mp3(20, (byte) 1);

        store.save(MESSAGE, owner, MAID, "同一句", 10L, audio);
        store.save(MESSAGE, owner, MAID, "同一句", 10L, audio);

        Path messageDir = root.resolve("messages").resolve(owner.toString()).resolve(MAID);
        try (Stream<Path> files = Files.list(messageDir)) {
            assertEquals(1L, files.filter(path -> path.getFileName().toString().endsWith(".json")).count());
        }
        assertArrayEquals(audio, store.read(owner, MAID, MESSAGE).audio());
    }

    @Test
    public void conflictingSameMessageIdIsRejected() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        store.save(MESSAGE, owner, MAID, "第一句", 10L, mp3(20, (byte) 1));

        VoiceException exception = expectThrows(VoiceException.Code.CONFLICT,
                () -> store.save(MESSAGE, owner, MAID, "不同的句子", 10L, mp3(20, (byte) 1)));
        assertTrue(exception.getMessage().contains(MESSAGE));
    }

    @Test
    public void readsAreScopedByOwnerAndMaid() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        store.save(MESSAGE, owner, MAID, "只给这个主人", 10L, mp3(20, (byte) 2));

        expectThrows(VoiceException.Code.NOT_FOUND, () -> store.read(otherOwner, MAID, MESSAGE));
        expectThrows(VoiceException.Code.NOT_FOUND, () -> store.read(owner, "maid_beta", MESSAGE));
        expectThrows(VoiceException.Code.VALIDATION, () -> store.read(null, MAID, MESSAGE));
    }

    @Test
    public void metadataCopiedToAnotherOwnerIsRejected() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        UUID otherOwner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        store.save(MESSAGE, owner, MAID, "归属检查", 10L, mp3(20, (byte) 3));

        Path source = root.resolve("messages").resolve(owner.toString())
                .resolve(MAID).resolve(MESSAGE + ".json");
        Path targetDir = root.resolve("messages").resolve(otherOwner.toString()).resolve(MAID);
        Files.createDirectories(targetDir);
        Files.copy(source, targetDir.resolve(MESSAGE + ".json"));

        expectThrows(VoiceException.Code.OWNERSHIP, () -> store.read(otherOwner, MAID, MESSAGE));
    }

    @Test
    public void invalidIdsAndPathsAreRejected() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] audio = mp3(20, (byte) 4);

        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.save("../escape", owner, MAID, "x", 1L, audio));
        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.save(MESSAGE, owner, "../escape", "x", 1L, audio));
        expectThrows(VoiceException.Code.VALIDATION,
                () -> store.save(MESSAGE, null, MAID, "x", 1L, audio));
        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.read(owner, MAID, "../../etc/passwd"));
        expectThrows(VoiceException.Code.VALIDATION,
                () -> store.save(MESSAGE, owner, MAID, "x", -1L, audio));
    }

    @Test
    public void audioAndTextBoundsAreEnforced() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);

        expectThrows(VoiceException.Code.AUDIO_EMPTY,
                () -> store.save(MESSAGE, owner, MAID, "x", 1L, new byte[0]));
        expectThrows(VoiceException.Code.AUDIO_INVALID,
                () -> store.save(MESSAGE, owner, MAID, "x", 1L,
                        "not-mp3".getBytes(StandardCharsets.UTF_8)));
        expectThrows(VoiceException.Code.AUDIO_TOO_LARGE,
                () -> store.save(MESSAGE, owner, MAID, "x", 1L,
                        new byte[VoiceAssetStore.MAX_AUDIO_BYTES + 1]));
        expectThrows(VoiceException.Code.TEXT_EMPTY,
                () -> store.save(MESSAGE, owner, MAID, "", 1L, mp3(20, (byte) 5)));
        expectThrows(VoiceException.Code.TEXT_TOO_LONG,
                () -> store.save(MESSAGE, owner, MAID,
                        "x".repeat(VoiceAssetStore.MAX_TEXT_CHARS + 1), 1L, mp3(20, (byte) 5)));
    }

    @Test
    public void byteArraysAreDefensivelyCopied() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] original = mp3(32, (byte) 6);
        byte[] callerCopy = original.clone();
        store.save(MESSAGE, owner, MAID, "防御复制", 1L, callerCopy);

        // 调用方修改传入数组不得影响落盘内容。
        callerCopy[0] = 0;
        byte[] readBack = store.read(owner, MAID, MESSAGE).audio();
        assertArrayEquals(original, readBack);

        // 读取返回值被修改后再次读取仍是原内容。
        readBack[0] = 0;
        assertArrayEquals(original, store.read(owner, MAID, MESSAGE).audio());
    }

    @Test
    public void tamperedAssetIsRejectedOnRead() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        VoiceMessage saved = store.save(MESSAGE, owner, MAID, "校验 hash", 1L, mp3(24, (byte) 7));

        Path asset = root.resolve("assets").resolve(saved.contentHash() + ".mp3");
        Files.write(asset, mp3(24, (byte) 8));
        expectThrows(VoiceException.Code.CORRUPT, () -> store.read(owner, MAID, MESSAGE));
    }

    @Test
    public void symlinkedAssetDirectoryIsRejected() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        Path outside = folder.newFolder("outside").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);

        try {
            Files.createSymbolicLink(root.resolve("assets"), outside);
        } catch (UnsupportedOperationException | IOException | SecurityException exception) {
            Assume.assumeNoException("symlinks are not available on this platform", exception);
        }
        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.save(MESSAGE, owner, MAID, "符号链接", 1L, mp3(20, (byte) 9)));
    }

    @Test
    public void differentContentHashesDoNotCollide() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);

        VoiceMessage first = store.save("msg-a", owner, MAID, "A", 1L, mp3(20, (byte) 10));
        VoiceMessage second = store.save("msg-b", owner, MAID, "B", 2L, mp3(20, (byte) 11));
        assertNotEquals(first.contentHash(), second.contentHash());
        assertArrayEquals(mp3(20, (byte) 10), store.read(owner, MAID, "msg-a").audio());
        assertArrayEquals(mp3(20, (byte) 11), store.read(owner, MAID, "msg-b").audio());
    }

    @Test
    public void windowsUnsafeNamesAreRejected() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        VoiceAssetStore store = new VoiceAssetStore(root);
        byte[] audio = mp3(20, (byte) 12);

        String[] unsafe = {
                "msg:1",          // ADS / 冒号
                "msg.",           // 尾点
                "msg ",           // 尾空格
                "CON", "con.txt", "NUL.json", "AUX", "PRN",
                "COM1", "com9.mp3", "LPT1", "lpt9.backup",
                "a/b", "a\\b", "..", ".hidden"
        };
        for (String id : unsafe) {
            expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                    () -> store.save(id, owner, MAID, "x", 1L, audio));
            expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                    () -> store.read(owner, MAID, id));
        }
        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.save(MESSAGE, owner, "CON", "x", 1L, audio));
        expectThrows(VoiceException.Code.INVALID_IDENTIFIER,
                () -> store.save(MESSAGE, owner, "maid:ads", "x", 1L, audio));

        // 非保留的相近名字仍可用。
        store.save("console", owner, "com10", "合法名字", 1L, audio);
        assertEquals("console", store.read(owner, "com10", "console").message().messageId());
    }

    @Test
    public void concurrentConflictingSavesAcrossInstancesHaveSingleWinner() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        byte[] audioA = mp3(24, (byte) 20);
        byte[] audioB = mp3(24, (byte) 21);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 5; round++) {
                String id = "race-" + round;
                CountDownLatch start = new CountDownLatch(1);
                Future<VoiceException> first = pool.submit(() -> {
                    start.await();
                    try {
                        new VoiceAssetStore(root).save(id, owner, MAID, "A", 1L, audioA);
                        return null;
                    } catch (VoiceException exception) {
                        return exception;
                    }
                });
                Future<VoiceException> second = pool.submit(() -> {
                    start.await();
                    try {
                        new VoiceAssetStore(root).save(id, owner, MAID, "B", 1L, audioB);
                        return null;
                    } catch (VoiceException exception) {
                        return exception;
                    }
                });
                start.countDown();
                VoiceException firstError = first.get(5, TimeUnit.SECONDS);
                VoiceException secondError = second.get(5, TimeUnit.SECONDS);

                assertTrue("exactly one save must succeed",
                        (firstError == null) ^ (secondError == null));
                VoiceException loser = firstError == null ? secondError : firstError;
                assertEquals(VoiceException.Code.CONFLICT, loser.code());

                VoiceAssetStore.VoiceAsset stored = new VoiceAssetStore(root).read(owner, MAID, id);
                if (firstError == null) {
                    assertEquals("A", stored.message().text());
                    assertArrayEquals(audioA, stored.audio());
                } else {
                    assertEquals("B", stored.message().text());
                    assertArrayEquals(audioB, stored.audio());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void concurrentIdenticalSavesRemainIdempotent() throws Exception {
        Path root = folder.newFolder("voice").toPath();
        UUID owner = UUID.randomUUID();
        byte[] audio = mp3(24, (byte) 22);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<VoiceMessage>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return new VoiceAssetStore(root).save(MESSAGE, owner, MAID, "同一内容", 1L, audio);
                }));
            }
            start.countDown();
            for (Future<VoiceMessage> future : futures) {
                assertEquals("同一内容", future.get(5, TimeUnit.SECONDS).text());
            }
            Path messageDir = root.resolve("messages").resolve(owner.toString()).resolve(MAID);
            try (Stream<Path> files = Files.list(messageDir)) {
                assertEquals(1L, files.filter(path -> path.getFileName().toString().endsWith(".json")).count());
            }
        } finally {
            pool.shutdownNow();
        }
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
}
