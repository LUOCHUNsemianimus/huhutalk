package com.huhutalk.core.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class PlayerItemTransferStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    @Test public void persistenceSequenceAuthorizationAndRetry() throws Exception {
        var root = folder.getRoot().toPath();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        UUID send = UUID.randomUUID(), claim = UUID.randomUUID();
        var stacks = List.of(new PlayerItemMessage.Stack("minecraft:stone", 3, "{id:\"minecraft:stone\"}"));
        var store = new PlayerTextMessageStore(root);
        var text = store.send(a, b, UUID.randomUUID(), "before");
        var item = store.sendItem(a, b, send, stacks);
        assertEquals(2, item.sequence());
        assertEquals(item, store.sendItem(a, b, send, stacks));
        assertThrows(IllegalStateException.class, () -> store.send(a, b, send, "conflict"));
        assertThrows(SecurityException.class, () -> store.claimItem(a, b, item.messageId(), claim));
        assertThrows(IOException.class, () -> store.claimItem(c, a, item.messageId(), claim));
        var claimed = store.claimItem(b, a, item.messageId(), claim);
        assertFalse(claimed.pending());
        var reopened = new PlayerTextMessageStore(root);
        assertEquals(claimed, reopened.claimItem(b, a, item.messageId(), claim));
        assertThrows(IllegalStateException.class, () -> reopened.claimItem(b, a, item.messageId(), UUID.randomUUID()));
        assertEquals(List.of(claimed), reopened.itemHistory(a, b, 0, 10));
        assertEquals(List.of(text), reopened.history(b, a, 0, 10));
        assertEquals(3, reopened.send(b, a, UUID.randomUUID(), "after").sequence());
        assertEquals(0, claimed.payload().pending);
        assertEquals(stacks.get(0).stackNbt(), claimed.payload().previews.get(0).stackNbt);
    }
}
