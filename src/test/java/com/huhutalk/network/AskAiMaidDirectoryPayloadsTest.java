package com.huhutalk.network;

import com.huhutalk.common.MaidStatus;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.MaidContactEntry;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Contact;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Reply;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Request;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Session;
import com.huhutalk.network.AskAiMaidDirectoryPayloads.Status;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class AskAiMaidDirectoryPayloadsTest {
    private final Request request = new Request(UUID.randomUUID(), 1);

    @Test
    public void readsPersistedUnloadedContactsWithoutMaidEntities() {
        var book = new MaidContactBook();
        book.getOrCreateEntry("offline", "  Alice\nMaid ", "owner");
        book.getOrCreateEntry("foreign", "", "other");
        var restored = MaidContactBook.load(book.save(new CompoundTag()));
        var reply = AskAiMaidDirectoryPayloads.build(request, "owner", restored.getAllEntries().values());
        assertEquals(new Reply(request, Status.OK, List.of(new Contact("offline", "Alice Maid"))), reply);
        assertEquals(List.of(), AskAiMaidDirectoryPayloads.build(request, "absent", restored.getAllEntries().values()).contacts());

        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Reply.CODEC.encode(buffer, reply);
            assertEquals(reply, Reply.CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void rejectsInvalidRowsAndOverLimitDirectories() {
        var entry = entry("same", "Alice");
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(request, "owner", List.of(entry, entry)).status());
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(request, "owner", List.of(entry("id", "\t"))).status());
        assertEquals(Status.INVALID, AskAiMaidDirectoryPayloads.build(request, "owner", List.of(entry("id", "雪".repeat(43)))).status());
        var rows = new java.util.ArrayList<MaidContactEntry>();
        for (int i = 0; i <= AskAiMaidDirectoryPayloads.MAX_ENTRIES; i++) {
            rows.add(entry("id" + i, "Alice"));
        }
        assertEquals(new Reply(request, Status.INCOMPLETE, Collections.emptyList()),
                AskAiMaidDirectoryPayloads.build(request, "owner", rows));
    }

    @Test
    public void ignoresReplayAndPreviousConnection() {
        var session = new Session(request.session());
        assertTrue(session.consume(request));
        assertFalse(session.consume(request));
        assertTrue(session.consume(new Request(request.session(), 2)));
        assertFalse(session.consume(request));
        assertFalse(new Session(UUID.randomUUID()).consume(request));
    }

    private static MaidContactEntry entry(String id, String name) {
        return new MaidContactEntry(id, name, MaidStatus.OFFLINE, 0, 0, "", 0, "owner");
    }
}
