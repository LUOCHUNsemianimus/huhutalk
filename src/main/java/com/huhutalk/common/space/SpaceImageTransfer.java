package com.huhutalk.common.space;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;

import java.util.Arrays;

/** Bounded assembly shared by space uploads and downloads. */
public final class SpaceImageTransfer {
    private final int byteSize;
    private final String hash;
    private final byte[][] chunks;
    private int received;
    private boolean cancelled;

    public SpaceImageTransfer(int byteSize, String hash) {
        PlayerImageMessageProtocol.requireHash(hash);
        this.byteSize = byteSize;
        this.hash = hash;
        chunks = new byte[PlayerImageMessageProtocol.chunkCount(byteSize)][];
    }

    public void add(int index, byte[] data) {
        requireActive();
        if (data.length != PlayerImageMessageProtocol.chunkLength(byteSize, index)) {
            throw new IllegalArgumentException("Invalid space image fragment length");
        }
        if (chunks[index] == null) {
            chunks[index] = data.clone();
            received++;
        } else if (!Arrays.equals(chunks[index], data)) {
            throw new IllegalArgumentException("Conflicting space image fragment");
        }
    }

    public byte[] finish() {
        requireActive();
        if (received != chunks.length) throw new IllegalArgumentException("Incomplete space image");
        byte[] image = new byte[byteSize];
        int offset = 0;
        for (byte[] chunk : chunks) {
            System.arraycopy(chunk, 0, image, offset, chunk.length);
            offset += chunk.length;
        }
        if (!hash.equals(VoiceUploadProtocol.sha256Hex(image))) {
            throw new IllegalArgumentException("Space image digest mismatch");
        }
        return image;
    }

    public void cancel() {
        cancelled = true;
        Arrays.fill(chunks, null);
    }

    private void requireActive() {
        if (cancelled) throw new IllegalArgumentException("Space media transfer was cancelled");
    }

    public static byte[] fragment(byte[] image, int index) {
        int length = PlayerImageMessageProtocol.chunkLength(image.length, index);
        int offset = PlayerImageMessageProtocol.MAX_CHUNK_BYTES * index;
        return Arrays.copyOfRange(image, offset, offset + length);
    }
}
