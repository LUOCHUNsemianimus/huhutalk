package com.huhutalk.network;

import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.MaidFeedPreference;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.PlayerFeedPreference;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.social.GroupPrivateSharing.Audience;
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

    public sealed interface Operation permits ReminderQuery, Feed, Author, Detail, Comments, Like, Comment, Publish,
            Begin, BeginGallery, Chunk, Commit, Cancel, ReadImage, ReadVoice, ReadPolicy, WritePolicy, Forward, PrivacyOperation, ProfileOperation {}

    public sealed interface PrivacyOperation extends Operation permits ReadPrivacy, WritePrivacy, ReadPolicyState,
            ReadContactPrivacy, SetContactPrivacy, ReadGroupSharing, SetGroupSharing {}
    public sealed interface WritePrivacy extends PrivacyOperation permits SetMaidTopics, SetMaidFeed, SetPlayerFeed {}
    public record ReadPrivacy() implements PrivacyOperation {}
    public record SetMaidTopics(MaidTopicVisibility value) implements WritePrivacy {}
    public record SetMaidFeed(MaidFeedPreference value) implements WritePrivacy {}
    public record SetPlayerFeed(PlayerFeedPreference value) implements WritePrivacy {}
    public record ReadPolicyState(SpaceSubject maid) implements PrivacyOperation {}
    public record ReadContactPrivacy(UUID contact) implements PrivacyOperation {}
    public record SetContactPrivacy(UUID contact, SpaceModels.ContactPrivacy rules) implements PrivacyOperation {}
    public record ReadGroupSharing(UUID after) implements PrivacyOperation {}
    public record SetGroupSharing(UUID group, UUID maid, Audience audience, UUID after) implements PrivacyOperation {}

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

    public sealed interface ProfileOperation extends Operation permits ReadProfile, EditProfile,
            SetMaidAlbumPublishing, BeginAlbumPhoto, LinkAlbumPhoto, RemoveAlbumPhoto, ReadAlbumPhoto,
            BeginMaidPhotoPost {
        SpaceSubject subject();
    }

    /** Older peers can still use the original space operations and packet ordinals. */
    public record ProfilePacket(C2SSpacePacket request) implements CustomPacketPayload {
        public static final Type<ProfilePacket> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "profile_album_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ProfilePacket> STREAM_CODEC =
                StreamCodec.of((buf, packet) -> encode(buf, packet.request()), buf -> new ProfilePacket(decode(buf)));

        public ProfilePacket {
            if (!(request.operation() instanceof ProfileOperation)) {
                throw new IllegalArgumentException("Expected a profile or album operation");
            }
        }

        @Override public Type<ProfilePacket> type() { return TYPE; }
    }

    public record ReadProfile(SpaceSubject subject) implements ProfileOperation {}
    public record EditProfile(SpaceSubject subject, ProfileAlbum.Details details) implements ProfileOperation {}
    public record SetMaidAlbumPublishing(SpaceSubject subject, boolean enabled) implements ProfileOperation {}
    public record BeginAlbumPhoto(SpaceSubject subject, UUID draftId, UploadPart part) implements ProfileOperation {}
    public record BeginMaidPhotoPost(SpaceSubject subject, UUID draftId, String text, boolean alsoInAlbum,
                                     UploadPart part) implements ProfileOperation {}
    public record LinkAlbumPhoto(SpaceSubject subject, UUID draftId, ProfileAlbum.PostPhoto source)
            implements ProfileOperation {}
    public record RemoveAlbumPhoto(SpaceSubject subject, UUID photoId) implements ProfileOperation {}
    public record ReadAlbumPhoto(SpaceSubject subject, UUID photoId, String hash) implements ProfileOperation {}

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
    public record ReminderQuery(UUID postId) implements Operation {}
    public record Publish(UUID draftId, PlayerVisibility visibility, String text, List<String> reminders) implements Operation {
        public static final int MAX_REMINDERS = 16;

        public Publish(UUID draftId, PlayerVisibility visibility, String text) {
            this(draftId, visibility, text, List.of());
        }
        public Publish {
            reminders = reminders.stream().distinct().sorted().toList();
            if (reminders.size() > MAX_REMINDERS) throw new IllegalArgumentException("Too many reminders");
            reminders.forEach(SpaceSubject::maid);
        }
    }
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
        READ_PRIVACY, SET_MAID_TOPICS, SET_MAID_FEED, SET_PLAYER_FEED, READ_POLICY_STATE, BEGIN_GALLERY, READ_CONTACT_PRIVACY, SET_CONTACT_PRIVACY, FORWARD,
        READ_PROFILE, EDIT_PROFILE, SET_MAID_ALBUM_PUBLISHING, BEGIN_ALBUM_PHOTO, LINK_ALBUM_PHOTO,
        REMOVE_ALBUM_PHOTO, READ_ALBUM_PHOTO, BEGIN_MAID_PHOTO_POST, READ_GROUP_SHARING, SET_GROUP_SHARING, REMINDER_QUERY }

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
            case ReminderQuery query -> {
                buf.writeEnum(Kind.REMINDER_QUERY);
                buf.writeOptional(java.util.Optional.ofNullable(query.postId()), (b, id) -> b.writeUUID(id));
            }
            case Publish op -> {
                buf.writeEnum(Kind.PUBLISH);
                writePublish(buf, op);
                writeReminders(buf, op);
            }
            case Begin op -> {
                buf.writeEnum(Kind.BEGIN);
                writePublish(buf, op.draft());
                buf.writeVarInt(op.size());
                buf.writeUtf(op.hash(), 64);
                buf.writeEnum(op.kind());
                writeReminders(buf, op.draft());
            }
            case BeginGallery op -> {
                buf.writeEnum(Kind.BEGIN_GALLERY);
                writePublish(buf, op.draft());
                buf.writeVarInt(op.parts().size());
                for (UploadPart part : op.parts()) {
                    writeUploadPart(buf, part);
                }
                writeReminders(buf, op.draft());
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
            case ReadGroupSharing read -> {
                buf.writeEnum(Kind.READ_GROUP_SHARING);
                buf.writeOptional(java.util.Optional.ofNullable(read.after()), (b, id) -> b.writeUUID(id));
            }
            case SetGroupSharing write -> {
                buf.writeEnum(Kind.SET_GROUP_SHARING);
                buf.writeUUID(write.group());
                buf.writeUUID(write.maid());
                buf.writeEnum(write.audience());
                buf.writeOptional(java.util.Optional.ofNullable(write.after()), (b, id) -> b.writeUUID(id));
            }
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
            case ReadProfile op -> writeProfileTarget(buf, Kind.READ_PROFILE, op);
            case EditProfile op -> {
                writeProfileTarget(buf, Kind.EDIT_PROFILE, op);
                SpaceWire.writeProfileDetails(buf, op.details());
            }
            case SetMaidAlbumPublishing op -> {
                writeProfileTarget(buf, Kind.SET_MAID_ALBUM_PUBLISHING, op);
                buf.writeBoolean(op.enabled());
            }
            case BeginAlbumPhoto op -> {
                writeProfileTarget(buf, Kind.BEGIN_ALBUM_PHOTO, op);
                buf.writeUUID(op.draftId());
                writeUploadPart(buf, op.part());
            }
            case BeginMaidPhotoPost op -> {
                writeProfileTarget(buf, Kind.BEGIN_MAID_PHOTO_POST, op);
                buf.writeUUID(op.draftId());
                SpaceWire.writeText(buf, op.text());
                buf.writeBoolean(op.alsoInAlbum());
                writeUploadPart(buf, op.part());
            }
            case LinkAlbumPhoto op -> {
                writeProfileTarget(buf, Kind.LINK_ALBUM_PHOTO, op);
                buf.writeUUID(op.draftId());
                buf.writeUUID(op.source().postId());
                buf.writeUtf(op.source().hash(), 64);
            }
            case RemoveAlbumPhoto op -> {
                writeProfileTarget(buf, Kind.REMOVE_ALBUM_PHOTO, op);
                buf.writeUUID(op.photoId());
            }
            case ReadAlbumPhoto op -> {
                writeProfileTarget(buf, Kind.READ_ALBUM_PHOTO, op);
                buf.writeUUID(op.photoId());
                buf.writeUtf(op.hash(), 64);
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
            case PUBLISH -> readReminders(buf, readPublish(buf));
            case REMINDER_QUERY -> new ReminderQuery(buf.readOptional(b -> b.readUUID()).orElse(null));
            case BEGIN -> {
                var draft = readPublish(buf);
                int size = buf.readVarInt();
                String hash = buf.readUtf(64);
                MediaKind kind = buf.readEnum(MediaKind.class);
                yield new Begin(readReminders(buf, draft), size, hash, kind);
            }
            case BEGIN_GALLERY -> readGallery(buf);
            case CHUNK -> new Chunk(buf.readVarInt(), buf.readByteArray(PlayerImageMessageProtocol.MAX_CHUNK_BYTES));
            case COMMIT -> new Commit();
            case CANCEL -> new Cancel();
            case READ_IMAGE -> new ReadImage(buf.readUUID(), buf.readUtf(64));
            case READ_VOICE -> new ReadVoice(buf.readUUID(), buf.readUtf(64));
            case READ_POLICY -> new ReadPolicy(SpaceWire.readSubject(buf));
            case WRITE_POLICY -> new WritePolicy(SpaceWire.readSubject(buf), buf.readEnum(MaidVisibilityChange.class));
            case READ_PRIVACY -> new ReadPrivacy();
            case READ_GROUP_SHARING -> new ReadGroupSharing(buf.readOptional(b -> b.readUUID()).orElse(null));
            case SET_GROUP_SHARING -> new SetGroupSharing(buf.readUUID(), buf.readUUID(), buf.readEnum(Audience.class),
                    buf.readOptional(b -> b.readUUID()).orElse(null));
            case SET_MAID_TOPICS -> new SetMaidTopics(buf.readEnum(MaidTopicVisibility.class));
            case SET_MAID_FEED -> new SetMaidFeed(buf.readEnum(MaidFeedPreference.class));
            case SET_PLAYER_FEED -> new SetPlayerFeed(buf.readEnum(PlayerFeedPreference.class));
            case READ_PROFILE -> new ReadProfile(SpaceWire.readSubject(buf));
            case EDIT_PROFILE -> new EditProfile(SpaceWire.readSubject(buf), SpaceWire.readProfileDetails(buf));
            case SET_MAID_ALBUM_PUBLISHING -> new SetMaidAlbumPublishing(SpaceWire.readSubject(buf), buf.readBoolean());
            case BEGIN_ALBUM_PHOTO -> new BeginAlbumPhoto(SpaceWire.readSubject(buf), buf.readUUID(), readUploadPart(buf));
            case BEGIN_MAID_PHOTO_POST -> new BeginMaidPhotoPost(SpaceWire.readSubject(buf), buf.readUUID(),
                    SpaceWire.readText(buf), buf.readBoolean(), readUploadPart(buf));
            case LINK_ALBUM_PHOTO -> new LinkAlbumPhoto(SpaceWire.readSubject(buf), buf.readUUID(),
                    new ProfileAlbum.PostPhoto(buf.readUUID(), buf.readUtf(64)));
            case REMOVE_ALBUM_PHOTO -> new RemoveAlbumPhoto(SpaceWire.readSubject(buf), buf.readUUID());
            case READ_ALBUM_PHOTO -> new ReadAlbumPhoto(SpaceWire.readSubject(buf), buf.readUUID(), buf.readUtf(64));
            case READ_POLICY_STATE -> new ReadPolicyState(SpaceWire.readSubject(buf));
            case READ_CONTACT_PRIVACY -> new ReadContactPrivacy(buf.readUUID());
            case SET_CONTACT_PRIVACY -> new SetContactPrivacy(buf.readUUID(),
                    new SpaceModels.ContactPrivacy(buf.readBoolean(), buf.readBoolean()));
        };
        return new C2SSpacePacket(exchange, dimension, operation);
    }

    private static void writeProfileTarget(RegistryFriendlyByteBuf buf, Kind kind, ProfileOperation op) {
        buf.writeEnum(kind);
        SpaceWire.writeSubject(buf, op.subject());
    }

    private static void writeUploadPart(RegistryFriendlyByteBuf buf, UploadPart part) {
        buf.writeVarInt(part.size());
        buf.writeUtf(part.hash(), 64);
    }

    private static UploadPart readUploadPart(RegistryFriendlyByteBuf buf) {
        return new UploadPart(buf.readVarInt(), buf.readUtf(64));
    }

    private static BeginGallery readGallery(RegistryFriendlyByteBuf buf) {
        Publish draft = readPublish(buf);
        int count = SpaceWire.readImageCount(buf, 1);
        var parts = new ArrayList<UploadPart>(count);
        for (int i = 0; i < count; i++) parts.add(readUploadPart(buf));
        return new BeginGallery(readReminders(buf, draft), parts);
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

    private static void writeReminders(RegistryFriendlyByteBuf buf, Publish draft) {
        if (!draft.reminders().isEmpty()) buf.writeCollection(draft.reminders(), (b, id) -> b.writeUtf(id, 128));
    }

    private static Publish readReminders(RegistryFriendlyByteBuf buf, Publish draft) {
        if (!buf.isReadable()) return draft;
        var ids = buf.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(java.util.ArrayList::new, Publish.MAX_REMINDERS),
                b -> b.readUtf(128));
        return new Publish(draft.draftId(), draft.visibility(), draft.text(), ids);
    }

    private static Publish readPublish(RegistryFriendlyByteBuf buf) {
        return new Publish(buf.readUUID(), buf.readEnum(PlayerVisibility.class), SpaceWire.readText(buf));
    }

    @Override
    public Type<C2SSpacePacket> type() {
        return TYPE;
    }
}
