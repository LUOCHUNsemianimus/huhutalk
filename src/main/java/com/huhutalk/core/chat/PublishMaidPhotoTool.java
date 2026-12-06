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
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Explicit phone-chat publication actions. Both modes use the same server authorization as the UI. */
public final class PublishMaidPhotoTool implements ITool<PublishMaidPhotoTool.Arguments> {
    private static final Codec<Arguments> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("text", "").forGetter(Arguments::text),
            Codec.STRING.optionalFieldOf("post_id", "").forGetter(Arguments::postId),
            Codec.STRING.optionalFieldOf("photo_hash", "").forGetter(Arguments::photoHash),
            Codec.STRING.optionalFieldOf("also_in_album", "no").forGetter(Arguments::alsoInAlbum),
            Codec.STRING.optionalFieldOf("pick_photo", "explicit").forGetter(Arguments::pickPhoto)
    ).apply(instance, Arguments::new));

    private final boolean albumOnly;

    public PublishMaidPhotoTool(boolean albumOnly) {
        this.albumOnly = albumOnly;
    }

    @Override
    public String id() {
        return albumOnly ? "huhutalk_publish_album_photo" : "huhutalk_publish_space";
    }

    @Override
    public String summary(EntityMaid maid) {
        if (albumOnly) {
            return "Only when your owner asks, file a real photo in your own album. Supply both post_id and photo_hash "
                    + "to choose an existing photo from your own space. Omit both to use the currently attached "
                    + "private photo (owner-only) or your most recent eligible space photo in a text chat. "
                    + "The owner must enable maid album publishing. Report the actual result.";
        }
        return "Only when your owner asks, publish a text post or an existing photo from your own space. "
                + "For a specific photo supply both post_id and photo_hash, or set pick_photo=latest to choose "
                + "your newest eligible space photo. Set also_in_album=yes only if your owner "
                + "also asks to file that photo in your album. Default is no. Private chat attachments "
                + "can be filed using huhutalk_publish_album_photo. Report the actual result.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) {
        root.addProperties("post_id", StringParameter.create().setDescription("Existing own space post UUID."), false);
        root.addProperties("photo_hash", StringParameter.create().setDescription("SHA-256 of a photo in that post."), false);
        if (!albumOnly) {
            root.addProperties("text", StringParameter.create().setDescription("Text of the new space post."), false);
            root.addProperties("pick_photo", StringParameter.create()
                    .setDescription("Choose latest to use your most recent space photo.").addEnumValues("explicit", "latest"),
                    false);
            root.addProperties("also_in_album", StringParameter.create()
                    .setDescription("File the space photo in the album too. Default no.").addEnumValues("no", "yes"), false);
        }
        return root;
    }

    @Override
    public Codec<Arguments> codec() {
        return CODEC;
    }

    @Override
    public LLMCallback onCall(String callId, Arguments args, LLMCallback callback) {
        if (!(callback instanceof HuhuTalkChatCallback phone) || phone.getSender() == null || args == null) {
            return callback.addToolResult("Publication requires an active owner phone chat.", callId);
        }
        var owner = phone.getSender();
        var turn = phone.getArchiveTurn();
        if (turn == null || !owner.getUUID().equals(turn.ownerUuid()) || !turn.maidStableId().equals(phone.getStableId())
                || !(turn.source() == ArchiveSource.ONLINE_PHONE_IMAGE
                || turn.source() == ArchiveSource.ONLINE_PHONE_TEXT && phone.isPrivateOwnerText())) {
            return callback.addToolResult("Publication requires a verified owner text or photo turn.", callId);
        }
        PostPhoto photo;
        try {
            photo = args.postId().isEmpty() && args.photoHash().isEmpty() ? null
                    : new PostPhoto(UUID.fromString(args.postId()), args.photoHash());
        } catch (IllegalArgumentException invalid) {
            return callback.addToolResult("Supply both a valid space post UUID and its photo SHA-256.", callId);
        }
        if (!args.alsoInAlbum().equals("no") && !args.alsoInAlbum().equals("yes")) {
            return callback.addToolResult("Choose no or yes for also_in_album.", callId);
        }
        boolean latest = args.pickPhoto().equals("latest");
        if ((!latest && !args.pickPhoto().equals("explicit")) || (latest && photo != null)) {
            return callback.addToolResult("Choose the latest space photo or supply one explicit photo reference.", callId);
        }
        UUID receipt = UUID.nameUUIDFromBytes((id() + "/" + owner.getUUID() + "/" + turn.playerMessageId())
                .getBytes(StandardCharsets.UTF_8));
        try {
            return callback.addToolResult(SpaceService.publishFromMaidChat(owner, phone.getMaid(), phone.getStableId(),
                    receipt, args.text(), photo, turn, albumOnly, args.alsoInAlbum().equals("yes"), latest), callId);
        } catch (ArchiveException | IOException | IllegalArgumentException | IllegalStateException failure) {
            HuhuTalk.LOGGER.warn("Maid phone publication failed for {}", phone.getStableId(), failure);
            return callback.addToolResult("The requested publication could not be saved.", callId);
        }
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, Arguments args, LLMCallback callback,
                                                       LLMClient client) {
        if (callback instanceof HuhuTalkChatCallback phone && phone.getSender() != null) {
            var server = phone.getSender().getServer();
            if (server != null && !server.isSameThread()) {
                return server.submit(() -> onCall(callId, args, callback));
            }
        }
        return CompletableFuture.completedFuture(onCall(callId, args, callback));
    }

    public record Arguments(String text, String postId, String photoHash, String alsoInAlbum, String pickPhoto) {}
}
