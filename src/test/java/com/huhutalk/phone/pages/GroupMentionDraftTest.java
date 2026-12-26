package com.huhutalk.phone.pages;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.chat.GroupChat.Mention;
import com.huhutalk.phone.pages.GroupMentionDraft.Fragment;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GroupMentionDraftTest {
    private final Member owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);
    private final Member player = new Member(Actor.player(UUID.randomUUID()), "Same", null);
    private final Member maid = new Member(Actor.maid(player.actor().id()), "Same", owner.actor().id());
    private final Group group = new Group(UUID.randomUUID(), "Group", List.of(owner, player, maid));

    @Test public void captureCanResumeTypingAtTheEndOfTheInsertedMention() {
        var draft = new GroupMentionDraft();
        draft.replace(draft.range(0, 0), Fragment.plain("@ tail"));
        assertEquals("@Same tail", draft.insert(player, 0, 1));
        int cursor = draft.cursor();
        assertEquals(5, cursor);
        var box = editBox(draft);
        box.moveCursorTo(cursor);
        box.setHighlightPos(cursor);
        box.insertText(" hello");
        assertEquals("@Same hello tail", box.getValue());
        assertEquals(List.of(new Mention(player.actor(), 0)), draft.mentions(group));
    }

    @Test public void cursorSkipsMentionsAndDeletionRemovesTheWholeTokenInBothDirections() {
        var draft = twoMentions();
        var box = editBox(draft);
        box.moveCursorTo(0);
        box.moveCursor(1);
        assertEquals(5, box.getCursorPosition());
        box.moveCursor(-1);
        assertEquals(0, box.getCursorPosition());
        box.deleteChars(1);
        assertEquals(" @Same ", box.getValue());
        assertEquals(List.of(new Mention(player.actor(), 1)), draft.mentions(group));

        box.moveCursorTo(6);
        box.deleteChars(-1);
        assertEquals("  ", box.getValue());
        assertEquals(List.of(), draft.mentions(group));
    }

    @Test public void replacingAPartialSelectionSpanningTwoMentionsConsumesBoth() {
        var draft = twoMentions();
        var box = editBox(draft);
        box.moveCursorTo(5);
        box.setHighlightPos(2);
        box.insertText("Hi");
        assertEquals("Hi @Same ", box.getValue());
        assertEquals(List.of(new Mention(player.actor(), 3)), draft.mentions(group));
        box.moveCursorTo(1);
        box.setHighlightPos(5);
        box.insertText("ello");
        assertEquals("Hello ", box.getValue());
        assertEquals(List.of(), draft.mentions(group));
    }

    @Test public void cutAndPasteMovesSameNamedActorsEvenWhenTextDoesNotChange() {
        var draft = twoMentions();
        draft.beginEdit();
        var selected = draft.range(2, 6);
        Fragment cut = draft.copy(selected);
        assertEquals("@Same ", cut.text());
        assertTrue(draft.replace(selected, Fragment.plain("")));
        assertTrue(draft.replace(draft.range(6, 6), cut));
        assertEquals("@Same @Same ", draft.text());
        assertEquals(List.of(new Mention(player.actor(), 0), new Mention(maid.actor(), 6)), draft.mentions(group));

        draft.endEdit("@Same @Same ", false);
        assertEquals(List.of(new Mention(maid.actor(), 0), new Mention(player.actor(), 6)), draft.mentions(group));
    }

    @Test public void plainPasteRemainsPlainAndStructuredPasteUsesTheCopiedIdentity() {
        var draft = twoMentions();
        var plain = Fragment.plain("@Same ");
        var copied = draft.copy(draft.range(7, 11));
        assertTrue(draft.replace(draft.range(0, 6), plain));
        assertEquals(List.of(new Mention(player.actor(), 6)), draft.mentions(group));
        assertTrue(draft.replace(draft.range(0, 5), copied));
        assertEquals(List.of(new Mention(player.actor(), 0), new Mention(player.actor(), 6)), draft.mentions(group));
        assertEquals(List.of(), draft.mentions(new Group(group.id(), group.name(), List.of(owner, maid))));
    }

    @Test public void boundaryAndLengthChecksPreserveExistingMentions() {
        var draft = twoMentions();
        assertFalse(draft.replace(draft.range(5, 6), Fragment.plain("")));
        assertFalse(draft.replace(draft.range(0, 0), Fragment.plain("x")));
        var copied = draft.copy(draft.range(0, 6));
        assertTrue(draft.replace(draft.range(12, 12), Fragment.plain("x".repeat(GroupChat.MAX_TEXT - 12))));
        assertFalse(draft.replace(draft.range(0, 0), copied));
        assertEquals(List.of(new Mention(maid.actor(), 0), new Mention(player.actor(), 6)), draft.mentions(group));
    }

    private GroupMentionDraft twoMentions() {
        var draft = new GroupMentionDraft();
        assertEquals("@Same ", draft.insert(maid, 0, 0));
        assertEquals("@Same @Same ", draft.insert(player, 6, 6));
        return draft;
    }

    private static GroupMentionEditBox editBox(GroupMentionDraft draft) {
        var box = new GroupMentionEditBox(null, draft, new GroupMentionEditBox.Clipboard());
        box.setMaxLength(GroupChat.MAX_TEXT);
        box.setValue(draft.text());
        return box;
    }
}
