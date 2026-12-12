package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.ConversationArchive.Kind;
import com.huhutalk.common.chat.ConversationArchive.Page;
import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.ConversationArchive.Row;
import com.huhutalk.common.chat.ConversationArchive.Scope;
import com.huhutalk.network.ConversationArchivePayloads.Read;
import com.huhutalk.network.ConversationArchivePayloads.Result;
import com.huhutalk.network.ConversationArchivePayloads.Status;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.*;

public class ConversationArchivePageTest {
    @Test
    public void selectsOnlyTheApprovedTargetInEachConversation() {
        for (Kind kind : Kind.values()) {
            var row = new Row(UUID.randomUUID().toString(), 4, "Author", "Archived text");
            var scope = new Scope(kind, UUID.randomUUID().toString());
            var request = new Read(UUID.randomUUID(), scope, "", 0, row.id());
            var page = new Page(List.of(row), 0);
            var approved = ConversationArchivePage.approvedTarget(request, new Result(request.id(), Status.OK, page));
            assertEquals(row, approved);
            assertEquals(row.id(), Quote.from(approved).id());
            assertEquals(row.text(), Quote.from(approved).preview());
            assertNull(ConversationArchivePage.approvedTarget(request, new Result(UUID.randomUUID(), Status.OK, page)));
            assertNull(ConversationArchivePage.approvedTarget(request,
                    new Result(request.id(), Status.UNAVAILABLE, new Page(List.of(), 0))));
            assertNull(ConversationArchivePage.approvedTarget(request,
                    new Result(request.id(), Status.OK, new Page(List.of(), 0))));
        }
    }

    @Test
    public void retainsTheSearchCursorAndResolvesTextWithoutALiveWindow() {
        var rows = IntStream.rangeClosed(1, 24).mapToObj(i -> new Row("text-" + i, i, "Author", "match")).toList();
        var scope = new Scope(Kind.MAID, "maid");
        var search = new Read(UUID.randomUUID(), scope, "match", 0, null);
        var first = search.page(rows);
        assertTrue(first.nextCursor() > 0);
        var next = new Read(UUID.randomUUID(), scope, search.query(), first.nextCursor(), null).page(rows);
        assertFalse(next.rows().isEmpty());
        assertTrue(next.rows().stream().noneMatch(first.rows()::contains));
        var row = next.rows().get(0);
        var locate = new Read(UUID.randomUUID(), scope, search.query(), 0, row.id());
        assertEquals(row, ConversationArchivePage.approvedTarget(locate,
                new Result(locate.id(), Status.OK, locate.page(rows))));
        assertEquals(first, search.page(rows));
    }
}
