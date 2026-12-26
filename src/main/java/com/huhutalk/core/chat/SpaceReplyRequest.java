package com.huhutalk.core.chat;

import java.util.regex.Pattern;

final class SpaceReplyRequest {
    private SpaceReplyRequest() {}
    private static final Pattern SPACE = Pattern.compile("空间|动态|朋友圈|\\b(?:space|timeline)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMENT = Pattern.compile("评论|留言|\\b(?:comments?|replies)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASK = Pattern.compile(
            "^(?:(?:请|麻烦|可以|能|记得)?你?(?:帮我|帮忙)?去?\\s*(?:回复|答复|补回|回一下|回应)"
            + "|(?:please\\s+|(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?|go\\s+)?(?:reply|respond|answer)\\b)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REFUSAL = Pattern.compile("不要|不用|别回|不必|无需|不想|禁止|不能|没有让|\\b(?:do not|don.t|never|without|stop|no need|must not)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern UUID_TEXT = Pattern.compile("(?<![0-9a-f])[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?![0-9a-f])", Pattern.CASE_INSENSITIVE);

    static boolean isExplicit(String text) {
        String source = text.strip();
        return ASK.matcher(source).find() && SPACE.matcher(source).find() && COMMENT.matcher(source).find()
                && !REFUSAL.matcher(source).find();
    }

    static boolean validTarget(String text, String post, String quote) {
        if (quote.isBlank() || quote.equalsIgnoreCase(post) || quote.length() > 256 || (!post.isEmpty() && !UUID_TEXT.matcher(post).matches())
                || !text.contains(quote) || !text.contains(post)) return false;
        var ids = UUID_TEXT.matcher(text);
        while (ids.find()) {
            if (!ids.group().equalsIgnoreCase(quote) && !ids.group().equalsIgnoreCase(post)) return false;
        }
        return true;
    }
}
