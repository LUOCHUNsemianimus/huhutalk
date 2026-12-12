package com.huhutalk.common.voice;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.BitSet;

/**
 * 客户端 READ 的音频分块重组器（纯 Java，可单测）。
 *
 * <p>只保存 {@link VoiceMessageRef#byteSize()} 大小的字节，块数由 ref 唯一确定；
 * 乱序到达可以组装，重复索引不重新分配、不增加已保存字节。所有索引、块长度、
 * ref 身份和最终 SHA-256 都严格校验。任何失败都抛出 {@link IllegalArgumentException}。</p>
 *
 * <p><b>线程：</b>不同步；生产只在客户端主线程 {@code enqueueWork} 中调用。</p>
 */
public final class VoiceChunkAssembler {

    public enum Result {
        ACCEPTED,
        DUPLICATE,
        COMPLETE
    }

    private final VoiceMessageRef ref;
    private final int chunkCount;
    private final byte[][] chunks;
    private final BitSet received;
    private int receivedCount;
    private byte[] complete;

    public VoiceChunkAssembler(VoiceMessageRef ref) {
        if (ref == null) {
            throw new IllegalArgumentException("voice ref is required");
        }
        this.ref = ref;
        this.chunkCount = VoiceProtocol.chunkCount(ref.byteSize());
        this.chunks = new byte[chunkCount][];
        this.received = new BitSet(chunkCount);
    }

    public VoiceMessageRef ref() {
        return ref;
    }

    public int expectedChunkCount() {
        return chunkCount;
    }

    /**
     * 接收一块音频。调用方已经完成连接代次、requestId、maid、message、world 校验；
     * 本方法再校验 ref、块数、索引与精确长度。
     */
    public Result accept(int index, int count, VoiceMessageRef incomingRef, byte[] data) {
        if (complete != null) {
            return Result.DUPLICATE;
        }
        if (!ref.equals(incomingRef)) {
            throw invalid("chunk ref does not match the pending read");
        }
        if (count != chunkCount) {
            throw invalid("chunk count does not match ref byte size");
        }
        if (index < 0 || index >= chunkCount) {
            throw invalid("chunk index is out of range");
        }
        int expectedLength = VoiceProtocol.chunkLength(ref.byteSize(), index);
        if (data == null || data.length != expectedLength) {
            throw invalid("chunk length does not match its index");
        }
        if (received.get(index)) {
            if (!Arrays.equals(chunks[index], data)) {
                throw invalid("duplicate chunk index carries different audio");
            }
            return Result.DUPLICATE;
        }
        // 只保存 ref 声明的有界长度；重复块在上方直接返回，不增加内存。
        chunks[index] = data.clone();
        received.set(index);
        receivedCount++;
        if (receivedCount != chunkCount) {
            return Result.ACCEPTED;
        }

        byte[] assembled = new byte[ref.byteSize()];
        int offset = 0;
        for (int i = 0; i < chunkCount; i++) {
            if (!received.get(i) || chunks[i] == null) {
                throw invalid("chunk set is not complete");
            }
            System.arraycopy(chunks[i], 0, assembled, offset, chunks[i].length);
            offset += chunks[i].length;
        }
        if (offset != assembled.length
                || !sha256(assembled).equals(ref.contentHash())) {
            throw invalid("assembled audio hash does not match ref");
        }
        complete = assembled;
        Arrays.fill(chunks, null);
        return Result.COMPLETE;
    }

    public boolean isComplete() {
        return complete != null;
    }

    /** 仅在 {@link #isComplete()} 后可用；返回防御性复制。 */
    public byte[] audio() {
        if (complete == null) {
            throw new IllegalStateException("voice audio is not complete");
        }
        return complete.clone();
    }

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                out.append(Character.forDigit((value >>> 4) & 0xF, 16));
                out.append(Character.forDigit(value & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
