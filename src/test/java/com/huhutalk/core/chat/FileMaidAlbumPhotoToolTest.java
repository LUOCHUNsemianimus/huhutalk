package com.huhutalk.core.chat;

import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class FileMaidAlbumPhotoToolTest {
    @Test
    public void omittedReferenceSelectsTheCurrentOrLatestPhoto() {
        assertNull(new FileMaidAlbumPhotoTool.Arguments("", "").photo());
    }

    @Test
    public void explicitSelectionRequiresBothCanonicalPostIdAndHash() {
        UUID id = UUID.randomUUID();
        String hash = "0".repeat(64);
        assertEquals(new PostPhoto(id, hash), new FileMaidAlbumPhotoTool.Arguments(id.toString(), hash).photo());
        assertThrows(IllegalArgumentException.class, () -> new FileMaidAlbumPhotoTool.Arguments("", hash).photo());
        assertThrows(IllegalArgumentException.class,
                () -> new FileMaidAlbumPhotoTool.Arguments(id.toString(), "").photo());
        assertThrows(IllegalArgumentException.class,
                () -> new FileMaidAlbumPhotoTool.Arguments("1-1-1-1-1", hash).photo());
    }
}
