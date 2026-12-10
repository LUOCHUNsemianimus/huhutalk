package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupChatDirectorTest {
    @Test
    public void playerEndRequiresReplyAndReviewOfCommittedContent() {
        assertEquals(GroupChatDirector.EndCheck.NEEDS_REPLY, GroupChatDirector.checkPlayerEnd(0, 7, 7));
        assertEquals(GroupChatDirector.EndCheck.NEEDS_REVIEW, GroupChatDirector.checkPlayerEnd(2, 7, 9));
        assertEquals(GroupChatDirector.EndCheck.END, GroupChatDirector.checkPlayerEnd(2, 9, 9));
    }

    @Test
    public void convergenceEscalatesWithoutDisablingPlans() {
        assertEquals(GroupChatDirector.Convergence.NORMAL, GroupChatDirector.convergence(5, 0, 20_000));
        assertEquals(GroupChatDirector.Convergence.CONSIDER_CLOSING, GroupChatDirector.convergence(20, 0, 20_000));
        assertEquals(GroupChatDirector.Convergence.PREFER_CLOSING, GroupChatDirector.convergence(10, 3, 20_000));
        UUID actor = UUID.randomUUID();
        assertNotNull(GroupChatDirector.decode(plan(action("continue", actor, "12")), Set.of(actor), Set.of(12L)));
    }

    @Test
    public void acceptsRepeatActorAndSeparatesChildRequests() {
        UUID actor = UUID.randomUUID();
        String first = action("continue", actor, "12");
        String second = action("invite_wait", actor, "13");
        var actions = GroupChatDirector.decode(plan(first, second), Set.of(actor), Set.of(12L, 13L));
        assertEquals(actor, actions.getFirst().actorId());
        assertEquals(actor, actions.getLast().actorId());
        assertTrue(actions.getLast().waits());
        assertNull(GroupChatDirector.decode(plan(first, second), Set.of(actor), Set.of(12L)));
        assertNull(GroupChatDirector.decode(plan(second, first), Set.of(actor), Set.of(12L, 13L)));
        assertEquals(GroupChatDirector.child(actor, 0), GroupChatDirector.child(actor, 0));
        assertNotEquals(GroupChatDirector.child(actor, 0), GroupChatDirector.child(actor, 1));
        var waited = GroupChatDirector.decode(plan(first, "{\"action\":\"invite_wait\"}"),
                Set.of(actor), Set.of(12L));
        assertEquals(1, waited.size());
        assertTrue(waited.getFirst().waits());
        assertEquals(actor, waited.getFirst().actorId());
        assertNull(GroupChatDirector.decode(plan("{\"action\":\"invite_wait\"}"), Set.of(actor), Set.of(12L)));
        UUID other = UUID.randomUUID();
        String partial = "{\"action\":\"invite_wait\",\"actorId\":\"%s\",\"purpose\":\"ask\"}".formatted(other);
        var both = GroupChatDirector.decode(plan(first, partial), Set.of(actor, other), Set.of(12L));
        assertEquals(other, both.getLast().actorId());
        assertEquals(12, both.getLast().replyTo());
        assertNull(GroupChatDirector.decode(plan(first, partial), Set.of(actor), Set.of(12L)));
    }

    @Test
    public void rejectsUnknownActorAndFutureDialogue() {
        UUID actor = UUID.randomUUID();
        String action = action("continue", actor, "12");
        assertNull(GroupChatDirector.decode(plan(action), Set.of(UUID.randomUUID()), Set.of(12L)));
        assertNull(GroupChatDirector.decode(plan(action.replace("12", "\"12\"")), Set.of(actor), Set.of(12L)));
        var withCommentary = GroupChatDirector.decode(plan(action.replace("}", ",\"text\":\"future\"}")),
                Set.of(actor), Set.of(12L));
        assertEquals("answer", withCommentary.getFirst().purpose());
        assertNull(GroupChatDirector.decode(plan(action.replace("}", ",\"actorId\":\"" + actor + "\"}")),
                Set.of(actor), Set.of(12L)));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\"}"), Set.of(), Set.of()).getFirst().ends());
        assertTrue(GroupChatDirector.decode("{\"action\":\"end\"}", Set.of(), Set.of()).getFirst().ends());
        assertNull(GroupChatDirector.decode("{\"action\":\"end\",\"actorId\":\"unexpected\"}", Set.of(), Set.of()));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\",\"actorId\":null,\"replyTo\":null,\"reason\":\"complete\"}"),
                Set.of(), Set.of()).getFirst().ends());
        assertNull(GroupChatDirector.decode(plan(action.replace("12", "null")), Set.of(actor), Set.of(12L)));
    }

    @Test
    public void autonomousOpeningCanEndSilentlyOrSpeakWithoutQuote() {
        UUID actor = UUID.randomUUID();
        String opening = plan(action("continue", actor, "0"));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\"}"), Set.of(), Set.of(), true).getFirst().ends());
        assertEquals(0L, GroupChatDirector.decode(opening, Set.of(actor), Set.of(), true).getFirst().replyTo());
        assertNull(GroupChatDirector.decode(opening, Set.of(actor), Set.of(0L)));
    }

    private static String plan(String... actions) {
        return "{\"actions\":[" + String.join(",", actions) + "]}";
    }

    private static String action(String kind, UUID actor, String sequence) {
        return """
                {"action":"%s","actorId":"%s","replyTo":%s,"purpose":"answer","messageType":"text"}
                """.formatted(kind, actor, sequence);
    }
}
