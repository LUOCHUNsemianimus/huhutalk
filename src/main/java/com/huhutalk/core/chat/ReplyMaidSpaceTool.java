package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

public final class ReplyMaidSpaceTool implements ITool<ReplyMaidSpaceTool.Request> {
    private static final Pattern EXPLICIT = Pattern.compile(
            "^(?:(?:请|麻烦|帮我|请帮我)?回复|(?:please )?(?:reply|respond) to)\s*.*(?:空间|动态|Space)\s*.*(?:评论|留言|comment).*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UUID_IN_TEXT = Pattern.compile(
            "\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b", Pattern.CASE_INSENSITIVE);
    private static final String TARGET = "Ask the owner for a unique visible comment ID or exact excerpt.";

    public record Request(String postId, String quote) {}

    public String id() { return "huhutalk_reply_to_space_comment"; }

    public String summary(EntityMaid maid) {
        return "Only use when the current owner explicitly asks for a Space comment reply. "
                + "Use the exact comment ID or excerpt and optional post ID from that owner message.";
    }

    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return root.addProperties("post_id", StringParameter.create().setDescription("Post UUID given by owner"))
                .addProperties("comment", StringParameter.create().setDescription("Comment UUID or exact excerpt given by owner"));
    }

    public Codec<Request> codec() {
        return RecordCodecBuilder.create(builder -> builder.group(
                Codec.STRING.optionalFieldOf("post_id", "").forGetter(Request::postId),
                Codec.STRING.optionalFieldOf("comment", "").forGetter(Request::quote)
        ).apply(builder, Request::new));
    }

    public LLMCallback onCall(String callId, Request request, LLMCallback callback) {
        return callback.addToolResult("Space replies require asynchronous execution.", callId);
    }

    public CompletableFuture<LLMCallback> onCallAsync(String callId, Request request, LLMCallback callback, LLMClient client) {
        return CommentMaidSpaceTool.inPhone(callId, callback, phone -> {
            String text = phone.getAgentGoalRequestText().strip();
            if (!EXPLICIT.matcher(text).matches() || Pattern.compile("不要|别回|不用|禁止|\b(?:never|do not|don't)\b",
                    Pattern.CASE_INSENSITIVE).matcher(text).find()) {
                return CommentMaidSpaceTool.result("The current owner message must explicitly request a Space reply.");
            }
            String quote = request.quote().strip();
            String post = request.postId().strip();
            if (quote.length() > 256 || (!post.isEmpty() && !UUID_IN_TEXT.matcher(post).matches())
                    || !text.contains(quote) || !text.contains(post)) return CommentMaidSpaceTool.result(TARGET);
            var supplied = UUID_IN_TEXT.matcher(text);
            while (supplied.find()) {
                if (!supplied.group().equalsIgnoreCase(quote) && !supplied.group().equalsIgnoreCase(post)) {
                    return CommentMaidSpaceTool.result(TARGET);
                }
            }
            var targets = SpaceService.findRequestedMaidReplies(phone.getSender(), phone.getMaid(), phone.getStableId(),
                    post.isEmpty() ? null : UUID.fromString(post), quote);
            if (targets.size() != 1) return CommentMaidSpaceTool.result(TARGET);
            var target = targets.get(0);
            if (target.alreadyReplied()) return CommentMaidSpaceTool.result("The maid already replied to that comment.");
            return CommentMaidSpaceTool.generate(phone, target.post().id(), target.incoming().id(),
                    SpaceService.replyContext(SpaceSubject.maid(phone.getStableId()), target));
        });
    }
}
