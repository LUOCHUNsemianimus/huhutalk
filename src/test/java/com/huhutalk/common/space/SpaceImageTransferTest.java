package com.huhutalk.common.space;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;

public class SpaceImageTransferTest {
    @Test
    public void cancelledTransferCannotFinishOrAcceptLateBytes() {
        byte[] media = new byte[PlayerImageMessageProtocol.MAX_CHUNK_BYTES + 1];
        String hash = VoiceUploadProtocol.sha256Hex(media);
        var cancelled = new SpaceImageTransfer(media.length, hash);
        cancelled.add(0, SpaceImageTransfer.fragment(media, 0));
        cancelled.cancel();
        assertThrows(IllegalArgumentException.class, () -> cancelled.add(1, new byte[1]));
        assertThrows(IllegalArgumentException.class, cancelled::finish);

        var retry = new SpaceImageTransfer(media.length, hash);
        retry.add(0, SpaceImageTransfer.fragment(media, 0));
        retry.add(1, SpaceImageTransfer.fragment(media, 1));
        assertArrayEquals(media, retry.finish());
    }

    @Test
    public void assemblesOutOfOrderAndAcceptsIdenticalRetry() {
        byte[] image = new byte[PlayerImageMessageProtocol.MAX_CHUNK_BYTES + 3];
        image[0] = 12;
        image[image.length - 1] = 34;
        var transfer = new SpaceImageTransfer(image.length, VoiceUploadProtocol.sha256Hex(image));

        transfer.add(1, SpaceImageTransfer.fragment(image, 1));
        transfer.add(0, SpaceImageTransfer.fragment(image, 0));
        transfer.add(1, SpaceImageTransfer.fragment(image, 1));

        assertArrayEquals(image, transfer.finish());
    }

    @Test
    public void rejectsIncompleteOversizedOrConflictingFragmentsAndChecksDigest() {
        byte[] image = new byte[PlayerImageMessageProtocol.MAX_CHUNK_BYTES + 1];
        String hash = VoiceUploadProtocol.sha256Hex(image);
        var transfer = new SpaceImageTransfer(image.length, hash);
        byte[] corrupt = Arrays.copyOf(image, PlayerImageMessageProtocol.MAX_CHUNK_BYTES);
        corrupt[0] = 1;

        assertThrows(IllegalArgumentException.class,
                () -> new SpaceImageTransfer(PlayerImageMessageProtocol.MAX_IMAGE_BYTES + 1, hash));
        assertThrows(IllegalArgumentException.class, transfer::finish);
        assertThrows(IllegalArgumentException.class, () -> transfer.add(2, new byte[1]));
        assertThrows(IllegalArgumentException.class, () -> transfer.add(1, new byte[2]));
        transfer.add(0, corrupt);
        assertThrows(IllegalArgumentException.class, () -> transfer.add(0, SpaceImageTransfer.fragment(image, 0)));
        transfer.add(1, new byte[1]);
        assertThrows(IllegalArgumentException.class, transfer::finish);
    }
}
