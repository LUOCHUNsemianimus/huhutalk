package com.huhutalk.core.chat;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class CommentMaidSpaceToolTest {
    @Test public void currentPlayerRequestMustAuthorizeTheExactResolvedPost() {
        UUID post = UUID.randomUUID();
        String latest = "请给我的最新一条动态评论一下";
        String previous = "请评论上一条动态";
        String quoted = "请评论那条说“去末地打龙”的动态";
        assertEquals(new ListMaidSpacePostsTool.Query("latest", "", "owner"),
                CommentMaidSpaceTool.OwnerRequest.requestedQuery(latest));
        assertEquals(new ListMaidSpacePostsTool.Query("previous", "", "visible"),
                CommentMaidSpaceTool.OwnerRequest.requestedQuery(previous));
        assertEquals(new ListMaidSpacePostsTool.Query("search", "去末地打龙", "visible"),
                CommentMaidSpaceTool.OwnerRequest.requestedQuery(quoted));
        assertEquals(post, CommentMaidSpaceTool.OwnerRequest.authorizedPostId(quoted, post.toString(), post::equals));
        assertNull(CommentMaidSpaceTool.OwnerRequest.authorizedPostId(quoted, post.toString(), ignored -> false));
        assertNull(CommentMaidSpaceTool.OwnerRequest.authorizedPostId(latest, UUID.randomUUID().toString(), post::equals));
        assertNull(CommentMaidSpaceTool.OwnerRequest.authorizedPostId("为什么不给我的动态回复😭", post.toString(), post::equals));
        assertNull(CommentMaidSpaceTool.OwnerRequest.authorizedPostId("查看我的最新动态", post.toString(), post::equals));
        assertEquals(post, CommentMaidSpaceTool.OwnerRequest.authorizedPostId("请评论空间帖子 " + post, "", ignored -> false));
        assertNull(CommentMaidSpaceTool.OwnerRequest.authorizedPostId("请评论空间帖子 " + post,
                UUID.randomUUID().toString(), ignored -> true));
    }
}
