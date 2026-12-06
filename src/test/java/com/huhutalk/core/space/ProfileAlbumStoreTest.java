package com.huhutalk.core.space;

import com.huhutalk.common.space.ProfileAlbum.Details;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.archive.ArchiveCoverage;
import com.huhutalk.core.archive.ArchiveEvent;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveRecord;
import com.huhutalk.core.archive.ArchiveRole;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.archive.ArchiveStore;
import com.huhutalk.core.archive.ArchiveTurnContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.huhutalk.common.space.SpaceModels.*;
import static org.junit.Assert.*;

public class ProfileAlbumStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void playerAlbumPersistsAndEnforcesOwnershipAndSourceAccess() throws Exception {
        var root = folder.getRoot().toPath();
        var store = new SpaceStore(root, id -> null);
        var owner = SpaceSubject.player(UUID.randomUUID());
        var other = SpaceSubject.player(UUID.randomUUID());
        UUID request = UUID.randomUUID();
        byte[] png = png();
        assertEquals(Details.EMPTY, store.profile(owner, owner).orElseThrow().details());
        assertTrue(store.editProfile(other, owner, Details.EMPTY).isEmpty());
        assertTrue(store.uploadAlbumPhoto(other, owner, request, png).isEmpty());
        assertThrows(ArchiveException.class, () -> store.uploadAlbumPhoto(owner, owner, request, new byte[8]));
        assertThrows(ArchiveException.class, () -> store.uploadAlbumPhoto(owner, owner, request,
                new byte[ArchiveAssetStore.MAX_ASSET_BYTES + 1]));
        var uploaded = store.uploadAlbumPhoto(owner, owner, request, png).orElseThrow();
        assertEquals(uploaded, store.uploadAlbumPhoto(owner, owner, request, png).orElseThrow());
        assertEquals(1, store.uploadAlbumPhoto(owner, owner, UUID.randomUUID(), png).orElseThrow().photos().size());
        var direct = uploaded.photos().getFirst();
        assertArrayEquals(png, store.readAlbumPhoto(other, owner, direct.id(), direct.image().sha256()).orElseThrow());

        var post = store.publishPlayer(UUID.fromString(owner.id()), UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "Private space photo", png);
        var source = new PostPhoto(post.id(), post.image().sha256());
        assertTrue(store.linkAlbumPhoto(other, other, UUID.randomUUID(), source).isEmpty());
        assertTrue(store.linkAlbumPhoto(owner, owner, UUID.randomUUID(),
                new PostPhoto(UUID.randomUUID(), post.image().sha256())).isEmpty());
        var linked = store.linkAlbumPhoto(owner, owner, UUID.randomUUID(), source).orElseThrow().photos().getFirst();
        var details = new Details("Display", "Signature", linked.id(), List.of(direct.id(), linked.id()));
        store.editProfile(owner, owner, details);
        var reloaded = new SpaceStore(root, id -> null);
        assertEquals(details, reloaded.profile(owner, owner).orElseThrow().details());
        var visible = reloaded.profile(other, owner).orElseThrow();
        assertEquals(List.of(direct), visible.photos());
        assertNull(visible.details().cover());
        assertEquals(List.of(direct.id()), visible.details().featured());
        assertTrue(reloaded.readAlbumPhoto(other, owner, linked.id(), linked.image().sha256()).isEmpty());

