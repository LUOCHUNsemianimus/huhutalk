package com.huhutalk.core.chat;

import com.github.tartaricacid.touhoulittlemaid.ai.agent.tool.ITool;
import com.github.tartaricacid.touhoulittlemaid.ai.manager.entity.LLMCallback;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.ObjectParameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.function.schema.parameter.Parameter;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMClient;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveService;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.space.SpaceService;
import com.mojang.serialization.Codec;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

public final class PublishMaidPhotoTool implements ITool<PublishMaidPhotoTool.Arguments> {
    private static final Pattern TEXT = Pattern.compile("(?:publish space text:|发布动态[:：])\\s*(.+)", Pattern.DOTALL);
    private static final Pattern PHOTO = Pattern.compile(
            "(?:publish space photo |发布自拍 )([0-9a-fA-F-]{36}) ([0-9a-f]{64})(; album|；存入相册)?"
                    + "(?:[:：]\\s*(.+))?", Pattern.DOTALL);

    public record Arguments() {}
    record Publication(String text, PostPhoto photo, boolean alsoInAlbum) {}

    static Publication parse(String request) {
        var text = TEXT.matcher(request.strip());
        if (text.matches() && !text.group(1).isBlank()) return new Publication(text.group(1), null, false);
        var photo = PHOTO.matcher(request.strip());
        if (!photo.matches()) return null;
        try {
            var id = UUID.fromString(photo.group(1));
            if (!id.toString().equalsIgnoreCase(photo.group(1))) return null;
            return new Publication(photo.group(4) == null ? "" : photo.group(4),
                    new PostPhoto(id, photo.group(2)), photo.group(3) != null);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public String id() { return "huhutalk_publish_space"; }

    @Override
    public String summary(EntityMaid maid) {
        return "Publish exactly the current owner's command: 发布动态：正文 or 发布自拍 <post UUID> <SHA-256>"
                + " with optional ；存入相册 then ：caption. English: publish space text: body or"
                + " publish space photo <post UUID> <SHA-256> with optional ; album then : caption."
                + " Say which command is required if the request is incomplete. Report the actual tool result.";
    }

    @Override
    public Parameter parameters(ObjectParameter root, EntityMaid maid) { return root; }

    @Override
    public Codec<Arguments> codec() { return Codec.unit(new Arguments()); }

    @Override
    public LLMCallback onCall(String callId, Arguments args, LLMCallback callback) {
        return callback.addToolResult("Space publishing requires asynchronous execution.", callId);
    }

    @Override
    public CompletableFuture<LLMCallback> onCallAsync(String callId, Arguments args, LLMCallback callback,
                                                       LLMClient client) {
        return CommentMaidSpaceTool.inPhone(callId, callback, phone -> {
            var owner = phone.getSender();
            var turn = phone.getArchiveTurn();
            if (!phone.isPrivateOwnerText() || turn == null || turn.source() != ArchiveSource.ONLINE_PHONE_TEXT
                    || !owner.getUUID().equals(turn.ownerUuid()) || !phone.getStableId().equals(turn.maidStableId())) {
                return CommentMaidSpaceTool.result("Publication requires a verified private owner text turn.");
            }
            var row = ArchiveService.findByMessageId(owner.getServer(), owner.getUUID(), phone.getStableId(),
                    turn.playerMessageId()).filter(saved -> saved.role() == ArchiveRole.PLAYER
                    && saved.source() == turn.source() && saved.turnId().equals(turn.turnId())
                    && saved.originWorldId().equals(turn.originWorldId())
                    && saved.text().equals(phone.getAgentGoalRequestText()));
            var publication = row.map(saved -> parse(saved.text())).orElse(null);
            if (publication == null) {
                return CommentMaidSpaceTool.result("An explicit Space publication command is required.");
            }
            String request = phone.publicationRequestId() == null ? turn.playerMessageId()
                    : phone.publicationRequestId().toString();
            UUID receipt = UUID.nameUUIDFromBytes((id() + "/" + owner.getUUID() + "/" + phone.getStableId()
                    + "/" + request).getBytes(StandardCharsets.UTF_8));
            return CommentMaidSpaceTool.result(phone.runWithActiveAgentSession(() -> {
                try {
                    return SpaceService.publishFromMaidChat(owner, phone.getMaid(), phone.getStableId(), receipt,
                            publication.text(), publication.photo(), publication.alsoInAlbum());
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }).orElse("The private phone turn has ended."));
        });
    }
}
