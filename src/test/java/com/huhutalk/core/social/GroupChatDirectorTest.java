package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupChatDirectorTest {
    @Test
    public void plannedEndRequiresOneCommittedPlayerReply() {
        assertFalse(GroupChatDirector.mayEndPlayerTurn(0));
        assertTrue(GroupChatDirector.mayEndPlayerTurn(1));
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
        assertEquals(actor, actions.get(0).actorId());
        assertEquals(actor, actions.get(actions.size() - 1).actorId());
        assertTrue(actions.get(actions.size() - 1).waits());
        assertNull(GroupChatDirector.decode(plan(first, second), Set.of(actor), Set.of(12L)));
        assertNull(GroupChatDirector.decode(plan(second, first), Set.of(actor), Set.of(12L, 13L)));
        assertEquals(GroupChatDirector.child(actor, 0), GroupChatDirector.child(actor, 0));
        assertNotEquals(GroupChatDirector.child(actor, 0), GroupChatDirector.child(actor, 1));
        var waited = GroupChatDirector.decode(plan(first, "{\"action\":\"invite_wait\"}"),
                Set.of(actor), Set.of(12L));
        assertEquals(1, waited.size());
        assertTrue(waited.get(0).waits());
        assertEquals(actor, waited.get(0).actorId());
        assertNull(GroupChatDirector.decode(plan("{\"action\":\"invite_wait\"}"), Set.of(actor), Set.of(12L)));
        UUID other = UUID.randomUUID();
        String partial = "{\"action\":\"invite_wait\",\"actorId\":\"%s\",\"purpose\":\"ask\"}".formatted(other);
        var both = GroupChatDirector.decode(plan(first, partial), Set.of(actor, other), Set.of(12L));
        assertEquals(other, both.get(both.size() - 1).actorId());
        assertEquals(12, both.get(both.size() - 1).replyTo());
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
        assertEquals("answer", withCommentary.get(0).purpose());
        assertNull(GroupChatDirector.decode(plan(action.replace("}", ",\"actorId\":\"" + actor + "\"}")),
                Set.of(actor), Set.of(12L)));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\"}"), Set.of(), Set.of()).get(0).ends());
        assertTrue(GroupChatDirector.decode("{\"action\":\"end\"}", Set.of(), Set.of()).get(0).ends());
        assertNull(GroupChatDirector.decode("{\"action\":\"end\",\"actorId\":\"unexpected\"}", Set.of(), Set.of()));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\",\"actorId\":null,\"replyTo\":null,\"reason\":\"complete\"}"),
                Set.of(), Set.of()).get(0).ends());
        assertNull(GroupChatDirector.decode(plan(action.replace("12", "null")), Set.of(actor), Set.of(12L)));
    }

    @Test
    public void autonomousOpeningCanEndSilentlyOrSpeakWithoutQuote() {
        UUID actor = UUID.randomUUID();
        String opening = plan(action("continue", actor, "0"));
        assertTrue(GroupChatDirector.decode(plan("{\"action\":\"end\"}"), Set.of(), Set.of(), true).get(0).ends());
        assertEquals(0L, GroupChatDirector.decode(opening, Set.of(actor), Set.of(), true).get(0).replyTo());
        assertNull(GroupChatDirector.decode(opening, Set.of(actor), Set.of(0L)));
    }

    @Test
    public void textRecoveryKeepsOnlyTheValidOpener() {
        var actor = UUID.randomUUID();
        var visible = Set.of(12L);
        var first = action("continue", actor, "0");
        var second = action("continue", actor, "12");
        var unknown = action("continue", actor, "13");
        var result = GroupChatDirector.textPlan(plan(first, second, unknown), Set.of(actor), visible, true, 12, true);
        assertTrue(result.openerOnly());
        assertEquals(0L, result.actions().get(0).replyTo());
        assertTrue(result.actions().get(1).ends());
        assertFalse(GroupChatDirector.textPlan(plan(first, second, unknown), Set.of(actor), visible, true, 12, false).accepted());
        assertFalse(GroupChatDirector.textPlan(plan(first, second, unknown) + "!", Set.of(actor), visible, true, 12, true).accepted());
    }

    @Test
    public void firstEndRecoveryDistinguishesPlayerAndPacedOpening() {
        var actor = UUID.randomUUID();
        var end = new GroupChatDirector.Action("end", null, 0, "", "text");
        assertEquals(12L, GroupChatDirector.firstAction(end, 0, false, false, actor, 12).replyTo());
        assertSame(end, GroupChatDirector.firstAction(end, 1, false, false, actor, 12));
        assertSame(end, GroupChatDirector.firstAction(end, 0, true, false, actor, 0));
        var opening = GroupChatDirector.firstAction(end, 0, true, true, actor, 0);
        assertFalse(opening.ends());
        assertEquals(0L, opening.replyTo());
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
