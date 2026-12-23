package com.huhutalk.core.social;

import org.junit.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupChatDirectorTest {
    @Test public void futureSecondQuoteNeverExecutesOrDiscardsValidFirstSpeaker() {
        var id=UUID.randomUUID();
        var actors=Set.of(id);
        var visible=Set.of(4L);
        String action="""
                {"action":"continue","actorId":"%s","replyTo":%d,"purpose":"talk","messageType":"text"}
                """;
        String first=action.formatted(id,4);
        java.util.function.Function<String,String> plan=next->
                "{\"actions\":["+first+","+next+",{\"action\":\"end\"}]}";
        var future=plan.apply(action.formatted(id,5));
        var result=GroupChatDirector.decodeText(future,actors,visible,true,4);
        assertEquals(2,result.size());
        assertEquals(4,result.getFirst().replyTo());
        assertTrue(result.getLast().ends());
        assertNull(GroupChatDirector.decode(future,actors,visible,true));
        assertNull(GroupChatDirector.decodeText(future,actors,visible,true,5));
        assertNull(GroupChatDirector.decodeText(future,actors,Set.of(),true,4));
        assertNull(GroupChatDirector.decodeText(plan.apply(action.formatted(id,3)),actors,visible,true,4));
        assertNull(GroupChatDirector.decodeText(plan.apply(action.formatted(id,6)),actors,visible,true,4));
        assertNull(GroupChatDirector.decodeText(plan.apply(action.formatted(UUID.randomUUID(),5)),actors,visible,true,4));
        assertNull(GroupChatDirector.decodeText(future+"!",actors,visible,true,4));
    }

    @Test public void firstEndUsesOnePublicActorOnlyForUnansweredOrPacedTurns() {
        var actor=UUID.randomUUID();
        var end=GroupChatDirector.decode("{\"action\":\"end\"}",Set.of(actor),Set.of(7L)).getFirst();
        var first=GroupChatDirector.firstAction(end,0,false,false,actor,7);
        assertEquals("continue",first.action());
        assertEquals(actor,first.actorId());
        assertEquals(7L,first.replyTo());
        assertSame(end,GroupChatDirector.firstAction(end,1,false,false,actor,7));
        assertSame(end,GroupChatDirector.firstAction(end,0,false,false,null,7));
        assertSame(end,GroupChatDirector.firstAction(end,0,false,false,actor,0));
        assertSame(end,GroupChatDirector.firstAction(end,0,true,false,actor,0));
        var opening=GroupChatDirector.firstAction(end,0,true,true,actor,0);
        assertFalse(opening.ends());
        assertEquals(0L,opening.replyTo());
        assertSame(end,GroupChatDirector.firstAction(end,1,true,true,actor,0));
        var sticker=new GroupChatDirector.Action("continue",UUID.randomUUID(),7,"react","sticker_hint");
        assertSame(sticker,GroupChatDirector.firstAction(sticker,0,false,false,actor,7));
        assertSame(first,GroupChatDirector.firstAction(first,0,false,false,actor,7));
    }

    @Test public void reactionRequiresExplicitSilenceWithoutSideEffects() {
        assertTrue(GroupChatScheduler.explicitPlayerSilence("{\"mode\":\"silence\",\"text\":\"\"}"));
        for(var invalid:new String[]{null,"","error","{}","{\"mode\":\"silence\"}",
                "{\"mode\":\"private\",\"text\":\"\"}",
                "{\"mode\":\"silence\",\"text\":\"\",\"picnic\":true}",
                "{\"mode\":\"silence\",\"text\":\"\",\"stickerId\":\"unknown\"}"})
            assertFalse(GroupChatScheduler.explicitPlayerSilence(invalid));
        assertTrue(GroupChatScheduler.validText("……",false));
    }

    @Test public void textPrioritiesDoNotChangeVideoOrRequireEndlessReplies() {
        var variants=new java.util.HashSet<String>();
        for(var pace:com.huhutalk.common.chat.PaceProfile.values()){
            var open=GroupChatDirector.textInstruction(true,true,true,pace);
            assertTrue(open.contains("No news is needed"));
            assertTrue(variants.add(open));
            assertFalse(GroupChatDirector.textInstruction(true,false,true,pace).contains("scheduled opening"));
        }
        assertTrue(GroupChatDirector.textInstruction(false,true,false,null).contains("sourceSequence now"));
        assertFalse(GroupChatDirector.INSTRUCTION.contains("scheduled opening"));
    }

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

    @Test public void onlyOpeningCanRecoverLaterNextQuote() {
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var actors = Set.of(a,b);
        var visible = Set.of(15L);
        var first = action("continue",a,"0");
        var second = action("continue",b,"15");
        var next = action("continue",b,"16");
        var invite = action("invite_wait",a,"0");
        var value = plan(first,second,next,invite);
        var p = GroupChatDirector.textPlan(value,actors,visible,true,15,true);
        assertTrue(p.openerOnly());
        assertEquals(2,p.actions().size());
        assertEquals(a,p.actions().getFirst().actorId());
        assertTrue(p.actions().getLast().ends());
        assertEquals(new GroupChatDirector.Diagnostic(GroupChatDirector.Fault.NEXT_QUOTE,3,2),p.diagnostic());
        assertFalse(GroupChatDirector.textPlan(value,actors,visible,true,15,false).accepted());
        assertFalse(GroupChatDirector.textPlan(plan(second,second,next),actors,visible,false,15,true).accepted());
        assertFalse(GroupChatDirector.textPlan(value,actors,Set.of(),true,15,true).accepted());
        assertFalse(GroupChatDirector.textPlan(value,Set.of(a),visible,true,15,true).accepted());
        assertFalse(GroupChatDirector.textPlan(plan(first,second,action("invite_wait",a,"16")),actors,visible,true,15,true).accepted());
        var full = GroupChatDirector.textPlan(plan(first,second,invite),actors,visible,true,15,true);
        assertNull(full.diagnostic());
        assertTrue(full.actions().getLast().waits());
    }

    @Test public void neverSkipBadSuffixOrLogContent() {
        var id = UUID.randomUUID();
        var actors = Set.of(id);
        var first = action("continue",id,"0");
        var next = action("continue",id,"16");
        for (String bad : new String[]{next,action("continue",UUID.randomUUID(),"0"),
                action("continue",id,"17"),action("continue",id,"12"),action("continue",id,"1.5"),
                first.replace("answer"," "),first.replace("text","picture"),
                first.replace("{","{\"purpose\":\"secret\","),
                "{\"action\":\"invite_wait\"}", "{\"action\":\"end\",\"purpose\":\"secret\"}"}) {
            var result = GroupChatDirector.textPlan(plan(first,first,next,bad),actors,Set.of(),true,15,true);
            assertFalse(result.accepted());
            assertFalse(result.diagnostic().toString().contains(id.toString()));
            assertFalse(result.diagnostic().toString().contains("secret"));
        }
        for (String invalid : new String[]{plan(first,first,next)+"!", plan(first,first,next).substring(0,20),
                plan(next,first),plan(first.replace("text","sticker_hint"),first,next),
                plan(first,first,next,first,first,first,first,first,first)}) {
            assertFalse(GroupChatDirector.textPlan(invalid,actors,Set.of(),true,15,true).accepted());
        }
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
