package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.MaidFeedPreference;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.PlayerFeedPreference;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceSubject;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The author and viewer are derived from the server connection. */
public record C2SSpacePacket(UUID exchange, ResourceLocation dimension, Operation operation)
        implements CustomPacketPayload {
    public static final Type<C2SSpacePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "space_request"));
    public static final StreamCodec<RegistryFriendlyByteBuf, C2SSpacePacket> STREAM_CODEC =
            StreamCodec.of(C2SSpacePacket::encode, C2SSpacePacket::decode);

    public sealed interface Operation permits Feed, Author, Detail, Comments, Like, Comment, Publish,
            Begin, BeginGallery, Chunk, Commit, Cancel, ReadImage, ReadVoice, ReadPolicy, WritePolicy, Forward, PrivacyOperation {}

    public sealed interface PrivacyOperation extends Operation permits ReadPrivacy, WritePrivacy, ReadPolicyState,
            ReadContactPrivacy, SetContactPrivacy {}
    public sealed interface WritePrivacy extends PrivacyOperation permits SetMaidTopics, SetMaidFeed, SetPlayerFeed {}
    public record ReadPrivacy() implements PrivacyOperation {}
    public record SetMaidTopics(MaidTopicVisibility value) implements WritePrivacy {}
    public record SetMaidFeed(MaidFeedPreference value) implements WritePrivacy {}
    public record SetPlayerFeed(PlayerFeedPreference value) implements WritePrivacy {}
    public record ReadPolicyState(SpaceSubject maid) implements PrivacyOperation {}
    public record ReadContactPrivacy(UUID contact) implements PrivacyOperation {}
    public record SetContactPrivacy(UUID contact, SpaceModels.ContactPrivacy rules) implements PrivacyOperation {}

    /** A separate optional request channel advertises privacy support. */
    public record PrivacyPacket(C2SSpacePacket request) implements CustomPacketPayload {
        public static final Type<PrivacyPacket> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_privacy_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PrivacyPacket> STREAM_CODEC =
                StreamCodec.of((buf, packet) -> encode(buf, packet.request()), buf -> new PrivacyPacket(decode(buf)));

        public PrivacyPacket {
            if (!(request.operation() instanceof PrivacyOperation)) {
                throw new IllegalArgumentException("Expected a space privacy operation");
            }
        }

        @Override public Type<PrivacyPacket> type() { return TYPE; }
    }

    public record Feed(long cursor, int limit) implements Operation {}
    public record Author(SpaceSubject author, long cursor, int limit) implements Operation {}
    public record Detail(UUID postId) implements Operation {}
    public record Forward(UUID postId, SpaceSubject recipient) implements Operation {}
    public record Comments(UUID postId, long cursor, int limit) implements Operation {}
    public record Like(UUID postId, boolean liked) implements Operation {}
    public record Comment(UUID postId, UUID draftId, String text, UUID targetId) implements Operation {
        public Comment(UUID postId, UUID draftId, String text) {
            this(postId, draftId, text, null);
        }
    }
    public record Publish(UUID draftId, PlayerVisibility visibility, String text) implements Operation {}
    public record Begin(Publish draft, int size, String hash, MediaKind kind) implements Operation {
        public Begin(Publish draft, int size, String hash) {
            this(draft, size, hash, MediaKind.IMAGE);
        }
    }
    public record UploadPart(int size, String hash) {}
    public record BeginGallery(Publish draft, List<UploadPart> parts) implements Operation {
        public BeginGallery {
            parts = List.copyOf(parts);
            if (parts.isEmpty() || parts.size() > SpaceModels.MAX_POST_IMAGES) {
                throw new IllegalArgumentException("Invalid space upload image count");
            }
        }
    }
    public record Chunk(int index, byte[] bytes) implements Operation {}
    /** Finishes the active part. The final part commits the post. */
    public record Commit() implements Operation {}
    public record Cancel() implements Operation {}
    public record ReadImage(UUID postId, String hash) implements Operation {}
    public record ReadVoice(UUID postId, String hash) implements Operation {}
    public record ReadPolicy(SpaceSubject maid) implements Operation {}
    public record WritePolicy(SpaceSubject maid, MaidVisibilityChange change) implements Operation {}

    private enum Kind { FEED, AUTHOR, DETAIL, COMMENTS, LIKE, COMMENT, PUBLISH, BEGIN, CHUNK, COMMIT,
        CANCEL, READ_IMAGE, READ_POLICY, WRITE_POLICY, READ_VOICE,
        READ_PRIVACY, SET_MAID_TOPICS, SET_MAID_FEED, SET_PLAYER_FEED, READ_POLICY_STATE, BEGIN_GALLERY, READ_CONTACT_PRIVACY, SET_CONTACT_PRIVACY, FORWARD }

    private static void encode(RegistryFriendlyByteBuf buf, C2SSpacePacket packet) {
        buf.writeUUID(packet.exchange());
        buf.writeResourceLocation(packet.dimension());
        switch (packet.operation()) {
            case Feed op -> {
                buf.writeEnum(Kind.FEED);
                writePage(buf, op.cursor(), op.limit());
            }
            case Author op -> {
                buf.writeEnum(Kind.AUTHOR);
                SpaceWire.writeSubject(buf, op.author());
                writePage(buf, op.cursor(), op.limit());
            }
            case Detail op -> {
                buf.writeEnum(Kind.DETAIL);
                buf.writeUUID(op.postId());
            }
            case Forward op -> {
                buf.writeEnum(Kind.FORWARD);
                buf.writeUUID(op.postId());
                SpaceWire.writeSubject(buf, op.recipient());
            }
            case Comments op -> {
                buf.writeEnum(Kind.COMMENTS);
                buf.writeUUID(op.postId());
                writePage(buf, op.cursor(), op.limit());
            }
            case Like op -> {
                buf.writeEnum(Kind.LIKE);
                buf.writeUUID(op.postId());
                buf.writeBoolean(op.liked());
            }
            case Comment op -> {
                buf.writeEnum(Kind.COMMENT);
                buf.writeUUID(op.postId());
                buf.writeUUID(op.draftId());
                SpaceWire.writeText(buf, op.text());
                buf.writeBoolean(op.targetId() != null);
                if (op.targetId() != null) buf.writeUUID(op.targetId());
            }
            case Publish op -> {
                buf.writeEnum(Kind.PUBLISH);
                writePublish(buf, op);
            }
            case Begin op -> {
                buf.writeEnum(Kind.BEGIN);
                writePublish(buf, op.draft());
                buf.writeVarInt(op.size());
                buf.writeUtf(op.hash(), 64);
                buf.writeEnum(op.kind());
            }
            case BeginGallery op -> {
                buf.writeEnum(Kind.BEGIN_GALLERY);
                writePublish(buf, op.draft());
                buf.writeVarInt(op.parts().size());
                for (UploadPart part : op.parts()) {
                    buf.writeVarInt(part.size());
                    buf.writeUtf(part.hash(), 64);
                }
            }
            case Chunk op -> {
                buf.writeEnum(Kind.CHUNK);
                buf.writeVarInt(op.index());
                buf.writeByteArray(op.bytes());
            }
            case Commit ignored -> buf.writeEnum(Kind.COMMIT);
            case Cancel ignored -> buf.writeEnum(Kind.CANCEL);
            case ReadImage op -> {
                buf.writeEnum(Kind.READ_IMAGE);
                buf.writeUUID(op.postId());
                buf.writeUtf(op.hash(), 64);
            }
            case ReadVoice op -> {
                buf.writeEnum(Kind.READ_VOICE);
                buf.writeUUID(op.postId());
                buf.writeUtf(op.hash(), 64);
            }
            case ReadPolicy op -> {
                buf.writeEnum(Kind.READ_POLICY);
                SpaceWire.writeSubject(buf, op.maid());
            }
            case WritePolicy op -> {
                buf.writeEnum(Kind.WRITE_POLICY);
                SpaceWire.writeSubject(buf, op.maid());
                buf.writeEnum(op.change());
            }
            case ReadPrivacy ignored -> buf.writeEnum(Kind.READ_PRIVACY);
            case SetMaidTopics op -> {
                buf.writeEnum(Kind.SET_MAID_TOPICS);
                buf.writeEnum(op.value());
            }
            case SetMaidFeed op -> {
                buf.writeEnum(Kind.SET_MAID_FEED);
                buf.writeEnum(op.value());
            }
            case SetPlayerFeed op -> {
                buf.writeEnum(Kind.SET_PLAYER_FEED);
                buf.writeEnum(op.value());
            }
            case ReadContactPrivacy op -> {
                buf.writeEnum(Kind.READ_CONTACT_PRIVACY);
                buf.writeUUID(op.contact());
            }
            case SetContactPrivacy op -> {
                buf.writeEnum(Kind.SET_CONTACT_PRIVACY);
                buf.writeUUID(op.contact());
                buf.writeBoolean(op.rules().hideFromFeed());
                buf.writeBoolean(op.rules().denyAccess());
            }
            case ReadPolicyState op -> {
                buf.writeEnum(Kind.READ_POLICY_STATE);
                SpaceWire.writeSubject(buf, op.maid());
            }
        }
    }

    private static C2SSpacePacket decode(RegistryFriendlyByteBuf buf) {
        UUID exchange = buf.readUUID();
        ResourceLocation dimension = buf.readResourceLocation();
        Operation operation = switch (buf.readEnum(Kind.class)) {
            case FEED -> new Feed(buf.readVarLong(), buf.readVarInt());
            case AUTHOR -> new Author(SpaceWire.readSubject(buf), buf.readVarLong(), buf.readVarInt());
            case DETAIL -> new Detail(buf.readUUID());
            case FORWARD -> new Forward(buf.readUUID(), SpaceWire.readSubject(buf));
            case COMMENTS -> new Comments(buf.readUUID(), buf.readVarLong(), buf.readVarInt());
            case LIKE -> new Like(buf.readUUID(), buf.readBoolean());
            case COMMENT -> new Comment(buf.readUUID(), buf.readUUID(), SpaceWire.readText(buf),
                    buf.readBoolean() ? buf.readUUID() : null);
            case PUBLISH -> readPublish(buf);
            case BEGIN -> new Begin(readPublish(buf), buf.readVarInt(), buf.readUtf(64), buf.readEnum(MediaKind.class));
            case BEGIN_GALLERY -> readGallery(buf);
            case CHUNK -> new Chunk(buf.readVarInt(), buf.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
            case COMMIT -> new Commit();
            case CANCEL -> new Cancel();
            case READ_IMAGE -> new ReadImage(buf.readUUID(), buf.readUtf(64));
            case READ_VOICE -> new ReadVoice(buf.readUUID(), buf.readUtf(64));
            case READ_POLICY -> new ReadPolicy(SpaceWire.readSubject(buf));
            case WRITE_POLICY -> new WritePolicy(SpaceWire.readSubject(buf), buf.readEnum(MaidVisibilityChange.class));
            case READ_PRIVACY -> new ReadPrivacy();
            case SET_MAID_TOPICS -> new SetMaidTopics(buf.readEnum(MaidTopicVisibility.class));
            case SET_MAID_FEED -> new SetMaidFeed(buf.readEnum(MaidFeedPreference.class));
            case SET_PLAYER_FEED -> new SetPlayerFeed(buf.readEnum(PlayerFeedPreference.class));
            case READ_POLICY_STATE -> new ReadPolicyState(SpaceWire.readSubject(buf));
            case READ_CONTACT_PRIVACY -> new ReadContactPrivacy(buf.readUUID());
            case SET_CONTACT_PRIVACY -> new SetContactPrivacy(buf.readUUID(),
                    new SpaceModels.ContactPrivacy(buf.readBoolean(), buf.readBoolean()));
        };
        return new C2SSpacePacket(exchange, dimension, operation);
    }

    private static BeginGallery readGallery(RegistryFriendlyByteBuf buf) {
        Publish draft = readPublish(buf);
        int count = SpaceWire.readImageCount(buf, 1);
        var parts = new ArrayList<UploadPart>(count);
        for (int i = 0; i < count; i++) parts.add(new UploadPart(buf.readVarInt(), buf.readUtf(64)));
        return new BeginGallery(draft, parts);
    }

    private static void writePage(RegistryFriendlyByteBuf buf, long cursor, int limit) {
        buf.writeVarLong(cursor);
        buf.writeVarInt(limit);
    }

    private static void writePublish(RegistryFriendlyByteBuf buf, Publish post) {
        buf.writeUUID(post.draftId());
        buf.writeEnum(post.visibility());
        SpaceWire.writeText(buf, post.text());
    }

    private static Publish readPublish(RegistryFriendlyByteBuf buf) {
        return new Publish(buf.readUUID(), buf.readEnum(PlayerVisibility.class), SpaceWire.readText(buf));
    }

    @Override
    public Type<C2SSpacePacket> type() {
        return TYPE;
    }
}
