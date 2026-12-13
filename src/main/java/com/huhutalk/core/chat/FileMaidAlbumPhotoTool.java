package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.StringParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class FileMaidAlbumPhotoTool implements ITool<FileMaidAlbumPhotoTool.Arguments> {
    private static final String UNAVAILABLE = "Album filing requires an active, verified owner phone chat.";
    private static final Codec<Arguments> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("post_id", "").forGetter(Arguments::postId),
            Codec.STRING.optionalFieldOf("photo_hash", "").forGetter(Arguments::photoHash)
    ).apply(instance, Arguments::new));

    @Override
    public String id() {
        return "huhutalk_publish_album_photo";
    }

    @Override
    public String summary(EntityMaid maid) {
        return "When your owner asks, file a real photo in your own album. Supply both post_id and photo_hash "
                + "to choose a photo from your Space. Omit both for the current private attachment, visible only to "
                + "your owner, or for your most recent eligible Space photo in a text chat. "
                + "The owner must enable maid album publishing. Report the actual result.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("post_id", StringParameter.create().setDescription("UUID of your existing Space post."), false);
        root.addProperties("photo_hash", StringParameter.create().setDescription("SHA-256 of a photo in that post."), false);
        return root;
    }

    @Override
    public Codec<Arguments> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String id, Arguments args, LLMCallback callback) {
        return callback.addToolResult("Album filing must run on the server thread.", id);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, Arguments args, LLMCallback callback,
                                                      LLMClient client) {
        if (!(callback instanceof HuhuTalkChatCallback phone) || phone.getSender() == null
                || phone.getSender().getServer() == null || args == null) {
            return CompletableFuture.completedFuture(callback.addToolResult(UNAVAILABLE, callId));
        }
        var server = phone.getSender().getServer();
        return server.submit(() -> phone.runWithActiveAlbumSession(() -> file(phone, args)).orElse(UNAVAILABLE))
                .thenApplyAsync(text -> callback.addToolResult(text, callId), server);
    }

    private String file(HuhuTalkChatCallback phone, Arguments args) {
        PostPhoto source;
        try {
            source = args.photo();
        } catch (IllegalArgumentException invalid) {
            return "Supply both a valid Space post UUID and its photo SHA-256.";
        }
        var owner = phone.getSender();
        var turn = phone.getArchiveTurn();
        UUID receipt = UUID.nameUUIDFromBytes((id() + "/" + owner.getUUID() + "/" + turn.playerMessageId())
                .getBytes(StandardCharsets.UTF_8));
        try {
            return SpaceService.filePhotoFromMaidChat(owner, phone.getMaid(), phone.getStableId(),
                    receipt, turn, source);
        } catch (ArchiveException | IOException | IllegalArgumentException | IllegalStateException failure) {
            HuhuTalk.LOGGER.warn("Maid album filing failed for {}", phone.getStableId(), failure);
            return "The requested photo could not be filed.";
        }
    }

    public record Arguments(String postId, String photoHash) {
        PostPhoto photo() {
            if (postId.isEmpty() && photoHash.isEmpty()) return null;
            UUID uuid = UUID.fromString(postId);
            if (!uuid.toString().equalsIgnoreCase(postId)) throw new IllegalArgumentException("Invalid post ID");
            return new PostPhoto(uuid, photoHash);
        }
    }
}
