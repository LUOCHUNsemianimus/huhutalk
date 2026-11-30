package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceModels.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;
import java.util.UUID;

public record S2CSpacePacket(UUID exchange, Result result) implements CustomPacketPayload {
    public static final Type<S2CSpacePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "space_result"));
    public static final StreamCodec<RegistryFriendlyByteBuf, S2CSpacePacket> STREAM_CODEC =
            StreamCodec.of(S2CSpacePacket::encode, S2CSpacePacket::decode);
    public static final UUID NOTICE = new UUID(0L, 0L);

    public sealed interface Result permits Posts, Details, Comments, Published, Commented, Policy,
            UploadReady, ImageStart, ImageChunk, ImageEnd, ImageData, VoiceData, Failure, Change,
            Preferences, PolicyState, ContactPreferences, Forwarded {}
    public record Posts(Page<PostView> page) implements Result {}
    public record Details(PostView view) implements Result {}
    public record Forwarded() implements Result {}
    public record Comments(Page<Comment> page) implements Result {}
    public record Published(Post post) implements Result {}
    public record Commented(Comment comment) implements Result {}
    public record Policy(MaidVisibility visibility) implements Result {}
    public record Preferences(PrivacySettings settings) implements Result {}
    public record ContactPreferences(ContactPrivacy rules) implements Result {}
    public record PolicyState(Optional<MaidVisibility> explicit) implements Result {}
    public record UploadReady() implements Result {}
    public record ImageStart(int size) implements Result {}
    public record ImageChunk(int index, byte[] bytes) implements Result {}
    public record ImageEnd() implements Result {}
    /** Assembled on the client, never encoded as a payload. */
    public record ImageData(byte[] png) implements Result {}
    /** Assembled on the client, never encoded as a payload. */
    public record VoiceData(byte[] wav) implements Result {}
    public record Failure(ErrorCode code) implements Result {}
    public record Change(boolean discard) implements Result {}

    private enum Kind { POSTS, DETAILS, COMMENTS, PUBLISHED, COMMENTED, POLICY, UPLOAD_READY,
        IMAGE_START, IMAGE_CHUNK, IMAGE_END, FAILURE, CHANGE, PREFERENCES, POLICY_STATE, CONTACT_PREFERENCES, FORWARDED }

    private static void encode(RegistryFriendlyByteBuf buf, S2CSpacePacket packet) {
        buf.writeUUID(packet.exchange());
        switch (packet.result()) {
            case Posts result -> {
                buf.writeEnum(Kind.POSTS);
                SpaceWire.writePage(buf, result.page(), SpaceWire::writeView);
            }
            case Details result -> {
                buf.writeEnum(Kind.DETAILS);
                SpaceWire.writeView(buf, result.view());
            }
            case Comments result -> {
                buf.writeEnum(Kind.COMMENTS);
                SpaceWire.writePage(buf, result.page(), SpaceWire::writeComment);
            }
            case Published result -> {
                buf.writeEnum(Kind.PUBLISHED);
                SpaceWire.writePost(buf, result.post());
            }
            case Commented result -> {
                buf.writeEnum(Kind.COMMENTED);
                SpaceWire.writeComment(buf, result.comment());
            }
            case Policy result -> {
                buf.writeEnum(Kind.POLICY);
                buf.writeEnum(result.visibility());
            }
            case Preferences result -> {
                buf.writeEnum(Kind.PREFERENCES);
                buf.writeEnum(result.settings().maidTopics());
                buf.writeEnum(result.settings().maidFeed());
                buf.writeEnum(result.settings().playerFeed());
            }
            case ContactPreferences result -> {
                buf.writeEnum(Kind.CONTACT_PREFERENCES);
                buf.writeBoolean(result.rules().hideFromFeed());
                buf.writeBoolean(result.rules().denyAccess());
            }
            case PolicyState result -> {
                buf.writeEnum(Kind.POLICY_STATE);
                buf.writeBoolean(result.explicit().isPresent());
                result.explicit().ifPresent(buf::writeEnum);
            }
            case UploadReady ignored -> buf.writeEnum(Kind.UPLOAD_READY);
            case Forwarded ignored -> buf.writeEnum(Kind.FORWARDED);
            case ImageStart result -> {
                buf.writeEnum(Kind.IMAGE_START);
                buf.writeVarInt(result.size());
            }
            case ImageChunk result -> {
                buf.writeEnum(Kind.IMAGE_CHUNK);
                buf.writeVarInt(result.index());
                buf.writeByteArray(result.bytes());
            }
            case ImageEnd ignored -> buf.writeEnum(Kind.IMAGE_END);
            case Failure result -> {
                buf.writeEnum(Kind.FAILURE);
                buf.writeEnum(result.code());
            }
            case Change result -> {
                buf.writeEnum(Kind.CHANGE);
                buf.writeBoolean(result.discard());
            }
            case ImageData ignored -> throw new IllegalArgumentException("Encode media fragments instead");
            case VoiceData ignored -> throw new IllegalArgumentException("Encode media fragments instead");
        }
    }

    private static S2CSpacePacket decode(RegistryFriendlyByteBuf buf) {
        UUID exchange = buf.readUUID();
        Result result = switch (buf.readEnum(Kind.class)) {
            case POSTS -> new Posts(SpaceWire.readPage(buf, SpaceWire::readView));
            case DETAILS -> new Details(SpaceWire.readView(buf));
            case COMMENTS -> new Comments(SpaceWire.readPage(buf, SpaceWire::readComment));
            case PUBLISHED -> new Published(SpaceWire.readPost(buf));
            case COMMENTED -> new Commented(SpaceWire.readComment(buf));
            case POLICY -> new Policy(buf.readEnum(MaidVisibility.class));
            case PREFERENCES -> new Preferences(new PrivacySettings(buf.readEnum(MaidTopicVisibility.class),
                    buf.readEnum(MaidFeedPreference.class), buf.readEnum(PlayerFeedPreference.class)));
            case CONTACT_PREFERENCES -> new ContactPreferences(
                    new ContactPrivacy(buf.readBoolean(), buf.readBoolean()));
            case POLICY_STATE -> new PolicyState(buf.readBoolean()
                    ? Optional.of(buf.readEnum(MaidVisibility.class)) : Optional.empty());
            case UPLOAD_READY -> new UploadReady();
            case FORWARDED -> new Forwarded();
            case IMAGE_START -> new ImageStart(buf.readVarInt());
            case IMAGE_CHUNK -> new ImageChunk(buf.readVarInt(), buf.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
            case IMAGE_END -> new ImageEnd();
            case FAILURE -> new Failure(buf.readEnum(ErrorCode.class));
            case CHANGE -> new Change(buf.readBoolean());
        };
        return new S2CSpacePacket(exchange, result);
    }

    @Override
    public Type<S2CSpacePacket> type() {
        return TYPE;
    }
}
