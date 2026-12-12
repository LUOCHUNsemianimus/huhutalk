package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

public final class SetMaidSpaceVisibilityTool implements ITool<MaidVisibilityChange> {
    private static final Codec<MaidVisibilityChange> CODEC = Codec.STRING.comapFlatMap(value -> switch (value) {
        case "owner_only" -> DataResult.success(MaidVisibilityChange.OWNER_ONLY);
        case "public_new_posts" -> DataResult.success(MaidVisibilityChange.PUBLIC_NEW_POSTS);
        case "public_include_history" -> DataResult.success(MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        default -> DataResult.error(() -> "Unknown Space visibility choice");
    }, SetMaidSpaceVisibilityTool::visibilityId).fieldOf("visibility").codec();

    @Override
    public String id() {
        return "huhutalk_set_maid_space_visibility";
    }

    @Override
    public String summary(EntityMaid maid) {
        return "Use for an explicit request from the owner in private phone text to change your Space visibility. "
                + "owner_only restricts all posts to the owner. public_new_posts opens new posts and preserves "
                + "restricted history. Choose public_include_history only if the owner explicitly asks to open past posts.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        return root.addProperties("visibility", StringParameter.create()
                .addEnumValues("owner_only", "public_new_posts", "public_include_history"), true);
    }

    @Override
    public Codec<MaidVisibilityChange> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, MaidVisibilityChange change, LLMCallback callback) {
        if (change == null || !(callback instanceof HuhuTalkChatCallback phone) || phone.getSender() == null) {
            return callback.addToolResult("A private owner phone session and a visibility choice are required.", callId);
        }
        String result = phone.runWithActiveAgentSession(() -> apply(phone, change))
                .orElse("The private phone turn has ended.");
        return callback.addToolResult(result, callId);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, MaidVisibilityChange change,
                                                      LLMCallback callback, LLMClient client) {
        if (callback instanceof HuhuTalkChatCallback phone && phone.getSender() != null) {
            var server = phone.getSender().getServer();
            if (server != null && !server.isSameThread()) {
                return server.submit(() -> onCall(callId, change, callback));
            }
        }
        return CompletableFuture.completedFuture(onCall(callId, change, callback));
    }

    private static String apply(HuhuTalkChatCallback phone, MaidVisibilityChange change) {
        if (!phone.isAuthenticatedOwnerText()) return "A live private owner phone text is required.";
        try {
            if (SpaceService.setMaidVisibilityFromOwnerChat(phone.getSender(), phone.getMaid(),
                    phone.getStableId(), change)) {
                return "Space visibility choice applied: " + visibilityId(change);
            }
            return "The session maid or its ownership could not be verified.";
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not save Space visibility for maid {}", phone.getStableId(), failure);
            return "Could not save the requested Space visibility.";
        }
    }

    private static String visibilityId(MaidVisibilityChange change) {
        return switch (change) {
            case OWNER_ONLY -> "owner_only";
            case PUBLIC_NEW_POSTS -> "public_new_posts";
            case PUBLIC_INCLUDE_HISTORY -> "public_include_history";
        };
    }
}
