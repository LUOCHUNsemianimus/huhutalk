package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.contact.PlayerContactBook;
import net.minecraft.nbt.CompoundTag;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.huhutalk.common.space.SpaceModels.*;
import static org.junit.Assert.*;

public class SpaceStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void forwardRequiresBothPrincipalsAndDoesNotGrantReadAfterRevocation() throws Exception {
        var publisher = UUID.randomUUID();
        var sender = UUID.randomUUID();
        var recipient = UUID.randomUUID();
        var senderSubject = SpaceSubject.player(sender);
        var recipientSubject = SpaceSubject.player(recipient);
        var maid = SpaceSubject.maid("recipient-maid");
        var store = new SpaceStore(folder.getRoot().toPath(), id -> recipient);
        var post = store.publishPlayer(publisher, UUID.randomUUID(), "Original body", png());

        assertEquals(Optional.of(post), store.forwardablePost(senderSubject, recipientSubject, post.id()));
        assertEquals(Optional.of(post), store.forwardablePost(senderSubject, maid, post.id()));
        assertTrue(store.forwardablePost(senderSubject, recipientSubject, UUID.randomUUID()).isEmpty());
        store.setContactPrivacy(publisher, recipient, new ContactPrivacy(false, true));
        assertTrue(store.forwardablePost(senderSubject, recipientSubject, post.id()).isEmpty());
        assertTrue(store.forwardablePost(senderSubject, maid, post.id()).isEmpty());
        assertTrue(store.detail(recipientSubject, post.id()).isEmpty());
        assertTrue(store.readImage(recipientSubject, post.id(), post.image().sha256()).isEmpty());
        store.setContactPrivacy(publisher, recipient, ContactPrivacy.DEFAULT);
        store.setContactPrivacy(publisher, sender, new ContactPrivacy(false, true));
        assertTrue(store.forwardablePost(senderSubject, recipientSubject, post.id()).isEmpty());
        assertTrue(store.detail(recipientSubject, post.id()).isPresent());
    }

    @Test public void contactFeedFiltersBeforePaginationWithoutChangingDirectAccess() throws Exception {
        UUID reader = UUID.randomUUID();
        UUID contact = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        SpaceSubject viewer = SpaceSubject.player(reader);
        SpaceSubject author = SpaceSubject.player(contact);
        var store = new SpaceStore(folder.getRoot().toPath(), maid -> null, (a, b) -> false);
        Post earlier = store.publishPlayer(other, UUID.randomUUID(), "Other author", null);
        Post hidden = store.publishPlayer(contact, UUID.randomUUID(), "Hidden from feed", png());
        store.setContactPrivacy(reader, contact, new ContactPrivacy(true, false));

        assertEquals(List.of(earlier), posts(store.feed(viewer, 0, 1)));
        assertEquals(0, store.feed(viewer, 0, 1).nextCursor());
        assertEquals(List.of(hidden), posts(store.authorSpace(viewer, author, 0, 1)));
        assertTrue(store.detail(viewer, hidden.id()).isPresent());
        assertTrue(store.readImage(viewer, hidden.id(), hidden.image().sha256()).isPresent());
        assertTrue(store.setLiked(viewer, hidden.id(), true).isPresent());
        assertTrue(posts(store.feed(SpaceSubject.player(other), 0, 10)).contains(hidden));
    }

    @Test public void publisherDenialRevokesExistingInteractionAndMediaAccess() throws Exception {
        UUID publisher = UUID.randomUUID();
        UUID contact = UUID.randomUUID();
        SpaceSubject reader = SpaceSubject.player(contact);
        SpaceSubject author = SpaceSubject.player(publisher);
        SpaceSubject readersMaid = SpaceSubject.maid("readers-maid");
        var store = new SpaceStore(folder.getRoot().toPath(), maid -> contact);
        Post image = store.publishPlayer(publisher, UUID.randomUUID(), "Public image", png());
        Post voice = store.publishPlayer(publisher, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Public voice", MediaKind.VOICE, wav());
        Post selfOnly = store.publishPlayer(publisher, UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "Private", null);
        assertTrue(store.addComment(reader, image.id(), UUID.randomUUID(), "Before restriction").isPresent());
        assertTrue(store.readVoice(reader, voice.id(), voice.voice().sha256()).isPresent());

        store.setContactPrivacy(publisher, contact, new ContactPrivacy(false, true));
        assertHidden(store, reader, image);
        assertTrue(store.readVoice(reader, voice.id(), voice.voice().sha256()).isEmpty());
        assertTrue(store.maidCommentTarget(readersMaid, image.id()).isEmpty());
        assertTrue(store.detail(author, image.id()).isPresent());
        assertTrue(store.detail(SpaceSubject.player(UUID.randomUUID()), image.id()).isPresent());

        store.setContactPrivacy(publisher, contact, ContactPrivacy.DEFAULT);
        assertTrue(store.readVoice(reader, voice.id(), voice.voice().sha256()).isPresent());
        assertEquals(1, store.detail(reader, image.id()).orElseThrow().commentCount());
        assertTrue(store.detail(reader, selfOnly.id()).isEmpty());
    }

    @Test public void contactPrivacyMigratesAndPersistsPerOwnerAndPeer() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID contact = UUID.randomUUID();
        var store = new SpaceStore(world, maid -> null);
        store.publishPlayer(owner, UUID.randomUUID(), "Legacy post", null);
        Path metadata = world.resolve("huhutalk_space/space.json");
        var legacy = JsonParser.parseString(Files.readString(metadata)).getAsJsonObject();
        legacy.remove("contactRules");
        Files.writeString(metadata, legacy.toString());

        assertEquals(ContactPrivacy.DEFAULT, store.contactPrivacy(owner, contact));
        var both = new ContactPrivacy(true, true);
        store.setContactPrivacy(owner, contact, both);
        var reopened = new SpaceStore(world, maid -> null);
        assertEquals(both, reopened.contactPrivacy(owner, contact));
        assertEquals(ContactPrivacy.DEFAULT, reopened.contactPrivacy(contact, owner));
        assertEquals(ContactPrivacy.DEFAULT, reopened.contactPrivacy(owner, UUID.randomUUID()));
        reopened.setContactPrivacy(owner, contact, ContactPrivacy.DEFAULT);
        assertEquals(ContactPrivacy.DEFAULT, new SpaceStore(world, maid -> null).contactPrivacy(owner, contact));
    }

    @Test public void sourcePermissionsUsePersistentInteractionAndProtectAllPostResources() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        UUID callerId = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(ownerId);
        SpaceSubject friend = SpaceSubject.player(friendId);
        SpaceSubject stranger = SpaceSubject.player(strangerId);
        SpaceSubject maid = SpaceSubject.maid(strangerId.toString());
        SpaceSubject ownersOtherMaid = SpaceSubject.maid("owner-other-maid");
        SpaceSubject friendsMaid = SpaceSubject.maid("friend-maid");
        SpaceSubject strangersMaid = SpaceSubject.maid("stranger-maid");
        var messages = new PlayerTextMessageStore(world);
        assertTrue(messages.history(ownerId, friendId, 0, 1).isEmpty());

        var contactRoot = new CompoundTag();
        var allContacts = new CompoundTag();
        var strangersContacts = new CompoundTag();
        strangersContacts.putString(ownerId.toString(), "Owner");
        allContacts.put(strangerId.toString(), strangersContacts);
        contactRoot.put("contacts", allContacts);
        var savedContacts = PlayerContactBook.load(contactRoot, null);
        assertTrue(savedContacts.list(new PlayerIdentity(strangerId)).containsKey(new PlayerIdentity(ownerId)));
        assertTrue(savedContacts.list(new PlayerIdentity(ownerId)).isEmpty());

        SpaceStore store = new SpaceStore(world, id -> {
            if (id.equals(maid.id()) || id.equals(ownersOtherMaid.id())) return ownerId;
            if (id.equals(friendsMaid.id())) return friendId;
            return strangerId;
        });
        Post topic = store.publishMaid(maid, UUID.randomUUID(), MaidSource.PRIVATE_CHAT, "topic", png());
        Post life = store.publishMaid(maid, UUID.randomUUID(), MaidSource.LIFE_STATUS, "life", png());
        Post progress = store.publishMaid(maid, UUID.randomUUID(), MaidSource.AGENT, "progress", png());
        assertEquals(PrivacySettings.DEFAULT, store.privacySettings(ownerId));
        for (Post post : List.of(topic, life, progress)) {
            assertHidden(store, friend, post);
            assertHidden(store, stranger, post);
            assertTrue(store.detail(owner, post.id()).isPresent());
            assertTrue(store.detail(maid, post.id()).isPresent());
            assertTrue(store.detail(ownersOtherMaid, post.id()).isPresent());
        }
        assertTrue(store.maidCommentTarget(friendsMaid, topic.id()).isEmpty());
        // Both endpoints appear in conversation discovery after one successful delivery.
        messages.send(friendId, ownerId, UUID.randomUUID(), "fixture conversation");
        assertEquals(List.of(friendId), messages.conversations(ownerId, "", 10));
        assertEquals(List.of(ownerId), messages.conversations(friendId, "", 10));
        messages.recordConnectedCall(ownerId, callerId);
        assertTrue(store.detail(SpaceSubject.player(callerId), life.id()).isPresent());
        assertEquals(List.of(progress, life, topic), posts(store.authorSpace(friend, maid, 0, 10)));
        assertArrayEquals(png(), store.readImage(friend, topic.id(), topic.image().sha256()).orElseThrow());
        assertEquals(friend, store.addComment(friend, topic.id(), UUID.randomUUID(), "reply").orElseThrow().author());
        assertTrue(store.setLiked(friend, topic.id(), true).orElseThrow().likedByViewer());
        assertTrue(store.maidCommentTarget(friendsMaid, topic.id()).isPresent());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addMaidComment(friendsMaid, topic.id(), "reply"));
        assertEquals(friendsMaid, store.comments(owner, topic.id(), 1, 10).orElseThrow().entries().getFirst().author());
        assertHidden(store, stranger, topic);
        assertTrue(store.maidCommentTarget(strangersMaid, topic.id()).isEmpty());

        store.updatePrivacySettings(ownerId, settings -> new PrivacySettings(MaidTopicVisibility.PUBLIC,
                settings.maidFeed(), settings.playerFeed()));
        assertTrue(store.detail(stranger, topic.id()).isPresent());
        assertHidden(store, stranger, life);
        store.updatePrivacySettings(ownerId, settings -> new PrivacySettings(MaidTopicVisibility.OWNER_ONLY,
                settings.maidFeed(), settings.playerFeed()));
        assertHidden(store, friend, topic);
        assertTrue(store.maidCommentTarget(friendsMaid, topic.id()).isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE, store.addMaidComment(friendsMaid, topic.id(), "retry"));
        assertTrue(store.detail(ownersOtherMaid, topic.id()).isPresent());
        assertTrue(store.detail(friend, life.id()).isPresent());
    }

    @Test public void autonomousLifePostKeepsItsOwnerAndOnlyReusesPhotosForTheSameAudience() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(ownerId);
        SpaceSubject friend = SpaceSubject.player(friendId);
        SpaceSubject stranger = SpaceSubject.player(strangerId);
        SpaceSubject maid = SpaceSubject.maid("life-post-maid");
        var currentOwner = new java.util.concurrent.atomic.AtomicReference<>(ownerId);
        var messages = new PlayerTextMessageStore(world);
        messages.recordConnectedCall(ownerId, friendId);
        SpaceStore store = new SpaceStore(world, id -> currentOwner.get());
        Post privatePhoto = store.publishMaid(maid, UUID.randomUUID(), MaidSource.PRIVATE_CHAT, "private", png());
        assertTrue(store.reusableLifeImage(maid, ownerId, privatePhoto.id(), privatePhoto.image().sha256()).isEmpty());
        Post old = store.publishMaid(maid, UUID.randomUUID(), MaidSource.LIFE_STATUS, "older photo", png());
        assertArrayEquals(png(), store.reusableLifeImage(maid, ownerId, old.id(), old.image().sha256()).orElseThrow());
        assertTrue(store.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY));
        assertTrue(store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        assertTrue(store.reusableLifeImage(maid, ownerId, old.id(), old.image().sha256()).isEmpty());

        String body = "  今天忙完啦。  ";
        UUID batch = UUID.randomUUID();
        Post posted = store.publishLifeDecision(maid, ownerId, batch, body, png());
        var reopened = new SpaceStore(world, id -> currentOwner.get());
        assertEquals(posted, reopened.publishLifeDecision(maid, ownerId, batch, body, png()));
        assertEquals(body, reopened.detail(friend, posted.id()).orElseThrow().post().text());
        assertArrayEquals(png(), reopened.readImage(friend, posted.id(), posted.image().sha256()).orElseThrow());
        assertHidden(reopened, stranger, posted);
        assertTrue(reopened.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY));
        assertHidden(reopened, friend, posted);
        assertTrue(reopened.detail(owner, posted.id()).isPresent());
        currentOwner.set(strangerId);
        assertHidden(reopened, stranger, posted);
    }

    @Test public void picnicRecapCanReplayAsOneTextOnlyOwnerBoundLifePost() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        var owner = SpaceSubject.player(ownerId);
        var friend = SpaceSubject.player(friendId);
        var maid = SpaceSubject.maid("picnic-maid");
        new PlayerTextMessageStore(world).recordConnectedCall(ownerId, friendId);
        var store = new SpaceStore(world, id -> ownerId);
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY);
        UUID request = UUID.randomUUID();
        String body = "Two maids gathered for a picnic.";
        var post = store.publishLifeDecision(maid, ownerId, request, body, null);
        var reopened = new SpaceStore(world, id -> ownerId);
        assertEquals(post, reopened.publishLifeDecision(maid, ownerId, request, body, null));
        assertTrue(post.images().isEmpty());
        assertEquals(List.of(post), posts(reopened.authorSpace(owner, maid, 0, 10)));
        assertHidden(reopened, friend, post);
    }

    @Test public void newsUsesStableReaderSamplingOnlyInFeed() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("reporter");
        var messages = new PlayerTextMessageStore(world);
        messages.recordConnectedCall(ownerId, friendId);
        SpaceStore store = new SpaceStore(world, id -> ownerId);
        Post news = store.publishMaid(maid, UUID.randomUUID(), MaidSource.WORLD_NEWS, "news", png());
        assertEquals(List.of(news), posts(store.feed(SpaceSubject.player(ownerId), 0, 1)));
        assertEquals(List.of(news), posts(store.feed(SpaceSubject.player(friendId), 0, 1)));

        SpaceStore reopened = new SpaceStore(world, id -> ownerId);
        int recommended = 0;
        for (int index = 1; index <= 250; index++) {
            SpaceSubject reader = SpaceSubject.player(new UUID(0, index));
            List<Post> firstFeed = posts(store.feed(reader, 0, 1));
            assertEquals(firstFeed, posts(reopened.feed(reader, 0, 10)));
            if (!firstFeed.isEmpty()) recommended++;
            assertEquals(List.of(news), posts(reopened.authorSpace(reader, maid, 0, 1)));
            assertTrue(reopened.detail(reader, news.id()).isPresent());
        }
        assertTrue("Expected roughly 20% of strangers, got " + recommended, recommended >= 20 && recommended <= 80);
        assertTrue(reopened.setMaidVisibility(maid, maid, MaidVisibilityChange.OWNER_ONLY));
        assertHidden(reopened, SpaceSubject.player(friendId), news);
    }

    @Test public void feedPreferencesPersistPerPlayerAndFilterBeforePaging() throws Exception {
        Path world = folder.newFolder().toPath();
        UUID viewerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        SpaceSubject reader = SpaceSubject.player(viewerId);
        SpaceSubject ownMaid = SpaceSubject.maid("own");
        SpaceSubject friendsMaid = SpaceSubject.maid("friend");
        SpaceSubject strangersMaid = SpaceSubject.maid("stranger");
        new PlayerTextMessageStore(world).send(viewerId, friendId, UUID.randomUUID(), "interaction");
        var owners = java.util.Map.of(ownMaid.id(), viewerId, friendsMaid.id(), friendId, strangersMaid.id(), strangerId);
        SpaceStore store = new SpaceStore(world, owners::get);
        Post ownPlayer = store.publishPlayer(viewerId, UUID.randomUUID(), "own player", null);
        Post otherPlayer = store.publishPlayer(strangerId, UUID.randomUUID(), "stranger player", null);
        Post friendPlayer = store.publishPlayer(friendId, UUID.randomUUID(), "friend player", null);
        Post owned = store.publishMaid(ownMaid, UUID.randomUUID(), MaidSource.LIFE_STATUS, "owned", null);
        Post friendly = store.publishMaid(friendsMaid, UUID.randomUUID(), MaidSource.AGENT, "friendly", null);
        store.setMaidVisibility(strangersMaid, strangersMaid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        Post stranger = store.publishMaid(strangersMaid, UUID.randomUUID(), "public legacy", null);
        assertEquals(List.of(stranger, friendly, owned, friendPlayer, otherPlayer, ownPlayer),
                posts(store.feed(reader, 0, 10)));

        store.updatePrivacySettings(viewerId, settings -> new PrivacySettings(settings.maidTopics(),
                MaidFeedPreference.OWN_AND_FRIENDS, PlayerFeedPreference.FRIENDS));
        Page<PostView> first = store.feed(reader, 0, 2);
        assertEquals(List.of(friendly, owned), posts(first));
        assertEquals(owned.sequence(), first.nextCursor());
        Page<PostView> second = store.feed(reader, first.nextCursor(), 2);
        assertEquals(List.of(friendPlayer, ownPlayer), posts(second));
        assertEquals(0, second.nextCursor());

        SpaceStore reopened = new SpaceStore(world, owners::get);
        assertEquals(new PrivacySettings(MaidTopicVisibility.FRIENDS, MaidFeedPreference.OWN_AND_FRIENDS,
                PlayerFeedPreference.FRIENDS), reopened.privacySettings(viewerId));
        assertEquals(PrivacySettings.DEFAULT, reopened.privacySettings(friendId));
        assertEquals(PrivacySettings.DEFAULT,
                new SpaceStore(folder.newFolder().toPath(), owners::get).privacySettings(viewerId));
        reopened.updatePrivacySettings(viewerId, settings -> new PrivacySettings(settings.maidTopics(),
                MaidFeedPreference.OWN_ONLY, PlayerFeedPreference.SELF_ONLY));
        assertEquals(List.of(owned, ownPlayer), posts(reopened.feed(reader, 0, 10)));
        reopened.updatePrivacySettings(viewerId, settings -> new PrivacySettings(settings.maidTopics(),
                MaidFeedPreference.NONE, settings.playerFeed()));
        assertEquals(List.of(ownPlayer), posts(reopened.feed(reader, 0, 10)));
        assertEquals(List.of(stranger), posts(reopened.authorSpace(reader, strangersMaid, 0, 10)));
        assertTrue(reopened.detail(reader, otherPlayer.id()).isPresent());
    }

    @Test public void oldSourceLessReceiptsRetainTheirVisibilityAndExplicitBoundaries() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(ownerId);
        SpaceSubject visitor = SpaceSubject.player(UUID.randomUUID());
        SpaceSubject maid = SpaceSubject.maid("legacy");
        SpaceStore store = new SpaceStore(world, ignored -> ownerId);
        UUID oldRequest = UUID.randomUUID();
        Post historical = store.publishMaid(maid, oldRequest, "historical news", png());
        Path file = world.resolve("huhutalk_space/space.json");
        var oldJson = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        oldJson.remove("settings");
        oldJson.getAsJsonArray("posts").get(0).getAsJsonObject().remove("maidSourceId");
        Files.writeString(file, oldJson.toString());

        SpaceStore reopened = new SpaceStore(world, ignored -> ownerId);
        assertTrue(reopened.explicitMaidVisibility(owner, maid).isEmpty());
        assertEquals(historical, reopened.publishMaid(maid, oldRequest, MaidSource.WORLD_NEWS, "historical news", png()));
        assertHidden(reopened, visitor, historical);
        Post news = reopened.publishMaid(maid, UUID.randomUUID(), MaidSource.WORLD_NEWS, "new news", png());
        assertTrue(reopened.detail(visitor, news.id()).isPresent());
        assertTrue(reopened.setMaidVisibility(owner, maid, MaidVisibilityChange.OWNER_ONLY));
        assertEquals(Optional.of(MaidVisibility.OWNER_ONLY), reopened.explicitMaidVisibility(owner, maid));
        assertHidden(reopened, visitor, news);
        assertTrue(reopened.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        Post latest = reopened.publishMaid(maid, UUID.randomUUID(), MaidSource.WORLD_NEWS, "later news", null);
        assertHidden(reopened, visitor, historical);
        assertHidden(reopened, visitor, news);
        assertTrue(reopened.detail(visitor, latest.id()).isPresent());
        assertTrue(reopened.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        Post life = reopened.publishMaid(maid, UUID.randomUUID(), MaidSource.LIFE_STATUS, "restricted", png());
        assertHidden(reopened, visitor, life);
        assertEquals(List.of(latest, news, historical), posts(reopened.authorSpace(visitor, maid, 0, 10)));
    }

    @Test public void readsOriginalSchemaOneTextAndGalleryRecords() throws Exception {
        Path world = folder.getRoot().toPath();
        Path directory = world.resolve("huhutalk_space");
        Files.createDirectories(directory);
        String hash = new ArchiveAssetStore(directory).store(png());
        UUID author = UUID.randomUUID();
        UUID picture = UUID.randomUUID();
        UUID legacyCommentId = UUID.randomUUID();
        Files.writeString(directory.resolve("space.json"), """
                {"schema":1,"maidPolicies":{},"posts":[
                  {"requestId":"%s","post":{"id":"%s","sequence":1,"author":{"kind":"PLAYER","id":"%s"},
                    "createdAtMillis":42,"playerVisibility":"PUBLIC","text":"legacy text"},"likes":[],"comments":[
                      {"requestId":"%s","comment":{"id":"%s","sequence":1,"author":{"kind":"PLAYER","id":"%s"},
                        "createdAtMillis":43,"text":"legacy comment"}}]},
                  {"requestId":"%s","post":{"id":"%s","sequence":2,"author":{"kind":"PLAYER","id":"%s"},
                    "createdAtMillis":43,"playerVisibility":"PUBLIC","text":"","image":{"sha256":"%s","byteSize":%d}},
                    "likes":[],"comments":[]}
                ]}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), author, UUID.randomUUID(), legacyCommentId,
                author, UUID.randomUUID(), picture,
                author, hash, png().length));
        SpaceStore reopened = new SpaceStore(world, ignored -> author);
        SpaceSubject reader = SpaceSubject.player(UUID.randomUUID());
        var legacy = posts(reopened.feed(reader, 0, 10));
        assertEquals(2, legacy.size());
        assertEquals("legacy text", legacy.getLast().text());
        assertNull(legacy.getLast().voice());
        assertEquals(new Image(hash, png().length), legacy.getFirst().image());
        assertEquals(List.of(legacy.getFirst().image()), legacy.getFirst().images());
        assertArrayEquals(png(), reopened.readImage(reader, picture, hash).orElseThrow());
        UUID textId = legacy.getLast().id();
        var oldComment = reopened.comments(reader, textId, 0, 1).orElseThrow().entries().getFirst();
        assertEquals(legacyCommentId, oldComment.id());
        assertNull(oldComment.replyTo());
        var reply = reopened.addComment(reader, textId, UUID.randomUUID(), "reply to legacy", oldComment.id()).orElseThrow();
        assertEquals(new ReplyTarget(oldComment.id(), SpaceSubject.player(author)), reply.replyTo());
        var reloaded = new SpaceStore(world, ignored -> author);
        assertEquals(List.of(oldComment, reply), reloaded.detail(reader, textId).orElseThrow().recentComments());
        assertTrue(reopened.claimAutomaticComment(author, legacy.getLast().id(), List.of(SpaceSubject.maid("maid")))
                .isEmpty());
    }

    @Test public void keepsRepliesScopedToTheirVisiblePostAndIncludesBoundedInteractions() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID visitor = UUID.randomUUID();
        var reader = SpaceSubject.player(visitor);
        var writer = SpaceSubject.player(owner);
        var store = new SpaceStore(world, ignored -> null);
        var post = store.publishPlayer(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "First post", png());
        var other = store.publishPlayer(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "Second post", null);
        var parent = store.addComment(writer, post.id(), UUID.randomUUID(), "Parent").orElseThrow();
        var sibling = store.addComment(writer, post.id(), UUID.randomUUID(), "Another comment").orElseThrow();
        UUID request = UUID.randomUUID();
        assertTrue(store.addComment(reader, other.id(), request, "Reply", parent.id()).isEmpty());
        assertTrue(store.addComment(reader, post.id(), request, "Reply", UUID.randomUUID()).isEmpty());
        var reply = store.addComment(reader, post.id(), request, "Reply", parent.id()).orElseThrow();
        assertEquals(new ReplyTarget(parent.id(), writer), reply.replyTo());
        assertEquals(reply, store.addComment(reader, post.id(), request, "Reply", parent.id()).orElseThrow());
        assertThrows(IllegalStateException.class, () -> store.addComment(reader, post.id(), request, "Reply", sibling.id()));
        for (int i = 0; i <= MAX_LIKER_PREVIEW; i++) {
            store.setLiked(SpaceSubject.player(UUID.randomUUID()), post.id(), true);
        }
        var authorView = store.authorSpace(reader, writer, 0, 10).entries().getLast();
        assertEquals(MAX_LIKER_PREVIEW + 1, authorView.likeCount());
        assertEquals(MAX_LIKER_PREVIEW, authorView.likers().size());
        assertEquals(List.of(sibling, reply), authorView.recentComments());
        assertEquals(List.of(reply), store.comments(reader, post.id(), 2, 1).orElseThrow().entries());
        store.setContactPrivacy(owner, visitor, new ContactPrivacy(false, true));
        assertHidden(store, reader, post);
        assertTrue(store.addComment(reader, post.id(), request, "Reply", parent.id()).isEmpty());
    }

    @Test public void autoCommentRequiresTheOwnersPublicPhonePostWithText() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID visitor = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("owners-maid");
        SpaceSubject otherMaid = SpaceSubject.maid("visitors-maid");
        SpaceStore store = new SpaceStore(world, id -> maid.id().equals(id) ? owner : visitor);
        Post privatePost = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "private text", MediaKind.IMAGE, null);
        Post imageOnly = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "", MediaKind.IMAGE, png());
        Post maidPost = store.publishMaid(maid, UUID.randomUUID(), "maid text", null);
        store.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        Post publicPost = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "caption", MediaKind.IMAGE, png());

        for (Post invalid : List.of(privatePost, imageOnly, maidPost)) {
            assertTrue(store.claimAutomaticComment(owner, invalid.id(), List.of(maid)).isEmpty());
        }
        assertTrue(store.claimAutomaticComment(visitor, publicPost.id(), List.of(otherMaid)).isEmpty());
        assertTrue(store.claimAutomaticComment(owner, publicPost.id(), List.of(otherMaid)).isEmpty());
        var claim = store.claimAutomaticComment(owner, publicPost.id(), List.of(otherMaid, maid)).orElseThrow();
        assertEquals(maid, claim.maid());
        assertEquals("caption", claim.text());
    }

    @Test public void automaticReplyTargetsTheExactIncomingCommentOnAnyReadableThread() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        SpaceSubject friend = SpaceSubject.player(friendId);
        SpaceSubject maid = SpaceSubject.maid("first");
        SpaceSubject secondMaid = SpaceSubject.maid("second");
        SpaceStore store = new SpaceStore(world, id -> id.equals(maid.id()) ? owner : friendId,
                (a, b) -> true);
        Post post = store.publishMaid(maid, UUID.randomUUID(), MaidSource.LIFE_STATUS, "Maid post", null);
        UUID draft = UUID.randomUUID();
        var first = store.writeComment(friend, post.id(), draft, "First question?", null).orElseThrow();
        var second = store.addComment(friend, post.id(), UUID.randomUUID(), "Second question?").orElseThrow();
        assertTrue(first.created());
        var replay = store.writeComment(friend, post.id(), draft, "First question?", null).orElseThrow();
        assertEquals(first.comment(), replay.comment());
        assertFalse(replay.created());
        assertEquals(maid, store.automaticReplyRecipient(post.id(), first.comment()).orElseThrow());
        assertTrue(store.automaticReplyTarget(friendId, post.id(), first.comment().id(), secondMaid).isEmpty());
        var otherTalk = store.addComment(friend, post.id(), UUID.randomUUID(), "Talking to another player",
                first.comment().id()).orElseThrow();
        assertTrue(store.automaticReplyRecipient(post.id(), otherTalk).isEmpty());
        var selfEcho = store.addComment(maid, post.id(), UUID.randomUUID(), "My own update").orElseThrow();
        assertTrue(store.automaticReplyRecipient(post.id(), selfEcho).isEmpty());
        assertTrue(store.finishAutomaticReply(owner, post.id(), second.id(), maid, "Answer second"));
        assertTrue(store.finishAutomaticReply(owner, post.id(), first.comment().id(), maid, "Answer first"));

        SpaceStore reopened = new SpaceStore(world, id -> id.equals(maid.id()) ? owner : friendId, (a, b) -> true);
        assertFalse(reopened.finishAutomaticReply(owner, post.id(), first.comment().id(), maid, "Duplicate"));
        var entries = reopened.comments(friend, post.id(), 0, 10).orElseThrow().entries();
        assertEquals(new ReplyTarget(second.id(), friend), entries.get(4).replyTo());
        assertEquals(new ReplyTarget(first.comment().id(), friend), entries.get(5).replyTo());
        var nested = reopened.addComment(secondMaid, post.id(), UUID.randomUUID(), "Follow-up?",
                entries.getLast().id()).orElseThrow();
        var target = reopened.automaticReplyTarget(owner, post.id(), nested.id(), maid).orElseThrow();
        assertEquals(nested, target.incoming());
        assertEquals(entries.getLast(), target.parent());
        assertEquals(post, target.post());

        reopened.setContactPrivacy(owner, friendId, new ContactPrivacy(false, true));
        assertTrue(reopened.automaticReplyTarget(owner, post.id(), nested.id(), maid).isEmpty());
        assertFalse(reopened.finishAutomaticReply(owner, post.id(), nested.id(), maid, "Revoked"));
    }

    @Test public void manualReplyRequiresSharedVisibilityAndUsesTheSameSavedReplyIdentity() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();
        SpaceSubject player = SpaceSubject.player(outsider);
        SpaceSubject maid = SpaceSubject.maid("first");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        Post post = store.publishPlayer(outsider, UUID.randomUUID(), "Someone else's post", null);
        store.addMaidComment(maid, post.id(), "Maid comment");
        var parent = store.comments(player, post.id(), 0, 10).orElseThrow().entries().getFirst();
        var incoming = store.addComment(player, post.id(), UUID.randomUUID(), "Where?", parent.id()).orElseThrow();
        assertEquals(incoming, store.automaticReplyTarget(owner, post.id(), incoming.id(), maid).orElseThrow().incoming());
        assertEquals(incoming, store.findSharedReplies(owner, maid, null, "Where?").getFirst().incoming());
        store.addComment(player, post.id(), UUID.randomUUID(), "Where?", parent.id()).orElseThrow();
        assertEquals(2, store.findSharedReplies(owner, maid, post.id(), "Where?").size());
        assertEquals(1, store.findSharedReplies(owner, maid, post.id(), incoming.id().toString()).size());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addRequestedMaidReply(owner, maid, post.id(),
                incoming.id(), "Over here", comment -> assertEquals(new ReplyTarget(incoming.id(), player), comment.replyTo())));
        assertFalse(store.finishAutomaticReply(owner, post.id(), incoming.id(), maid, "Duplicate"));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED, store.addRequestedMaidReply(owner, maid, post.id(),
                incoming.id(), "Duplicate", comment -> fail("Replay must not emit an event")));

        store.setContactPrivacy(outsider, owner, new ContactPrivacy(false, true));
        assertTrue(store.findSharedReplies(owner, maid, post.id(), "Where?").isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE, store.addRequestedMaidReply(owner, maid, post.id(),
                incoming.id(), "Revoked", comment -> fail("Revoked reply must not emit an event")));
        assertFalse(store.finishAutomaticReply(owner, UUID.randomUUID(), incoming.id(), maid, "Missing post"));
    }

    @Test public void autoCommentSkipSurvivesReplayAndDoesNotConsumeAnInvitation() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("first");
        SpaceSubject second = SpaceSubject.maid("second");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        Post post = store.publishPhonePost(owner, draft, PlayerVisibility.PUBLIC, "hello", MediaKind.IMAGE, null);
        var claim = store.claimAutomaticComment(owner, post.id(), List.of(maid, second)).orElseThrow();
        assertEquals(maid, claim.maid());
        assertFalse(store.finishAutomaticComment(owner, post.id(), claim, Optional.empty()));

        SpaceStore reopened = new SpaceStore(world, ignored -> owner);
        assertEquals(post, reopened.publishPhonePost(owner, draft, PlayerVisibility.PUBLIC, "hello", MediaKind.IMAGE, null));
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(second, maid)).isEmpty());
        assertEquals(0, reopened.detail(SpaceSubject.player(owner), post.id()).orElseThrow().commentCount());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, reopened.addMaidComment(maid, post.id(), "Invited reply"));
    }

    @Test public void autoCommentAndInvitationShareOneCommentAcrossRestarts() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("maid");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        for (boolean invitationFirst : List.of(true, false)) {
            Post post = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                    "hello", MediaKind.IMAGE, null);
            var claim = store.claimAutomaticComment(owner, post.id(), List.of(maid)).orElseThrow();
            if (invitationFirst) {
                assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addMaidComment(maid, post.id(), "Invited"));
            }
            assertEquals(!invitationFirst, store.finishAutomaticComment(owner, post.id(), claim, Optional.of("Automatic")));

            SpaceStore reopened = new SpaceStore(world, ignored -> owner);
            assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                    reopened.addMaidComment(maid, post.id(), "Duplicate"));
            assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(maid)).isEmpty());
            var comments = reopened.comments(SpaceSubject.player(owner), post.id(), 0, 10).orElseThrow().entries();
            assertEquals(1, comments.size());
            assertEquals(invitationFirst ? "Invited" : "Automatic", comments.getFirst().text());
        }
        Post alreadyInvited = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "already discussed", MediaKind.IMAGE, null);
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addMaidComment(maid, alreadyInvited.id(), "Invited"));
        assertTrue(store.claimAutomaticComment(owner, alreadyInvited.id(), List.of(maid)).isEmpty());
        assertTrue(store.claimAutomaticComment(owner, alreadyInvited.id(), List.of(SpaceSubject.maid("second"))).isEmpty());
    }

    @Test public void autoCommentRetryKeepsMaidAndRejectsOldClaimsOrChangedOwnership() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var currentOwner = new AtomicReference<>(owner);
        SpaceSubject maid = SpaceSubject.maid("first");
        SpaceSubject second = SpaceSubject.maid("second");
        SpaceStore store = new SpaceStore(world, ignored -> currentOwner.get());
        Post post = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "hello", MediaKind.IMAGE, null);
        var first = store.claimAutomaticComment(owner, post.id(), List.of(maid, second)).orElseThrow();
        assertEquals(1, first.attempt());

        SpaceStore reopened = new SpaceStore(world, ignored -> currentOwner.get());
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(second)).isEmpty());
        var retry = reopened.claimAutomaticComment(owner, post.id(), List.of(second, maid)).orElseThrow();
        assertEquals(2, retry.attempt());
        assertEquals(maid, retry.maid());
        assertFalse(reopened.finishAutomaticComment(owner, post.id(), first, Optional.of("Old result")));
        currentOwner.set(UUID.randomUUID());
        assertFalse(reopened.finishAutomaticComment(owner, post.id(), retry, Optional.of("Wrong owner")));

        currentOwner.set(owner);
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(maid, second)).isEmpty());
        assertEquals(0, reopened.detail(SpaceSubject.player(owner), post.id()).orElseThrow().commentCount());
    }

    @Test public void mediaOnlyPostsRoundTripWithPerPostAuthorizationAndIdempotentDrafts() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID author = UUID.randomUUID();
        SpaceSubject reader = SpaceSubject.player(UUID.randomUUID());
        SpaceStore store = new SpaceStore(world, ignored -> null);
        byte[] audio = wav();
        UUID draft = UUID.randomUUID();
        Post voice = store.publishPlayer(author, draft, PlayerVisibility.PUBLIC, "", MediaKind.VOICE, audio);
        Post sticker = store.publishPlayer(author, UUID.randomUUID(), PlayerVisibility.PUBLIC, "", MediaKind.STICKER, png());
        Post privateVoice = store.publishPlayer(author, UUID.randomUUID(), PlayerVisibility.PRIVATE, "", MediaKind.VOICE, audio);
        Post privateSticker = store.publishPlayer(author, UUID.randomUUID(), PlayerVisibility.PRIVATE, "", MediaKind.STICKER, png());

        SpaceStore reopened = new SpaceStore(world, ignored -> null);
        assertEquals(1_000, voice.voice().durationMillis());
        assertArrayEquals(audio, reopened.readVoice(reader, voice.id(), voice.voice().sha256()).orElseThrow());
        assertTrue(sticker.image().sticker());
        assertArrayEquals(png(), reopened.readImage(reader, sticker.id(), sticker.image().sha256()).orElseThrow());
        assertTrue(reopened.readVoice(reader, privateVoice.id(), voice.voice().sha256()).isEmpty());
        assertTrue(reopened.readImage(reader, privateSticker.id(), sticker.image().sha256()).isEmpty());
        assertTrue(reopened.readVoice(reader, sticker.id(), voice.voice().sha256()).isEmpty());
        assertTrue(reopened.readImage(reader, voice.id(), voice.voice().sha256()).isEmpty());
        assertTrue(reopened.readVoice(reader, voice.id(), "0".repeat(64)).isEmpty());
        assertEquals(voice, reopened.publishPlayer(author, draft, PlayerVisibility.PUBLIC, "", MediaKind.VOICE, audio));
        audio[audio.length - 1] ^= 1;
        assertThrows(IllegalStateException.class,
                () -> reopened.publishPlayer(author, draft, PlayerVisibility.PUBLIC, "", MediaKind.VOICE, audio));
        assertEquals(List.of(sticker, voice), posts(reopened.feed(reader, 0, 10)));
    }

    private static byte[] wav() {
        int pcm = 32_000;
        return ByteBuffer.allocate(44 + pcm).order(ByteOrder.LITTLE_ENDIAN)
                .put(new byte[]{'R', 'I', 'F', 'F'}).putInt(36 + pcm)
                .put(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(16_000).putInt(32_000)
                .putShort((short) 2).putShort((short) 16)
                .put(new byte[]{'d', 'a', 't', 'a'}).putInt(pcm).array();
    }

    @Test public void playerPostsArePerPostPrivateAndWorldScopedWithoutMaidIntegration() throws Exception {
        Path firstWorld = folder.newFolder().toPath();
        Path secondWorld = folder.newFolder().toPath();
        SpaceSubject author = SpaceSubject.player(UUID.randomUUID());
        SpaceSubject visitor = SpaceSubject.player(UUID.randomUUID());
        UUID authorId = UUID.fromString(author.id());
        SpaceStore store = new SpaceStore(firstWorld, ignored -> {
            throw new AssertionError("Player access must not resolve a maid");
        });
        UUID request = UUID.randomUUID();
        Post publicPost = store.publishPlayer(authorId, request, "public", null);
        Post privatePost = store.publishPlayer(authorId, UUID.randomUUID(), PlayerVisibility.PRIVATE, "private", png());
        Post next = store.publishPlayer(authorId, UUID.randomUUID(), "also public", null);
        assertEquals(PlayerVisibility.PUBLIC, publicPost.playerVisibility());
        assertEquals(List.of(next), posts(store.feed(visitor, 0, 1)));
        long cursor = store.feed(visitor, 0, 1).nextCursor();
        assertEquals(next.sequence(), cursor);
        assertEquals(List.of(publicPost), posts(store.feed(visitor, cursor, 1)));
        assertEquals(0, store.feed(visitor, cursor, 1).nextCursor());
        assertEquals(List.of(next, publicPost), posts(store.authorSpace(visitor, author, 0, 10)));
        assertEquals(List.of(next, privatePost, publicPost), posts(store.authorSpace(author, author, 0, 10)));
        assertHidden(store, visitor, privatePost);
        assertArrayEquals(png(), store.readImage(author, privatePost.id(), privatePost.image().sha256()).orElseThrow());

        SpaceStore isolated = new SpaceStore(secondWorld, ignored -> null);
        assertTrue(isolated.feed(author, 0, 10).entries().isEmpty());
        assertHidden(isolated, author, privatePost);
        Post isolatedPost = isolated.publishPlayer(authorId, request, "second world", null);
        assertEquals(1, isolatedPost.sequence());
        assertNotEquals(isolatedPost.id(), publicPost.id());
        assertEquals(List.of(next, privatePost, publicPost), posts(store.feed(author, 0, 10)));
        assertThrows(IllegalArgumentException.class, () -> store.feed(author, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> store.feed(author, 0, MAX_PAGE_SIZE + 1));
    }

    @Test public void maidPolicyHistoryAndDirectAccessFollowLastAuthorizedWriteAfterReopen() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(ownerId);
        SpaceSubject maid = SpaceSubject.maid(owner.id());
        SpaceSubject visitor = SpaceSubject.player(UUID.randomUUID());
        SpaceStore initial = new SpaceStore(world, id -> maid.id().equals(id) ? ownerId : null);
        assertEquals(MaidVisibility.OWNER_ONLY, initial.maidVisibility(owner, maid).orElseThrow());
        assertTrue(initial.maidVisibility(visitor, maid).isEmpty());
        UUID request = UUID.randomUUID();
        Post original = initial.publishMaid(maid, request, "original", png());
        Post playerPost = initial.publishPlayer(ownerId, request, PlayerVisibility.PRIVATE, "player", null);
        assertTrue(initial.detail(maid, playerPost.id()).isEmpty());
        assertEquals(List.of(original), posts(initial.authorSpace(owner, maid, 0, 10)));
        assertHidden(initial, visitor, original);
        assertFalse(initial.setMaidVisibility(visitor, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));

        assertTrue(initial.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        Post firstPublic = initial.publishMaid(maid, UUID.randomUUID(), "new", png());
        assertTrue(initial.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        assertHidden(initial, visitor, original);
        assertArrayEquals(png(), initial.readImage(visitor, firstPublic.id(), firstPublic.image().sha256()).orElseThrow());
        assertTrue(initial.setLiked(visitor, firstPublic.id(), true).orElseThrow().likedByViewer());
        UUID commentRequest = UUID.randomUUID();
        Comment comment = initial.addComment(visitor, firstPublic.id(), commentRequest, "public comment").orElseThrow();

        assertTrue(initial.setMaidVisibility(maid, maid, MaidVisibilityChange.OWNER_ONLY));
        assertHidden(initial, visitor, firstPublic);
        assertTrue(initial.addComment(visitor, firstPublic.id(), commentRequest, "public comment").isEmpty());
        SpaceStore reopened = new SpaceStore(world, id -> maid.id().equals(id) ? ownerId : null);
        assertEquals(MaidVisibility.OWNER_ONLY, reopened.maidVisibility(owner, maid).orElseThrow());
        assertHidden(reopened, visitor, original);
        assertHidden(reopened, visitor, firstPublic);
        assertArrayEquals(png(), reopened.readImage(owner, firstPublic.id(), firstPublic.image().sha256()).orElseThrow());
        assertEquals(comment, reopened.comments(owner, firstPublic.id(), 0, 1).orElseThrow().entries().getFirst());
        assertEquals(1, reopened.detail(maid, firstPublic.id()).orElseThrow().likeCount());

        assertTrue(reopened.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        Post newest = reopened.publishMaid(maid, UUID.randomUUID(), "after reopening", null);
        assertEquals(List.of(newest), posts(reopened.feed(visitor, 0, 10)));
        assertHidden(reopened, visitor, firstPublic);
        assertTrue(reopened.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        SpaceStore historyOpened = new SpaceStore(world, ignored -> ownerId);
        assertEquals(List.of(newest, firstPublic, original), posts(historyOpened.authorSpace(visitor, maid, 0, 10)));
        assertEquals(comment, historyOpened.addComment(visitor, firstPublic.id(), commentRequest, "public comment").orElseThrow());
    }

    @Test public void ownershipChangesRevokeOldOwnerAndUnknownOwnershipFailsClosed() throws Exception {
        UUID former = UUID.randomUUID();
        UUID current = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("stable-id");
        SpaceSubject oldOwner = SpaceSubject.player(former);
        SpaceSubject newOwner = SpaceSubject.player(current);
        UUID[] trustedOwner = {former};
        SpaceStore store = new SpaceStore(folder.getRoot().toPath(), id -> trustedOwner[0]);
        Post post = store.publishMaid(maid, UUID.randomUUID(), "owned", png());
        assertTrue(store.detail(oldOwner, post.id()).isPresent());
        trustedOwner[0] = current;
        assertFalse(store.setMaidVisibility(oldOwner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        assertHidden(store, oldOwner, post);
        assertTrue(store.detail(newOwner, post.id()).isPresent());
        trustedOwner[0] = null;
        assertHidden(store, newOwner, post);
        assertTrue(store.detail(maid, post.id()).isPresent());
        assertTrue(store.setMaidVisibility(maid, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        assertTrue(store.detail(oldOwner, post.id()).isPresent());
    }

    @Test public void retryConflictsLeavePostsAndInteractionsUnchanged() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID authorId = UUID.randomUUID();
        SpaceSubject author = SpaceSubject.player(authorId);
        SpaceSubject maid = SpaceSubject.maid(author.id());
        UUID request = UUID.randomUUID();
        SpaceStore initial = new SpaceStore(world, ignored -> null);
        Post post = initial.publishPlayer(authorId, request, "", png());
        Post other = initial.publishPlayer(authorId, UUID.randomUUID(), "another", null);
        UUID commentRequest = UUID.randomUUID();
        Comment first = initial.addComment(maid, post.id(), commentRequest, "maid comment").orElseThrow();
        Comment second = initial.addComment(author, post.id(), commentRequest, "player comment").orElseThrow();
        assertEquals(1, initial.setLiked(maid, post.id(), true).orElseThrow().likeCount());
        assertEquals(1, initial.setLiked(maid, post.id(), true).orElseThrow().likeCount());
        SpaceStore store = new SpaceStore(world, ignored -> null);
        byte[] priorMetadata = Files.readAllBytes(world.resolve("huhutalk_space/space.json"));
        assertEquals(post, store.publishPlayer(authorId, request, "", png()));
        assertThrows(IllegalStateException.class, () -> store.publishPlayer(authorId, request, "different", png()));
        assertThrows(IllegalStateException.class,
                () -> store.publishPlayer(authorId, request, PlayerVisibility.PRIVATE, "", png()));
        byte[] otherImage = png();
        otherImage[otherImage.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> store.publishPlayer(authorId, request, "", otherImage));
        assertThrows(IllegalStateException.class, () -> store.addComment(author, post.id(), request, "collision"));
        assertThrows(IllegalStateException.class, () -> store.addComment(maid, other.id(), commentRequest, first.text()));
        assertThrows(IllegalStateException.class, () -> store.addComment(maid, post.id(), commentRequest, "different"));
        assertThrows(IllegalStateException.class, () -> store.publishMaid(maid, commentRequest, "collision", null));
        assertEquals(first, store.addComment(maid, post.id(), commentRequest, first.text()).orElseThrow());
        assertEquals(second, store.addComment(author, post.id(), commentRequest, second.text()).orElseThrow());
        assertArrayEquals(priorMetadata, Files.readAllBytes(world.resolve("huhutalk_space/space.json")));
        Page<Comment> page = store.comments(author, post.id(), 0, 1).orElseThrow();
        assertEquals(List.of(first), page.entries());
        assertEquals(first.sequence(), page.nextCursor());
        assertEquals(new Page<>(List.of(second), 0), store.comments(author, post.id(), page.nextCursor(), 1).orElseThrow());
        assertTrue(store.detail(maid, post.id()).orElseThrow().likedByViewer());
        assertFalse(store.detail(author, post.id()).orElseThrow().likedByViewer());
        assertEquals(0, store.setLiked(maid, post.id(), false).orElseThrow().likeCount());
        assertEquals(0, store.setLiked(maid, post.id(), false).orElseThrow().likeCount());
        assertFalse(new SpaceStore(world, ignored -> null).detail(maid, post.id()).orElseThrow().likedByViewer());
    }

    @Test public void maidCommentRetryKeepsFirstTextAndIdentityAcrossReopen() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        SpaceSubject player = SpaceSubject.player(owner);
        SpaceSubject maid = SpaceSubject.maid("reader-maid");
        SpaceSubject otherMaid = SpaceSubject.maid("another-reader-maid");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        Post post = store.publishPlayer(owner, UUID.randomUUID(), "Our village has a new bridge.", null);
        var target = store.maidCommentTarget(maid, post.id()).orElseThrow();
        assertEquals(post.text(), target.text());
        assertFalse(target.alreadyCommented());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, store.addMaidComment(maid, post.id(), "Nice bridge!"));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                store.addMaidComment(maid, post.id(), "A different generated reply."));
        Comment first = store.comments(player, post.id(), 0, 10).orElseThrow().entries().getFirst();
        assertEquals(maid, first.author());
        assertEquals("Nice bridge!", first.text());

        SpaceStore reopened = new SpaceStore(world, ignored -> owner);
        assertTrue(reopened.maidCommentTarget(maid, post.id()).orElseThrow().alreadyCommented());
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                reopened.addMaidComment(maid, post.id(), "Another retry."));
        assertEquals(List.of(first), reopened.comments(player, post.id(), 0, 10).orElseThrow().entries());

        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED,
                reopened.addMaidComment(otherMaid, post.id(), "Looking forward to crossing it."));
        var playerComment = reopened.addComment(player, post.id(), UUID.randomUUID(), "Thank you!").orElseThrow();
        assertEquals(player, playerComment.author());
        assertEquals(3, reopened.setLiked(player, post.id(), true).orElseThrow().commentCount());
    }

    @Test public void maidCommentUsesMaidVisibilityAndRechecksAfterPolicyChanges() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        SpaceSubject player = SpaceSubject.player(owner);
        SpaceSubject writer = SpaceSubject.maid("writer-maid");
        SpaceSubject reader = SpaceSubject.maid("reader-maid");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        Post playerPrivate = store.publishPlayer(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE, "private", null);
        Post mediaOnly = store.publishPlayer(owner, UUID.randomUUID(), "", png());
        Post maidPost = store.publishMaid(writer, UUID.randomUUID(), "word from a maid", null);
        assertTrue(store.detail(player, maidPost.id()).isPresent());
        UUID missing = UUID.randomUUID();
        for (UUID id : List.of(playerPrivate.id(), maidPost.id(), mediaOnly.id(), missing)) {
            assertTrue(store.maidCommentTarget(reader, id).isEmpty());
            assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE, store.addMaidComment(reader, id, "no write"));
        }

        assertTrue(store.setMaidVisibility(writer, writer, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        Post publicMaidPost = store.publishMaid(writer, UUID.randomUUID(), "public news", null);
        assertEquals(maidPost.text(), store.maidCommentTarget(reader, maidPost.id()).orElseThrow().text());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED,
                store.addMaidComment(reader, publicMaidPost.id(), "A public reply."));
        assertTrue(store.setMaidVisibility(writer, writer, MaidVisibilityChange.OWNER_ONLY));
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE,
                store.addMaidComment(reader, maidPost.id(), "a reply generated before the change"));
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE,
                store.addMaidComment(reader, publicMaidPost.id(), "retry after visibility changed"));
        assertTrue(store.maidCommentTarget(reader, publicMaidPost.id()).isEmpty());
        assertEquals(0, store.detail(player, maidPost.id()).orElseThrow().commentCount());
        assertEquals(1, store.detail(player, publicMaidPost.id()).orElseThrow().commentCount());
        assertEquals(0, store.detail(player, playerPrivate.id()).orElseThrow().commentCount());
    }

    @Test public void galleryRetainsOrderAndAuthorizesEachAttachmentAgainstItsPost() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID author = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(author);
        SpaceSubject visitor = SpaceSubject.player(UUID.randomUUID());
        SpaceStore store = new SpaceStore(world, ignored -> null);
        var photos = new ArrayList<byte[]>();
        for (int i = 0; i < MAX_POST_IMAGES; i++) {
            var image = new BufferedImage(8 + i, 6, BufferedImage.TYPE_INT_RGB);
            var encoded = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(image, "png", encoded));
            photos.add(encoded.toByteArray());
        }

        assertThrows(IllegalArgumentException.class, () -> store.publishPlayerGallery(author, UUID.randomUUID(),
                PlayerVisibility.PUBLIC, "Too many", Collections.nCopies(MAX_POST_IMAGES + 1, png()), false));
        assertThrows(RuntimeException.class, () -> store.publishPlayerGallery(author, UUID.randomUUID(),
                PlayerVisibility.PUBLIC, "Invalid second", List.of(photos.getFirst(), new byte[4]), false));
        assertTrue(store.feed(owner, 0, 10).entries().isEmpty());

        UUID draft = UUID.randomUUID();
        Post gallery = store.publishPlayerGallery(author, draft, PlayerVisibility.PUBLIC, "", photos, false);
        var last = gallery.images().getLast();
        Post privateGallery = store.publishPlayerGallery(author, UUID.randomUUID(), PlayerVisibility.PRIVATE,
                "Private", photos.subList(7, 9), false);
        Post unrelated = store.publishPlayer(author, UUID.randomUUID(), "No images", null);
        SpaceStore reopened = new SpaceStore(world, ignored -> null);
        assertEquals(gallery, reopened.publishPlayerGallery(author, draft, PlayerVisibility.PUBLIC, "", photos, false));
        assertThrows(RuntimeException.class, () -> reopened.publishPlayerGallery(author, draft,
                PlayerVisibility.PUBLIC, "", photos.reversed(), false));
        var feed = reopened.feed(visitor, 0, 1);
        assertEquals(List.of(unrelated), posts(feed));
        assertEquals(List.of(gallery), posts(reopened.feed(visitor, feed.nextCursor(), 1)));
        assertEquals(List.of(unrelated, gallery), posts(reopened.authorSpace(visitor, owner, 0, 10)));

        assertEquals(MAX_POST_IMAGES, gallery.images().size());
        for (int i = 0; i < photos.size(); i++) {
            var photo = gallery.images().get(i);
            assertEquals(ArchiveAssetStore.sha256Hex(photos.get(i)), photo.sha256());
            assertArrayEquals(photos.get(i), reopened.readImage(visitor, gallery.id(), photo.sha256()).orElseThrow());
        }
        assertArrayEquals(photos.getLast(), reopened.readImage(owner, privateGallery.id(), last.sha256()).orElseThrow());
        assertTrue(reopened.readImage(visitor, privateGallery.id(), last.sha256()).isEmpty());
        assertTrue(reopened.readImage(visitor, unrelated.id(), last.sha256()).isEmpty());
    }

    @Test public void assetsRequireMatchingPostAndExistingImageValidation() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID player = UUID.randomUUID();
        SpaceSubject actor = SpaceSubject.player(player);
        SpaceStore store = new SpaceStore(world, ignored -> null);
        assertThrows(RuntimeException.class, () -> store.publishPlayer(player, UUID.randomUUID(), "", new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> store.publishPlayer(player, UUID.randomUUID(), "",
                new byte[ArchiveAssetStore.MAX_ASSET_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> store.publishPlayer(player, UUID.randomUUID(), " ", null));
        assertTrue(store.feed(actor, 0, 10).entries().isEmpty());
        Post image = store.publishPlayer(player, UUID.randomUUID(), "", png());
        Post sameImage = store.publishPlayer(player, UUID.randomUUID(), PlayerVisibility.PRIVATE, "caption", png());
        Post text = store.publishPlayer(player, UUID.randomUUID(), "another", null);
        assertEquals(image.image(), sameImage.image());
        try (var files = Files.list(world.resolve("huhutalk_space/assets"))) {
            assertEquals(1, files.count());
        }
        SpaceSubject visitor = SpaceSubject.player(UUID.randomUUID());
        assertHidden(store, visitor, sameImage);
        assertTrue(store.readImage(actor, text.id(), image.image().sha256()).isEmpty());
        assertTrue(store.readImage(actor, UUID.randomUUID(), image.image().sha256()).isEmpty());
        assertTrue(store.readImage(actor, image.id(), "0".repeat(64)).isEmpty());
        assertArrayEquals(png(), store.readImage(actor, image.id(), image.image().sha256()).orElseThrow());
        Path metadata = world.resolve("huhutalk_space/space.json");
        Files.writeString(metadata, "{\"schema\":2}");
        assertThrows(IOException.class, () -> store.publishPlayer(player, UUID.randomUUID(), "overwrite", null));
        assertEquals("{\"schema\":2}", Files.readString(metadata));
    }

    @Test public void freshJvmReadsCommittedOrderPolicyAndInteractions() throws Exception {
        Path world = folder.newFolder().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID visitorId = UUID.randomUUID();
        SpaceSubject owner = SpaceSubject.player(ownerId);
        SpaceSubject visitor = SpaceSubject.player(visitorId);
        SpaceSubject maid = SpaceSubject.maid("restart-maid");
        SpaceStore store = new SpaceStore(world, ignored -> ownerId);
        Post old = store.publishMaid(maid, UUID.randomUUID(), "old", png());
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        store.setLiked(visitor, old.id(), true);
        UUID commentRequest = UUID.randomUUID();
        Comment comment = store.addComment(visitor, old.id(), commentRequest, "saved comment").orElseThrow();
        store.setMaidVisibility(maid, maid, MaidVisibilityChange.OWNER_ONLY);
        store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS);
        Post newer = store.publishMaid(maid, UUID.randomUUID(), "newer", null);

        String classpath = String.join(File.pathSeparator, classPathOf(RestartProbe.class),
                classPathOf(SpaceStore.class), classPathOf(Gson.class));
        Path log = folder.newFile().toPath();
        Path executable = Path.of(System.getProperty("java.home"), "bin",
                File.separatorChar == '\\' ? "java.exe" : "java");
        Process reader = new ProcessBuilder(executable.toString(), "-cp", classpath, RestartProbe.class.getName(),
                world.toString(), ownerId.toString(), visitorId.toString(), old.id().toString(), newer.id().toString(),
                comment.id().toString(), old.image().sha256()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue("Fresh JVM did not exit", reader.waitFor(30, TimeUnit.SECONDS));
            assertEquals(Files.readString(log), 0, reader.exitValue());
        } finally {
            if (reader.isAlive()) reader.destroyForcibly();
        }
    }

    public static final class RestartProbe {
        public static void main(String[] args) throws IOException {
            UUID ownerId = UUID.fromString(args[1]);
            SpaceSubject owner = SpaceSubject.player(ownerId);
            SpaceSubject visitor = SpaceSubject.player(UUID.fromString(args[2]));
            UUID oldPost = UUID.fromString(args[3]);
            UUID newPost = UUID.fromString(args[4]);
            UUID comment = UUID.fromString(args[5]);
            SpaceStore store = new SpaceStore(Path.of(args[0]), ignored -> ownerId);
            require(store.feed(owner, 0, 10).entries().stream().map(view -> view.post().id()).toList()
                    .equals(List.of(newPost, oldPost)));
            require(store.feed(visitor, 0, 10).entries().stream().map(view -> view.post().id()).toList()
                    .equals(List.of(newPost)));
            require(store.detail(visitor, oldPost).isEmpty());
            require(store.readImage(visitor, oldPost, args[6]).isEmpty());
            require(store.readImage(owner, oldPost, args[6]).isPresent());
            require(store.comments(visitor, oldPost, 0, 10).isEmpty());
            require(store.comments(owner, oldPost, 0, 10).orElseThrow().entries().getFirst().id().equals(comment));
            require(store.detail(owner, oldPost).orElseThrow().likeCount() == 1);
        }

        private static void require(boolean condition) {
            if (!condition) throw new AssertionError("Stored order, permissions, asset or interaction mismatch");
        }
    }

    private static String classPathOf(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    private static List<Post> posts(Page<PostView> page) {
        return page.entries().stream().map(PostView::post).toList();
    }

    private static void assertHidden(SpaceStore store, SpaceSubject viewer, Post post) throws IOException {
        assertFalse(posts(store.feed(viewer, 0, 100)).contains(post));
        assertFalse(posts(store.authorSpace(viewer, post.author(), 0, 100)).contains(post));
        assertTrue(store.detail(viewer, post.id()).isEmpty());
        for (var image : post.images()) {
            assertTrue(store.readImage(viewer, post.id(), image.sha256()).isEmpty());
        }
        assertTrue(store.comments(viewer, post.id(), 0, 10).isEmpty());
        assertTrue(store.setLiked(viewer, post.id(), false).isEmpty());
        assertTrue(store.addComment(viewer, post.id(), UUID.randomUUID(), "denied").isEmpty());
    }

    private static byte[] png() {
        return Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aQAAAABJRU5ErkJggg==");
    }
}
