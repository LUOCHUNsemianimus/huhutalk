package com.huhutalk.core.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GoalChatCommandTest {
    @Test
    public void recognizesExplicitCommandsWithSeparateScopes() {
        assertEquals(GoalChatCommand.PAUSE, GoalChatCommand.parse(" 请暂停任务！ ", true));
        assertEquals(GoalChatCommand.RESUME, GoalChatCommand.parse("Resume the task.", true));
        assertEquals(GoalChatCommand.CLEAR, GoalChatCommand.parse("取消当前任务", false));
        assertEquals(GoalChatCommand.CLEAR, GoalChatCommand.parse("清除小队任务", true));
        assertEquals(GoalChatCommand.RECALL, GoalChatCommand.parse("召回小队", true));
        assertEquals(GoalChatCommand.RECALL, GoalChatCommand.parse(" 到我这里来！ ", false));
        assertNull(GoalChatCommand.parse("到我这里来", true));
        assertEquals(GoalChatCommand.PAUSE, GoalChatCommand.parse("暂停任务", false));
        assertEquals(GoalChatCommand.RESUME, GoalChatCommand.parse("续办任务", false));
        assertNull(GoalChatCommand.parse("取消当前任务", true));
        assertNull(GoalChatCommand.parse("清除小队任务", false));
    }

    @Test
    public void progressQuestionsAndMentionsRemainConversation() {
        assertNull(GoalChatCommand.parse("任务暂停了吗？", true));
        assertNull(GoalChatCommand.parse("别取消任务。", false));
        assertNull(GoalChatCommand.parse("你可以说取消任务，但我只想问进度。", false));
        assertNull(GoalChatCommand.parse("did she say cancel the task?", false));
        assertNull(GoalChatCommand.parse("召回和取消任务有什么区别？", true));
        assertNull(GoalChatCommand.parse("你能和我说一下怎么到我这里来吗？", false));
        assertNull(GoalChatCommand.replacement("我刚才说了换任务：种小麦"));
        assertEquals("种小麦", GoalChatCommand.replacement(" 换任务： 种小麦 "));
    }
}