        reloaded.setContactPrivacy(UUID.fromString(owner.id()), UUID.fromString(other.id()), new ContactPrivacy(false, true));
        assertTrue(reloaded.profile(other, owner).isEmpty());
        assertTrue(reloaded.readAlbumPhoto(other, owner, direct.id(), direct.image().sha256()).isEmpty());
        assertTrue(reloaded.removeAlbumPhoto(other, owner, direct.id()).isEmpty());
        reloaded.removeAlbumPhoto(owner, owner, direct.id());
        assertEquals(List.of(linked), reloaded.uploadAlbumPhoto(owner, owner, request, png).orElseThrow().photos());
        assertEquals(List.of(linked.id()), reloaded.profile(owner, owner).orElseThrow().details().featured());
    }

    @Test public void maidPublishingIsOptInAndRetainsPhotoProvenance() throws Exception {
        var ownership = new AtomicReference<>(UUID.randomUUID());
        UUID ownerId = ownership.get();
        var owner = SpaceSubject.player(ownerId);
        var stranger = SpaceSubject.player(UUID.randomUUID());
        var maid = SpaceSubject.maid("album-maid");
        var store = new SpaceStore(folder.getRoot().toPath(), id -> ownership.get());
        byte[] png = png();
        var original = store.publishMaidPhoto(owner, maid, UUID.randomUUID(), "Original", png, false).orElseThrow();
        var source = new PostPhoto(original.id(), original.image().sha256());
        assertTrue(store.profile(owner, maid).orElseThrow().photos().isEmpty());
        assertFalse(store.maidFilePhoto(maid, ownerId, UUID.randomUUID(), source));
        assertTrue(store.publishMaidFromConversation(maid, ownerId, UUID.randomUUID(), "Photo", source, true).isEmpty());
        assertTrue(store.setAlbumPublishing(stranger, maid, true).isEmpty());
        assertTrue(store.setAlbumPublishing(owner, maid, true).orElseThrow().maidPublishing());
        assertTrue(store.publishMaidFromConversation(maid, ownerId, UUID.randomUUID(), "", null, true).isEmpty());
        assertTrue(store.publishMaidFromConversation(maid, ownerId, UUID.randomUUID(), "Text", null, false).isPresent());
        store.updatePrivacySettings(ownerId,
                old -> new PrivacySettings(MaidTopicVisibility.PUBLIC, old.maidFeed(), old.playerFeed()));
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        UUID request = UUID.randomUUID();
        var post = store.publishMaidFromConversation(maid, ownerId, request, "Photo", source, true).orElseThrow();
        assertEquals(post, store.publishMaidFromConversation(maid, ownerId, request, "Photo", source, true).orElseThrow());
        var photo = store.profile(stranger, maid).orElseThrow().photos().getFirst();
        assertArrayEquals(png, store.readAlbumPhoto(stranger, maid, photo.id(), photo.image().sha256()).orElseThrow());

        store.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY);
        assertTrue(store.readAlbumPhoto(stranger, maid, photo.id(), photo.image().sha256()).isEmpty());
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS);
        var repost = store.publishMaidFromConversation(maid, ownerId, UUID.randomUUID(), "New", source, true).orElseThrow();
        assertTrue(store.detail(stranger, repost.id()).isEmpty());
        assertTrue(store.profile(stranger, maid).orElseThrow().photos().isEmpty());

        store.setAlbumPublishing(owner, maid, false);
        assertFalse(store.maidFilePhoto(maid, ownerId, UUID.randomUUID(), source));
        assertTrue(store.publishMaidPhoto(owner, maid, UUID.randomUUID(), "Refuse", png, true).isEmpty());
        assertTrue(store.removeAlbumPhoto(owner, maid, photo.id()).isPresent());
        store.setAlbumPublishing(owner, maid, true);
        store.publishMaidFromConversation(maid, ownerId, request, "Photo", source, true).orElseThrow();
        assertTrue(store.profile(owner, maid).orElseThrow().photos().stream().noneMatch(photo::equals));
        ownership.set(UUID.fromString(stranger.id()));
        assertFalse(store.profile(stranger, maid).orElseThrow().maidPublishing());
        assertFalse(store.maidFilePhoto(maid, ownerId, UUID.randomUUID(), source));
        assertTrue(store.removeAlbumPhoto(owner, maid, photo.id()).isEmpty());
    }

    @Test public void privateChatPhotoRemainsOwnerOnlyEvenWhenMaidSpaceIsPublic() throws Exception {
        var root = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        var owner = SpaceSubject.player(ownerId);
        var stranger = SpaceSubject.player(UUID.randomUUID());
        var maid = SpaceSubject.maid("private-chat-album");
        var archive = new ArchiveStore(root.resolve(ArchiveStore.WORLD_DIRECTORY));
        byte[] png = png();
        String hash = new ArchiveAssetStore(archive.root()).store(png);
        var imageTurn = new ArchiveTurnContext(ownerId, maid.id(), "turn", "message", "world",
                ArchiveSource.ONLINE_PHONE_IMAGE);
        var image = new ArchiveRecord("message", "turn", null, ArchiveSource.ONLINE_PHONE_IMAGE, ArchiveRole.PLAYER,
                "Photo", 0, "world", 0, 0, List.of(hash), null, ArchiveEvent.imageSent());
        archive.appendOrCreate(ownerId, maid.id(), "world", new ArchiveCoverage(true, List.of("online_phone_image")), image);
        var store = new SpaceStore(root, id -> ownerId);
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        assertFalse(store.maidFileChatPhoto(maid, UUID.randomUUID(), imageTurn));
        store.setAlbumPublishing(owner, maid, true);
        assertFalse(store.maidFileChatPhoto(maid, UUID.randomUUID(), new ArchiveTurnContext(ownerId, maid.id(),
                "wrong-turn", "message", "world", ArchiveSource.ONLINE_PHONE_IMAGE)));
        assertTrue(store.maidFileChatPhoto(maid, UUID.randomUUID(), imageTurn));
        var photo = store.profile(owner, maid).orElseThrow().photos().getFirst();
        store.editProfile(owner, maid, new Details("Maid", "", photo.id(), List.of(photo.id())));
        assertArrayEquals(png, store.readAlbumPhoto(owner, maid, photo.id(), hash).orElseThrow());
        assertTrue(store.profile(stranger, maid).orElseThrow().photos().isEmpty());
        assertNull(store.profile(stranger, maid).orElseThrow().details().cover());
        assertTrue(store.readAlbumPhoto(stranger, maid, photo.id(), hash).isEmpty());
        assertTrue(store.publicMaidAlbumPhoto(maid, ownerId, java.util.Set.of(ownerId)).isEmpty());
        assertTrue(store.publishMaidFromConversation(maid, ownerId, UUID.randomUUID(), "",
                new PostPhoto(photo.id(), hash), false).isEmpty());
    }

    @Test public void groupPhotoRequiresPublicSourceAndAlbumPermission() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID readerId = UUID.randomUUID();
        var owner = SpaceSubject.player(ownerId);
        var maid = SpaceSubject.maid("group-album-maid");
        var store = new SpaceStore(folder.getRoot().toPath(), id -> ownerId);
        byte[] png = png();
        var readers = java.util.Set.of(ownerId, readerId);
        store.setAlbumPublishing(owner, maid, true);
        assertTrue(store.publicMaidAlbumPhoto(maid, ownerId, readers).isEmpty());
        store.publishMaidPhoto(owner, maid, UUID.randomUUID(), "Public original", png, true).orElseThrow();
        assertTrue(store.publicMaidAlbumPhoto(maid, ownerId, readers).isEmpty());
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        assertArrayEquals(png, store.publicMaidAlbumPhoto(maid, ownerId, readers).orElseThrow());
        store.setContactPrivacy(ownerId, readerId, new ContactPrivacy(false, true));
        assertTrue(store.publicMaidAlbumPhoto(maid, ownerId, readers).isEmpty());
        store.setAlbumPublishing(owner, maid, false);
        assertTrue(store.publicMaidAlbumPhoto(maid, ownerId, java.util.Set.of(ownerId)).isEmpty());
    }

    private static byte[] png() throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }
}
