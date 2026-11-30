package com.huhutalk.core.chat;

import java.util.regex.Pattern;

final class SpaceReplyRequest {
    private SpaceReplyRequest() {}

    private static final Pattern SPACE = Pattern.compile("空间|动态|朋友圈|space|timeline", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMENT = Pattern.compile("评论|留言|回复|comments?|repl(?:y|ies)|respond", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASK = Pattern.compile(
            "(?:^|[。！？.!?]\\s*)(?:请|麻烦|能不能|可以|能|帮我|帮忙|记得|去|补回|回复|给|把|"
                    + "please\\b|(?:can|could|would|will) you\\b|(?:go )?(?:reply|respond)\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPLY_INTENT = Pattern.compile("回|答复|repl(?:y|ies)|respond|answer", Pattern.CASE_INSENSITIVE);
    private static final Pattern REFUSAL = Pattern.compile(
            "不要|不用|别回|不必|无需|不想|禁止|不能|没有让|\\b(?:do not|don.t|never|without|stop|no need|must not)\\b",
            Pattern.CASE_INSENSITIVE);

    static boolean isExplicit(String text) {
        String source = text.strip();
        return ASK.matcher(source).find() && SPACE.matcher(source).find() && COMMENT.matcher(source).find()
                && REPLY_INTENT.matcher(source).find() && !REFUSAL.matcher(source).find();
    }
}
