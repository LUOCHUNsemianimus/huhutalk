package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.PhoneHelper;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.core.social.SocialModel.Reply;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.core.space.SpaceStore.MaidReplyTarget;
import com.huhutalk.core.space.SpaceStore.MaidCommentResult;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

public final class ReplyMaidSpaceTool implements ITool<ReplyMaidSpaceTool.Request> {
    private static final long TURN_TIMEOUT = TimeUnit.MINUTES.toNanos(2);
    private static final double FACE_RANGE_SQUARED = 64;
    private static final String NO_SESSION = "A current owner phone text or nearby in-person request is required.";
    private static final String NO_TARGET = "I couldn't identify a visible space comment. Ask the owner for a comment ID or exact excerpt.";
    private static final String FAILED = "No space reply was posted because generation failed. The owner can ask again.";
    private static final String STORAGE = "The space reply could not be confirmed because storage failed.";
    private static final Pattern UUID_IN_TEXT = Pattern.compile(
            "\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b", Pattern.CASE_INSENSITIVE);
    private static final Map<EntityMaid, NativeTurn> NATIVE_LATEST = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<LLMCallback, NativeTurn> NATIVE_TURNS = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<MinecraftServer, Set<String>> pending = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<LLMCallback> attempted = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    public record Request(String postId, String quote) {}

    private static final Codec<Request> CODEC = RecordCodecBuilder.create(builder -> builder.group(
            Codec.STRING.optionalFieldOf("post_id", "").forGetter(Request::postId),
            Codec.STRING.optionalFieldOf("comment", "").forGetter(Request::quote)
    ).apply(builder, Request::new));

    @Override
    public String id() {
        return "huhutalk_reply_to_space_comment";
    }

    @Override
    public String summary(EntityMaid maid) {
        return """
                Use once only when the current owner explicitly asks you to post a reply to a space comment.
                Supply an exact excerpt or ID of the target comment from the owner's current message, if present.
                Supply a post ID only if the owner gave it in the current message. Omit unknown values.
                Never pass a reply draft or private instructions. If the tool asks for clarification, ask the owner
                for a comment ID or exact excerpt and wait for their next explicit reply request.
                Report the result without claiming success unless confirmed.
                """;
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return root.addProperties("post_id", StringParameter.create().setDescription("Exact post UUID given by the owner"))
                .addProperties("comment", StringParameter.create().setDescription("Exact comment UUID or excerpt given by the owner"));
    }

