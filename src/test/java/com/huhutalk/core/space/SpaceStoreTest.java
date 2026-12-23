package com.huhutalk.core.space;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.core.archive.ArchiveAssetStore;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.S2CSpacePacket.ReminderOutcome;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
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
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.huhutalk.common.space.SpaceModels.*;
import static org.junit.Assert.*;

public class SpaceStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void batchSnapshotsMatchSingleReadsAndRejectRevokedOwnership() throws Exception {
        UUID owner = UUID.randomUUID();
        var owners = new java.util.HashMap<String, UUID>();
        var first = SpaceSubject.maid("first");
        var second = SpaceSubject.maid("second");
        owners.put(first.id(), owner);
        owners.put(second.id(), owner);
        var player = SpaceSubject.player(owner);
        var store = new SpaceStore(folder.getRoot().toPath(), owners::get);
        store.setMaidVisibility(player, first, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
        var post = store.publishPlayer(owner, UUID.randomUUID(), "public", null);
        var maids = List.of(first, second);
        var visibility = store.explicitMaidVisibilities(player, maids);
        var threads = store.smartThreads(owner, maids, post.id(), null, true);
        for (var maid : maids) {
            assertEquals(store.explicitMaidVisibility(player, maid), visibility.get(maid));
            assertEquals(store.smartThread(owner, maid, post.id(), null, true), Optional.ofNullable(threads.get(maid)));
        }
        owners.put(second.id(), UUID.randomUUID());
        assertFalse(store.explicitMaidVisibilities(player, maids).containsKey(second));
        assertFalse(store.smartThreads(owner, maids, post.id(), null, true).containsKey(second));
        store.setMaidVisibility(player, first, MaidVisibilityChange.OWNER_ONLY);
        assertNotEquals(visibility.get(first), store.explicitMaidVisibilities(player, maids).get(first));
    }

    @Test public void likerPagesFollowPreviewOrderAndRecheckVisibility() throws Exception {
        var owner = UUID.randomUUID();
        var reader = SpaceSubject.player(UUID.randomUUID());
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        var post = store.publishPlayer(owner, UUID.randomUUID(), "public", null);
        int pageSize = SpaceModels.LIKER_PAGE_SIZE;
        var empty = store.likers(reader, post.id(), 0).orElseThrow();
        assertTrue(empty.entries().isEmpty());
        assertEquals(0L, empty.nextCursor());
        for (int i = pageSize; i >= 0; i--) {
            store.setLiked(SpaceSubject.player(new UUID(0, i)), post.id(), true).orElseThrow();
        }
        var first = store.likers(reader, post.id(), 0).orElseThrow();
        assertEquals(pageSize, first.entries().size());
        assertEquals((long) pageSize, first.nextCursor());
        assertEquals(store.detail(reader, post.id()).orElseThrow().likers(),
                first.entries().subList(0, SpaceModels.MAX_LIKER_PREVIEW));
        var second = store.likers(reader, post.id(), pageSize).orElseThrow();
        assertEquals(1, second.entries().size());
        assertEquals(SpaceSubject.player(new UUID(0, pageSize)), second.entries().getFirst().subject());
        assertEquals(0L, second.nextCursor());
        assertTrue(store.likers(reader, post.id(), pageSize * 2).isEmpty());
        assertTrue(store.likers(reader, post.id(), 1).isEmpty());
        assertTrue(store.likers(reader, post.id(), -1).isEmpty());

        store.setContactPrivacy(owner, UUID.fromString(reader.id()), new ContactPrivacy(true, true));
        assertEquals(store.likers(reader, UUID.randomUUID(), pageSize), store.likers(reader, post.id(), pageSize));
        assertTrue(store.likers(reader, post.id(), 0).isEmpty());
        var privatePost = store.publishPlayer(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE, "private", null);
        assertTrue(store.likers(reader, privatePost.id(), 0).isEmpty());
    }

