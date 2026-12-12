package com.huhutalk.core.social;

import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.MessageType;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static com.huhutalk.core.social.GroupChatIdentityProjection.Role.*;
import static org.junit.Assert.*;

public class GroupChatIdentityProjectionTest {
    @Test public void classifiesSpeakersAndQuotedAuthorIndependently() {
        var player = new Actor(Kind.PLAYER, UUID.randomUUID());
        var self = new Actor(Kind.MAID, UUID.randomUUID());
        var other = new Actor(Kind.MAID, UUID.randomUUID());
        var quote = new Quote("message-1", 1, "Player", "Question");
        var history = List.of(
                new GroupChatStore.HistoryLine(player, "Player", 1, 1, MessageType.TEXT, "Question", null),
                new GroupChatStore.HistoryLine(self, "Maid", 2, 2, MessageType.TEXT, "Answer", quote, player),
                new GroupChatStore.HistoryLine(other, "Maid", 3, 3, MessageType.TEXT, "Reply", quote));

        var rows = GroupChatIdentityProjection.lines(history, self);
        assertEquals(List.of(PLAYER, SELF, OTHER_MAID),
                rows.stream().map(GroupChatIdentityProjection.Line::speaker).toList());
        assertEquals(new GroupChatIdentityProjection.Identity(player, "Player", PLAYER), rows.get(1).quotedAuthor());
        assertEquals(quote, rows.get(2).quote());
        assertNull(rows.get(2).quotedAuthor());
    }
}
