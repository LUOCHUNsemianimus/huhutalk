package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.core.space.SpaceService;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/** Changes this phone session's maid space using the same policy as the owner UI. */
public final class SetMaidSpaceVisibilityTool implements ITool<MaidVisibilityChange> {
    private static final Codec<MaidVisibilityChange> CODEC = Codec.STRING.comapFlatMap(value -> switch (value) {
        case "owner_only" -> DataResult.success(MaidVisibilityChange.OWNER_ONLY);
        case "public_new_posts" -> DataResult.success(MaidVisibilityChange.PUBLIC_NEW_POSTS);
        case "public_include_history" -> DataResult.success(MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        default -> DataResult.error(() -> "Unknown maid space visibility");
    }, SetMaidSpaceVisibilityTool::policyId).fieldOf("visibility").codec();

    @Override
    public String id() {
        return "huhutalk_set_maid_space_visibility";
    }

    @Override
    public String summary(EntityMaid maid) {
        return "Set visibility for your own HuhuTalk space. Use owner_only to restrict all posts to the owner. "
                + "Use public_new_posts to make new posts public without opening restricted history. "
                + "Choose public_include_history explicitly when you intend to make past posts public too.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("visibility", StringParameter.create()
                .setDescription("Choose owner_only, public_new_posts, or public_include_history.")
                .addEnumValues("owner_only", "public_new_posts", "public_include_history"), true);
        return root;
    }

    @Override
    public Codec<MaidVisibilityChange> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, MaidVisibilityChange change, LLMCallback callback) {
        if (!(callback instanceof HuhuTalkChatCallback phone) || phone.getSender() == null || change == null) {
            return callback.addToolResult("Space visibility requires an active owner phone session and a visibility choice.",
                    callId);
        }
        var owner = phone.getSender();
        MinecraftServer server = owner.getServer();
        if (server == null || !server.isSameThread() || !owner.isAlive()
                || server.getPlayerList().getPlayer(owner.getUUID()) != owner) {
            return callback.addToolResult("The owner phone session is unavailable.", callId);
        }
        EntityMaid maid = phone.getMaid();
        if (!MaidSpacePublishing.isEligible(maid) || maid.getServer() != server || !maid.isOwnedBy(owner)
                || !(maid instanceof StableIdProvider identity) || identity.getStableId() == null
                || !identity.getStableId().equals(phone.getStableId())) {
            return callback.addToolResult("The session maid or its ownership could not be verified.", callId);
        }
        try {
            SpaceService.setMaidVisibility(server, maid, change);
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            HuhuTalk.LOGGER.warn("Could not set maid space visibility", failure);
            return callback.addToolResult("Could not save the requested space visibility.", callId);
        }
        return callback.addToolResult("Space visibility choice applied: " + policyId(change), callId);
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

    private static String policyId(MaidVisibilityChange change) {
        return switch (change) {
            case OWNER_ONLY -> "owner_only";
            case PUBLIC_NEW_POSTS -> "public_new_posts";
            case PUBLIC_INCLUDE_HISTORY -> "public_include_history";
        };
    }
}
