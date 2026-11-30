package com.huhutalk.core.chat;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReplyMaidSpaceToolTest {
    @Test public void aCurrentExplicitRequestIsRequiredInEitherLanguage() {
        assertTrue(SpaceReplyRequest.isExplicit("请帮我回复空间里那条留言。"));
        assertTrue(SpaceReplyRequest.isExplicit("Could you reply to the comment on your space post?"));
        assertFalse(SpaceReplyRequest.isExplicit("有没有回复空间里的评论？"));
        assertFalse(SpaceReplyRequest.isExplicit("请不要回复空间评论。"));
        assertFalse(SpaceReplyRequest.isExplicit("Please don't reply to the space comment."));
        assertFalse(SpaceReplyRequest.isExplicit("She said, ‘please reply to the space comment.’"));
        assertFalse(SpaceReplyRequest.isExplicit("Please tell me about your space comments."));
    }
}
