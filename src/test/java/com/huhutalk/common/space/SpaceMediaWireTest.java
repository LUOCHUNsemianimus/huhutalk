package com.huhutalk.common.space;

import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.S2CSpacePacket;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.huhutalk.common.space.SpaceModels.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SpaceMediaWireTest {
    @Test public void roundTripsProfileRequestsAndResult() {
        UUID exchange = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        var subject = SpaceSubject.maid("profile-wire");
        var photo = new ProfileAlbum.Photo(id, new Image("a".repeat(64), 321));
        var details = new ProfileAlbum.Details("Name", "Signature", id, List.of(id));
        var part = new C2SSpacePacket.UploadPart(photo.image().byteSize(), photo.image().sha256());
        for (var operation : List.of(new C2SSpacePacket.ReadProfile(subject),
                new C2SSpacePacket.EditProfile(subject, details), new C2SSpacePacket.SetMaidAlbumPublishing(subject, true),
                new C2SSpacePacket.BeginAlbumPhoto(subject, id, part),
                new C2SSpacePacket.BeginMaidPhotoPost(subject, id, "A photo", false, part),
                new C2SSpacePacket.LinkAlbumPhoto(subject, id, new ProfileAlbum.PostPhoto(id, part.hash())),
                new C2SSpacePacket.RemoveAlbumPhoto(subject, id), new C2SSpacePacket.ReadAlbumPhoto(subject, id, part.hash()))) {
            var request = new C2SSpacePacket.ProfilePacket(new C2SSpacePacket(exchange,
                    ResourceLocation.withDefaultNamespace("overworld"), operation));
            assertEquals(request, roundTrip(C2SSpacePacket.ProfilePacket.STREAM_CODEC, request));
        }
        var result = new S2CSpacePacket(exchange, new S2CSpacePacket.Profile(
                new ProfileAlbum.View(subject, details, List.of(photo), true, true)));
        assertEquals(result, roundTrip(S2CSpacePacket.STREAM_CODEC, result));
    }

    @Test
    public void roundTripsDirectedRepliesAndInteractionPreviews() {
        UUID exchange = UUID.randomUUID();
        var author = SpaceSubject.player(UUID.randomUUID());
        var commenter = SpaceSubject.maid("reply-fixture");
        var post = new Post(UUID.randomUUID(), 1, author, 42, PlayerVisibility.PUBLIC, "Post", null);
        var parent = new Comment(UUID.randomUUID(), 1, author, 43, "Parent");
        var reply = new Comment(UUID.randomUUID(), 2, commenter, 44, "Reply", new ReplyTarget(parent.id(), author));
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var request = new C2SSpacePacket(exchange, dimension,
                new C2SSpacePacket.Comment(post.id(), UUID.randomUUID(), reply.text(), parent.id()));
        assertEquals(request, roundTrip(C2SSpacePacket.STREAM_CODEC, request));
        var view = new PostView(post, 1, true, 2, List.of(new Liker(author, "Alice")), List.of(parent, reply));
        for (var result : List.of(new S2CSpacePacket.Details(view), new S2CSpacePacket.Commented(reply),
                new S2CSpacePacket.Comments(new Page<>(List.of(parent, reply), 0)))) {
            var response = new S2CSpacePacket(exchange, result);
            assertEquals(response, roundTrip(S2CSpacePacket.STREAM_CODEC, response));
        }
    }

    @Test
    public void roundTripsForwardRequestAndReceipt() {
        UUID exchange = UUID.randomUUID();
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        UUID postId = UUID.randomUUID();
        for (var recipient : List.of(SpaceSubject.player(UUID.randomUUID()), SpaceSubject.maid("forward-fixture"))) {
            var request = new C2SSpacePacket(exchange, dimension, new C2SSpacePacket.Forward(postId, recipient));
            assertEquals(request, roundTrip(C2SSpacePacket.STREAM_CODEC, request));
        }
        var response = new S2CSpacePacket(exchange, new S2CSpacePacket.Forwarded());
        assertEquals(response, roundTrip(S2CSpacePacket.STREAM_CODEC, response));
    }

    @Test
    public void transfersAuthenticatedPrivacyOperationsAndReceipts() {
        UUID exchange = UUID.randomUUID();
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var maid = SpaceSubject.maid("privacy-fixture");
        UUID contact = UUID.randomUUID();
        var contactPrivacy = new ContactPrivacy(true, false);
        for (var operation : List.of(new C2SSpacePacket.ReadPrivacy(),
                new C2SSpacePacket.SetMaidTopics(MaidTopicVisibility.OWNER_ONLY),
                new C2SSpacePacket.SetMaidFeed(MaidFeedPreference.OWN_AND_FRIENDS),
                new C2SSpacePacket.SetPlayerFeed(PlayerFeedPreference.FRIENDS),
                new C2SSpacePacket.ReadPolicyState(maid), new C2SSpacePacket.ReadContactPrivacy(contact),
                new C2SSpacePacket.SetContactPrivacy(contact, contactPrivacy))) {
            var request = new C2SSpacePacket.PrivacyPacket(new C2SSpacePacket(exchange, dimension, operation));
            assertEquals(request, roundTrip(C2SSpacePacket.PrivacyPacket.STREAM_CODEC, request));
        }
        for (var result : List.of(new S2CSpacePacket.Preferences(PrivacySettings.DEFAULT),
                new S2CSpacePacket.PolicyState(Optional.empty()),
                new S2CSpacePacket.PolicyState(Optional.of(MaidVisibility.OWNER_ONLY)),
                new S2CSpacePacket.ContactPreferences(contactPrivacy))) {
            var response = new S2CSpacePacket(exchange, result);
            assertEquals(response, roundTrip(S2CSpacePacket.STREAM_CODEC, response));
        }
    }

    @Test
    public void decodesOriginalPolicyPackets() {
        UUID exchange = UUID.randomUUID();
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var maid = SpaceSubject.maid("legacy-policy-fixture");
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            buffer.writeUUID(exchange);
            buffer.writeResourceLocation(dimension);
            buffer.writeVarInt(12); // Original READ_POLICY opcode
            buffer.writeEnum(maid.kind());
            buffer.writeUtf(maid.id(), 128);
            assertEquals(new C2SSpacePacket(exchange, dimension, new C2SSpacePacket.ReadPolicy(maid)),
                    C2SSpacePacket.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());

            buffer.clear();
            buffer.writeUUID(exchange);
            buffer.writeVarInt(5); // Original POLICY opcode
            buffer.writeEnum(MaidVisibility.OWNER_ONLY);
            assertEquals(new S2CSpacePacket(exchange, new S2CSpacePacket.Policy(MaidVisibility.OWNER_ONLY)),
                    S2CSpacePacket.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void transfersMediaKindRequestsAndPostReferences() {
        UUID exchange = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        String hash = "a".repeat(64);
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var draft = new C2SSpacePacket.Publish(UUID.randomUUID(), PlayerVisibility.PUBLIC, "");
        for (var operation : List.of(new C2SSpacePacket.Begin(draft, 32044, hash, MediaKind.VOICE),
                new C2SSpacePacket.Begin(draft, 128, hash, MediaKind.STICKER),
                new C2SSpacePacket.ReadVoice(postId, hash), new C2SSpacePacket.Cancel())) {
            var request = new C2SSpacePacket(exchange, dimension, operation);
            assertEquals(request, roundTrip(C2SSpacePacket.STREAM_CODEC, request));
        }
        var author = SpaceSubject.player(UUID.randomUUID());
        var sticker = new Post(UUID.randomUUID(), 1, author, 42, PlayerVisibility.PUBLIC,
                "", new Image(hash, 128, true));
        var voice = new Post(postId, 2, author, 43, PlayerVisibility.PUBLIC, "", null,
                new Voice(hash, 32_044, 1_000));
        var response = new S2CSpacePacket(exchange,
                new S2CSpacePacket.Posts(new Page<>(List.of(new PostView(voice, 0, false, 0),
                        new PostView(sticker, 0, false, 0)), 0)));
        assertEquals(response, roundTrip(S2CSpacePacket.STREAM_CODEC, response));
    }

    @Test
    public void roundTripsOrderedGalleryManifestAndPostPage() {
        UUID exchange = UUID.randomUUID();
        var author = SpaceSubject.player(UUID.randomUUID());
        String caption = "图".repeat(SpaceModels.MAX_TEXT_LENGTH);
        var draft = new C2SSpacePacket.Publish(UUID.randomUUID(), PlayerVisibility.PUBLIC, caption);
        var images = IntStream.range(0, SpaceModels.MAX_POST_IMAGES)
                .mapToObj(index -> new Image(Integer.toHexString(index).repeat(64), 100 + index)).toList();
        var parts = images.stream().map(image -> new C2SSpacePacket.UploadPart(image.byteSize(), image.sha256())).toList();
        assertThrows(IllegalArgumentException.class, () -> new C2SSpacePacket.BeginGallery(draft, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new C2SSpacePacket.BeginGallery(draft,
                Collections.nCopies(SpaceModels.MAX_POST_IMAGES + 1, parts.getFirst())));
        var begin = new C2SSpacePacket.BeginGallery(draft, parts);
        var request = new C2SSpacePacket(exchange, ResourceLocation.withDefaultNamespace("overworld"), begin);
        assertEquals(request, roundTrip(C2SSpacePacket.STREAM_CODEC, request));

        var entries = IntStream.rangeClosed(1, SpaceModels.MAX_PAGE_SIZE).mapToObj(index ->
                new PostView(Post.withImages(UUID.randomUUID(), index, author, 42, PlayerVisibility.PUBLIC,
                        caption, images, null), 0, false, 0)).toList();
        var response = new S2CSpacePacket(exchange, new S2CSpacePacket.Posts(new Page<>(entries, 0)));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            S2CSpacePacket.STREAM_CODEC.encode(buffer, response);
            assertTrue(buffer.readableBytes() < 1_048_576);
            assertEquals(response, S2CSpacePacket.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T value) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            codec.encode(buffer, value);
            T decoded = codec.decode(buffer);
            assertEquals(0, buffer.readableBytes());
            return decoded;
        } finally {
            buffer.release();
        }
    }
}
