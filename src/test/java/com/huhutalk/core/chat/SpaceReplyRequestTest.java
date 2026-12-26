package com.huhutalk.core.chat;
import org.junit.Test;
import static org.junit.Assert.*;
public class SpaceReplyRequestTest {
    @Test public void refusalTakesPriority() {
        assertTrue(SpaceReplyRequest.isExplicit("请回复空间评论 hello"));
        assertFalse(SpaceReplyRequest.isExplicit("请回复空间评论 hello，但是不要回复"));
        assertTrue(SpaceReplyRequest.isExplicit("Please reply to the Space comment hello"));
        assertFalse(SpaceReplyRequest.isExplicit("Please reply to the Space comment hello, but do not reply"));
    }
    @Test public void explicitUniqueTargetAndUuid() {
        String id = "12345678-1234-1234-1234-123456789abc";
        String other = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        assertTrue(SpaceReplyRequest.validTarget("请回复空间评论 " + id, "", id));
        assertFalse(SpaceReplyRequest.validTarget("请回复空间评论 " + id, "", ""));
        assertFalse(SpaceReplyRequest.validTarget("请回复空间评论 " + id + " " + other, "", id));
        assertTrue(SpaceReplyRequest.validTarget("请回复空间 " + id + " 评论 hello", id, "hello"));
        assertFalse(SpaceReplyRequest.validTarget("请回复空间评论 hello", "bad", "hello"));
    }
    @Test public void adviceAndReportedSpeechAreNotCommands() {
        assertFalse(SpaceReplyRequest.isExplicit("请解释怎么回复空间评论 hello"));
        assertFalse(SpaceReplyRequest.isExplicit("请看看我回复的空间评论 hello"));
        assertFalse(SpaceReplyRequest.isExplicit("有人说。请回复空间评论 hello"));
        assertFalse(SpaceReplyRequest.isExplicit("Please explain how to reply to a Space comment"));
        assertFalse(SpaceReplyRequest.isExplicit("Reply to a workspace comment hello"));
        assertFalse(SpaceReplyRequest.isExplicit("回复空间评论 hello？不必回复"));
        assertTrue(SpaceReplyRequest.isExplicit("请帮我回复空间里的留言 hello"));
        assertTrue(SpaceReplyRequest.isExplicit("Could you please respond to the timeline comment hello"));
    }
    @Test public void rejectAmbiguousIdsNextToChineseText() {
        String id = "12345678-1234-1234-1234-123456789abc";
        String other = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        assertFalse(SpaceReplyRequest.validTarget("回复空间评论" + id + "和" + other, "", id));
        assertFalse(SpaceReplyRequest.validTarget("回复空间评论" + id, id, id));
    }
}
