package com.huhutalk.client;

import java.util.UUID;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ChatDraftStoreTest {
    @After public void reset() {
        ChatDraftStore.reset();
    }

    @Test public void lateAcknowledgmentPreservesEditedDraftEvenWhenTextReturnsToOriginal() {
        UUID peer = UUID.randomUUID();
        ChatDraftStore.editPlayer(peer, "original");
        var sent = ChatDraftStore.player(peer);
        ChatDraftStore.editPlayer(peer, "new text");
        ChatDraftStore.acknowledge(peer, sent);
        assertEquals("new text", ChatDraftStore.player(peer).text());
        ChatDraftStore.editPlayer(peer, "original");
        ChatDraftStore.acknowledge(peer, sent);
        assertEquals("original", ChatDraftStore.player(peer).text());
        ChatDraftStore.acknowledge(peer, ChatDraftStore.player(peer));
        assertEquals("", ChatDraftStore.player(peer).text());
    }

    @Test public void draftsStayWithTheirContactUntilConnectionReset() {
        UUID peer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        ChatDraftStore.editPlayer(peer, "player draft");
        ChatDraftStore.editMaid(peer.toString(), "maid draft");
        assertEquals("", ChatDraftStore.player(other).text());
        assertEquals("player draft", ChatDraftStore.player(peer).text());
        assertEquals("maid draft", ChatDraftStore.maid(peer.toString()));
        ChatDraftStore.reset();
        assertEquals("", ChatDraftStore.player(peer).text());
        assertEquals("", ChatDraftStore.maid(peer.toString()));
    }
}
