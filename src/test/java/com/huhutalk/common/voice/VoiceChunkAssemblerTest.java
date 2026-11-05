package com.huhutalk.common.voice;

import org.junit.Test;

import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * 纯 JUnit 分块重组测试：乱序、重复、冲突、ref/长度/块数/索引/最终 hash 与内存边界。
 */
public class VoiceChunkAssemblerTest {

    private static final String WORLD = "8c7b5a6d-1111-2222-3333-444455556666";

    @Test
    public void acceptsOutOfOrderChunksAndReassembles() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertEquals(ref, assembler.ref());
        assertEquals(3, assembler.expectedChunkCount());
        assertFalse(assembler.isComplete());
        assertThrows(IllegalStateException.class, assembler::audio);

        assertEquals(VoiceChunkAssembler.Result.ACCEPTED,
                assembler.accept(2, 3, ref, chunk(audio, 2)));
        assertEquals(VoiceChunkAssembler.Result.ACCEPTED,
                assembler.accept(0, 3, ref, chunk(audio, 0)));
        assertEquals(VoiceChunkAssembler.Result.COMPLETE,
                assembler.accept(1, 3, ref, chunk(audio, 1)));

        assertTrue(assembler.isComplete());
        assertArrayEquals(audio, assembler.audio());
        // audio() 是防御性复制。
        byte[] copy = assembler.audio();
        copy[0] ^= 0x7F;
        assertArrayEquals(audio, assembler.audio());
    }

    @Test
    public void duplicateIdenticalChunkIsIgnored() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertEquals(VoiceChunkAssembler.Result.ACCEPTED,
                assembler.accept(0, 3, ref, chunk(audio, 0)));
        assertEquals(VoiceChunkAssembler.Result.DUPLICATE,
                assembler.accept(0, 3, ref, chunk(audio, 0)));
        assertFalse(assembler.isComplete());
    }

    @Test
    public void duplicateIndexWithDifferentAudioIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        byte[] first = chunk(audio, 0);
        assembler.accept(0, 3, ref, first);

        byte[] conflicting = chunk(audio, 0);
        conflicting[0] ^= 0x01;
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 3, ref, conflicting));
        assertFalse(assembler.isComplete());
    }

    @Test
    public void mismatchedRefIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceMessageRef other = new VoiceMessageRef(
                "msg-other", ref.contentHash(), ref.byteSize(), ref.durationMillis(), WORLD);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 3, other, chunk(audio, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 3, ref, null));
    }

    @Test
    public void wrongChunkLengthIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        int expected = VoiceProtocol.chunkLength(ref.byteSize(), 0);
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 3, ref, new byte[expected + 1]));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 3, ref, new byte[expected - 1]));
        // 最后一块的长度必须等于剩余字节数，而不是固定块长。
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(2, 3, ref, new byte[VoiceProtocol.MAX_CHUNK_BYTES]));
        assertFalse(assembler.isComplete());
    }

    @Test
    public void wrongChunkCountIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 2, ref, chunk(audio, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 4, ref, chunk(audio, 0)));
    }

    @Test
    public void outOfRangeIndexIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(-1, 3, ref, chunk(audio, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(3, 3, ref, chunk(audio, 0)));
    }

    @Test
    public void finalHashMismatchIsRejected() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        assembler.accept(0, 3, ref, chunk(audio, 0));
        assembler.accept(1, 3, ref, chunk(audio, 1));

        byte[] tampered = chunk(audio, 2);
        tampered[0] ^= 0x01;
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(2, 3, ref, tampered));
        assertFalse(assembler.isComplete());
        assertThrows(IllegalStateException.class, assembler::audio);
    }

    @Test
    public void acceptAfterCompleteIsDuplicateAndAudioStaysValid() {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        assembler.accept(0, 3, ref, chunk(audio, 0));
        assembler.accept(1, 3, ref, chunk(audio, 1));
        assertEquals(VoiceChunkAssembler.Result.COMPLETE,
                assembler.accept(2, 3, ref, chunk(audio, 2)));

        assertEquals(VoiceChunkAssembler.Result.DUPLICATE,
                assembler.accept(0, 3, ref, new byte[0]));
        assertArrayEquals(audio, assembler.audio());
    }

    @Test
    public void completedAssemblerReleasesPerChunkArrays() throws Exception {
        byte[] audio = audio(50_000);
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);
        assembler.accept(0, 3, ref, chunk(audio, 0));
        assembler.accept(1, 3, ref, chunk(audio, 1));
        assembler.accept(2, 3, ref, chunk(audio, 2));

        Field field = VoiceChunkAssembler.class.getDeclaredField("chunks");
        field.setAccessible(true);
        byte[][] chunks = (byte[][]) field.get(assembler);
        assertEquals(3, chunks.length);
        for (byte[] chunk : chunks) {
            assertNull(chunk);
        }
        assertArrayEquals(audio, assembler.audio());
    }

    @Test
    public void maxRefUsesBoundedChunkTableAndDoesNotPreallocateAudio() {
        byte[] audio = new byte[VoiceMessageRef.MAX_AUDIO_BYTES];
        VoiceMessageRef ref = refFor(audio);
        VoiceChunkAssembler assembler = new VoiceChunkAssembler(ref);

        assertEquals(VoiceProtocol.MAX_CHUNKS, assembler.expectedChunkCount());
        assertEquals(86, assembler.expectedChunkCount());
        int last = assembler.expectedChunkCount() - 1;
        assertEquals(VoiceChunkAssembler.Result.ACCEPTED,
                assembler.accept(last, assembler.expectedChunkCount(), ref,
                        chunk(audio, last)));
        assertFalse(assembler.isComplete());
    }

    private static VoiceMessageRef refFor(byte[] audio) {
        return new VoiceMessageRef(
                "msg-" + audio.length, sha256(audio), audio.length, 1000L, WORLD);
    }

    private static byte[] audio(int size) {
        byte[] data = new byte[size];
        new Random(42L).nextBytes(data);
        return data;
    }

    private static byte[] chunk(byte[] audio, int index) {
        int count = VoiceProtocol.chunkCount(audio.length);
        int offset = index * VoiceProtocol.MAX_CHUNK_BYTES;
        int length = VoiceProtocol.chunkLength(audio.length, index);
        byte[] out = new byte[length];
        System.arraycopy(audio, offset, out, 0, length);
        return out;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }
}
