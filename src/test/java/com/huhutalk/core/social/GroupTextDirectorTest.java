package com.huhutalk.core.social;

import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupTextDirectorTest {
    @Test
    public void quietInstructionKeepsNormalQuestionHandling() {
        assertEquals(GroupTextDirector.INSTRUCTION, GroupTextDirector.instruction(false));
        var quiet = GroupTextDirector.instruction(true);
        assertTrue(quiet.startsWith(GroupTextDirector.INSTRUCTION));
        assertTrue(quiet.contains("pass silently"));
        assertTrue(quiet.contains("Answer genuine questions and direct addresses normally"));
    }

    @Test
    public void ordinaryReplySilenceInstructionUsesTheAcceptedEnvelope() {
        var instruction = GroupTextDirector.EXPLICIT_SILENCE_INSTRUCTION;
        var envelope = instruction.substring(instruction.indexOf('{'), instruction.indexOf('}') + 1);
        assertTrue(GroupChatScheduler.explicitPlayerSilence(envelope));
        assertFalse(GroupTextDirector.REPLY_INSTRUCTION.contains(envelope));
        assertFalse(GroupTextDirector.FOLLOWUP_INSTRUCTION.contains(envelope));
    }

    @Test
    public void onlyAuthorizesVisibleTextActions() {
        var maid = UUID.randomUUID();
        var allowed = Set.of(maid);
        var visible = Set.of(12L);
        var single = plan("continue", maid, 12, "text");
        assertNotNull(GroupTextDirector.decodePlan(single, allowed, visible));
        assertNull(GroupTextDirector.decodePlan(single.replace("]}", ",{\"action\":\"end\"}]}"), allowed, visible));
        assertNull(GroupTextDirector.decodePlan(plan("continue", UUID.randomUUID(), 12, "text"), allowed, visible));
        assertNull(GroupTextDirector.decodePlan(plan("continue", maid, 13, "text"), allowed, visible));
        assertNull(GroupTextDirector.decodePlan(plan("invite_wait", maid, 12, "text"), allowed, visible));
        assertNull(GroupTextDirector.decodePlan(plan("continue", maid, 12, "sticker_hint"), allowed, visible));
        assertNull(GroupTextDirector.decodePlan(plan("retrieve_history", maid, 12, "text"), allowed, visible));
    }

    @Test
    public void stableGroupScopedContextRequestHasNoPersonalTarget() {
        var group = UUID.randomUUID();
        var player = UUID.randomUUID();
        var request = GroupTextDirector.request(group, player, 12);
        assertEquals(request, GroupTextDirector.request(group, player, 12));
        assertNotEquals(request.id(), GroupTextDirector.request(group, player, 13).id());
        assertNotEquals(request.id(), GroupTextDirector.request(UUID.randomUUID(), player, 12).id());
        assertEquals(GroupDialogueScheduler.Trigger.CONTEXT, request.trigger());
        assertTrue(request.targetMaid().isEmpty());
        assertTrue(request.scope().call().isEmpty());
    }

    private static String plan(String action, UUID actor, long sequence, String type) {
        return """
                {"actions":[{"action":"%s","actorId":"%s","replyTo":%d,"purpose":"answer","messageType":"%s"}]}
                """.formatted(action, actor, sequence, type);
    }
}