    @Override
    public Codec<Request> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, Request request, LLMCallback callback) {
        return callback.addToolResult("Space replies require asynchronous tool execution.", callId);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, Request request, LLMCallback callback,
                                                      LLMClient client) {
        MinecraftServer server = callback.getMaid().getServer();
        if (server == null) return CompletableFuture.failedFuture(new IllegalStateException(NO_SESSION));
        return server.submit(() -> start(server, callback, request)).thenCompose(Function.identity())
                .thenApplyAsync(result -> callback.addToolResult(result, callId), server);
    }

    private CompletableFuture<String> start(MinecraftServer server, LLMCallback callback, Request request) {
        OwnerRequest ownerRequest = currentOwner(callback);
        if (ownerRequest == null) return CompletableFuture.completedFuture(NO_SESSION);
        String text = ownerRequest.text();
        if (!SpaceReplyRequest.isExplicit(text)) {
            return CompletableFuture.completedFuture("The current owner message must explicitly ask for a space reply.");
        }
        String quote = request.quote().strip();
        String post = request.postId().strip();
        if (quote.length() > 256 || post.length() > 36 || !text.contains(quote) || !text.contains(post)) {
            return CompletableFuture.completedFuture(NO_TARGET);
        }
        var suppliedId = UUID_IN_TEXT.matcher(text);
        while (suppliedId.find()) {
            if (!suppliedId.group().equalsIgnoreCase(post) && !suppliedId.group().equalsIgnoreCase(quote)) {
                return CompletableFuture.completedFuture(NO_TARGET);
            }
        }
        var owner = ownerRequest.owner();
        var maid = callback.getMaid();
        try {
            UUID postId = post.isEmpty() ? null : UUID.fromString(post);
            var targets = SpaceService.findRequestedMaidReplies(owner, maid, postId, quote);
            if (targets.size() != 1) return CompletableFuture.completedFuture(NO_TARGET);
            var target = targets.getFirst();
            if (target.alreadyReplied()) return CompletableFuture.completedFuture("I already replied to that comment.");
            var model = MaidSpacePublishing.requestedReplyModel(maid);
            if (model.isEmpty()) return CompletableFuture.completedFuture(FAILED);
            var worldPending = pending.computeIfAbsent(server, ignored -> new HashSet<>());
            var maidId = ownerRequest.maidId();
            if (!worldPending.add(maidId)) return CompletableFuture.completedFuture("I am already preparing a space reply.");
            try {
                if (!attempted.add(callback)) {
                    worldPending.remove(maidId);
                    return CompletableFuture.completedFuture("This turn has already requested a space reply.");
                }
                var policy = SpaceService.socialPolicy(server);
                var scope = new SocialPolicyStore.Scope(owner.getUUID(), maidId);
                var receipt = policy.reserveRequestedSpaceReply(scope, target.incoming().id(), System.currentTimeMillis());
                CompletableFuture<Reply> generation;
                try {
                    generation = model.get().request(target);
                } catch (RuntimeException failure) {
                    HuhuTalk.LOGGER.warn("Could not dispatch requested space reply {}", receipt.id(), failure);
                    generation = CompletableFuture.failedFuture(failure);
                }
                return generation.handleAsync((reply, failure) -> {
                    try {
                        return finish(callback, ownerRequest, target, policy, receipt, reply, failure);
                    } finally {
                        worldPending.remove(maidId);
                    }
                }, server);
            } catch (IOException | RuntimeException failure) {
                worldPending.remove(maidId);
                throw failure;
            }
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not start requested space reply", failure);
            return CompletableFuture.completedFuture(STORAGE);
        }
    }

    private static String finish(LLMCallback callback, OwnerRequest original, MaidReplyTarget target,
                                 SocialPolicyStore policy, SocialPolicyStore.Request receipt, Reply reply,
                                 Throwable failure) {
        try {
            if (failure != null || reply == null) {
                policy.settle(receipt.id(), Status.UNKNOWN, "no_callback", null, null);
                return FAILED;
            }
            if (reply.status() != Status.SUCCEEDED) {
                policy.settle(receipt.id(), reply.status(), reply.result(), reply.usage(), null);
                return FAILED;
            }
            if (!original.equals(currentOwner(callback))) {
                policy.settle(receipt.id(), Status.FAILED, "eligibility_changed", reply.usage(), null);
                return NO_SESSION;
            }
            if ("SKIP".equals(reply.text().strip())) {
                policy.settle(receipt.id(), Status.SUCCEEDED, "silent", reply.usage(), null);
                return "I left that comment without a reply.";
            }
            var result = SpaceService.addRequestedMaidReply(original.owner(), callback.getMaid(), target.post().id(),
                    target.incoming().id(), reply.text());
            policy.settle(receipt.id(), result == MaidCommentResult.UNAVAILABLE
                    ? Status.FAILED : Status.SUCCEEDED, result.name().toLowerCase(Locale.ROOT), reply.usage(), null);
            return switch (result) {
                case PUBLISHED -> "I posted a reply directly to that space comment.";
                case ALREADY_PUBLISHED -> "I already replied to that comment.";
                case UNAVAILABLE -> "That comment is no longer available.";
            };
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.warn("Could not finish requested space reply {}", receipt.id(), error);
            try {
                policy.settle(receipt.id(), Status.UNKNOWN, "delivery_or_receipt_error",
                        reply == null ? null : reply.usage(), null);
            } catch (IOException receiptError) {
                HuhuTalk.LOGGER.warn("Could not settle requested space reply {}", receipt.id(), receiptError);
            }
            return STORAGE;
        }
    }

    private static OwnerRequest currentOwner(LLMCallback callback) {
        EntityMaid maid = callback.getMaid();
        if (!MaidSpacePublishing.isEligible(maid) || !(maid instanceof StableIdProvider identity)) return null;
        var server = maid.getServer();
        if (server == null || !server.isSameThread()) return null;
        String maidId = identity.getStableId();
        ServerPlayer owner;
        String source;
        if (callback instanceof HuhuTalkChatCallback phone) {
            if (!phone.isPrivateOwnerText() || !phone.isAgentGoalEnabled()
                    || !PhoneHelper.hasPhone(maid) || !maidId.equals(phone.getStableId())) return null;
            owner = phone.getSender();
            source = phone.getAgentGoalRequestText();
        } else {
            var turn = NATIVE_TURNS.get(callback);
            if (turn == null || NATIVE_LATEST.get(maid) != turn || System.nanoTime() - turn.startedAt() > TURN_TIMEOUT
                    || !nearby(maid, turn.owner())) return null;
            owner = turn.owner();
            source = turn.text();
        }
        if (owner == null || !owner.isAlive() || owner.isRemoved() || !maid.isOwnedBy(owner)
                || owner.getServer() != server || server.getPlayerList().getPlayer(owner.getUUID()) != owner) return null;
        return new OwnerRequest(owner, maidId, source);
    }

    private static boolean nearby(EntityMaid maid, ServerPlayer owner) {
        return owner.level() == maid.level() && owner.distanceToSqr(maid) <= FACE_RANGE_SQUARED;
    }

    public static NativeTurn beginNativeTurn(EntityMaid maid, ServerPlayer sender, String text) {
        if (!maid.isOwnedBy(sender) || !nearby(maid, sender)) return null;
        var turn = new NativeTurn(sender, text, System.nanoTime());
        NATIVE_LATEST.put(maid, turn);
        return turn;
    }

    public static void bindNativeTurn(LLMCallback callback, NativeTurn turn) {
        if (turn != null && NATIVE_LATEST.get(callback.getMaid()) == turn) NATIVE_TURNS.put(callback, turn);
    }

    public record NativeTurn(ServerPlayer owner, String text, long startedAt) {}
    private record OwnerRequest(ServerPlayer owner, String maidId, String text) {}
}
