package com.huhutalk.core.social;

import com.huhutalk.common.chat.ConversationArchive.Quote;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Kind;
import com.huhutalk.common.chat.GroupChat.MessageType;

import java.util.List;

public final class GroupChatIdentityProjection {
    private GroupChatIdentityProjection() {}

    public enum Role { PLAYER, SELF, OTHER_MAID }

    record Identity(Actor actor, String name, Role role) {}

    record Line(Actor sender, String author, Role speaker, long sequence, long timestampMillis,
                MessageType type, String text, Quote quote, Identity quotedAuthor, String imageDescription) {
        Line withImageDescription(String description) {
            return new Line(sender, author, speaker, sequence, timestampMillis, type, text, quote, quotedAuthor, description);
        }
    }

    public static Role role(boolean player, boolean sameActor) {
        if (player) return Role.PLAYER;
        return sameActor ? Role.SELF : Role.OTHER_MAID;
    }

    static Identity identity(Actor actor, String name, Actor self) {
        return new Identity(actor, name, role(actor.kind() == Kind.PLAYER, actor.equals(self)));
    }

    static List<Line> lines(List<GroupChatStore.HistoryLine> history, Actor self) {
        return history.stream().map(row -> {
            var quotedAuthor = row.quote() != null && row.quoteSender() != null
                    ? identity(row.quoteSender(), row.quote().author(), self) : null;
            return new Line(row.sender(), row.author(), role(row.sender().kind() == Kind.PLAYER, row.sender().equals(self)),
                    row.sequence(), row.timestampMillis(), row.type(), row.text(), row.quote(), quotedAuthor, null);
        }).toList();
    }
}
