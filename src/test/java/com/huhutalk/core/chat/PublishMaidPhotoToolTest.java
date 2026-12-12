package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class PublishMaidPhotoToolTest {
    @Test
    public void onlyCompleteOwnerCommandsSelectContent() {
        assertNull(PublishMaidPhotoTool.parse("Don't publish space text: secret"));
        assertNull(PublishMaidPhotoTool.parse("发布动态："));
        assertNull(PublishMaidPhotoTool.parse("发布自拍 " + UUID.randomUUID()));
        assertEquals("原文", PublishMaidPhotoTool.parse("发布动态：原文").text());

        var post = UUID.randomUUID();
        var hash = "a".repeat(64);
        var publication = PublishMaidPhotoTool.parse("发布自拍 " + post + " " + hash + "；存入相册：自拍");
        assertEquals(post, publication.photo().postId());
        assertEquals(hash, publication.photo().hash());
        assertEquals("自拍", publication.text());
        assertTrue(publication.alsoInAlbum());
        assertFalse(PublishMaidPhotoTool.parse("publish space photo " + post + " " + hash).alsoInAlbum());
    }
}