    @Test public void randomLikePlanSurvivesReopenAndReplaysWithoutAddingAnotherLike() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        var maid = SpaceSubject.maid("reader");
        var player = SpaceSubject.player(owner);
        var store = new SpaceStore(world, id -> owner);
        var config = new SpaceParticipationSettings.RandomLike(true, 100, 2);
        var media = List.of(png());
        var post = store.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "", MediaKind.IMAGE,
                media, List.of(), () -> 100L, List::of, SpaceParticipationSettings.DEFAULT_TIMING,
                () -> List.of(maid.id(), maid.id()), config);
        assertTrue(store.dueRandomLikes(2099).isEmpty());

        var reopened = new SpaceStore(world, id -> owner);
        var due = reopened.dueRandomLikes(2100);
        assertEquals(1, due.size());
        assertFalse(reopened.completeRandomLike(due.getFirst(), 2099, true));
        reopened.addComment(maid, post.id(), UUID.randomUUID(), "Nice photo").orElseThrow();
        assertFalse(reopened.completeRandomLike(due.getFirst(), 2100, true));
        assertEquals(1, reopened.detail(player, post.id()).orElseThrow().likeCount());
        assertEquals(post, reopened.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "",
                MediaKind.IMAGE, media, List.of(), () -> 9000L, List::of, SpaceParticipationSettings.DEFAULT_TIMING,
                () -> { throw new AssertionError("Replay selected candidates"); }, config));
        assertTrue(new SpaceStore(world, id -> owner).dueRandomLikes(Long.MAX_VALUE).isEmpty());
    }

    @Test public void smartCommentAndRandomPlansCoexistAndSettleInOneBatch() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var maid = SpaceSubject.maid("reader");
        var store = new SpaceStore(world, id -> owner);
        var config = new SpaceParticipationSettings.RandomLike(true, 100, 3);
        var post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "New post", MediaKind.IMAGE, List.of(), List.of(), () -> 100L, List::of,
                SpaceParticipationSettings.DEFAULT_TIMING, () -> List.of(maid.id(), "other"), config, true, () -> {});
        assertTrue(store.claimAutomaticComment(owner, post.id(), List.of(maid)).isPresent());

        var reopened = new SpaceStore(world, id -> owner);
        var plans = reopened.dueRandomLikes(Long.MAX_VALUE);
        assertEquals(2, plans.size());
        assertTrue(plans.stream().allMatch(plan -> plan.dueAtMillis() == 3100L));
        var settlements = plans.stream().map(plan -> new SpaceStore.LikeSettlement(plan, plan.maidId().equals(maid.id())))
                .toList();
        assertFalse(reopened.completeRandomLikes(settlements, 3099L));
        assertTrue(reopened.completeRandomLikes(settlements, 3100L));
        assertFalse(reopened.completeRandomLikes(settlements, 3100L));
        assertTrue(reopened.dueRandomLikes(Long.MAX_VALUE).isEmpty());
        assertEquals(1, reopened.detail(SpaceSubject.player(owner), post.id()).orElseThrow().likeCount());
    }

    @Test public void smartOpportunityPersistsAndOnlyCurrentOwnerCanCommitAReply() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var currentOwner = new AtomicReference<>(owner);
        var first = SpaceSubject.maid("first");
        var second = SpaceSubject.maid("second");
        var store = new SpaceStore(world, id -> currentOwner.get());
        var post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                "Picnic at the farm", MediaKind.IMAGE, List.of(), List.of(), () -> 100L, List::of,
                SpaceParticipationSettings.DEFAULT_TIMING, List::of, SpaceParticipationSettings.DEFAULT_RANDOM_LIKE);
        assertTrue(store.claimSmartOpportunity(owner, first, post.id(), null));
        var comment = store.writeSmartComment(owner, first, post.id(), null,
                new SpaceInteractionDecision("I can bring lunch", null, second.id())).orElseThrow();

        var reopened = new SpaceStore(world, id -> currentOwner.get());
        assertFalse(reopened.claimSmartOpportunity(owner, second, post.id(), null));
        assertTrue(reopened.claimSmartOpportunity(owner, second, post.id(), comment.id()));
        assertFalse(reopened.claimSmartOpportunity(owner, first, post.id(), comment.id()));
        var decision = new SpaceInteractionDecision("I'll bring tea", comment.id(), null);
        currentOwner.set(UUID.randomUUID());
        assertTrue(reopened.writeSmartComment(owner, second, post.id(), comment.id(), decision).isEmpty());
        currentOwner.set(owner);
        var reply = reopened.writeSmartComment(owner, second, post.id(), comment.id(), decision).orElseThrow();
        assertEquals(second, reply.author());
        assertEquals(new ReplyTarget(comment.id(), first), reply.replyTo());
        assertTrue(reopened.writeSmartComment(owner, second, post.id(), comment.id(), decision).isEmpty());
    }

    @Test public void randomLikeChecksCurrentOwnershipReadAccessAndAuthorization() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID newOwner = UUID.randomUUID();
        var currentOwner = new AtomicReference<>(owner);
        var store = new SpaceStore(world, id -> currentOwner.get());
        var player = SpaceSubject.player(owner);
        var config = new SpaceParticipationSettings.RandomLike(true, 100, 0);
        for (int scenario = 0; scenario < 4; scenario++) {
            var post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC,
                    "post", MediaKind.IMAGE, List.of(), List.of(), () -> 100L, List::of,
                    SpaceParticipationSettings.DEFAULT_TIMING, () -> List.of("reader"), config);
            var plan = store.dueRandomLikes(100).getFirst();
            if (scenario == 0) currentOwner.set(newOwner);
            Path metadata = world.resolve("huhutalk_space/space.json");
            if (scenario == 1) {
                var json = JsonParser.parseString(Files.readString(metadata)).getAsJsonObject();
                var rules = new com.google.gson.JsonObject();
                rules.add(owner.toString(), new Gson().toJsonTree(new ContactPrivacy(false, true)));
                json.getAsJsonObject("contactRules").add(owner.toString(), rules);
                Files.writeString(metadata, json.toString());
            }
            assertEquals(scenario == 3, store.completeRandomLike(plan, 100, scenario != 2));
            assertEquals(scenario == 3 ? 1 : 0, store.detail(player, post.id()).orElseThrow().likeCount());
            assertFalse(store.completeRandomLike(plan, 100, true));
            assertTrue(store.dueRandomLikes(100).isEmpty());
            assertFalse(store.completeRandomLike(new SpaceStore.ScheduledLike(owner, UUID.randomUUID(),
                    plan.maidId(), plan.dueAtMillis()), 100, true));
            currentOwner.set(owner);
            if (scenario == 1) {
                var json = JsonParser.parseString(Files.readString(metadata)).getAsJsonObject();
                json.getAsJsonObject("contactRules").remove(owner.toString());
                Files.writeString(metadata, json.toString());
            }
        }
    }

    @Test public void randomLikeDoesNotSelectCandidatesForZeroOrLegacyReplay() throws Exception {
        UUID owner = UUID.randomUUID();
        var store = new SpaceStore(folder.getRoot().toPath(), id -> owner);
        UUID draft = UUID.randomUUID();
        var legacy = store.publishPlayer(owner, draft, "legacy", null);
        SpaceStore.AutomaticTargets unexpected = () -> { throw new AssertionError("Selected candidates"); };
        assertEquals(legacy, store.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "legacy",
                MediaKind.IMAGE, List.of(), List.of(), () -> 0L, List::of, SpaceParticipationSettings.DEFAULT_TIMING,
                unexpected, new SpaceParticipationSettings.RandomLike(true, 100, 0)));
        store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "zero",
                MediaKind.IMAGE, List.of(), List.of(), () -> 0L, List::of, SpaceParticipationSettings.DEFAULT_TIMING,
                unexpected, new SpaceParticipationSettings.RandomLike(true, 0, 0));
        UUID failedDraft = UUID.randomUUID();
        var enabled = new SpaceParticipationSettings.RandomLike(true, 100, 0);
        assertThrows(IOException.class, () -> store.publishParticipatingPost(owner, failedDraft,
                PlayerVisibility.PUBLIC, "failed", MediaKind.IMAGE, List.of(), List.of(), () -> 0L, List::of,
                SpaceParticipationSettings.DEFAULT_TIMING, () -> { throw new IOException("Eligibility unavailable"); },
                enabled));
        assertTrue(store.dueRandomLikes(Long.MAX_VALUE).isEmpty());
    }

    @Test public void sharedSpaceLookupKeepsRealOrderAndWritesOnlyTheSelectedVisiblePost() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("reader");
        SpaceStore store = new SpaceStore(folder.getRoot().toPath(), id -> "reader".equals(id) ? owner : other);
        var previous = store.publishPlayer(owner, UUID.randomUUID(), "上次邀请去村庄", null);
        var hidden = store.publishPlayer(other, UUID.randomUUID(), PlayerVisibility.PRIVATE, "邀请", null);
        var invitation = store.publishPlayer(owner, UUID.randomUUID(), "去末地打龙、有谁要来", null);
        var rows = store.sharedMaidPosts(owner, maid, "", false, 2);
        assertEquals(List.of(invitation, previous), rows);
        assertTrue(invitation.sequence() > hidden.sequence());
        assertTrue(hidden.sequence() > previous.sequence());
        assertEquals(List.of(invitation), store.sharedMaidPosts(owner, maid, "末地打龙", true, 2));
        assertEquals(List.of(previous), store.sharedMaidPosts(owner, maid, "邀请", false, 2));
        assertTrue(store.sharedMaidPosts(other, maid, "", false, 2).isEmpty());
        assertTrue(store.sharedMaidPosts(owner, SpaceSubject.maid("other"), "", false, 2).isEmpty());
        assertTrue(store.requestedMaidCommentTarget(owner, maid, hidden.id()).isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE,
                store.addRequestedMaidComment(other, maid, invitation.id(), "我也来", ignored -> {}));
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED,
                store.addRequestedMaidComment(owner, maid, invitation.id(), "我也来", ignored -> {}));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                store.addRequestedMaidComment(owner, maid, invitation.id(), "再试一次", ignored -> {}));
        assertEquals("我也来", store.comments(SpaceSubject.player(owner), invitation.id(), 0, 2)
                .orElseThrow().entries().getFirst().text());
        assertTrue(store.comments(SpaceSubject.player(owner), previous.id(), 0, 2).orElseThrow().entries().isEmpty());
        var secondMatch = store.publishPlayer(owner, UUID.randomUUID(), "又要去末地打龙", null);
        assertEquals(List.of(secondMatch, invitation), store.sharedMaidPosts(owner, maid, "末地打龙", true, 2));
    }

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

    @Test public void publicGroupForwardUsesEachMembersSpacePrincipal() throws Exception {
        UUID author = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        var hostSubject = SpaceSubject.player(host);
        var authorSubject = SpaceSubject.player(author);
        var maidSubject = SpaceSubject.maid(UUID.randomUUID().toString());
        var store = new SpaceStore(folder.getRoot().toPath(), id -> host);
        var post = store.publishPlayer(author, UUID.randomUUID(), "Public group reference", null);

        assertEquals(Optional.of(post), store.forwardablePost(hostSubject, hostSubject, post.id()));
        assertEquals(Optional.of(post), store.forwardablePost(hostSubject, authorSubject, post.id()));
        assertEquals(Optional.of(post), store.forwardablePost(hostSubject, maidSubject, post.id()));

        store.setContactPrivacy(author, host, new ContactPrivacy(false, true));
        assertTrue(store.forwardablePost(authorSubject, maidSubject, post.id()).isEmpty());
        assertTrue(store.forwardablePost(hostSubject, authorSubject, post.id()).isEmpty());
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

    @Test public void groupTextPersistsOnceWithOwnerBoundSource() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        var currentOwner = new java.util.concurrent.atomic.AtomicReference<>(ownerId);
        var owner = SpaceSubject.player(ownerId);
        var stranger = SpaceSubject.player(strangerId);
        var maid = SpaceSubject.maid("group-maid");
        UUID request = UUID.randomUUID();
        var store = new SpaceStore(world, id -> currentOwner.get());
        Post post = store.publishGroupText(maid, ownerId, request, "收成不错");
        var reopened = new SpaceStore(world, id -> currentOwner.get());
        assertEquals(post, reopened.publishGroupText(maid, ownerId, request, "收成不错"));
        assertTrue(post.images().isEmpty());
        assertEquals(List.of(post), posts(reopened.authorSpace(owner, maid, 0, 10)));
        var json = JsonParser.parseString(Files.readString(world.resolve("huhutalk_space/space.json"))).getAsJsonObject();
        assertEquals("GROUP_CHAT", json.getAsJsonArray("posts").get(0).getAsJsonObject().get("maidSourceId").getAsString());
        assertHidden(reopened, stranger, post);
        currentOwner.set(strangerId);
        assertHidden(reopened, stranger, post);
        assertHidden(reopened, owner, post);
    }

    @Test public void autonomousGroupNoteStaysWithOriginalCurrentOwner() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID ownerId = UUID.randomUUID();
        UUID friendId = UUID.randomUUID();
        UUID newOwnerId = UUID.randomUUID();
        var currentOwner = new java.util.concurrent.atomic.AtomicReference<>(ownerId);
        var owner = SpaceSubject.player(ownerId);
        var friend = SpaceSubject.player(friendId);
        var newOwner = SpaceSubject.player(newOwnerId);
        var maid = SpaceSubject.maid("autonomous-maid");
        var otherMaid = SpaceSubject.maid("other-maid");
        new PlayerTextMessageStore(world).recordConnectedCall(ownerId, friendId);
        var store = new SpaceStore(world, id -> currentOwner.get());
        var template = SpaceService.AutonomousGroupNote.GROUP_ACTIVITY_UPDATE;
        UUID event = UUID.randomUUID();
        var creations = new java.util.ArrayList<Post>();
        assertThrows(IllegalArgumentException.class, () -> store.publishMaid(maid, event,
                MaidSource.AUTONOMOUS_GROUP_NOTE, "arbitrary content", null));

        var legacy = store.publishGroupText(maid, ownerId, UUID.randomUUID(), "Existing group note");
        assertTrue(store.detail(friend, legacy.id()).isPresent());
        assertTrue(store.forwardablePost(owner, friend, legacy.id()).isPresent());
        assertTrue(store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_NEW_POSTS));
        var post = store.publishAutonomousGroupNote(maid, ownerId, event, template, creations::add).orElseThrow();
        assertEquals(template.body(), post.text());
        assertTrue(post.images().isEmpty());
        assertNull(post.voice());
        assertTrue(store.detail(owner, post.id()).isPresent());
        assertTrue(store.forwardablePost(owner, owner, post.id()).isPresent());

        for (var viewer : List.of(friend, maid, otherMaid, newOwner)) {
            assertHidden(store, viewer, post);
            assertTrue(store.forwardablePost(owner, viewer, post.id()).isEmpty());
            assertTrue(store.forwardablePost(viewer, owner, post.id()).isEmpty());
        }
        assertTrue(store.setMaidVisibility(owner, maid, MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY));
        var reopened = new SpaceStore(world, id -> currentOwner.get());
        assertEquals(post, reopened.publishAutonomousGroupNote(maid, ownerId, event, template,
                creations::add).orElseThrow());
        assertEquals(List.of(post), creations);
        assertEquals(2, posts(reopened.authorSpace(owner, maid, 0, 10)).size());
        assertHidden(reopened, friend, post);
        assertHidden(reopened, maid, post);

        currentOwner.set(newOwnerId);
        assertHidden(reopened, owner, post);
        assertHidden(reopened, newOwner, post);
        assertTrue(reopened.publishAutonomousGroupNote(maid, ownerId, event, template, creations::add).isEmpty());
        assertTrue(reopened.publishAutonomousGroupNote(maid, newOwnerId, event, template, creations::add).isEmpty());
        assertEquals(List.of(post), creations);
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

    @Test public void reminderScheduleSurvivesReplayAndReopenAtOriginalDueTimes() throws Exception {
        var world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        var store = new SpaceStore(world, ignored -> owner);
        var maids = List.of("first", "second");
        assertTrue(store.scheduledReminders().isEmpty());

        var post = store.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), maids, () -> 10_000L);
        var reopened = new SpaceStore(world, ignored -> owner);
        assertEquals(post.id(), reopened.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC,
                "caption", MediaKind.IMAGE, List.of(), maids, () -> 30_000L).id());

        var scheduled = reopened.scheduledReminders();
        var first = new SpaceStore.ScheduledReminder(owner, post.id(), "first", 14_000L);
        var second = new SpaceStore.ScheduledReminder(owner, post.id(), "second", 16_000L);
        assertEquals(java.util.Set.of(first, second), java.util.Set.copyOf(scheduled));
        assertFalse(first.isDue(13_999L));
        assertTrue(first.isDue(14_000L));
        assertFalse(second.isDue(15_999L));
        assertTrue(second.isDue(16_000L));
        assertEquals(ReminderOutcome.PENDING, reopened.reminderOutcomes(owner, post.id()).get("first"));

        reopened.recordReminderOutcome(owner, post.id(), "first", ReminderOutcome.BUDGET);
        assertEquals(List.of(second), new SpaceStore(world, ignored -> owner).scheduledReminders());

        var metadata = world.resolve("huhutalk_space/space.json");
        var legacy = JsonParser.parseString(Files.readString(metadata)).getAsJsonObject();
        legacy.getAsJsonArray("posts").get(0).getAsJsonObject().remove("reminderDueTimes");
        Files.writeString(metadata, legacy.toString());
        var legacyStore = new SpaceStore(world, ignored -> owner);
        assertTrue(legacyStore.scheduledReminders().isEmpty());
        assertEquals(ReminderOutcome.BUDGET, legacyStore.reminderOutcomes(owner, post.id()).get("first"));
        assertEquals(ReminderOutcome.FAILED, legacyStore.reminderOutcomes(owner, post.id()).get("second"));
        assertEquals(legacyStore.reminderOutcomes(owner, post.id()),
                legacyStore.participationOutcomes(owner, post.id(), 0, 128).orElseThrow().outcomes());
    }

    @Test public void customTimingIsPersistedAndReplayDoesNotReschedule() throws Exception {
        var world = folder.getRoot().toPath();
        var owner = UUID.randomUUID();
        var draft = UUID.randomUUID();
        var store = new SpaceStore(world, ignored -> owner);
        var timing = new SpaceParticipationSettings.Timing(0, 3);
        var post = store.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of("first"), () -> 10_000L,
                () -> List.of("second"), timing);
        var reopened = new SpaceStore(world, ignored -> owner);
        reopened.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of("first"), () -> 90_000L,
                List::of, new SpaceParticipationSettings.Timing(8, 9));
        assertEquals(Set.of(new SpaceStore.ScheduledReminder(owner, post.id(), "first", 10_000L),
                new SpaceStore.ScheduledReminder(owner, post.id(), "second", 13_000L)),
                Set.copyOf(reopened.scheduledReminders()));
        var explicit = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "explicit",
                MediaKind.IMAGE, List.of(), List.of("first"), () -> 20_000L,
                new SpaceParticipationSettings.Timing(7, 0));
        assertTrue(new SpaceStore(world, ignored -> owner).scheduledReminders().contains(
                new SpaceStore.ScheduledReminder(owner, explicit.id(), "first", 27_000L)));
    }

    @Test public void participationSurvivesReplayAndContinuesAfterSuccessAndIneligibility() throws Exception {
        var world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        var owners = new java.util.HashMap<String, UUID>();
        for (String maid : List.of("first", "second", "third", "fourth")) owners.put(maid, owner);
        var store = new SpaceStore(world, owners::get);
        var post = store.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of("first"), () -> 10_000L,
                () -> List.of("first", "second", "third", "fourth", "stranger"));
        var reopened = new SpaceStore(world, owners::get);
        assertEquals(post.id(), reopened.publishParticipatingPost(owner, draft, PlayerVisibility.PUBLIC,
                "caption", MediaKind.IMAGE, List.of(), List.of("first"), () -> 30_000L,
                () -> { throw new AssertionError("Replayed draft selected targets again"); }).id());
        assertEquals(4, reopened.scheduledReminders().size());
        assertEquals(Map.of("first", ReminderOutcome.PENDING, "second", ReminderOutcome.PENDING,
                        "third", ReminderOutcome.PENDING, "fourth", ReminderOutcome.PENDING),
                reopened.participationOutcomes(owner, post.id(), 0, 128).orElseThrow().outcomes());
        assertEquals(java.util.Set.of("first"), reopened.reminderOutcomes(owner, post.id()).keySet());
        assertFalse(reopened.isAutomaticReminder(owner, post.id(), "first"));
        assertTrue(reopened.isAutomaticReminder(owner, post.id(), "second"));
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(SpaceSubject.maid("second"))).isEmpty());

        var first = SpaceSubject.maid("first");
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, reopened.addRequestedMaidComment(owner, first, post.id(), "manual", ignored -> {}));
        assertTrue(reopened.reminderTarget(owner, post.id(), first).orElseThrow().alreadyCommented());
        owners.remove("second");
        assertTrue(reopened.reminderTarget(owner, post.id(), SpaceSubject.maid("second")).isEmpty());
        reopened.recordReminderOutcome(owner, post.id(), "second", ReminderOutcome.NOT_ELIGIBLE);
        var third = SpaceSubject.maid("third");
        assertEquals("caption", reopened.reminderTarget(owner, post.id(), third).orElseThrow().text());
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, reopened.finishReminder(owner, post.id(), third, "third"));
        assertEquals(Map.of("first", ReminderOutcome.REPLIED, "second", ReminderOutcome.NOT_ELIGIBLE,
                        "third", ReminderOutcome.REPLIED, "fourth", ReminderOutcome.PENDING),
                new SpaceStore(world, owners::get).participationOutcomes(owner, post.id(), 0, 128)
                        .orElseThrow().outcomes());
        assertEquals(List.of(new SpaceStore.ScheduledReminder(owner, post.id(), "fourth", 20_000L)),
                new SpaceStore(world, owners::get).scheduledReminders());
    }

    @Test public void participationResultsPageThroughPersistedPlans() throws Exception {
        var world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var store = new SpaceStore(world, ignored -> owner);
        var ids = java.util.stream.IntStream.range(1000, 1257).mapToObj(Integer::toString).toList();
        for (int count : List.of(256, 257)) {
            var targets = ids.subList(0, count);
            var post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption",
                    MediaKind.IMAGE, List.of(), List.of(ids.getFirst()), () -> 10_000L, () -> targets);
            var reopened = new SpaceStore(world, ignored -> owner);
            var first = reopened.participationOutcomes(owner, post.id(), 0, 128).orElseThrow();
            assertEquals(128, first.nextCursor());
            assertEquals(targets.subList(0, 128), List.copyOf(first.outcomes().keySet()));
            var second = reopened.participationOutcomes(owner, post.id(), first.nextCursor(), 128).orElseThrow();
            assertEquals(targets.subList(128, 256), List.copyOf(second.outcomes().keySet()));
            assertEquals(count == 256 ? 0 : 256, second.nextCursor());
            if (second.nextCursor() != 0) {
                var last = reopened.participationOutcomes(owner, post.id(), second.nextCursor(), 128).orElseThrow();
                assertEquals(List.of(ids.getLast()), List.copyOf(last.outcomes().keySet()));
                assertEquals(0, last.nextCursor());
            }
            assertTrue(reopened.participationOutcomes(owner, post.id(), -1, 128).isEmpty());
            assertTrue(reopened.participationOutcomes(owner, post.id(), Integer.MAX_VALUE, 128).isEmpty());
            assertTrue(reopened.participationOutcomes(UUID.randomUUID(), post.id(), 0, 128).isEmpty());
        }
        var legacy = store.publishPlayer(owner, UUID.randomUUID(), "Legacy post", null);
        var empty = store.participationOutcomes(owner, legacy.id(), 0, 128).orElseThrow();
        assertTrue(empty.outcomes().isEmpty());
        assertEquals(0, empty.nextCursor());
        assertTrue(store.participationOutcomes(owner, UUID.randomUUID(), 0, 128).isEmpty());
    }

    @Test public void savedSelectionPlansOnlyEligibleContactsAndDeduplicatesExplicitReminders() throws Exception {
        var world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var store = new SpaceStore(world, ignored -> owner);
        var mode = com.huhutalk.common.space.SpaceModels.ParticipationMode.SELECTED;
        SpaceParticipationSettings.write(world, owner, new com.huhutalk.common.space.SpaceModels.Participation(
                mode, List.of("first", "second", "ineligible")));
        var eligible = List.of("first", "second", "unselected");
        var post = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of("first"), () -> 10_000L,
                () -> SpaceParticipationSettings.automaticTargets(SpaceParticipationSettings.read(world, owner), eligible));
        assertEquals(Set.of("first", "second"), store.scheduledReminders().stream()
                .map(SpaceStore.ScheduledReminder::maidId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, store.scheduledReminders().size());
        assertEquals(Set.of("first"), store.reminderOutcomes(owner, post.id()).keySet());
        assertEquals(Set.of("first", "second"),
                store.participationOutcomes(owner, post.id(), 0, 128).orElseThrow().outcomes().keySet());
        assertFalse(store.hasSmartCommentPlan(owner, post.id()));

        SpaceParticipationSettings.write(world, owner, new com.huhutalk.common.space.SpaceModels.Participation(mode, List.of()));
        var empty = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of(), () -> 10_000L,
                () -> SpaceParticipationSettings.automaticTargets(SpaceParticipationSettings.read(world, owner), eligible));
        assertFalse(store.hasSmartCommentPlan(owner, empty.id()));
        assertEquals(2, store.scheduledReminders().size());
    }

    @Test public void participationKeepsExplicitRemindersAndDoesNotInferImageContent() throws Exception {
        UUID owner = UUID.randomUUID();
        var store = new SpaceStore(folder.getRoot().toPath(), ignored -> owner);
        var explicit = SpaceSubject.maid("explicit");
        var automatic = SpaceSubject.maid("automatic");
        var off = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of(explicit.id()), () -> 10_000L, List::of);
        assertFalse(store.hasSmartCommentPlan(owner, off.id()));
        assertEquals(List.of(explicit.id()), store.scheduledReminders().stream()
                .map(SpaceStore.ScheduledReminder::maidId).toList());
        var photo = store.publishParticipatingPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "",
                MediaKind.IMAGE, List.of(png()), List.of(explicit.id()), () -> 10_000L,
                () -> List.of(automatic.id()));
        assertTrue(store.reminderTarget(owner, photo.id(), automatic).orElseThrow().text().isBlank());
        assertFalse(store.reminderTarget(owner, photo.id(), explicit).orElseThrow().text().isBlank());
    }

    @Test public void remindersUsePersistedPostIdentityAndKeepUnselectedAutoCandidate() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        var selected = SpaceSubject.maid("selected");
        var other = SpaceSubject.maid("other");
        var store = new SpaceStore(world, ignored -> owner);
        var post = store.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC, "caption", MediaKind.IMAGE,
                List.of(), List.of(selected.id()));
        var reopened = new SpaceStore(world, ignored -> owner);
        assertNotEquals(draft, post.id());
        assertEquals(post.id(), reopened.publishRemindedPost(owner, draft, PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of(selected.id())).id());
        assertTrue(reopened.reminderTarget(owner, draft, selected).isEmpty());
        assertTrue(reopened.reminderTarget(owner, post.id(), other).isEmpty());
        assertTrue(reopened.reminderOutcomes(UUID.randomUUID(), post.id()).isEmpty());
        assertEquals(ReminderOutcome.PENDING, reopened.reminderOutcomes(owner, post.id()).get(selected.id()));
        assertEquals(SpaceStore.MaidCommentResult.PUBLISHED, reopened.finishReminder(owner, post.id(), selected, "Reply"));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                reopened.finishReminder(owner, post.id(), selected, "Replayed"));
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                reopened.addRequestedMaidComment(owner, selected, post.id(), "Private chat", ignored -> {}));
        var claim = reopened.claimAutomaticComment(owner, post.id(), List.of(selected, other)).orElseThrow();
        assertEquals(other, claim.maid());
        assertTrue(reopened.finishAutomaticComment(owner, post.id(), claim, Optional.of("Automatic")));
        assertEquals(ReminderOutcome.REPLIED, store.reminderOutcomes(owner, post.id()).get(selected.id()));
        assertEquals(2, store.comments(SpaceSubject.player(owner), post.id(), 0, 10).orElseThrow().entries().size());
    }

    @Test public void imageReminderUsesMetadataAndRejectsLateWriteAfterOwnershipChange() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var currentOwner = new AtomicReference<>(owner);
        var selected = SpaceSubject.maid("selected");
        var store = new SpaceStore(world, ignored -> currentOwner.get());
        var post = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "", MediaKind.IMAGE,
                List.of(png(), png()), List.of(selected.id()));
        assertTrue(store.reminderTarget(owner, post.id(), selected).orElseThrow().text().contains("Only the image count is known"));
        assertTrue(store.requestedMaidCommentTarget(owner, selected, post.id()).isEmpty());
        var privatePost = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PRIVATE, "private",
                MediaKind.IMAGE, List.of(), List.of(selected.id()));
        assertTrue(store.reminderTarget(owner, privatePost.id(), selected).isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE,
                store.finishReminder(owner, privatePost.id(), selected, "Denied"));
        currentOwner.set(UUID.randomUUID());
        assertEquals(SpaceStore.MaidCommentResult.UNAVAILABLE, store.finishReminder(owner, post.id(), selected, "Late"));
        store.recordReminderOutcome(owner, post.id(), selected.id(), ReminderOutcome.NOT_ELIGIBLE);
        var reopened = new SpaceStore(world, ignored -> currentOwner.get());
        assertEquals(ReminderOutcome.NOT_ELIGIBLE, reopened.reminderOutcomes(owner, post.id()).get(selected.id()));
        assertTrue(reopened.comments(SpaceSubject.player(owner), post.id(), 0, 10).orElseThrow().entries().isEmpty());
    }

    @Test public void reminderUsesExistingPostAndMaidBudgetAcrossReplay() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        var maid = SpaceSubject.maid("selected");
        var store = new SpaceStore(world, ignored -> owner);
        var post = store.publishRemindedPost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption",
                MediaKind.IMAGE, List.of(), List.of(maid.id()));
        var policy = new SocialPolicyStore(world);
        policy.setWorld(policy.world().withDailyLimit(1));
        var scope = new SocialPolicyStore.Scope(owner, maid.id());
        var stage = SocialPolicyStore.Stage.SPACE_COMMENT;
        long now = System.currentTimeMillis();
        var request = policy.reserveSpaceInteraction(scope, stage, post.id(), 1, now).request();
        assertNotNull(request);
        var reopened = new SocialPolicyStore(world);
        assertEquals(SocialPolicyStore.Admission.DUPLICATE,
                reopened.reserveSpaceInteraction(scope, stage, post.id(), 1, now).admission());
        assertEquals(SocialPolicyStore.Admission.LIMIT, reopened.reserveSpaceInteraction(
                new SocialPolicyStore.Scope(owner, "second"), stage, post.id(), 1, now).admission());
        assertEquals(1, reopened.usedToday(now));
        reopened.setWorld(reopened.world().withDailyLimit(0));
        assertFalse(reopened.canDeliverRequest(request, now));
    }

    @Test public void reminderWireRoundTripsAllPublishFormsAndLegacyEmptyDrafts() {
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var part = new C2SSpacePacket.UploadPart(16, "a".repeat(64));
        UUID postId = UUID.randomUUID();
        for (var ids : List.of(List.<String>of(), List.of("second", "first", "first"))) {
            var draft = new C2SSpacePacket.Publish(UUID.randomUUID(), PlayerVisibility.PUBLIC, "caption", ids);
            assertEquals(ids.isEmpty() ? List.of() : List.of("first", "second"), draft.reminders());
            for (var operation : List.of(draft, new C2SSpacePacket.Begin(draft, part.size(), part.hash()),
                    new C2SSpacePacket.BeginGallery(draft, List.of(part, part)), new C2SSpacePacket.ReminderQuery(postId),
                    new C2SSpacePacket.ReminderQuery(null))) {
                var packet = new C2SSpacePacket(UUID.randomUUID(), dimension, operation);
                var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
                try {
                    C2SSpacePacket.STREAM_CODEC.encode(buffer, packet);
                    assertEquals(packet, C2SSpacePacket.STREAM_CODEC.decode(buffer));
                    assertFalse(buffer.isReadable());
                } finally {
                    buffer.release();
                }
            }
        }
        var rows = new S2CSpacePacket.ReminderRows(List.of(
                new S2CSpacePacket.ReminderRow("first", "First", ReminderOutcome.NOT_ELIGIBLE)));
        var response = new S2CSpacePacket(UUID.randomUUID(), rows);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            S2CSpacePacket.STREAM_CODEC.encode(buffer, response);
            assertEquals(response, S2CSpacePacket.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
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

    @Test public void autoCommentSkipSurvivesReplayAndAdvancesOnce() throws Exception {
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
        assertEquals(0, reopened.detail(SpaceSubject.player(owner), post.id()).orElseThrow().commentCount());
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(maid, second), next -> false).isEmpty());
        var next = reopened.claimAutomaticComment(owner, post.id(), List.of(maid, second)).orElseThrow();
        assertEquals(second, next.maid());
        assertEquals(2, next.attempt());
        assertFalse(reopened.finishAutomaticComment(owner, post.id(), claim, Optional.of("Old callback")));
        assertTrue(reopened.finishAutomaticComment(owner, post.id(), next, Optional.of("Second reply")));
        assertTrue(reopened.claimAutomaticComment(owner, post.id(), List.of(second, maid)).isEmpty());
        assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                reopened.addMaidComment(second, post.id(), "Invited reply"));
    }

    @Test public void allCandidatesCanSkipWithinTheExistingAttemptLimit() throws Exception {
        UUID owner = UUID.randomUUID();
        SpaceStore store = new SpaceStore(folder.getRoot().toPath(), ignored -> owner);
        var candidates = List.of(SpaceSubject.maid("first"), SpaceSubject.maid("second"), SpaceSubject.maid("third"));
        Post post = store.publishPhonePost(owner, UUID.randomUUID(), PlayerVisibility.PUBLIC, "hello", MediaKind.IMAGE, null);
        for (var maid : candidates.subList(0, 2)) {
            var claim = store.claimAutomaticComment(owner, post.id(), candidates).orElseThrow();
            assertEquals(maid, claim.maid());
            assertEquals(SpaceStore.AutomaticCommentResult.SILENT,
                    store.settleAutomaticComment(owner, post.id(), claim, Optional.empty()));
        }
        assertTrue(store.claimAutomaticComment(owner, post.id(), candidates).isEmpty());
        assertEquals(0, store.detail(SpaceSubject.player(owner), post.id()).orElseThrow().commentCount());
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
        for (var other : List.of(SpaceSubject.maid("second"), SpaceSubject.maid("third"))) {
            assertEquals(SpaceStore.MaidCommentResult.PUBLISHED,
                    store.addMaidComment(other, alreadyInvited.id(), "Another invited reply"));
            assertEquals(SpaceStore.MaidCommentResult.ALREADY_PUBLISHED,
                    store.addMaidComment(other, alreadyInvited.id(), "Duplicate"));
        }
        assertEquals(3, store.detail(SpaceSubject.player(owner), alreadyInvited.id()).orElseThrow().commentCount());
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

        Path file = world.resolve("huhutalk_space/space.json");
        var legacy = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        legacy.getAsJsonArray("posts").get(0).getAsJsonObject()
                .getAsJsonObject("automaticComment").remove("skipped");
        Files.writeString(file, legacy.toString());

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

    @Test public void maidCommentLikesCurrentOwnerPostOnceAndPersists() throws Exception {
        Path world = folder.getRoot().toPath();
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        SpaceSubject maid = SpaceSubject.maid("maid-like");
        SpaceStore store = new SpaceStore(world, ignored -> owner);
        Post post = store.publishPlayer(owner, UUID.randomUUID(), "owner post", null);
        Post otherPost = store.publishPlayer(other, UUID.randomUUID(), "other post", null);
        UUID request = UUID.randomUUID();
        Comment comment = store.addComment(maid, post.id(), request, "hello").orElseThrow();
        assertEquals(1, store.detail(maid, post.id()).orElseThrow().likeCount());
        store.setLiked(maid, post.id(), false);
        assertEquals(comment, store.addComment(maid, post.id(), request, "hello").orElseThrow());
        assertEquals(0, store.detail(maid, post.id()).orElseThrow().likeCount());
        store.addComment(maid, post.id(), UUID.randomUUID(), "reply", comment.id()).orElseThrow();
        store.addComment(maid, otherPost.id(), UUID.randomUUID(), "other").orElseThrow();
        SpaceStore reopened = new SpaceStore(world, ignored -> owner);
        assertEquals(1, reopened.detail(maid, post.id()).orElseThrow().likeCount());
        assertEquals(0, reopened.detail(maid, otherPost.id()).orElseThrow().likeCount());
        assertEquals(2, reopened.detail(maid, post.id()).orElseThrow().commentCount());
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
