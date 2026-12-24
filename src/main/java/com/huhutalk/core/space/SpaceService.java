package com.huhutalk.core.space;

import com.huhutalk.integration.maid.MaidAgreements;
import com.huhutalk.HuhuTalk;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceLikersPayloads;
import com.huhutalk.network.SpaceParticipationOutcomePayloads;
import com.huhutalk.common.StableIdProvider;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.space.SpaceImageTransfer;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.space.SpaceModels.ContactPrivacy;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceModels.MaidFeedPreference;
import com.huhutalk.common.space.SpaceModels.MaidSource;
import com.huhutalk.common.space.SpaceModels.MaidTopicVisibility;
import com.huhutalk.common.space.ProfileAlbum.PostPhoto;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.PlayerFeedPreference;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.MaidCallInvitation;
import com.huhutalk.common.voice.MaidSelfieFraming;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.archive.ArchiveSource;
import com.huhutalk.core.archive.ArchiveTurnContext;
import com.huhutalk.core.chat.PlayerTextMessageStore;
import com.huhutalk.core.chat.PlayerTextMessageService;
import com.huhutalk.core.chat.MaidChatHandler;
import com.huhutalk.core.contact.MaidContactBook;
import com.huhutalk.core.contact.PlayerContactBook;
import com.huhutalk.core.social.GroupActivityService;
import com.huhutalk.core.social.GroupPicnic;
import com.huhutalk.core.social.GroupMining;
import com.huhutalk.core.social.HomeOuting;
import com.huhutalk.core.social.MaidLifeDecision;
import com.huhutalk.core.social.LifePostHint;
import com.huhutalk.core.social.PrivateDirector;
import com.huhutalk.core.social.MaidLifeProfile;
import com.huhutalk.core.social.MaidLifeFacts;
import com.huhutalk.core.social.MaidLifeProfile.Audience;
import com.huhutalk.core.social.MaidLifeProfile.Kind;
import com.huhutalk.core.social.MaidLifeStore;
import com.huhutalk.core.social.MaidStorageTasks;
import com.huhutalk.core.social.SocialPersona;
import com.huhutalk.core.social.SocialPersonaService;
import com.huhutalk.core.social.OutingService.Why;
import com.huhutalk.network.S2CMaidOutingPacket;
import com.huhutalk.core.social.SocialPolicyStore;
import com.huhutalk.core.social.SocialPolicyStore.Channel;
import com.huhutalk.core.social.SocialPolicyStore.Stage;
import com.huhutalk.core.social.SocialPolicyStore.Status;
import com.huhutalk.core.social.SocialPolicyStore.WorldContact;
import com.huhutalk.core.social.WorldEventDecision;
import com.huhutalk.core.social.WorldEventDecision.Outlet;
import com.huhutalk.core.social.WorldFactData;
import com.huhutalk.core.voice.VoiceCallService;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.integration.gazette.PublicGazetteIssues;
import com.huhutalk.integration.maid.MaidModPresence;
import com.huhutalk.integration.maid.MaidWorldFactEvents;
import com.huhutalk.integration.maid.MaidSocialModel;
import com.huhutalk.core.social.SocialModel;
import com.huhutalk.integration.maid.MaidSpacePublishing;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.S2CSpacePacket.ReminderOutcome;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

import static com.huhutalk.network.C2SSpacePacket.*;

public final class SpaceService {
    private static final long UPLOAD_EXPIRY = TimeUnit.SECONDS.toNanos(30);
    private static final long RATE_INTERVAL = TimeUnit.MILLISECONDS.toNanos(250);
    private static final int MAX_UPLOADS = 32;
    private static final int MAX_RESERVED_UPLOAD_BYTES = MAX_UPLOADS * PlayerImageMessageProtocol.MAX_IMAGE_BYTES;
    private static final int MAX_PENDING_AUTO_COMMENTS = 32;
    private static final int NEWS_POLL_TICKS = 200;
    // An integrated server and a dedicated server each own their state.
    private static final Map<MinecraftServer, State> STATES = new IdentityHashMap<>();

    private SpaceService() {}

    public static void handle(ServerPlayer player, C2SSpacePacket packet) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player
                || !supports(player) || packet.exchange().equals(S2CSpacePacket.NOTICE)) return;
        if (!dimension(player).equals(packet.dimension())) {
            fail(player, packet, ErrorCode.INVALID_REQUEST);
            return;
        }

        State state = state(server);
        Operation operation = packet.operation();
        if (operation instanceof PrivacyOperation
                && !NetworkRegistry.hasChannel(player.connection, PrivacyPacket.TYPE.id())) return;
        if (operation instanceof ProfileOperation
                && !NetworkRegistry.hasChannel(player.connection, ProfilePacket.TYPE.id())) return;
        Upload current = state.uploads.get(player);
        boolean matches = current != null && current.exchange.equals(packet.exchange())
                && current.dimension.equals(packet.dimension());
        if (operation instanceof Cancel) {
            if (matches) {
                state.uploads.remove(player);
                current.transfer.cancel();
            }
            return;
        }
        if (operation instanceof Chunk || operation instanceof Commit) {
            if (!matches) {
                if (operation instanceof Commit) fail(player, packet, ErrorCode.NOT_FOUND);
                return;
            }
            if (expired(current, System.nanoTime())) {
                state.uploads.remove(player);
                fail(player, packet, ErrorCode.NOT_FOUND);
                return;
            }
        } else if (!state.acquire(player, operation instanceof BeginGallery ? Begin.class : operation.getClass())) {
            fail(player, packet, ErrorCode.RATE_LIMITED);
            return;
        }

        SpaceSubject viewer = SpaceSubject.player(player.getUUID());
        try {
            S2CSpacePacket.Result result = switch (operation) {
                case Begin begin -> begin(state, player, packet, begin.draft(), begin.kind(),
                        List.of(new UploadPart(begin.size(), begin.hash())));
                case BeginGallery begin -> begin(state, player, packet, begin.draft(), MediaKind.IMAGE, begin.parts());
                case BeginAlbumPhoto begin -> store(server, state).canManageProfile(viewer, begin.subject())
                        ? begin(state, player, packet, begin, MediaKind.IMAGE, List.of(begin.part())) : hidden();
                case BeginMaidPhotoPost begin -> canPublishMaidPhoto(server, store(server, state), viewer, begin)
                        ? begin(state, player, packet, begin, MediaKind.IMAGE, List.of(begin.part())) : hidden();
                case Chunk chunk -> {
                    current.transfer.add(chunk.index(), chunk.bytes());
                    yield null;
                }
                case Commit ignored -> {
                    current.completed.add(current.transfer.finish());
                    current.transfer.cancel();
                    if (current.completed.size() < current.parts.size()) {
                        current.startPart();
                        yield new S2CSpacePacket.UploadReady();
                    }
                    state.uploads.remove(player);
                    yield finishUpload(server, state, player, viewer, current);
                }
                case Publish draft -> savePlayer(server, state, player, draft, MediaKind.IMAGE, List.of());
                case ReminderQuery query -> reminderRows(server, state, player, query.postId());
                case Forward forward -> forward(player, packet.exchange(), forward);
                case ReadImage read -> {
                    PlayerImageMessageProtocol.requireHash(read.hash());
                    sendMedia(player, packet, store(server, state).readImage(viewer, read.postId(), read.hash()));
                    yield null;
                }
                case ReadVoice read -> {
                    PlayerImageMessageProtocol.requireHash(read.hash());
                    sendMedia(player, packet, store(server, state).readVoice(viewer, read.postId(), read.hash()));
                    yield null;
                }
                case ReadProfile read -> visible(store(server, state).profile(viewer, read.subject()),
                        S2CSpacePacket.Profile::new);
                case EditProfile edit -> visible(store(server, state).editProfile(viewer, edit.subject(), edit.details()),
                        S2CSpacePacket.Profile::new);
                case SetMaidAlbumPublishing write -> visible(store(server, state).setAlbumPublishing(viewer,
                        write.subject(), write.enabled()), S2CSpacePacket.Profile::new);
                case LinkAlbumPhoto link -> visible(store(server, state).linkAlbumPhoto(viewer, link.subject(),
                        link.draftId(), link.source()), S2CSpacePacket.Profile::new);
                case RemoveAlbumPhoto remove -> visible(store(server, state).removeAlbumPhoto(viewer, remove.subject(),
                        remove.photoId()), S2CSpacePacket.Profile::new);
                case ReadAlbumPhoto read -> {
                    PlayerImageMessageProtocol.requireHash(read.hash());
                    sendMedia(player, packet, store(server, state).readAlbumPhoto(viewer, read.subject(),
                            read.photoId(), read.hash()));
                    yield null;
                }
                case ReadPrivacy ignored -> new S2CSpacePacket.Preferences(privacySettings(player));
                case C2SSpacePacket.ReadGroupSharing read -> new S2CSpacePacket.GroupSharing(
                        com.huhutalk.core.social.GroupPrivateSharing.options(player, read.after()));
                case C2SSpacePacket.SetGroupSharing write -> {
                    com.huhutalk.core.social.GroupPrivateSharing.set(player, write.group(), write.maid(), write.audience());
                    yield new S2CSpacePacket.GroupSharing(
                            com.huhutalk.core.social.GroupPrivateSharing.options(player, write.after()));
                }
                case SetMaidTopics write -> new S2CSpacePacket.Preferences(setMaidTopicVisibility(player, write.value()));
                case SetMaidFeed write -> new S2CSpacePacket.Preferences(setMaidFeedPreference(player, write.value()));
                case SetPlayerFeed write -> new S2CSpacePacket.Preferences(setPlayerFeedPreference(player, write.value()));
                case ReadContactPrivacy read -> contactPrivacy(server, state, player, read.contact(), null);
                case SetContactPrivacy write -> contactPrivacy(server, state, player, write.contact(), write.rules());
                default -> execute(server, state, viewer, operation);
            };
            if (result != null) send(player, packet.exchange(), result);
            if (result instanceof S2CSpacePacket.Published || result instanceof S2CSpacePacket.Commented
                    || operation instanceof Like && result instanceof S2CSpacePacket.Details) {
                notifyChange(server, false);
            } else if (result instanceof S2CSpacePacket.Profile && (operation instanceof EditProfile
                    || operation instanceof LinkAlbumPhoto || operation instanceof RemoveAlbumPhoto
                    || operation instanceof SetMaidAlbumPublishing || operation instanceof Commit)) {
                notifyChange(server, operation instanceof RemoveAlbumPhoto);
            } else if (operation instanceof WritePolicy policy && result instanceof S2CSpacePacket.Policy) {
                notifyChange(server, policy.change() != MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
            }
            if (MaidModPresence.isLoaded()) {
                if (result instanceof S2CSpacePacket.Published published
                        && SpaceStore.isAutomaticCommentPost(published.post())
                        && store(server, state).hasSmartCommentPlan(player.getUUID(), published.post().id())) {
                    queueSmartInteraction(server, state, player.getUUID(), player,
                            published.post().id(), null, null);
                }
            }
        } catch (ArchiveException e) {
            if (matches) state.uploads.remove(player);
            ErrorCode code = switch (e.code()) {
                case VALIDATION -> ErrorCode.IMAGE_INVALID;
                case CONFLICT -> ErrorCode.CONFLICT;
                default -> ErrorCode.INTERNAL;
            };
            if (code == ErrorCode.INTERNAL) HuhuTalk.LOGGER.warn("Space asset operation failed", e);
            fail(player, packet, code);
        } catch (VoiceException e) {
            if (matches) state.uploads.remove(player);
            if (operation instanceof Commit && (e.code() == VoiceException.Code.AUDIO_EMPTY
                    || e.code() == VoiceException.Code.AUDIO_INVALID || e.code() == VoiceException.Code.AUDIO_TOO_LARGE)) {
                fail(player, packet, ErrorCode.IMAGE_INVALID);
            } else {
                HuhuTalk.LOGGER.warn("Space voice asset operation failed", e);
                fail(player, packet, ErrorCode.INTERNAL);
            }
        } catch (IllegalArgumentException e) {
            if (matches) state.uploads.remove(player);
            fail(player, packet, operation instanceof Chunk || operation instanceof Commit
                    ? ErrorCode.IMAGE_INVALID : ErrorCode.INVALID_REQUEST);
        } catch (IllegalStateException e) {
            if (matches) state.uploads.remove(player);
            fail(player, packet, ErrorCode.CONFLICT);
        } catch (IOException e) {
            if (matches) state.uploads.remove(player);
            HuhuTalk.LOGGER.warn("Space storage operation failed", e);
            fail(player, packet, ErrorCode.INTERNAL);
        }
    }

    private static S2CSpacePacket.Result forward(ServerPlayer sender, UUID requestId, Forward request) throws IOException {
        var recipient = request.recipient();
        if (recipient.kind() == SpaceSubject.Kind.MAID) {
            if (!MaidModPresence.isLoaded()) return hidden();
            return MaidChatHandler.forwardSpacePost(sender, recipient.id(), requestId, request.postId());
        }
        if (store(sender.getServer(), state(sender.getServer())).forwardablePost(
                SpaceSubject.player(sender.getUUID()), recipient, request.postId()).isEmpty()) return hidden();
        return PlayerTextMessageService.forwardPost(sender, UUID.fromString(recipient.id()), requestId, request.postId())
                ? new S2CSpacePacket.Forwarded() : hidden();
    }

    /** Called with the live maid from the private phone chat path. */
    /** Resolve only a group's shareable copy of an already public maid album photo. */
    public static Optional<byte[]> publicMaidAlbumPhoto(MinecraftServer server, String stableId, UUID owner,
                                                       Set<UUID> groupReaders) throws IOException {
        return store(server, state(server)).publicMaidAlbumPhoto(SpaceSubject.maid(stableId), owner, groupReaders);
    }

    public static Optional<Post> postForMaidForward(ServerPlayer sender, TamableAnimal maid, UUID postId) throws IOException {
        var server = authenticatedServer(sender);
        if (!maid.isOwnedBy(sender)) return Optional.empty();
        return store(server, state(server)).forwardablePost(SpaceSubject.player(sender.getUUID()),
                maidOperator(server, maid), postId);
    }

    public static boolean canForwardToGroup(ServerPlayer sender, com.huhutalk.common.chat.GroupChat.Group group,
                                            UUID postId) throws IOException {
        var server = authenticatedServer(sender);
        var viewer = SpaceSubject.player(sender.getUUID());
        var state = state(server);
        var space = store(server, state);
        for (var member : group.members()) {
            SpaceSubject recipient;
            if (member.actor().kind() == com.huhutalk.common.chat.GroupChat.Kind.PLAYER) {
                recipient = SpaceSubject.player(member.actor().id());
            } else {
                if (!MaidModPresence.isLoaded()) return false;
                String stableId = member.actor().id().toString();
                TamableAnimal maid = MaidSpacePublishing.findMaid(server, stableId);
                if (!MaidSpacePublishing.isEligible(maid) || !member.owner().equals(maid.getOwnerUUID())
                        || !member.owner().equals(state.owner(server, stableId))) return false;
                recipient = maidOperator(server, maid);
            }
            if (space.forwardablePost(viewer, recipient, postId).isEmpty()) return false;
        }
        return true;
    }

    public static boolean canReadGroupPost(ServerPlayer player, UUID postId) throws IOException {
        var server = authenticatedServer(player);
        return store(server, state(server)).detail(SpaceSubject.player(player.getUUID()), postId).isPresent();
    }

    private static S2CSpacePacket.Result execute(MinecraftServer server, State state, SpaceSubject viewer,
                                                  Operation operation) throws IOException {
        SpaceStore store = store(server, state);
        return switch (operation) {
            case Feed request -> namedPosts(server, state,
                    store.feed(viewer, request.cursor(), postPageLimit(request.limit())));
            case Author request -> namedPosts(server, state,
                    store.authorSpace(viewer, request.author(), request.cursor(), postPageLimit(request.limit())));
            case Detail request -> visible(store.detail(viewer, request.postId()),
                    view -> new S2CSpacePacket.Details(namedLikers(server, state, view)));
            case Comments request -> visible(store.comments(viewer, request.postId(), request.cursor(), request.limit()),
                    S2CSpacePacket.Comments::new);
            case Like request -> visible(store.setLiked(viewer, request.postId(), request.liked()),
                    view -> new S2CSpacePacket.Details(namedLikers(server, state, view)));
            case Comment request -> {
                var written = store.writeComment(viewer, request.postId(), request.draftId(), request.text(),
                        request.targetId());
                if (written.isEmpty()) yield hidden();
                if (written.get().created()) onCommentWritten(server, state, request.postId(), written.get().comment());
                yield new S2CSpacePacket.Commented(written.get().comment());
            }
            case ReadPolicy request -> visible(store.maidVisibility(viewer, request.maid()), S2CSpacePacket.Policy::new);
            case ReadPolicyState request -> {
                var explicit = store.explicitMaidVisibility(viewer, request.maid());
                if (explicit.isEmpty() && store.maidVisibility(viewer, request.maid()).isEmpty()) yield hidden();
                yield new S2CSpacePacket.PolicyState(explicit);
            }
            case WritePolicy request -> {
                if (!store.setMaidVisibility(viewer, request.maid(), request.change())) yield hidden();
                MaidVisibility visibility = request.change() == MaidVisibilityChange.OWNER_ONLY
                        ? MaidVisibility.OWNER_ONLY : MaidVisibility.PUBLIC;
                yield new S2CSpacePacket.Policy(visibility);
            }
            default -> throw new IllegalArgumentException("Unsupported space operation");
        };
    }

    private static int postPageLimit(int requested) {
        // Post responses contain full text plus a bounded discussion preview for every entry.
        return requested > SpaceModels.MAX_PAGE_SIZE ? requested : Math.min(requested, 24);
    }

    private static S2CSpacePacket.Posts namedPosts(MinecraftServer server, State state,
                                                    SpaceModels.Page<PostView> page) {
        return new S2CSpacePacket.Posts(new SpaceModels.Page<>(
                page.entries().stream().map(view -> namedLikers(server, state, view)).toList(), page.nextCursor()));
    }

    private static PostView namedLikers(MinecraftServer server, State state, PostView view) {
        var likers = namedLikers(server, state, view.likers());
        return new PostView(view.post(), view.likeCount(), view.likedByViewer(), view.commentCount(),
                likers, view.recentComments());
    }

    private static List<SpaceModels.Liker> namedLikers(MinecraftServer server, State state,
                                                     List<SpaceModels.Liker> likers) {
        return likers.stream().map(liker -> {
            SpaceSubject subject = liker.subject();
            String name;
            if (subject.kind() == SpaceSubject.Kind.PLAYER) {
                UUID id = UUID.fromString(subject.id());
                var online = server.getPlayerList().getPlayer(id);
                name = online == null ? server.getProfileCache().get(id).map(profile -> profile.getName()).orElse("")
                        : online.getGameProfile().getName();
            } else {
                TrackedMaid maid = state.maids.get(subject.id());
                name = maid == null ? "" : maid.entity().getDisplayName().getString();
            }
            return new SpaceModels.Liker(subject, name.substring(0, name.offsetByCodePoints(0,
                    Math.min(name.codePointCount(0, name.length()), 32))));
        }).toList();
    }

    public static SpaceLikersPayloads.Result likers(ServerPlayer player, SpaceLikersPayloads.Request request) {
        var server = player.getServer();
        UUID viewer = player.getUUID();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(viewer) != player
                || player.hasDisconnected() || !player.connection.getConnection().isConnected()) return null;
        var state = state(server);
        if (!state.acquire(player, SpaceLikersPayloads.Request.class)) {
            return SpaceLikersPayloads.Result.denied(request);
        }
        try {
            var page = store(server, state).likers(SpaceSubject.player(viewer), request.postId(), request.cursor());
            if (page.isPresent()) {
                return new SpaceLikersPayloads.Result(request.exchange(), request.postId(), request.cursor(), true,
                        Math.toIntExact(page.get().nextCursor()), namedLikers(server, state, page.get().entries()));
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read space likers for {}", request.postId(), failure);
        }
        return SpaceLikersPayloads.Result.denied(request);
    }

    private static S2CSpacePacket.Result begin(State state, ServerPlayer player, C2SSpacePacket packet,
                                               Operation draft, MediaKind kind, List<UploadPart> parts) {
        if (state.uploads.containsKey(player) || state.uploads.size() >= MAX_UPLOADS) {
            return new S2CSpacePacket.Failure(ErrorCode.BUSY);
        }
        int limit = kind == MediaKind.VOICE ? SpaceModels.MAX_VOICE_BYTES : PlayerImageMessageProtocol.MAX_IMAGE_BYTES;
        int bytes = 0;
        for (UploadPart part : parts) {
            if (part.size() > limit) return new S2CSpacePacket.Failure(ErrorCode.IMAGE_TOO_LARGE);
            PlayerImageMessageProtocol.chunkCount(part.size());
            PlayerImageMessageProtocol.requireHash(part.hash());
            bytes += part.size();
        }
        int reserved = state.uploads.values().stream().mapToInt(upload -> upload.byteSize).sum();
        if (reserved + bytes > MAX_RESERVED_UPLOAD_BYTES) return new S2CSpacePacket.Failure(ErrorCode.BUSY);
        state.uploads.put(player, new Upload(packet.exchange(), packet.dimension(), draft, kind, parts, bytes));
        return new S2CSpacePacket.UploadReady();
    }

    private static S2CSpacePacket.Result finishUpload(MinecraftServer server, State state, ServerPlayer player,
                                                       SpaceSubject viewer, Upload upload) throws IOException {
        byte[] first = upload.completed.getFirst();
        SpaceStore store = store(server, state);
        return switch (upload.draft) {
            case BeginAlbumPhoto draft -> visible(store.uploadAlbumPhoto(viewer, draft.subject(), draft.draftId(), first),
                    S2CSpacePacket.Profile::new);
            case BeginMaidPhotoPost draft -> canPublishMaidPhoto(server, store, viewer, draft)
                    ? visible(store.publishMaidPhoto(viewer, draft.subject(), draft.draftId(),
                            draft.text(), first, draft.alsoInAlbum()), S2CSpacePacket.Published::new) : hidden();
            case Publish draft -> savePlayer(server, state, player, draft, upload.kind, upload.completed);
            default -> throw new IllegalStateException("Unexpected space upload draft");
        };
    }

    private static boolean canPublishMaidPhoto(MinecraftServer server, SpaceStore store, SpaceSubject viewer,
                                               BeginMaidPhotoPost draft) throws IOException {
        return store.canPublishMaidPhoto(viewer, draft.subject(), draft.alsoInAlbum())
                && socialPolicy(server).effective(new SocialPolicyStore.Scope(
                        UUID.fromString(viewer.id()), draft.subject().id())).spacePost();
    }

    private static S2CSpacePacket.Published savePlayer(MinecraftServer server, State state, ServerPlayer player,
                                                        Publish draft, MediaKind kind, List<byte[]> media) throws IOException {
        SpaceStore store = store(server, state);
        UUID owner = player.getUUID();
        boolean maidLoaded = MaidModPresence.isLoaded();
        var participation = playerParticipation(server, owner, maidLoaded);
        boolean smart = participation.mode() == ParticipationMode.SMART;
        var timing = interactionTiming(server, owner);
        var randomLike = maidLoaded ? randomLikeSettings(server, owner) : SpaceParticipationSettings.DEFAULT_RANDOM_LIKE;
        Post post = store.publishParticipatingPost(owner, draft.draftId(), draft.visibility(), draft.text(), kind,
                media, draft.reminders(), state.lifeClock,
                smart ? List::of : () -> participationTargets(server, state, player, participation), timing,
                () -> randomLikeTargets(server, state, player, participation, randomLike), randomLike,
                smart && (maidLoaded || !draft.reminders().isEmpty()), () -> state.scheduledLikes = null);
        if (!smart || !draft.reminders().isEmpty()) state.scheduledReminders = null;
        return new S2CSpacePacket.Published(post);
    }

    private static S2CSpacePacket.Result reminderRows(MinecraftServer server, State state, ServerPlayer player,
                                                      UUID postId) throws IOException {
        UUID owner = player.getUUID();
        if (postId == null) {
            if (!MaidModPresence.isLoaded()) return new S2CSpacePacket.ReminderRows(List.of());
            var policy = socialPolicy(server);
            var rows = new ArrayList<ReminderRow>();
            for (var entry : ownedSocialMaids(player).entrySet()) {
                var scope = new SocialPolicyStore.Scope(owner, entry.getKey());
                if (reminderCandidate(server, state, policy, scope).isEmpty()) continue;
                rows.add(new ReminderRow(scope.maidId(), reminderName(entry.getValue()), ReminderOutcome.SELECTABLE));
                if (rows.size() == 256) break;
            }
            return new S2CSpacePacket.ReminderRows(rows);
        }
        var outcomes = store(server, state).reminderOutcomes(owner, postId);
        if (outcomes.isEmpty()) return hidden();
        var rows = new ArrayList<ReminderRow>();
        outcomes.forEach((maid, outcome) ->
                rows.add(new ReminderRow(maid, reminderRowName(state, owner, maid), outcome)));
        return new S2CSpacePacket.ReminderRows(rows);
    }

    public static SpaceParticipationOutcomePayloads.Result participationOutcomes(
            ServerPlayer player, SpaceParticipationOutcomePayloads.Request request) {
        var server = player.getServer();
        UUID owner = player.getUUID();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(owner) != player
                || player.hasDisconnected() || !player.connection.getConnection().isConnected()) return null;
        var status = SpaceParticipationOutcomePayloads.Status.UNAVAILABLE;
        try {
            var state = state(server);
            var page = store(server, state).participationOutcomes(owner, request.postId(), request.cursor(),
                    SpaceParticipationOutcomePayloads.PAGE_SIZE);
            if (page.isPresent()) {
                var rows = new ArrayList<ReminderRow>();
                page.get().outcomes().forEach((maid, outcome) ->
                        rows.add(new ReminderRow(maid, reminderRowName(state, owner, maid), outcome)));
                return new SpaceParticipationOutcomePayloads.Result(request.exchange(), owner, request.postId(),
                        request.cursor(), SpaceParticipationOutcomePayloads.Status.OK, page.get().nextCursor(), rows);
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read participation outcomes for {}", request.postId(), failure);
            status = SpaceParticipationOutcomePayloads.Status.FAILED;
        }
        return new SpaceParticipationOutcomePayloads.Result(request.exchange(), owner, request.postId(),
                request.cursor(), status, 0, List.of());
    }

    private static String reminderRowName(State state, UUID owner, String maid) {
        var tracked = state.maids.get(maid);
        return tracked != null && owner.equals(tracked.entity().getOwnerUUID())
                ? reminderName(tracked.entity().getDisplayName()) : "";
    }

    private static Participation playerParticipation(MinecraftServer server, UUID owner, boolean fromPhone) {
        if (!fromPhone) return new Participation(ParticipationMode.SMART, List.of());
        try {
            return SpaceParticipationSettings.read(server.getWorldPath(LevelResource.ROOT), owner);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Space automatic participation disabled for {}", owner, failure);
            return new Participation(ParticipationMode.OFF, List.of());
        }
    }

    public static SpaceInteractionTimingPayloads.Result interactionTiming(
            ServerPlayer player, SpaceInteractionTimingPayloads.Request request) {
        var server = player.getServer();
        UUID owner = player.getUUID();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(owner) != player
                || player.hasDisconnected() || !player.connection.getConnection().isConnected()) return null;
        if (!owner.equals(request.owner()) || !player.level().dimension().location().equals(request.dimension())
                || !MaidModPresence.isLoaded()) {
            return new SpaceInteractionTimingPayloads.Result(request.exchange(), owner,
                    SpaceInteractionTimingPayloads.Status.UNAVAILABLE, 0, 0);
        }

        SpaceParticipationSettings.Timing timing;
        try {
            timing = new SpaceParticipationSettings.Timing(request.firstSeconds(), request.intervalSeconds());
        } catch (IllegalArgumentException invalid) {
            return new SpaceInteractionTimingPayloads.Result(request.exchange(), owner,
                    SpaceInteractionTimingPayloads.Status.INVALID, 0, 0);
        }
        var world = server.getWorldPath(LevelResource.ROOT);
        try {
            if (request.save()) SpaceParticipationSettings.writeTiming(world, owner, timing);
            var saved = SpaceParticipationSettings.readTiming(world, owner);
            return new SpaceInteractionTimingPayloads.Result(request.exchange(), owner,
                    SpaceInteractionTimingPayloads.Status.OK, saved.firstSeconds(), saved.intervalSeconds());
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not access space interaction timing for {}", owner, failure);
            return new SpaceInteractionTimingPayloads.Result(request.exchange(), owner,
                    SpaceInteractionTimingPayloads.Status.FAILED, 0, 0);
        }
    }

    public static SpaceLikeSettingsPayloads.Result randomLikeSettings(
            ServerPlayer player, SpaceLikeSettingsPayloads.Request request) {
        var server = player.getServer();
        UUID owner = player.getUUID();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(owner) != player
                || player.hasDisconnected() || !player.connection.getConnection().isConnected()) return null;
        if (!owner.equals(request.owner()) || !player.level().dimension().location().equals(request.dimension())
                || !MaidModPresence.isLoaded()) {
            return new SpaceLikeSettingsPayloads.Result(request.exchange(), owner,
                    SpaceLikeSettingsPayloads.Status.UNAVAILABLE, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
        }

        var scope = switch (request.scope()) {
            case SpaceLikeSettingsPayloads.ALL -> SpaceParticipationSettings.RandomLikeScope.ALL;
            case SpaceLikeSettingsPayloads.SELECTED -> SpaceParticipationSettings.RandomLikeScope.SELECTED;
            default -> null;
        };
        SpaceParticipationSettings.RandomLike settings;
        try {
            settings = new SpaceParticipationSettings.RandomLike(
                    request.enabled(), request.probability(), request.delaySeconds(), scope);
        } catch (IllegalArgumentException invalid) {
            return new SpaceLikeSettingsPayloads.Result(request.exchange(), owner,
                    SpaceLikeSettingsPayloads.Status.INVALID, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
        }
        var world = server.getWorldPath(LevelResource.ROOT);
        try {
            if (request.save()) SpaceParticipationSettings.writeRandomLike(world, owner, settings);
            var saved = SpaceParticipationSettings.readRandomLike(world, owner);
            return new SpaceLikeSettingsPayloads.Result(request.exchange(), owner,
                    SpaceLikeSettingsPayloads.Status.OK, saved.enabled(), saved.probability(),
                    saved.delaySeconds(), saved.scope() == SpaceParticipationSettings.RandomLikeScope.ALL
                            ? SpaceLikeSettingsPayloads.ALL : SpaceLikeSettingsPayloads.SELECTED);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not access space random like settings for {}", owner, failure);
            return new SpaceLikeSettingsPayloads.Result(request.exchange(), owner,
                    SpaceLikeSettingsPayloads.Status.FAILED, false, 0, 0, SpaceLikeSettingsPayloads.ALL);
        }
    }

    public static SpaceParticipationPayloads.Result participation(ServerPlayer player,
                                                                  SpaceParticipationPayloads.Request request) {
        var server = player.getServer();
        UUID owner = player.getUUID();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(owner) != player
                || player.hasDisconnected() || !player.connection.getConnection().isConnected()) return null;
        if (!owner.equals(request.owner()) || !MaidModPresence.isLoaded()) {
            return new SpaceParticipationPayloads.Result(request.exchange(), owner, SpaceParticipationPayloads.Status.UNAVAILABLE, null, List.of());
        }
        var world = server.getWorldPath(LevelResource.ROOT);
        var currentState = state(server);
        SpaceParticipationPayloads.Status status = SpaceParticipationPayloads.Status.OK;
        Participation saved = null;
        List<ParticipationContact> contacts = List.of();
        try {
            var candidates = participationContacts(server, currentState, player);
            boolean overflow = candidates.size() > Participation.MAX_CONTACTS;
            if (!overflow) contacts = candidates;
            if (request.action() == SpaceParticipationPayloads.Action.RESTORE) {
                SpaceParticipationSettings.write(world, owner, null);
            } else if (request.action() == SpaceParticipationPayloads.Action.SAVE) {
                try {
                    var next = new Participation(request.mode(), request.selected());
                    var eligible = candidates.stream().map(ParticipationContact::id).collect(java.util.stream.Collectors.toSet());
                    if (eligible.containsAll(next.selected()) || SpaceParticipationSettings.validSelection(next,
                            SpaceParticipationSettings.read(world, owner), eligible,
                            id -> isOwnedParticipationContact(server, currentState, owner, id))) {
                        SpaceParticipationSettings.write(world, owner, next);
                    } else {
                        status = SpaceParticipationPayloads.Status.INVALID_SELECTION;
                    }
                } catch (IllegalArgumentException invalid) {
                    status = SpaceParticipationPayloads.Status.INVALID_SELECTION;
                }
            }
            if (overflow && status == SpaceParticipationPayloads.Status.OK) status = SpaceParticipationPayloads.Status.TOO_MANY_CONTACTS;
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not load or save space participation for {}", owner, failure);
            status = SpaceParticipationPayloads.Status.FAILED;
        }
        try {
            saved = SpaceParticipationSettings.read(world, owner);
            saved = new Participation(saved.mode(), saved.selected().stream()
                    .filter(id -> isOwnedParticipationContact(server, currentState, owner, id))
                    .toList());
        } catch (IOException invalid) {
            HuhuTalk.LOGGER.warn("Could not read space participation for {}", owner, invalid);
            if (status == SpaceParticipationPayloads.Status.OK || status == SpaceParticipationPayloads.Status.TOO_MANY_CONTACTS) status = SpaceParticipationPayloads.Status.INVALID_SETTING;
        }
        return new SpaceParticipationPayloads.Result(request.exchange(), owner, status, saved, contacts);
    }

    private static List<String> participationTargets(MinecraftServer server, State state, ServerPlayer player,
                                                     Participation participation) throws IOException {
        if (participation.mode() == ParticipationMode.OFF
                || participation.mode() == ParticipationMode.SELECTED && participation.selected().isEmpty()
                || !socialPolicy(server).hasBudgetForNewRequest(state.lifeClock.getAsLong())) return List.of();
        var eligible = participationContacts(server, state, player).stream().map(ParticipationContact::id).toList();
        return SpaceParticipationSettings.automaticTargets(participation, eligible);
    }

    private static List<ParticipationContact> participationContacts(MinecraftServer server, State state,
                                                                     ServerPlayer player) throws IOException {
        var policy = socialPolicy(server);
        UUID owner = player.getUUID();
        return ownedSocialMaids(player).entrySet().stream()
                .filter(entry -> isMaidContact(server, owner, entry.getKey()))
                .filter(entry -> reminderCandidate(server, state, policy, new SocialPolicyStore.Scope(owner, entry.getKey()))
                        .filter(candidate -> candidate.level() == player.serverLevel()).isPresent())
                .map(entry -> new ParticipationContact(entry.getKey(), reminderName(entry.getValue())))
                .toList();
    }

    private static boolean isMaidContact(MinecraftServer server, UUID owner, String maid) {
        var entry = MaidContactBook.get(server).getEntry(maid);
        return entry != null && owner.toString().equals(entry.getOwnerUuid());
    }

    private static boolean isOwnedParticipationContact(MinecraftServer server, State state, UUID owner, String maid) {
        return isMaidContact(server, owner, maid) && owner.equals(state.owner(server, maid));
    }

    private static String reminderName(Component component) {
        String name = component.getString();
        return name.substring(0, name.offsetByCodePoints(0, Math.min(64, name.codePointCount(0, name.length()))));
    }

    private static Optional<AutomaticCommentCandidate> reminderCandidate(
            MinecraftServer server, State state, SocialPolicyStore policy, SocialPolicyStore.Scope scope) {
        var tracked = state.maids.get(scope.maidId());
        if (tracked == null || activityScope(server, tracked.entity(), scope.owner(), scope.maidId()) == null
                || !(tracked.entity().level() instanceof ServerLevel level)
                || !policy.effective(scope).spaceComment()) return Optional.empty();
        var permission = policy.channelPermission(scope, Channel.SPACE_INTERACTION);
        return MaidSpacePublishing.automaticCommentModel(server, scope.owner(), tracked.entity())
                .map(model -> new AutomaticCommentCandidate(tracked, level, model, permission));
    }

    private static SpaceParticipationSettings.RandomLike randomLikeSettings(MinecraftServer server, UUID owner) {
        try {
            return SpaceParticipationSettings.readRandomLike(server.getWorldPath(LevelResource.ROOT), owner);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read space random like settings for {}", owner, failure);
            return SpaceParticipationSettings.DEFAULT_RANDOM_LIKE;
        }
    }

    private static List<String> randomLikeTargets(MinecraftServer server, State state, ServerPlayer player,
                                                  Participation participation,
                                                  SpaceParticipationSettings.RandomLike settings) {
        UUID owner = player.getUUID();
        try {
            var policy = socialPolicy(server);
            return ownedSocialMaids(player).keySet().stream()
                    .filter(maid -> settings.includesContact(participation, maid))
                    .filter(maid -> isMaidContact(server, owner, maid))
                    .filter(maid -> canRandomLike(server, state.maids.get(maid), policy,
                            new SocialPolicyStore.Scope(owner, maid)))
                    .toList();
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not determine random like candidates for {}", owner, failure);
            return List.of();
        }
    }

    private static boolean canRandomLike(MinecraftServer server, TrackedMaid tracked, SocialPolicyStore policy,
                                         SocialPolicyStore.Scope scope) {
        return activityScope(server, tracked.entity(), scope.owner(), scope.maidId()) != null
                && MaidSpacePublishing.hasPhone(tracked.entity()) && policy.effective(scope).spaceComment();
    }

    private record PendingLike(SpaceStore.ScheduledLike plan, long checkAtMillis) {}

    private static void tickRandomLikes(MinecraftServer server, State state) {
        long now = state.lifeClock.getAsLong();
        if (now < state.retryLikesAt) return;
        var queue = state.scheduledLikes;
        if (queue != null && (queue.isEmpty() || queue.element().checkAtMillis() > now)) return;
        var batch = new ArrayList<PendingLike>(4);
        try {
            var space = store(server, state);
            if (queue == null) {
                queue = new PriorityQueue<>(Comparator.comparingLong(PendingLike::checkAtMillis));
                for (var plan : space.dueRandomLikes(Long.MAX_VALUE)) {
                    queue.add(new PendingLike(plan, plan.dueAtMillis()));
                }
                state.scheduledLikes = queue;
            }
            var settlements = new ArrayList<SpaceStore.LikeSettlement>(4);
            var deferred = new ArrayList<PendingLike>(4);
            for (int count = 0; count < 4 && !queue.isEmpty() && queue.element().checkAtMillis() <= now; count++) {
                var pending = queue.remove();
                batch.add(pending);
                var plan = pending.plan();
                var scope = new SocialPolicyStore.Scope(plan.owner(), plan.maidId());
                boolean authorized;
                try {
                    var world = server.getWorldPath(LevelResource.ROOT);
                    var settings = SpaceParticipationSettings.readRandomLike(world, plan.owner());
                    authorized = settings.enabled()
                            && (settings.scope() == SpaceParticipationSettings.RandomLikeScope.ALL
                                    || settings.includesContact(SpaceParticipationSettings.read(world, plan.owner()), plan.maidId()))
                            && isMaidContact(server, plan.owner(), plan.maidId())
                            && plan.owner().equals(state.owner(server, plan.maidId()));
                } catch (IOException failure) {
                    deferred.add(new PendingLike(plan, now + 5_000L));
                    HuhuTalk.LOGGER.warn("Could not verify random like settings for {}", plan.owner(), failure);
                    continue;
                }
                if (authorized) {
                    var policy = socialPolicy(server);
                    var tracked = state.maids.get(plan.maidId());
                    if (tracked == null && policy.effective(scope).spaceComment()) {
                        deferred.add(new PendingLike(plan, now + 5_000L));
                        continue;
                    }
                    authorized = tracked != null && canRandomLike(server, tracked, policy, scope);
                }
                settlements.add(new SpaceStore.LikeSettlement(plan, authorized));
            }
            boolean liked = space.completeRandomLikes(settlements, now);
            queue.addAll(deferred);
            batch.clear();
            if (liked) notifyChange(server, false);
        } catch (IOException | RuntimeException failure) {
            if (queue != null) queue.addAll(batch);
            state.retryLikesAt = now + 5_000L;
            HuhuTalk.LOGGER.warn("Could not advance scheduled space random likes", failure);
        }
    }

    private static void tickReminders(MinecraftServer server, State state) {
        long now = state.lifeClock.getAsLong();
        var queue = state.scheduledReminders;
        if (queue != null && (queue.isEmpty() || !queue.element().isDue(now))) return;
        var space = store(server, state);
        try {
            if (queue == null) {
                queue = new PriorityQueue<>(Comparator.comparingLong(SpaceStore.ScheduledReminder::dueAtMillis));
                queue.addAll(space.scheduledReminders());
                state.scheduledReminders = queue;
            }
            for (int count = 0; count < 4 && !queue.isEmpty() && queue.element().isDue(now); count++) {
                var scheduled = queue.element();
                var task = new ReminderTask(scheduled.postId(), scheduled.maidId());
                if (!state.activeReminders.contains(task)) {
                    var player = server.getPlayerList().getPlayer(scheduled.owner());
                    ReminderOutcome outcome;
                    try {
                        outcome = player == null ? ReminderOutcome.NOT_ELIGIBLE
                                : startReminder(server, state, player, space, task);
                    } catch (IOException | RuntimeException failure) {
                        HuhuTalk.LOGGER.warn("Could not start space reminder for {}", task.postId(), failure);
                        outcome = ReminderOutcome.FAILED;
                    }
                    if (outcome == ReminderOutcome.BUSY) {
                        queue.remove();
                        queue.add(new SpaceStore.ScheduledReminder(scheduled.owner(), scheduled.postId(),
                                scheduled.maidId(), now + 2_000L));
                        continue;
                    }
                    if (outcome != ReminderOutcome.PENDING && outcome != ReminderOutcome.REPLIED) {
                        space.recordReminderOutcome(scheduled.owner(), task.postId(), task.maidId(), outcome);
                    }
                }
                queue.remove();
            }
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not advance scheduled space reminders", failure);
        }
    }

    private static ReminderOutcome startReminder(MinecraftServer server, State state, ServerPlayer player,
                                                  SpaceStore space, ReminderTask task) throws IOException {
        if (!MaidModPresence.isLoaded() || !isOnline(server, player)) return ReminderOutcome.NOT_ELIGIBLE;
        var scope = new SocialPolicyStore.Scope(player.getUUID(), task.maidId());
        var maid = SpaceSubject.maid(task.maidId());
        var target = space.reminderTarget(scope.owner(), task.postId(), maid).orElse(null);
        if (target == null) return ReminderOutcome.NOT_ELIGIBLE;
        if (target.alreadyCommented()) return ReminderOutcome.REPLIED;
        if (target.text().isBlank()) return ReminderOutcome.NO_CONTENT;
        var policy = socialPolicy(server);
        var candidate = reminderCandidate(server, state, policy, scope).orElse(null);
        if (candidate == null || player.serverLevel() != candidate.level()) return ReminderOutcome.NOT_ELIGIBLE;
        boolean automatic = space.isAutomaticReminder(scope.owner(), task.postId(), task.maidId());
        if (automatic && !isMaidContact(server, scope.owner(), task.maidId())) return ReminderOutcome.NOT_ELIGIBLE;
        if (state.activeReminders.size() >= MAX_PENDING_AUTO_COMMENTS
                || state.activeReminders.stream().anyMatch(active -> active.maidId().equals(task.maidId()))
                || (automatic && MaidSpacePublishing.spaceReplyBusy(server, scope.owner(),
                        candidate.tracked().entity(), task.maidId()))) return ReminderOutcome.BUSY;
        // Same durable post/maid reservation as the first automatic comment attempt.
        var reservation = policy.reserveSpaceInteraction(scope, Stage.SPACE_COMMENT, task.postId(), 1,
                state.lifeClock.getAsLong(), candidate.model().tracksDispatch());
        if (reservation.request() == null) {
            return switch (reservation.admission()) {
                case LIMIT, COOLDOWN -> ReminderOutcome.BUDGET;
                case DISABLED -> ReminderOutcome.NOT_ELIGIBLE;
                case RESERVED, DUPLICATE -> ReminderOutcome.FAILED;
            };
        }
        var request = reservation.request();
        state.activeReminders.add(task);
        try {
            if (state.spaceRequestTrace != null) state.spaceRequestTrace.accept(request, target.text());
            var observer = spaceDispatchObserver(server, state, policy, candidate, request, () ->
                    state.activeReminders.contains(task) && reminderEligible(server, state, player, task,
                            candidate, request, policy, space)
                            && (!automatic || !MaidSpacePublishing.spaceReplyBusy(server, scope.owner(),
                                    candidate.tracked().entity(), task.maidId()))
                            && space.reminderTarget(scope.owner(), task.postId(), maid)
                                    .filter(current -> !current.alreadyCommented() && current.equals(target)).isPresent());
            candidate.model().request(target.text(), false, observer).whenCompleteAsync((reply, failure) ->
                    completeReminder(server, state, player, task, candidate, request, policy, space, reply, failure),
                    server);
        } catch (RuntimeException failure) {
            completeReminder(server, state, player, task, candidate, request, policy, space, null, failure);
            return ReminderOutcome.FAILED;
        }
        return ReminderOutcome.PENDING;
    }

    private static void completeReminder(MinecraftServer server, State state, ServerPlayer player, ReminderTask task,
                                         AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                         SocialPolicyStore policy, SpaceStore space, SocialModel.Reply reply,
                                         Throwable failure) {
        if (STATES.get(server) != state || !state.activeReminders.remove(task)) return;
        var outcome = ReminderOutcome.FAILED;
        var status = Status.UNKNOWN;
        try {
            if (failure != null) HuhuTalk.LOGGER.warn("Space reminder generation failed for {}", task.postId(), failure);
            if (state.spaceResponseTrace != null) state.spaceResponseTrace.accept(request, reply);
            if (failure == null && reply != null) {
                status = reply.status();
                if (status == Status.SUCCEEDED) {
                    outcome = finishReminder(server, state, player, task, candidate, request, policy, space, reply.text());
                    if (outcome != ReminderOutcome.REPLIED && outcome != ReminderOutcome.SKIPPED) status = Status.FAILED;
                }
            }
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.warn("Could not deliver space reminder for {}", task.postId(), error);
            status = Status.UNKNOWN;
        }
        try {
            policy.settle(request.id(), status, "space_reminder_" + outcome.name().toLowerCase(java.util.Locale.ROOT),
                    reply == null ? null : reply.usage(), null);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.warn("Could not settle space reminder {}", request.id(), error);
        }
        if (outcome != ReminderOutcome.REPLIED) {
            try {
                space.recordReminderOutcome(request.scope().owner(), task.postId(), task.maidId(), outcome);
            } catch (IOException error) {
                HuhuTalk.LOGGER.warn("Could not save space reminder result for {}", task.postId(), error);
            }
        }
    }

    private static ReminderOutcome finishReminder(MinecraftServer server, State state, ServerPlayer player,
                                                   ReminderTask task, AutomaticCommentCandidate candidate,
                                                   SocialPolicyStore.Request request, SocialPolicyStore policy,
                                                   SpaceStore space, String text) throws IOException {
        var scope = request.scope();
        var maid = SpaceSubject.maid(task.maidId());
        if (!reminderEligible(server, state, player, task, candidate, request, policy, space)) {
            return ReminderOutcome.NOT_ELIGIBLE;
        }
        if (!policy.canDeliverSpaceInteraction(request, candidate.permission(), state.lifeClock.getAsLong())) {
            return ReminderOutcome.BUDGET;
        }
        if (text.isBlank() || "SKIP".equals(text.strip())) return ReminderOutcome.SKIPPED;
        var result = space.finishReminder(scope.owner(), task.postId(), maid, text);
        if (result == SpaceStore.MaidCommentResult.UNAVAILABLE) return ReminderOutcome.NOT_ELIGIBLE;
        if (result == SpaceStore.MaidCommentResult.PUBLISHED) notifyChange(server, false);
        return ReminderOutcome.REPLIED;
    }

    private static boolean reminderEligible(MinecraftServer server, State state, ServerPlayer player,
                                            ReminderTask task, AutomaticCommentCandidate candidate,
                                            SocialPolicyStore.Request request, SocialPolicyStore policy,
                                            SpaceStore space) throws IOException {
        var scope = request.scope();
        var tracked = candidate.tracked();
        var level = candidate.level();
        return isOnline(server, player) && player.getUUID().equals(scope.owner()) && player.serverLevel() == level
                && state.maids.get(task.maidId()) == tracked && tracked.entity().level() == level
                && server.getLevel(level.dimension()) == level
                && reminderCandidate(server, state, policy, scope).isPresent()
                && policy.channelPermission(scope, Channel.SPACE_INTERACTION).equals(candidate.permission())
                && (!space.isAutomaticReminder(scope.owner(), task.postId(), task.maidId())
                        || isMaidContact(server, scope.owner(), task.maidId()))
                && space.reminderTarget(scope.owner(), task.postId(), SpaceSubject.maid(task.maidId())).isPresent();
    }

    private static void sendMedia(ServerPlayer player, C2SSpacePacket packet, Optional<byte[]> media) {
        if (media.isEmpty()) {
            send(player, packet.exchange(), hidden());
            return;
        }
        byte[] bytes = media.get();
        send(player, packet.exchange(), new S2CSpacePacket.ImageStart(bytes.length));
        int count = PlayerImageMessageProtocol.chunkCount(bytes.length);
        for (int index = 0; index < count; index++) {
            send(player, packet.exchange(), new S2CSpacePacket.ImageChunk(index, SpaceImageTransfer.fragment(bytes, index)));
        }
        send(player, packet.exchange(), new S2CSpacePacket.ImageEnd());
    }

    /** Trusted maid tools pass the actual subject entity on the server thread. */
    public static Post publishMaid(MinecraftServer server, Entity maid, UUID draftId, String text, byte[] png)
            throws IOException {
        return publishMaid(server, maid, draftId, MaidSource.LEGACY, text, png);
    }

    /** Trusted source producers pass the live maid. Ownership is taken from the server world. */
    public static Post publishMaid(MinecraftServer server, Entity maid, UUID draftId, MaidSource source,
                                   String text, byte[] png) throws IOException {
        SpaceSubject operator = maidOperator(server, maid);
        if (source != MaidSource.LEGACY && !MaidSpacePublishing.isEligible(maid)) {
            throw new IllegalArgumentException("Expected a live maid with a server owner");
        }
        UUID owner = maid instanceof TamableAnimal animal ? animal.getOwnerUUID() : null;
        Post post = store(server, state(server)).publishMaid(operator, draftId, source, text, png,
                created -> recordMaidLifeEvent(server, maid, owner, operator.id(), Kind.SPACE_POST,
                        created.id().toString(), List.of(), created.images().stream()
                                .filter(image -> !image.sticker()).map(Image::sha256).toList()));
        notifyChange(server, false);
        return post;
    }

    /** A conversational tool may act only for its live maid and authenticated owner. */
    public static String publishFromMaidChat(ServerPlayer owner, TamableAnimal maid, String stableId,
                                            UUID request, String text, PostPhoto source, ArchiveTurnContext turn,
                                            boolean albumOnly, boolean alsoInAlbum, boolean latest) throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        if (activityScope(server, maid, owner.getUUID(), stableId) == null || !MaidSpacePublishing.hasPhone(maid)) {
            return "The active owner and maid could not be verified. Nothing was published.";
        }
        var subject = maidOperator(server, maid);
        var store = store(server, state(server));
        if ((albumOnly || alsoInAlbum) && !store.canPublishMaidPhoto(SpaceSubject.player(owner.getUUID()), subject, true)) {
            return "The owner has not enabled maid album publishing. Nothing was published.";
        }
        if (albumOnly) {
            if (source == null && turn.source() == ArchiveSource.ONLINE_PHONE_IMAGE) {
                if (!store.maidFileChatPhoto(subject, request, turn)) {
                    return "No available photo was filed from this private chat message.";
                }
                notifyChange(server, false);
                return "The photo was filed in your album for the owner only.";
            }
            if (source == null) source = store.latestMaidPhoto(subject, owner.getUUID()).orElse(null);
            if (source == null || !store.maidFilePhoto(subject, owner.getUUID(), request, source)) {
                return "There is no available photo from your own space to file in the album.";
            }
            notifyChange(server, false);
            return "The photo was filed in your album with its original space permissions.";
        }
        if (!socialPolicy(server).effective(new SocialPolicyStore.Scope(owner.getUUID(), stableId)).spacePost()) {
            return "Space posting is disabled. Nothing was published.";
        }
        if (latest) {
            source = store.latestMaidPhoto(subject, owner.getUUID()).orElse(null);
            if (source == null) return "There is no available photo from your own space. Nothing was published.";
        }
        var post = store.publishMaidFromConversation(subject, owner.getUUID(), request, text, source, alsoInAlbum);
        if (post.isEmpty()) return "No allowed photo or post content was available. Nothing was published.";
        notifyChange(server, false);
        return "Space post saved with ID " + post.get().id() + ".";
    }

    public enum AutonomousGroupNote {
        GROUP_ACTIVITY_UPDATE;

        String body() {
            return switch (this) {
                case GROUP_ACTIVITY_UPDATE -> "记录了一次群活动。";
            };
        }
    }

    /** Publishes a fixed owner-only note for a trusted server caller with a live source check. */
    public static Optional<UUID> publishAutonomousGroupNote(ServerPlayer owner, Entity maid, String stableMaidId,
                                                           UUID eventId, AutonomousGroupNote template,
                                                           BooleanSupplier sourceStillAllowed) throws IOException {
        if (owner == null || eventId == null || template == null || sourceStillAllowed == null) {
            return Optional.empty();
        }
        MinecraftServer server = owner.getServer();
        if (server == null || !server.isSameThread() || !isOnline(server, owner)
                || activityScope(server, maid, owner.getUUID(), stableMaidId) == null
                || !MaidSpacePublishing.hasPhone(maid)) return Optional.empty();

        UUID ownerId = owner.getUUID();
        State state = state(server);
        if (!ownerId.equals(state.owner(server, stableMaidId))) return Optional.empty();
        var policy = socialPolicy(server).effective(new SocialPolicyStore.Scope(ownerId, stableMaidId));
        if (!policy.social() || !policy.spacePost()) return Optional.empty();

        var space = store(server, state);
        var author = maidOperator(server, maid);
        if (!sourceStillAllowed.getAsBoolean()) return Optional.empty();
        return space.publishAutonomousGroupNote(author, ownerId, eventId, template,
                ignored -> send(owner, S2CSpacePacket.NOTICE, new S2CSpacePacket.Change(false))).map(Post::id);
    }

    /** A group command creates an owner-bound text post. */
    public static Post publishGroupText(ServerPlayer owner, Entity maid, String stableId, UUID receipt, String text)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        if (!isOnline(server, owner) || activityScope(server, maid, owner.getUUID(), stableId) == null
                || !MaidSpacePublishing.hasPhone(maid)) throw new SecurityException("Maid or owner unavailable");
        var policy = socialPolicy(server).effective(new SocialPolicyStore.Scope(owner.getUUID(), stableId));
        if (!policy.social() || !policy.spacePost()) throw new SecurityException("Social or space posting disabled");
        Post post = store(server, state(server)).publishGroupText(maidOperator(server, maid), owner.getUUID(), receipt, text);
        notifyChange(server, false);
        return post;
    }

    public static void publishPicnic(MinecraftServer server, Entity maid, SocialPolicyStore.Scope scope,
                                    UUID receipt, String text) throws IOException {
        if (activityScope(server, maid, scope.owner(), scope.maidId()) == null
                || !socialPolicy(server).effective(scope).spacePost() || !MaidSpacePublishing.hasPhone(maid)) return;
        store(server, state(server)).publishLifeDecision(maidOperator(server, maid), scope.owner(), receipt, text, null);
        notifyChange(server, false);
    }

    /** Receives an accepted phone text turn bound to the live maid and authenticated owner. */
    public static void onOwnerPhoneText(ServerPlayer owner, Entity maid, ArchiveTurnContext turn) {
        MinecraftServer server = owner.getServer();
        if (server == null || !server.isSameThread() || !isOnline(server, owner)
                || turn.source() != ArchiveSource.ONLINE_PHONE_TEXT || !owner.getUUID().equals(turn.ownerUuid())) {
            return;
        }
        var scope = activityScope(server, maid, turn.ownerUuid(), turn.maidStableId());
        if (scope == null) return;
        recordMaidLifeEvent(server, maid, scope.owner(), scope.maidId(), Kind.OWNER_MESSAGE, turn.playerMessageId());
    }

    /** The next accepted owner phone text answers the single open invitation in this private thread. */
    public static Optional<UUID> pendingOutingReply(ServerPlayer owner, Entity maid, String maidId) {
        MinecraftServer server = owner.getServer();
        if (server == null || !isOnline(server, owner)) return Optional.empty();
        var scope = activityScope(server, maid, owner.getUUID(), maidId);
        if (scope == null) return Optional.empty();
        try {
            long now = server.overworld().getGameTime();
            return activity(server, state(server)).replyTarget(scope, now)
                    .map(HomeOuting::id);
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not read open outing maid={} error={}", maidId, error.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public static void onOwnerOutingReply(ServerPlayer owner, Entity maid, ArchiveTurnContext turn, UUID episode) {
        MinecraftServer server = owner.getServer();
        if (server == null || !server.isSameThread() || !isOnline(server, owner)
                || turn.source() != ArchiveSource.ONLINE_PHONE_TEXT || !owner.getUUID().equals(turn.ownerUuid())) return;
        var scope = activityScope(server, maid, turn.ownerUuid(), turn.maidStableId());
        if (scope == null) return;
        try {
            activity(server, state(server)).recordOwnerReply(scope, episode, server.overworld().getGameTime())
                    .ifPresent(outing -> HuhuTalk.LOGGER.info(
                            "Autonomous outing result=responded maid={} owner={} episode={} observedTicks={}",
                            scope.maidId(), scope.owner(), outing.id(), outing.observedTicks()));
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not record owner outing reply maid={} error={}", scope.maidId(),
                    error.getClass().getSimpleName());
        }
    }

    /** Receives a verified arrival for a live Agent goal, measured from its persisted origin. */
    public static void onAgentArrival(ServerLevel level, UUID maidUuid, UUID owner, String stableId,
                                      String goalId, long horizontalDistanceSquared) {
        MinecraftServer server = level.getServer();
        if (!server.isSameThread()) return;
        Entity maid = level.getEntity(maidUuid);
        var scope = activityScope(server, maid, owner, stableId);
        if (scope == null) return;
        recordMaidLifeEvent(server, maid, owner, stableId, Kind.AGENT_ARRIVAL, goalId);
    }

    private static MaidSourceActivity.Scope activityScope(MinecraftServer server, Entity entity,
                                                          UUID owner, String stableId) {
        if (!server.isSameThread() || !MaidModPresence.isLoaded() || !(entity instanceof TamableAnimal maid)
                || !(maid instanceof StableIdProvider identity) || maid.getServer() != server
                || owner == null || !owner.equals(maid.getOwnerUUID()) || stableId == null
                || !stableId.equals(identity.getStableId()) || !MaidSpacePublishing.isEligible(maid)) return null;
        return new MaidSourceActivity.Scope(stableId, owner);
    }

    private static MaidSourceActivity activity(MinecraftServer server, State state) throws IOException {
        if (state.maidActivity == null) {
            state.maidActivity = new MaidSourceActivity(server.getWorldPath(LevelResource.ROOT));
        }
        return state.maidActivity;
    }

    private static MaidLifeStore life(MinecraftServer server, State state) throws IOException {
        if (state.maidLife == null) state.maidLife = new MaidLifeStore(server.getWorldPath(LevelResource.ROOT));
        return state.maidLife;
    }

    public static MaidAgreements privateAgreements(ServerPlayer owner, Entity maid, String stableId) {
        MinecraftServer server = owner.getServer();
        if (server == null || !isOnline(server, owner)
                || activityScope(server, maid, owner.getUUID(), stableId) == null) return null;
        return state(server).agreements();
    }

    public static SocialPolicyStore socialPolicy(MinecraftServer server) throws IOException {
        if (!server.isSameThread()) throw new IllegalStateException("Expected server thread");
        State state = state(server);
        if (state.socialPolicy == null) {
            state.socialPolicy = new SocialPolicyStore(server.getWorldPath(LevelResource.ROOT));
        }
        return state.socialPolicy;
    }

    /** Server-thread entry point shared by activity planning, live participation and return handling. */
    public static GroupActivityService groupActivities(MinecraftServer server) throws IOException {
        if (!server.isSameThread()) throw new IllegalStateException("Expected server thread");
        var state = state(server);
        if (state.groupActivities == null) {
            state.groupActivities = new GroupActivityService(server.getWorldPath(LevelResource.ROOT), socialPolicy(server),
                    () -> server.overworld().getGameTime(), scope -> {
                        var tracked = state.maids.get(scope.maidId());
                        if (tracked == null || activityScope(server, tracked.entity(), scope.owner(), scope.maidId()) == null) {
                            return Optional.empty();
                        }
                        return Optional.of(MaidSpacePublishing.observeGroupActivity(tracked.entity()));
                    });
        }
        return state.groupActivities;
    }

    public enum SourceStatus {
        AVAILABLE, MAID_UNAVAILABLE, LLM_DISABLED, SITE_MISSING, SITE_DISABLED, MODEL_MISSING, CREDENTIAL_MISSING
    }

    public record AutomaticSource(SourceStatus status, String provider, String model) {
        public static final int MAX_LABEL = 256;

        public static AutomaticSource unavailable(SourceStatus status) {
            return new AutomaticSource(status, "", "");
        }
    }

    public static AutomaticSource automaticSource(ServerPlayer player, String stableId) {
        var scope = ownedSocialMaid(player, stableId);
        if (scope.isEmpty()) return AutomaticSource.unavailable(SourceStatus.MAID_UNAVAILABLE);
        var server = authenticatedServer(player);
        var entity = state(server).maids.get(scope.get().maidId()).entity();
        if (entity.level() != player.level()) return AutomaticSource.unavailable(SourceStatus.MAID_UNAVAILABLE);
        return MaidSpacePublishing.automaticSource(server, scope.get().owner(), entity);
    }

    /** A stable ID is a lookup key only. The requester must still own the live maid. */
    public static Optional<SocialPolicyStore.Scope> ownedSocialMaid(ServerPlayer player, String stableId) {
        MinecraftServer server = authenticatedServer(player);
        TrackedMaid tracked = state(server).maids.get(stableId);
        if (tracked == null || activityScope(server, tracked.entity(), player.getUUID(), stableId) == null) {
            return Optional.empty();
        }
        return Optional.of(new SocialPolicyStore.Scope(player.getUUID(), stableId));
    }

    public static Map<String, Component> ownedSocialMaids(ServerPlayer player) {
        MinecraftServer server = authenticatedServer(player);
        Map<String, Component> owned = new java.util.TreeMap<>();
        state(server).maids.forEach((id, tracked) -> {
            if (activityScope(server, tracked.entity(), player.getUUID(), id) != null) {
                owned.put(id, tracked.entity().getDisplayName());
            }
        });
        return owned;
    }

    /** Records only opaque metadata from a trusted, current owner/maid event on the server thread. */
    public static void recordMaidLifeEvent(ServerLevel level, UUID maidUuid, UUID owner, String stableId,
                                           Kind kind, String reference) {
        MinecraftServer server = level.getServer();
        if (!server.isSameThread()) return;
        recordMaidLifeEvent(server, level.getEntity(maidUuid), owner, stableId, kind, reference);
    }

    public static void recordMaidLifeEvent(MinecraftServer server, Entity maid, UUID owner, String stableId,
                                           Kind kind, String reference) {
        recordMaidLifeEvent(server, maid, owner, stableId, kind, reference, List.of(), List.of());
    }

    public static void recordMaidWorkOutput(ServerLevel level, UUID maidUuid, UUID owner, String stableId,
                                           Kind kind, String reference, List<MaidLifeFacts.ItemCount> outputs) {
        MinecraftServer server = level.getServer();
        if (!server.isSameThread()) return;
        Entity maid = level.getEntity(maidUuid);
        recordMaidLifeEvent(server, maid, owner, stableId, kind, reference, outputs, List.of());
        if (activityScope(server, maid, owner, stableId) != null && !outputs.isEmpty()) {
            state(server).agreements().recordWork(server, owner, maidUuid, stableId, kind + "/" + reference, outputs);
        }
    }

    public static void recordMaidArchiveImage(MinecraftServer server, Entity maid, UUID owner, String stableId,
                                            String messageId, String sha256) {
        recordMaidLifeEvent(server, maid, owner, stableId, Kind.OWNER_IMAGE, messageId, List.of(), List.of(sha256));
    }

    private static void recordMaidLifeEvent(MinecraftServer server, Entity maid, UUID owner, String stableId,
                                            Kind kind, String reference, List<MaidLifeFacts.ItemCount> outputs,
                                            List<String> photos) {
        var scope = activityScope(server, maid, owner, stableId);
        if (scope == null) return;
        Audience audience = kind == Kind.SPACE_POST ? Audience.SPACE_POLICY : Audience.OWNER_ONLY;
        long tick = server.overworld().getGameTime();
        try {
            var archive = life(server, state(server));
            boolean reply = kind == Kind.OWNER_MESSAGE || kind == Kind.OWNER_IMAGE;
            boolean duplicate = reply && archive.profile(scope.owner(), scope.maidId(), tick, MaidSourceActivity.POLL_TICKS)
                    .map(profile -> profile.recentEvents().stream().anyMatch(event -> event.kind() == kind
                            && java.util.Objects.equals(event.reference(), reference))).orElse(false);
            archive.record(scope.owner(), scope.maidId(),
                    new MaidLifeProfile.Event(kind, audience, reference, tick), outputs,
                    photos.stream().map(hash -> new MaidLifeFacts.Photo(kind.source(), audience, reference, hash, tick))
                            .toList());
            State state = state(server);
            if (reply && !duplicate) {
                if (state.privateDirector == null) state.privateDirector = new PrivateDirector(socialPolicy(server));
                state.privateDirector.replied(scope.owner(), state.lifeClock.getAsLong());
            }
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not record maid life metadata", failure);
        }
    }

    public static void recordStorageTransfer(MinecraftServer server, Entity maid, UUID owner, String stableId,
                                             MaidStorageTasks.Target target,
                                             Map<String, MaidStorageTasks.Transfer> transfers) {
        var scope = activityScope(server, maid, owner, stableId);
        if (scope == null) return;
        try {
            life(server, state(server)).observeStorage(new SocialPolicyStore.Scope(owner, stableId),
                    target, transfers, server.overworld().getGameTime());
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not record storage transfer for maid {}", stableId, error);
        }
    }

    public static Optional<MaidLifeProfile> maidLifeProfile(ServerPlayer owner, Entity maid, String stableId)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        var scope = activityScope(server, maid, owner.getUUID(), stableId);
        return scope == null ? Optional.empty() : life(server, state(server)).profile(scope.owner(), scope.maidId(),
                server.overworld().getGameTime(), MaidSourceActivity.POLL_TICKS);
    }

    public static Optional<MaidLifeFacts.Batch> pendingLifeFacts(ServerPlayer owner, Entity maid, String stableId)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        if (!isOnline(server, owner) || activityScope(server, maid, owner.getUUID(), stableId) == null) {
            return Optional.empty();
        }
        return life(server, state(server)).pending(new SocialPolicyStore.Scope(owner.getUUID(), stableId));
    }

    /** Call only when the sender is ready to dispatch. The claim consumes the batch, including silent decisions. */
    public static Optional<MaidLifeFacts.Claim> claimLifeFacts(ServerPlayer owner, Entity maid, String stableId,
                                                             UUID batchId) throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        if (!isOnline(server, owner) || activityScope(server, maid, owner.getUUID(), stableId) == null) {
            return Optional.empty();
        }
        return life(server, state(server)).claim(new SocialPolicyStore.Scope(owner.getUUID(), stableId),
                batchId, System.currentTimeMillis(), socialPolicy(server));
    }

    public static Optional<HomeOuting> latestHomeOuting(ServerPlayer owner, Entity maid, String stableId)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        var scope = activityScope(server, maid, owner.getUUID(), stableId);
        return scope == null ? Optional.empty() : activity(server, state(server)).latestOuting(scope);
    }

    public static List<HomeOuting> recentHomeOutings(ServerPlayer owner, Entity maid, String stableId)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        var scope = activityScope(server, maid, owner.getUUID(), stableId);
        return scope == null ? List.of() : activity(server, state(server)).recentOutings(scope);
    }

    public static Optional<HomeOuting> homeOutingCandidate(ServerPlayer owner, Entity maid, String stableId)
            throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        var scope = activityScope(server, maid, owner.getUUID(), stableId);
        State state = state(server);
        if (scope == null) return Optional.empty();
        return activity(server, state).candidate(scope, server.overworld().getGameTime(),
                MaidSpacePublishing.observedHome(maid));
    }

    /** Updates an existing owner-scoped episode; the autonomous sender alone can mark it shared. */
    public static boolean markHomeOuting(ServerPlayer owner, Entity maid, String stableId, UUID id,
                                         HomeOuting.Update update) throws IOException {
        MinecraftServer server = authenticatedServer(owner);
        var scope = activityScope(server, maid, owner.getUUID(), stableId);
        if (scope == null || id == null || update == null) return false;
        State state = state(server);
        if (update == HomeOuting.Update.SHARED) return false;
        return activity(server, state).markOuting(scope, id, update, server.overworld().getGameTime(),
                MaidSpacePublishing.observedHome(maid));
    }

    public static PrivacySettings privacySettings(ServerPlayer player) throws IOException {
        MinecraftServer server = authenticatedServer(player);
        return store(server, state(server)).privacySettings(player.getUUID());
    }

    public static Optional<MaidVisibility> explicitMaidVisibility(ServerPlayer player, SpaceSubject maid)
            throws IOException {
        MinecraftServer server = authenticatedServer(player);
        return store(server, state(server)).explicitMaidVisibility(SpaceSubject.player(player.getUUID()), maid);
    }

    public static PrivacySettings setMaidTopicVisibility(ServerPlayer player, MaidTopicVisibility visibility)
            throws IOException {
        return updatePrivacySettings(player, current -> new PrivacySettings(visibility, current.maidFeed(),
                current.playerFeed()));
    }

    public static PrivacySettings setMaidFeedPreference(ServerPlayer player, MaidFeedPreference preference)
            throws IOException {
        return updatePrivacySettings(player, current -> new PrivacySettings(current.maidTopics(), preference,
                current.playerFeed()));
    }

    public static PrivacySettings setPlayerFeedPreference(ServerPlayer player, PlayerFeedPreference preference)
            throws IOException {
        return updatePrivacySettings(player, current -> new PrivacySettings(current.maidTopics(), current.maidFeed(),
                preference));
    }

    private static PrivacySettings updatePrivacySettings(ServerPlayer player, UnaryOperator<PrivacySettings> update)
            throws IOException {
        MinecraftServer server = authenticatedServer(player);
        State state = state(server);
        var change = store(server, state).updatePrivacySettings(player.getUUID(), update);
        if (change.previous().maidTopics() != change.saved().maidTopics()) {
            notifyChange(server, true);
        } else if (!change.previous().equals(change.saved())) {
            invalidateViews(state, player);
        }
        return change.saved();
    }

    private static S2CSpacePacket.Result contactPrivacy(MinecraftServer server, State state, ServerPlayer player,
                                                       UUID contact, ContactPrivacy requested) throws IOException {
        UUID owner = player.getUUID();
        if (owner.equals(contact) || !knownContact(server, owner, contact)) return hidden();
        SpaceStore store = store(server, state);
        if (requested == null) {
            return new S2CSpacePacket.ContactPreferences(store.contactPrivacy(owner, contact));
        }
        ContactPrivacy previous = store.setContactPrivacy(owner, contact, requested);
        if (previous.hideFromFeed() != requested.hideFromFeed()) invalidateViews(state, player);
        if (previous.denyAccess() != requested.denyAccess()) {
            var reader = server.getPlayerList().getPlayer(contact);
            if (reader != null) invalidateViews(state, reader);
        }
        return new S2CSpacePacket.ContactPreferences(requested);
    }

    private static boolean knownContact(MinecraftServer server, UUID owner, UUID contact) throws IOException {
        return server.getPlayerList().getPlayer(contact) != null
                || server.getProfileCache().get(contact).isPresent()
                || PlayerContactBook.get(server).list(new PlayerIdentity(owner)).containsKey(new PlayerIdentity(contact))
                || new PlayerTextMessageStore(server.getWorldPath(LevelResource.ROOT)).hasConversation(owner, contact);
    }

    private static void invalidateViews(State state, ServerPlayer player) {
        state.uploads.remove(player);
        send(player, S2CSpacePacket.NOTICE, new S2CSpacePacket.Change(true));
    }

    private static MinecraftServer authenticatedServer(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        if (server == null || !server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) {
            throw new IllegalArgumentException("Expected the authenticated player on its server thread");
        }
        return server;
    }

    /** The actor can update only its own space. Callers must use the verified tool-session entity. */
    public static void setMaidVisibility(MinecraftServer server, Entity maid, MaidVisibilityChange change)
            throws IOException {
        SpaceSubject operator = maidOperator(server, maid);
        if (!store(server, state(server)).setMaidVisibility(operator, operator, change)) {
            throw new IllegalStateException("Verified maid could not manage its space");
        }
        notifyChange(server, change != MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
    }

    /** Reads only text the verified session maid can currently see. */
    public static Optional<SpaceStore.MaidCommentTarget> maidCommentTarget(MinecraftServer server, Entity maid,
                                                                          UUID postId) throws IOException {
        SpaceSubject operator = maidOperator(server, maid);
        return store(server, state(server)).maidCommentTarget(operator, postId);
    }

    /** Rechecks visibility at write time and signals the existing timeline and detail refresh. */
    public static SpaceStore.MaidCommentResult addMaidComment(MinecraftServer server, Entity maid,
                                                             UUID postId, String text) throws IOException {
        SpaceSubject operator = maidOperator(server, maid);
        var state = state(server);
        var result = store(server, state).addMaidComment(operator, postId, text,
                comment -> onCommentWritten(server, state, postId, comment));
        if (result == SpaceStore.MaidCommentResult.PUBLISHED) notifyChange(server, false);
        return result;
    }

    public static List<Post> sharedMaidPosts(
            ServerPlayer owner, TamableAnimal maid, String excerpt, boolean ownerOnly, int limit) throws IOException {
        var server = authenticatedServer(owner);
        if (!maid.isOwnedBy(owner)) return List.of();
        return store(server, state(server)).sharedMaidPosts(owner.getUUID(), maidOperator(server, maid),
                excerpt, ownerOnly, limit);
    }

    public static Optional<SpaceStore.MaidCommentTarget> requestedMaidCommentTarget(
            ServerPlayer owner, TamableAnimal maid, UUID postId) throws IOException {
        var server = authenticatedServer(owner);
        if (!maid.isOwnedBy(owner)) return Optional.empty();
        return store(server, state(server)).requestedMaidCommentTarget(owner.getUUID(), maidOperator(server, maid), postId);
    }

    public static SpaceStore.MaidCommentResult addRequestedMaidComment(
            ServerPlayer owner, TamableAnimal maid, UUID postId, String text) throws IOException {
        var server = authenticatedServer(owner);
        if (!maid.isOwnedBy(owner)) return SpaceStore.MaidCommentResult.UNAVAILABLE;
        var state = state(server);
        var result = store(server, state).addRequestedMaidComment(owner.getUUID(), maidOperator(server, maid),
                postId, text, comment -> onCommentWritten(server, state, postId, comment));
        if (result == SpaceStore.MaidCommentResult.PUBLISHED) notifyChange(server, false);
        return result;
    }

    public static List<SpaceStore.MaidReplyTarget> findRequestedMaidReplies(
            ServerPlayer owner, TamableAnimal maid, UUID postId, String quote) throws IOException {
        var server = authenticatedServer(owner);
        if (!maid.isOwnedBy(owner)) return List.of();
        return store(server, state(server)).findSharedReplies(owner.getUUID(), maidOperator(server, maid), postId, quote);
    }

    public static SpaceStore.MaidCommentResult addRequestedMaidReply(
            ServerPlayer owner, TamableAnimal maid, UUID postId, UUID commentId, String text) throws IOException {
        var server = authenticatedServer(owner);
        if (!maid.isOwnedBy(owner)) return SpaceStore.MaidCommentResult.UNAVAILABLE;
        var state = state(server);
        var result = store(server, state).addRequestedMaidReply(owner.getUUID(), maidOperator(server, maid),
                postId, commentId, text, comment -> onCommentWritten(server, state, postId, comment));
        if (result == SpaceStore.MaidCommentResult.PUBLISHED) notifyChange(server, false);
        return result;
    }

    private static SpaceSubject maidOperator(MinecraftServer server, Entity maid) {
        if (!server.isSameThread() || !MaidModPresence.isLoaded() || maid.getServer() != server
                || !maid.isAlive() || !(maid instanceof TamableAnimal) || !(maid instanceof StableIdProvider identity)) {
            throw new IllegalArgumentException("Expected a live server maid");
        }
        return SpaceSubject.maid(identity.getStableId());
    }

    private static SpaceStore store(MinecraftServer server, State state) {
        return new SpaceStore(server.getWorldPath(LevelResource.ROOT), maid -> state.owner(server, maid))
                .onMaidPublication(post -> {
                    UUID owner = state.owner(server, post.author().id());
                    if (owner != null) queueSmartInteraction(server, state, owner, null, post.id(), null, null);
                });
    }

    /** Uses the same relationship and contact privacy as the space audience controls. */
    public static boolean allowsPrivateGroupAudience(MinecraftServer server, UUID owner, UUID listener,
                                                     boolean friendsOnly) throws IOException {
        if (owner.equals(listener)) return true;
        return store(server, state(server)).allowsPrivateGroupAudience(owner, listener, friendsOnly);
    }

    private static <T> S2CSpacePacket.Result visible(Optional<T> value, Function<T, S2CSpacePacket.Result> result) {
        return value.isPresent() ? result.apply(value.get()) : hidden();
    }

    private static S2CSpacePacket.Failure hidden() {
        return new S2CSpacePacket.Failure(ErrorCode.NOT_FOUND);
    }

    private static void fail(ServerPlayer player, C2SSpacePacket packet, ErrorCode code) {
        send(player, packet.exchange(), new S2CSpacePacket.Failure(code));
    }

    private static void notifyChange(MinecraftServer server, boolean discard) {
        if (discard) state(server).uploads.clear();
        var notice = new S2CSpacePacket.Change(discard);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            send(player, S2CSpacePacket.NOTICE, notice);
        }
    }

    private static boolean supports(ServerPlayer player) {
        return NetworkRegistry.hasChannel(player.connection, S2CSpacePacket.TYPE.id());
    }

    private static void send(ServerPlayer player, UUID exchange, S2CSpacePacket.Result result) {
        if (supports(player)) PacketDistributor.sendToPlayer(player, new S2CSpacePacket(exchange, result));
    }

    private static ResourceLocation dimension(ServerPlayer player) {
        return player.level().dimension().location();
    }

    private static boolean expired(Upload upload, long now) {
        return now - upload.started >= UPLOAD_EXPIRY;
    }

    public static void tick(MinecraftServer server) {
        if (MaidModPresence.isLoaded() && server.getTickCount() % 5 == 0) {
            try {
                var groupActivities = groupActivities(server);
                if (server.getTickCount() % 20 == 0) groupActivities.reconcile();
                GroupPicnic.tick(server, groupActivities);
                GroupMining.tick(server, groupActivities);
            } catch (IOException error) {
                HuhuTalk.LOGGER.warn("Could not advance group activities", error);
            }
        }
        State state = MaidModPresence.isLoaded() ? state(server) : STATES.get(server);
        if (state == null) return;
        long now = System.nanoTime();
        state.uploads.entrySet().removeIf(entry -> expired(entry.getValue(), now));
        boolean ownerChanged = state.invalidateOwners;
        state.invalidateOwners = false;
        Iterator<TamableAnimal> unidentified = state.unidentified.keySet().iterator();
        while (unidentified.hasNext()) {
            TamableAnimal entity = unidentified.next();
            String id = state.unidentified.get(entity).getStableId();
            if (id != null) {
                unidentified.remove();
                ownerChanged |= track(state, id, entity);
            }
        }
        for (var entry : state.maids.entrySet()) {
            TrackedMaid maid = entry.getValue();
            if (state.groupActivities != null && server.getTickCount() % 20 == 0) {
                GroupPicnic.recoverSavedMovement(state.groupActivities, maid.entity());
            }
            UUID owner = maid.entity().getOwnerUUID();
            if (!Objects.equals(owner, maid.owner())) {
                forgetMaidObservation(state, entry.getKey());
                entry.setValue(new TrackedMaid(maid.entity(), owner));
                ownerChanged = true;
            }
        }
        if (ownerChanged) notifyChange(server, true);
        if (MaidModPresence.isLoaded()) {
            tickRandomLikes(server, state);
            if (server.getTickCount() % 5 == 0) tickReminders(server, state);
        }
        tickAutomaticComments(server, state);
        tickMaidLife(server);
        if (!state.maids.isEmpty() && server.getTickCount() % NEWS_POLL_TICKS == 0
                && MaidModPresence.isLoaded()) {
            tickMaidNews(server, state);
        }
    }

    private static void onCommentWritten(MinecraftServer server, State state, UUID postId,
                                         SpaceModels.Comment comment) {
        if (!MaidModPresence.isLoaded()) return;
        try {
            var space = store(server, state);
            var recipient = space.automaticReplyRecipient(postId, comment).orElse(null);
            UUID threadOwner = recipient == null ? space.smartOwner(postId, comment.author()).orElse(null)
                    : state.owner(server, recipient.id());
            if (threadOwner != null && playerParticipation(server, threadOwner, true).mode() == ParticipationMode.SMART) {
                queueSmartInteraction(server, state, threadOwner, null, postId, comment.id(), recipient);
                return;
            }
            if (recipient == null) return;
            var tracked = state.maids.get(recipient.id());
            if (tracked == null) return;
            UUID ownerId = tracked.entity().getOwnerUUID();
            if (ownerId == null) return;
            queueAutomaticInteraction(server, state, ownerId, null,
                    new AutomaticInteraction(postId, comment.id(), recipient));
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not select the recipient for space comment {}", comment.id(), failure);
        }
    }

    private static SpaceParticipationSettings.Timing interactionTiming(MinecraftServer server, UUID owner) {
        try {
            return SpaceParticipationSettings.readTiming(server.getWorldPath(LevelResource.ROOT), owner);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not read space interaction timing for {}; using defaults", owner, failure);
            return SpaceParticipationSettings.DEFAULT_TIMING;
        }
    }

    private static void queueSmartInteraction(MinecraftServer server, State state, UUID owner, ServerPlayer publisher,
                                              UUID postId, UUID replyId, SpaceSubject recipient) {
        if (!MaidModPresence.isLoaded() || playerParticipation(server, owner, true).mode() != ParticipationMode.SMART) return;
        queueAutomaticInteraction(server, state, owner, publisher,
                new AutomaticInteraction(postId, replyId, recipient, new SmartOpportunity(
                        state.lifeClock.getAsLong(), false)));
    }

    private static void queueAutomaticInteraction(MinecraftServer server, State state, UUID ownerId,
                                                  ServerPlayer publisher, AutomaticInteraction event) {
        if (event.sameTrigger(state.activeAutoComment)
                || state.autoComments.keySet().stream().anyMatch(event::sameTrigger)
                || state.autoComments.size() + (state.activeAutoComment == null ? 0 : 1) >= MAX_PENDING_AUTO_COMMENTS) return;
        try {
            var policy = socialPolicy(server);
            var allowed = policy.effectiveOwner(ownerId);
            long now = state.lifeClock.getAsLong();
            if (!allowed.spaceComment() || (event.replying() && !allowed.spaceReply())) return;
            if (!policy.hasBudgetForNewRequest(now)) {
                logAutomaticInteraction(event, "budget_denied");
                return;
            }
            var permissions = new LinkedHashMap<String, SocialPolicyStore.OutingPermission>();
            var candidates = event.replying() && event.smart() == null ? List.of(event.recipient().id())
                    : state.maids.keySet().stream().sorted().toList();
            for (String id : candidates) {
                var maid = state.maids.get(id).entity();
                var scope = new SocialPolicyStore.Scope(ownerId, id);
                var effective = policy.effective(scope);
                if (!ownerId.equals(maid.getOwnerUUID()) || !MaidSpacePublishing.hasPhone(maid)
                        || !effective.spaceComment() || (event.replying() && !effective.spaceReply())) continue;
                permissions.put(id, policy.channelPermission(scope, Channel.SPACE_INTERACTION));
            }
            if (!permissions.isEmpty()) {
                var timing = interactionTiming(server, ownerId);
                now = state.lifeClock.getAsLong();
                state.autoComments.put(event, new QueuedInteraction(ownerId, publisher, permissions, now,
                        now + 1_000L * timing.firstSeconds(), timing.intervalSeconds()));
            }
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not queue automatic space interaction for {}", event.reference(), failure);
        }
    }

    private static void tickAutomaticComments(MinecraftServer server, State state) {
        if (state.activeAutoComment != null || state.autoComments.isEmpty()) return;
        long tickNow = state.lifeClock.getAsLong();
        var queued = removeDueInteraction(state.autoComments, tickNow);
        if (queued == null) return;
        var event = queued.getKey();
        var publisher = queued.getValue().publisher();
        if (publisher != null && !isOnline(server, publisher)) return;
        if (event.smart() == null && !event.replying() && publisher == null) return;
        try {
            var policy = socialPolicy(server);
            var ownerId = queued.getValue().ownerId();
            long now = state.lifeClock.getAsLong();
            if (!policy.hasBudgetForNewRequest(now)) {
                logAutomaticInteraction(event, "budget_denied");
                return;
            }
            long openedAt = event.smart() == null ? queued.getValue().queuedAt() : event.smart().openedAt();
            if (now - openedAt >= TimeUnit.MINUTES.toMillis(2)) {
                logAutomaticInteraction(event, "queue_expired");
                return;
            }
            Map<SpaceSubject, AutomaticCommentCandidate> candidates = new LinkedHashMap<>();
            for (var saved : queued.getValue().permissions().entrySet()) {
                String id = saved.getKey();
                var scope = new SocialPolicyStore.Scope(ownerId, id);
                var tracked = state.maids.get(id);
                if (tracked == null || !policy.canDeliver(scope, Channel.SPACE_INTERACTION, saved.getValue())) continue;
                var maid = tracked.entity();
                if (!(maid.level() instanceof ServerLevel level)) continue;
                if (event.smart() == null && event.replying() && (policy.spaceReplyCoolingDown(scope, now)
                        || MaidSpacePublishing.spaceReplyBusy(server, ownerId, maid, id))) {
                    state.autoComments.put(event, queued.getValue());
                    return;
                }
                var model = MaidSpacePublishing.automaticCommentModel(server, ownerId, maid);
                if (model.isEmpty()) continue;
                var identity = maidOperator(server, maid);
                if (identity.id().equals(id)) {
                    candidates.put(identity, new AutomaticCommentCandidate(tracked, level, model.get(), saved.getValue()));
                }
            }
            if (event.smart() != null) {
                startSmartInteraction(server, state, policy, queued.getValue(), event, candidates, now);
                return;
            }
            if (event.replying() && candidates.isEmpty()) {
                logAutomaticInteraction(event, "no_eligible_candidate");
                return;
            }
            var space = store(server, state);
            SpaceStore.AutomaticCommentClaim claim = null;
            SpaceSubject maid;
            String input;
            SocialPolicyStore.Reservation reservation;
            if (event.replying()) {
                maid = candidates.keySet().iterator().next();
                var target = space.automaticReplyTarget(ownerId, event.postId(), event.replyId(), maid).orElse(null);
                if (target == null) return;
                input = MaidSpacePublishing.replyContext(candidates.get(maid).tracked().entity(), target);
                reservation = policy.reserveSpaceInteraction(new SocialPolicyStore.Scope(ownerId, maid.id()),
                        event.stage(), event.reference(), 1, now, candidates.get(maid).model().tracksDispatch());
            } else {
                // Keep the admission check and reservation on the same policy snapshot.
                synchronized (policy) {
                    if (!automaticCommentBudget(server, state, policy, ownerId, now)) return;
                    claim = space.claimAutomaticComment(ownerId, event.postId(), List.copyOf(candidates.keySet()),
                            next -> policy.spaceInteractionReady(new SocialPolicyStore.Scope(ownerId, next.maid().id()),
                                    event.stage(), event.reference(), next.attempt(), now)).orElse(null);
                    if (claim == null) return;
                    maid = claim.maid();
                    reservation = policy.reserveSpaceInteraction(new SocialPolicyStore.Scope(ownerId, maid.id()),
                            event.stage(), event.reference(), claim.attempt(), now, candidates.get(maid).model().tracksDispatch());
                }
                input = claim.text();
            }
            if (reservation.request() == null) {
                logAutomaticInteraction(event, reservation.admission().name());
                return;
            }
            dispatchAutomaticInteraction(server, state, policy, queued.getValue(), event, candidates.get(maid),
                    reservation.request(), claim, input);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not start automatic space interaction for {}", event.reference(), failure);
        }
    }

    private static void startSmartInteraction(MinecraftServer server, State state, SocialPolicyStore policy,
                                              QueuedInteraction queued, AutomaticInteraction event,
                                              Map<SpaceSubject, AutomaticCommentCandidate> candidates, long now)
            throws IOException {
        UUID owner = queued.ownerId();
        if (playerParticipation(server, owner, true).mode() != ParticipationMode.SMART) return;
        var space = store(server, state);
        var threads = space.smartThreads(owner, List.copyOf(candidates.keySet()), event.postId(), event.replyId(), !event.replying());
        var visible = new LinkedHashMap<SpaceSubject, SpaceStore.SmartThread>();
        var available = new ArrayList<SpaceSubject>();
        for (var entry : candidates.entrySet()) {
            var actor = entry.getKey();
            var view = threads.get(actor);
            if (view == null) continue;
            visible.put(actor, view);
            if (!event.replying() && view.alreadyCommented()) continue;
            var trigger = view.comments().stream().filter(row -> row.id().equals(event.replyId())).findFirst().orElse(null);
            if (trigger != null && trigger.author().equals(actor)) continue;
            var scope = new SocialPolicyStore.Scope(owner, actor.id());
            if (policy.spaceInteractionReady(scope, event.stage(), event.reference(), 1, now)
                    && (!event.replying() || !MaidSpacePublishing.spaceReplyBusy(
                            server, owner, entry.getValue().tracked().entity(), actor.id()))) {
                available.add(actor);
            }
        }
        boolean firstComment = !event.replying() && event.recipient() == null && !event.smart().continuation();
        SpaceFeed rotation = null;
        SpaceSubject selected;
        if (firstComment) {
            state.spaceSuggestions.entrySet().removeIf(entry -> now < entry.getValue().time()
                    || now - entry.getValue().time() >= 120_000L);
            var suggestion = state.spaceSuggestions.remove(event.postId());
            var suggested = suggestion != null && owner.equals(suggestion.owner()) ? suggestion.ids() : List.<String>of();
            rotation = state.feeds.computeIfAbsent(owner, id -> {
                var created = new SpaceFeed(state.lifeClock, now);
                policy.lastSpaceAttempt(id).ifPresent(created.director::restoreAttempt);
                return created;
            });
            var eligible = available.stream().filter(actor -> !actor.equals(visible.get(actor).post().author())).toList();
            var chosen = rotation.director.chooseCommenters(eligible.stream().map(SpaceSubject::id).toList(), suggested, 1);
            selected = chosen.isEmpty() ? null : eligible.stream().filter(actor -> actor.id().equals(chosen.getFirst())).findFirst().orElse(null);
        } else {
            selected = event.recipient() == null ? available.stream().findFirst().orElse(null) : event.recipient();
        }
        if (selected == null || !visible.containsKey(selected)) return;
        if (!available.contains(selected)) {
            var scope = new SocialPolicyStore.Scope(owner, selected.id());
            if (event.replying() && (policy.spaceReplyCoolingDown(scope, now)
                    || MaidSpacePublishing.spaceReplyBusy(server, owner, candidates.get(selected).tracked().entity(), selected.id()))) {
                state.autoComments.put(event, queued.afterAttempt(now + 1000));
            }
            return;
        }
        var view = visible.get(selected);
        var scope = new SocialPolicyStore.Scope(owner, selected.id());
        var candidate = candidates.get(selected);
        SocialPolicyStore.Request request;
        synchronized (policy) {
            if ((firstComment || event.smart().continuation())
                    && !automaticCommentBudget(server, state, policy, owner, now)) return;
            if (!event.smart().continuation() && !space.claimSmartOpportunity(
                    owner, selected, event.postId(), event.replyId())) return;
            request = policy.reserveSpaceInteraction(scope, event.stage(), event.reference(), 1,
                    now, candidate.model().tracksDispatch()).request();
        }
        if (request == null) return;
        if (firstComment) rotation.director.recordCommentAttempt(selected.id());

        var otherActors = new LinkedHashMap<String, String>();
        for (var actor : visible.keySet()) {
            if (!actor.equals(selected)) {
                otherActors.put(actor.id(), reminderName(candidates.get(actor).tracked().entity().getDisplayName()));
            }
        }
        var maid = candidate.tracked().entity();
        var current = MaidSpacePublishing.observeGroupActivity(maid);
        var ids = view.comments().stream().map(SpaceModels.Comment::id).collect(java.util.stream.Collectors.toSet());
        var messages = view.comments().stream().map(row -> {
            var senderRole = com.huhutalk.core.social.GroupChatIdentityProjection.role(
                    row.author().kind() == SpaceSubject.Kind.PLAYER, row.author().equals(selected));
            return Map.of("comment", row, "speaker", senderRole, "name", smartName(server, state, row.author()));
        }).toList();
        var prompt = new com.google.gson.Gson().toJson(Map.of(
                "post", Map.of("id", view.post().id(), "author", view.post().author(),
                        "name", smartName(server, state, view.post().author()), "text", view.post().text(),
                        "imageCount", view.post().images().size()),
                "self", Map.of("id", selected.id(), "name", reminderName(maid.getDisplayName()), "role",
                        com.huhutalk.integration.maid.MaidSocialModel.roleTemplate(maid).orElse(""),
                        "taskMode", current.taskId(), "schedule", current.schedule(),
                        "followingOwner", current.followingOwner(), "capabilities", policy.activityPermissions(scope)),
                "comments", messages, "candidates", otherActors,
                "allowedAction", event.replying() ? "reply" : "comment", "triggerComment", event.replyId() == null ? "" : event.replyId().toString()));

        state.activeAutoComment = event;
        SpaceSendEligibility eligible = () -> {
            if (!event.equals(state.activeAutoComment)
                    || playerParticipation(server, owner, true).mode() != ParticipationMode.SMART
                    || state.lifeClock.getAsLong() - event.smart().openedAt() >= TimeUnit.MINUTES.toMillis(2)
                    || !automaticInteractionEligible(server, state, queued.publisher(), event, candidate, request)) return false;
            var latest = space.smartThreads(owner, List.copyOf(visible.keySet()), event.postId(), event.replyId(), !event.replying());
            for (var actor : visible.keySet()) {
                var other = candidates.get(actor);
                var otherScope = new SocialPolicyStore.Scope(owner, actor.id());
                if (state.maids.get(actor.id()) != other.tracked()
                        || !owner.equals(other.tracked().entity().getOwnerUUID())
                        || !policy.canDeliver(otherScope, Channel.SPACE_INTERACTION, other.permission())
                        || !latest.containsKey(actor)) return false;
            }
            var selectedThread = latest.get(selected);
            return selectedThread != null && selectedThread.comments().stream().map(SpaceModels.Comment::id)
                    .collect(java.util.stream.Collectors.toSet()).containsAll(ids);
        };
        var observer = spaceDispatchObserver(server, state, policy, candidate, request, eligible);
        try {
            if (state.spaceRequestTrace != null) state.spaceRequestTrace.accept(request, prompt);
            candidate.model().smartRequest(prompt, observer).whenCompleteAsync((reply, failure) -> {
                if (STATES.get(server) != state || !event.equals(state.activeAutoComment)) return;
                try {
                    if (state.spaceResponseTrace != null) state.spaceResponseTrace.accept(request, reply);
                    if (failure != null || reply == null) {
                        policy.settle(request.id(), Status.UNKNOWN, "no_callback", null, null);
                        return;
                    }
                    if (reply.status() != Status.SUCCEEDED) {
                        policy.settle(request.id(), reply.status(), reply.result(), reply.usage(), null);
                        return;
                    }
                    if (!eligible.isCurrent() || !policy.canDeliverSpaceInteraction(
                            request, candidate.permission(), state.lifeClock.getAsLong())) {
                        policy.settle(request.id(), Status.FAILED, "eligibility_changed", reply.usage(), null);
                        return;
                    }
                    var decision = SpaceInteractionDecision.decode(reply.text(), event.replyId(), ids, otherActors.keySet());
                    // A response cannot change the permission or the ledger stage already reserved.
                    if (decision == null || decision.text() != null
                            && (decision.replyTo() != null) != event.replying()) {
                        policy.settle(request.id(), Status.FAILED, "invalid_response", reply.usage(), null);
                        return;
                    }
                    UUID nextTarget = event.replyId();
                    String result = decision.nextMaid() == null ? "silent" : "social_pass";
                    if (decision.text() != null) {
                        var written = space.writeSmartComment(owner, selected, event.postId(), event.replyId(), decision);
                        if (written.isEmpty()) {
                            policy.settle(request.id(), Status.FAILED, "eligibility_or_duplicate", reply.usage(), null);
                            return;
                        }
                        nextTarget = written.get().id();
                        result = decision.replyTo() == null ? "space_comment" : "space_reply";
                        notifyChange(server, false);
                    }
                    boolean settled = policy.settle(request.id(), Status.SUCCEEDED, result, reply.usage(), null);
                    if (settled && decision.nextMaid() != null) {
                        var next = new AutomaticInteraction(event.postId(), nextTarget, SpaceSubject.maid(decision.nextMaid()),
                                new SmartOpportunity(event.smart().openedAt(), true));
                        state.autoComments.putIfAbsent(next, queued.afterAttempt(state.lifeClock.getAsLong()));
                    }
                } catch (IOException | RuntimeException error) {
                    HuhuTalk.LOGGER.warn("Could not finish smart space interaction {}", request.id(), error);
                    try {
                        policy.settle(request.id(), Status.UNKNOWN, "delivery_or_receipt_error",
                                reply == null ? null : reply.usage(), null);
                    } catch (IOException receiptError) {
                        HuhuTalk.LOGGER.warn("Could not settle smart space interaction {}", request.id(), receiptError);
                    }
                } finally {
                    state.activeAutoComment = null;
                }
            }, server);
        } catch (RuntimeException failure) {
            state.activeAutoComment = null;
            policy.settle(request.id(), Status.UNKNOWN, "dispatch_error", null, null);
        }
    }

    private static String smartName(MinecraftServer server, State state, SpaceSubject actor) {
        if (actor.kind() == SpaceSubject.Kind.MAID) {
            var maid = state.maids.get(actor.id());
            return maid == null ? actor.id() : reminderName(maid.entity().getDisplayName());
        }
        var player = server.getPlayerList().getPlayer(UUID.fromString(actor.id()));
        return player == null ? actor.id() : player.getGameProfile().getName();
    }

    private static Map.Entry<AutomaticInteraction, QueuedInteraction> removeDueInteraction(
            Map<AutomaticInteraction, QueuedInteraction> queue, long now) {
        return SpaceInteractionSchedule.removeDue(queue, now, QueuedInteraction::dueAt);
    }

    private static void logAutomaticInteraction(AutomaticInteraction event, String outcome) {
        HuhuTalk.LOGGER.debug("Automatic space interaction {}: {}", event.reference(), outcome);
    }

    private static void dispatchAutomaticInteraction(MinecraftServer server, State state, SocialPolicyStore policy,
                                                      QueuedInteraction queued, AutomaticInteraction event,
                                                      AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                                      SpaceStore.AutomaticCommentClaim claim, String input) throws IOException {
        state.activeAutoComment = event;
        try {
            if (state.spaceRequestTrace != null) state.spaceRequestTrace.accept(request, input);
            logAutomaticInteraction(event, "request_content=text");
            var observer = spaceDispatchObserver(server, state, policy, candidate, request, () ->
                    event.equals(state.activeAutoComment)
                            && automaticInteractionEligible(server, state, queued.publisher(), event, candidate, request)
                            && automaticTargetCurrent(server, state, event, candidate, request, claim, input));
            candidate.model().request(input, event.replying(), observer).whenCompleteAsync((reply, failure) -> {
                if (STATES.get(server) != state) return;
                try {
                    if (state.spaceResponseTrace != null) state.spaceResponseTrace.accept(request, reply);
                    if (failure != null || reply == null) {
                        policy.settle(request.id(), Status.UNKNOWN, "no_callback", null, null);
                    } else if (reply.status() != Status.SUCCEEDED) {
                        policy.settle(request.id(), reply.status(), reply.result(), reply.usage(), null);
                    } else {
                        String outcome = finishAutomaticInteraction(server, state, policy, queued.publisher(), event, candidate,
                                request, claim, reply.text());
                        var status = switch (outcome) {
                            case "space_comment", "space_reply", "silent" -> Status.SUCCEEDED;
                            default -> Status.FAILED;
                        };
                        boolean settled = policy.settle(request.id(), status, outcome, reply.usage(), null);
                        if (settled && !event.replying() && "silent".equals(outcome)) {
                            state.autoComments.putFirst(event, queued.afterAttempt(state.lifeClock.getAsLong()));
                        }
                    }
                } catch (IOException | RuntimeException error) {
                    HuhuTalk.LOGGER.warn("Could not finish automatic space interaction for {}", event.reference(), error);
                    try {
                        policy.settle(request.id(), Status.UNKNOWN, "delivery_or_receipt_error",
                                reply == null ? null : reply.usage(), null);
                    } catch (IOException receiptError) {
                        HuhuTalk.LOGGER.warn("Could not settle space interaction {}", request.id(), receiptError);
                    }
                } finally {
                    state.activeAutoComment = null;
                }
            }, server);
        } catch (RuntimeException failure) {
            state.activeAutoComment = null;
            policy.settle(request.id(), Status.UNKNOWN, "dispatch_error", null, null);
            HuhuTalk.LOGGER.warn("Could not dispatch automatic space interaction {}", request.id(), failure);
        }
    }

    @FunctionalInterface
    private interface SpaceSendEligibility {
        boolean isCurrent() throws IOException;
    }

    private static SocialModel.DispatchObserver spaceDispatchObserver(
            MinecraftServer server, State state, SocialPolicyStore policy, AutomaticCommentCandidate candidate,
            SocialPolicyStore.Request request, SpaceSendEligibility eligibility) {
        if (request.dispatch() == null) {
            if (!candidate.model().tracksDispatch()) {
                HuhuTalk.LOGGER.debug("Automatic space model HTTP observation unavailable");
            }
            return null;
        }
        return new SocialModel.DispatchObserver() {
            @Override
            public boolean beforeSend(String provider, String model) throws IOException {
                if (!(server.isSameThread() && !server.isStopped() && STATES.get(server) == state
                        && state.socialPolicy == policy && candidate.model().matchesDispatch(provider, model)
                        && eligibility.isCurrent())) return false;
                var source = MaidSpacePublishing.automaticSource(server, request.scope().owner(),
                        candidate.tracked().entity());
                return policy.beginSpaceDispatch(request, candidate.permission(), state.lifeClock.getAsLong(),
                        source.provider(), source.model());
            }

            @Override
            public void response(int httpStatus, SocialPolicyStore.Usage usage) {
                server.execute(() -> {
                    if (STATES.get(server) != state || state.socialPolicy != policy) return;
                    try {
                        policy.observeSpaceResponse(request, httpStatus, usage);
                    } catch (IOException error) {
                        HuhuTalk.LOGGER.warn("Could not save space HTTP evidence {}", request.id());
                    }
                });
            }
        };
    }

    private static boolean automaticInteractionEligible(MinecraftServer server, State state, ServerPlayer publisher,
                                                        AutomaticInteraction event, AutomaticCommentCandidate candidate,
                                                        SocialPolicyStore.Request request) {
        var scope = request.scope();
        var maid = candidate.tracked().entity();
        var level = candidate.level();
        return (event.smart() != null ? publisher == null || isOnline(server, publisher)
                    : event.replying() || isOnline(server, publisher) && publisher.getUUID().equals(scope.owner()))
                && state.maids.get(scope.maidId()) == candidate.tracked()
                && maid.level() == level && server.getLevel(level.dimension()) == level
                && MaidSpacePublishing.automaticCommentModel(server, scope.owner(), maid).isPresent()
                && maidOperator(server, maid).equals(SpaceSubject.maid(scope.maidId()));
    }

    private static boolean automaticTargetCurrent(MinecraftServer server, State state, AutomaticInteraction event,
                                                  AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                                  SpaceStore.AutomaticCommentClaim claim, String input) throws IOException {
        var scope = request.scope();
        var identity = SpaceSubject.maid(scope.maidId());
        var space = store(server, state);
        var maid = candidate.tracked().entity();
        if (event.replying()) {
            return !MaidSpacePublishing.spaceReplyBusy(server, scope.owner(), maid, scope.maidId())
                    && space.automaticReplyTarget(scope.owner(), event.postId(), event.replyId(), identity)
                            .filter(target -> input.equals(MaidSpacePublishing.replyContext(maid, target))).isPresent();
        }
        var author = SpaceSubject.player(scope.owner());
        return claim.postId().equals(event.postId()) && claim.maid().equals(identity)
                && space.forwardablePost(author, identity, event.postId())
                        .filter(post -> post.author().equals(author) && SpaceStore.isAutomaticCommentPost(post)
                                && post.text().equals(claim.text())).isPresent();
    }

    private static String finishAutomaticInteraction(MinecraftServer server, State state, SocialPolicyStore policy,
                                                      ServerPlayer publisher, AutomaticInteraction event,
                                                      AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                                      SpaceStore.AutomaticCommentClaim claim, String text) throws IOException {
        var scope = request.scope();
        var maid = candidate.tracked().entity();
        var identity = SpaceSubject.maid(scope.maidId());
        if (!policy.canDeliverSpaceInteraction(request, candidate.permission(), state.lifeClock.getAsLong())
                || !automaticInteractionEligible(server, state, publisher, event, candidate, request)) {
            return "eligibility_changed";
        }
        var space = store(server, state);
        boolean silent = "SKIP".equals(text.strip());
        boolean published;
        if (event.replying()) {
            if (MaidSpacePublishing.spaceReplyBusy(server, scope.owner(), maid, scope.maidId())
                    || space.automaticReplyTarget(scope.owner(), event.postId(), event.replyId(), identity).isEmpty()) {
                return "eligibility_changed";
            }
            if (silent) return "silent";
            published = space.finishAutomaticReply(scope.owner(), event.postId(), event.replyId(), identity, text);
        } else {
            var result = space.settleAutomaticComment(scope.owner(), event.postId(), claim,
                    silent ? Optional.empty() : Optional.of(text));
            if (result == SpaceStore.AutomaticCommentResult.SILENT) return "silent";
            if (result == SpaceStore.AutomaticCommentResult.ALREADY_PUBLISHED) return "already_published";
            published = result == SpaceStore.AutomaticCommentResult.PUBLISHED;
        }
        if (!published) return "eligibility_changed";
        notifyChange(server, false);
        return event.replying() ? "space_reply" : "space_comment";
    }

    private static boolean isOnline(MinecraftServer server, ServerPlayer owner) {
        return owner != null && owner.isAlive() && owner.getServer() == server
                && server.getPlayerList().getPlayer(owner.getUUID()) == owner;
    }

    /** Called from the normal server tick; the same game tick is sampled at most once. */
    public static void tickMaidLife(MinecraftServer server) {
        if (!server.isSameThread() || !MaidModPresence.isLoaded()) return;
        State state = STATES.get(server);
        if (state == null) return;
        long now = server.overworld().getGameTime();
        if (now == state.lastLifePoll) return;
        var due = state.lifeSchedule.due(now, state.lastLifePoll);
        state.lastLifePoll = now;
        boolean boundary = now % MaidSourceActivity.POLL_TICKS == 0;
        if (due.isEmpty() && !boundary) {
            if (state.privateDirector != null) state.privateDirector.tick(state.lifeClock.getAsLong(), server, state.lifeClock);
            return;
        }
        long wallTime = state.lifeClock.getAsLong();
        SocialPolicyStore social = null;
        try {
            social = socialPolicy(server);
            if (state.personas == null) state.personas = new SocialPersonaService(social);
            if (state.lifeDecisions == null) state.lifeDecisions = new MaidLifeDecision(social);
            if (state.privateDirector == null) state.privateDirector = new PrivateDirector(social);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not open autonomous social state", failure);
        }
        for (String id : due) {
            TrackedMaid tracked = state.maids.get(id);
            if (tracked == null) continue;
            TamableAnimal entity = tracked.entity();
            var scope = activityScope(server, entity, entity.getOwnerUUID(), id);
            if (scope == null) {
                forgetMaidObservation(state, id);
                continue;
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(scope.owner());
            var sampling = state.lifeSampling.computeIfAbsent(id, ignored -> new LifeSampling());
            var dueSample = sampling.due(now, id, entity, scope.owner(), entity.level().dimension());
            if (dueSample.reset()) state.lifeEnvironment.remove(id);
            var position = entity.blockPosition();
            var cached = state.lifeEnvironment.get(id);
            if (dueSample.environment()) {
                cached = new LifeEnvironment(position.immutable(), MaidSpacePublishing.observeEnvironment(entity));
                state.lifeEnvironment.put(id, cached);
            }
            var environment = cached != null && cached.position().equals(position)
                    ? cached.situation() : MaidLifeProfile.Situation.UNKNOWN;
            var sample = MaidSpacePublishing.observeLife(entity, owner, environment);
            MaidWorldFactEvents.sampleHome(server, entity, scope.owner(), owner, sample.observedHome(),
                    now, MaidSourceActivity.POLL_TICKS);
            try {
                var preferences = social == null ? SocialPolicyStore.Preferences.DEFAULT
                        : social.preferences(new SocialPolicyStore.Scope(scope.owner(), scope.maidId()));
                life(server, state).observe(scope.owner(), scope.maidId(), now, sample, MaidSourceActivity.POLL_TICKS,
                        MaidSpacePublishing.hasWorkTask(sample), dueSample.inventory() ? MaidSpacePublishing.observeInventory(entity, now) : null,
                        Math.floorDiv(entity.level().getDayTime(), 24_000L), sample.observedHome(), preferences,
                        false); // TLM work mode and schedule are configuration. Actual outputs arrive via event hooks.
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not open maid life archive", failure);
            }
            updateLegacyOuting(server, state, scope, entity, now);
            if (social != null && owner != null && isOnline(server, owner)) {
                if (state.worldEvents.busy(scope.owner())) continue;
                var agreementPolicy = social;
                if (state.agreements().consider(owner, entity, scope.maidId(), agreementPolicy, state.lifeClock,
                        state::traceLifeModel, () -> server.isSameThread() && !server.isStopped()
                                && STATES.get(server) == state && state.socialPolicy == agreementPolicy,
                        () -> state.maids.get(scope.maidId()) == tracked
                                && scope.owner().equals(tracked.owner())
                                && activityScope(server, entity, scope.owner(), scope.maidId()) != null)) continue;
                if (considerWorldEvent(state, owner, entity, new SocialPolicyStore.Scope(scope.owner(), scope.maidId()),
                        social)) continue;
                considerLifeDecision(server, state, tracked, owner, scope, social, wallTime, sample.situation());
            }
        }
        if (state.privateDirector != null) state.privateDirector.tick(state.lifeClock.getAsLong(), server, state.lifeClock);
        if (!boundary) return;
        if (social != null) pollSpaceFeeds(server, state, social, wallTime);
        try {
            if (state.maidLife != null) state.maidLife.checkpoint(now);
            if (state.maidActivity != null) state.maidActivity.checkpoint(now);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not checkpoint maid life state", failure);
        }
    }

    private static void pollSpaceFeeds(MinecraftServer server, State state, SocialPolicyStore policy, long now) {
        state.feeds.entrySet().removeIf(entry -> {
            if (isOnline(server, server.getPlayerList().getPlayer(entry.getKey()))) {
                entry.getValue().lastOnline = now;
                return false;
            }
            return now >= entry.getValue().lastOnline && now - entry.getValue().lastOnline > 14_400_000L;
        });
        var owners = new TreeMap<UUID, List<String>>();
        state.maids.forEach((id, maid) -> {
            if (maid.owner() != null) owners.computeIfAbsent(maid.owner(), ignored -> new ArrayList<>()).add(id);
        });
        for (var entry : owners.entrySet()) {
            try {
                UUID ownerId = entry.getKey();
                ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
                if (!isOnline(server, owner) || !policy.effectiveOwner(ownerId).spacePost()
                        || state.worldEvents.busy(ownerId)) continue;
                SpaceFeed feed = state.feeds.computeIfAbsent(ownerId, id -> {
                    var created = new SpaceFeed(state.lifeClock, now);
                    policy.lastSpaceAttempt(id).ifPresent(created.director::restoreAttempt);
                    return created;
                });
                var pace = SpaceDirector.Pace.valueOf(policy.world().activity().name());
                if (!feed.director.mayPoll(pace, policy.controls().spaceMinutes()) || policy.remainingAutomatic(now) < 1
                        || (feed.lastPreparation != null && now >= feed.lastPreparation
                        && now - feed.lastPreparation < 60_000L)) continue;
                feed.lastPreparation = now;
                entry.getValue().sort(String::compareTo);
                var visibility = store(server, state).explicitMaidVisibilities(SpaceSubject.player(ownerId),
                        entry.getValue().stream().map(SpaceSubject::maid).toList());
                var groups = new LinkedHashMap<SpaceSource, List<SpaceActor>>();
                for (String id : entry.getValue()) {
                    long previous = feed.authorTimes.getOrDefault(id, now - 86_400_000L);
                    long age = now >= previous ? now - previous : 0;
                    try {
                        SpaceActor actor = SpaceActor.prepare(server, state, owner, id, policy, age, visibility);
                        if (actor != null) {
                            var candidate = actor.candidate();
                            groups.computeIfAbsent(new SpaceSource(candidate.provider(), candidate.modelName()),
                                    ignored -> new ArrayList<>()).add(actor);
                        }
                    } catch (IOException | RuntimeException failure) {
                        HuhuTalk.LOGGER.warn("Could not prepare autonomous space actor: {}", failure.getClass().getSimpleName());
                    }
                }
                if (groups.isEmpty()) continue;
                var sources = new ArrayList<>(groups.values());
                var actors = sources.get(Math.floorMod(feed.sourceIndex++, sources.size()));
                feed.cost = actors.size() == 1 ? 1 : 2;
                if (policy.remainingAutomatic(now) < feed.cost) continue;
                var byId = new HashMap<String, SpaceActor>();
                actors.forEach(actor -> byId.put(actor.candidate().scope().maidId(), actor));
                new SpaceRound(feed.director, policy).start(actors.stream().map(SpaceActor::candidate).toList(),
                        pace, server, state.lifeClock,
                        () -> server.isSameThread() && !server.isStopped() && STATES.get(server) == state
                                && state.socialPolicy == policy,
                        (author, suggestions, post, decision) -> {
                            SpaceActor actor = byId.get(author.scope().maidId());
                            if (actor == null || !actor.deliver(suggestions, post, decision)) return false;
                            feed.authorTimes.put(author.scope().maidId(), state.lifeClock.getAsLong());
                            return true;
                        });
            } catch (IOException | RuntimeException failure) {
                HuhuTalk.LOGGER.warn("Could not poll autonomous space feed: {}", failure.getClass().getSimpleName());
            }
        }
    }

    private record SpaceSource(String provider, String model) {}

    private static boolean automaticCommentBudget(MinecraftServer server, State state, SocialPolicyStore policy,
                                                   UUID ownerId, long now) throws IOException {
        var feed = state.feeds.get(ownerId);
        var pace = SpaceDirector.Pace.valueOf(policy.world().activity().name());
        var owner = server.getPlayerList().getPlayer(ownerId);
        if (feed == null || pace == SpaceDirector.Pace.OFF || !isOnline(server, owner)
                || !policy.effectiveOwner(ownerId).spacePost()) return true;
        var ids = state.maids.entrySet().stream().filter(entry -> ownerId.equals(entry.getValue().owner()))
                .map(Map.Entry::getKey).sorted().toList();
        var visibility = store(server, state).explicitMaidVisibilities(SpaceSubject.player(ownerId),
                ids.stream().map(SpaceSubject::maid).toList());
        var groups = new LinkedHashMap<SpaceSource, Integer>();
        for (String id : ids) {
            var actor = SpaceActor.prepare(server, state, owner, id, policy, 0, visibility);
            if (actor == null) continue;
            var candidate = actor.candidate();
            groups.merge(new SpaceSource(candidate.provider(), candidate.modelName()), 1, Integer::sum);
        }
        if (groups.isEmpty()) return true;
        var sizes = new ArrayList<>(groups.values());
        int cost = sizes.get(Math.floorMod(feed.sourceIndex, sizes.size())) == 1 ? 1 : 2;
        return feed.director.canSpend(pace, policy.controls().spaceMinutes(), policy.remainingAutomatic(now), 1, cost);
    }

    private static final class SpaceFeed {
        final SpaceDirector director;
        final Map<String, Long> authorTimes = new HashMap<>();
        int cost = 1, sourceIndex;
        long lastOnline;
        Long lastPreparation;
        SpaceFeed(LongSupplier clock, long now) { director = new SpaceDirector(clock); lastOnline = now; }
    }

    private static boolean considerWorldEvent(State state, ServerPlayer owner, TamableAnimal maid,
                                              SocialPolicyStore.Scope scope, SocialPolicyStore policy) {
        if (!policy.ownerRestrictions(scope.owner()).worldGreeting() || owner.isSpectator()) return false;
        var server = owner.serverLevel().getServer();
        var fact = WorldFactData.recentFacts(owner, maid).reversed().stream()
                .filter(candidate -> policy.worldEventReceipt(scope.owner(), candidate.id()).isEmpty())
                .findFirst().orElse(null);
        if (fact == null) return false;
        var outlets = EnumSet.of(Outlet.SILENT);
        if (MaidSocialModel.phoneGate(owner, maid, scope.maidId()) != Why.CHOSEN
                || VoiceCallService.hasReservedCall(server, scope.owner(), scope.maidId())) return false;
        if (policy.allowsWorldContact(scope, WorldContact.GREETING) && lifePrivateReady(owner, maid, scope.maidId())) {
            outlets.add(Outlet.PRIVATE);
        }
        boolean voice = policy.allowsWorldContact(scope, WorldContact.VOICE);
        boolean video = policy.allowsWorldContact(scope, WorldContact.VIDEO);
        if ((voice || video) && VoiceCallService.canInvite(owner, scope.maidId())) {
            if (voice) outlets.add(Outlet.VOICE);
            if (video) outlets.add(Outlet.VIDEO);
        }
        if (outlets.size() == 1) return false;
        var model = MaidSocialModel.directDecision(maid).orElse(null);
        if (model == null) return false;
        var privatePermission = policy.outingPermission(scope);
        try {
            return state.worldEvents.consider(policy, scope, fact, outlets, MaidSocialModel.chatLanguage(maid),
                    model.provider(), model.modelName(), model.model(), receipt -> {
                        // Always enqueue so completed futures cannot overtake queued HTTP evidence.
                        if (!server.isStopped()) {
                            server.tell(new net.minecraft.server.TickTask(server.getTickCount(), () -> {
                                if (STATES.get(server) == state && state.socialPolicy == policy) receipt.run();
                            }));
                        }
                    }, state.lifeClock, (id, outlet, body) -> {
                        if (STATES.get(server) != state || !isOnline(server, owner) || owner.isSpectator()
                                || activityScope(server, maid, scope.owner(), scope.maidId()) == null
                                || WorldFactData.knownFact(owner, maid, fact.id()).isEmpty()
                                || MaidSocialModel.phoneGate(owner, maid, scope.maidId()) != Why.CHOSEN
                                || VoiceCallService.hasReservedCall(server, scope.owner(), scope.maidId())) return false;
                        if (outlet == Outlet.PRIVATE) {
                            if (!policy.allowsWorldContact(scope, WorldContact.GREETING)
                                    || !policy.canDeliver(scope, privatePermission)
                                    || !lifePrivateReady(owner, maid, scope.maidId())
                                    || !MaidSocialModel.archiveLifeMessage(owner, maid, scope.maidId(), id, body)) return false;
                            PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(scope.maidId(), id, body));
                            return true;
                        }
                        boolean isVideo = outlet == Outlet.VIDEO;
                        var contact = isVideo ? WorldContact.VIDEO : WorldContact.VOICE;
                        var mode = isVideo ? MaidCallInvitation.Mode.VIDEO : MaidCallInvitation.Mode.VOICE;
                        return VoiceCallService.invite(owner, scope.maidId(), id, mode,
                                () -> STATES.get(server) == state && isOnline(server, owner) && !owner.isSpectator()
                                        && policy.allowsWorldContact(scope, contact)
                                        && MaidSocialModel.phoneGate(owner, maid, scope.maidId()) == Why.CHOSEN);
                    });
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not reserve world event {}", fact.id(), failure);
            return false;
        }
    }

    private static void updateLegacyOuting(MinecraftServer server, State state, MaidSourceActivity.Scope scope,
                                           Entity maid, long tick) {
        try {
            activity(server, state).observeLegacyDeparture(scope, tick,
                    key -> MaidSpacePublishing.isOutsideObservedHome(maid, key));
        } catch (IOException error) {
            HuhuTalk.LOGGER.warn("Could not update historical outing state for maid {}", scope.maidId(), error);
        }
    }

    private static void considerLifeDecision(MinecraftServer server, State state, TrackedMaid tracked,
                                             ServerPlayer owner, MaidSourceActivity.Scope activityScope,
                                             SocialPolicyStore policy, long now, MaidLifeProfile.Situation situation) {
        Entity maid = tracked.entity();
        var scope = new SocialPolicyStore.Scope(activityScope.owner(), activityScope.maidId());
        try {
            var archive = life(server, state);
            var effective = policy.effective(scope);
            if (!effective.spacePost()) archive.clearSpaceMaterial(scope);
            if (considerStorageNotice(server, state, tracked, owner, scope, policy, archive, now)) return;
            var candidate = archive.pending(scope).orElse(null);
            if (candidate == null) return;
            if (policy.lifeFactsReceipt(scope, candidate.id()).isPresent()) {
                if (!MaidSpacePublishing.hasPhone(maid)) return;
                archive.claim(scope, candidate.id(), now, policy);
                return;
            }

            long gameNow = server.overworld().getGameTime();
            if (!effective.spacePost() && policy.preferences(scope).outlet() == -1
                    && MaidLifeStore.purelyPublic(candidate) && candidate.photos().isEmpty()
                    && MaidLifeDecision.shareable(candidate, false)
                    && gameNow >= candidate.observedAt() && gameNow - candidate.observedAt() >= 18_000) {
                archive.discard(scope, candidate);
                return;
            }
            if (!MaidSpacePublishing.hasPhone(maid)) return;
            boolean protectedPrivate = effective.privateChat() && policy.preferences(scope).outlet() == -1
                    && MaidLifeStore.purelyPublic(candidate) && MaidLifeDecision.shareable(candidate, false)
                    && gameNow >= candidate.observedAt() && gameNow - candidate.observedAt() < 18_000;
            var batch = effective.spacePost() && !protectedPrivate
                    ? archive.yieldPrivateForSpace(scope, now, policy).orElseThrow() : candidate;
            boolean privateChat = effective.privateChat() && lifePrivateReady(owner, maid, scope.maidId());
            boolean privateFacts = MaidLifeDecision.privateFacts(batch) || MaidLifeDecision.shareable(batch, false);
            boolean farmPhoto = situation.terrain() == MaidLifeProfile.Terrain.FARMLAND_NEARBY
                    && owner.level() == maid.level()
                    && owner.distanceToSqr(maid) <= MaidSelfieFraming.GROUP_MAX_DISTANCE * MaidSelfieFraming.GROUP_MAX_DISTANCE
                    && MaidSpacePublishing.supportsGroupCapture(owner);
            boolean privatePath = privateChat && privateFacts
                    && (policy.preferences(scope).outlet() == -1 || farmPhoto)
                    && !(effective.spacePost() && policy.preferences(scope).outlet() == -1
                            && MaidLifeStore.purelyPublic(batch) && !protectedPrivate)
                    && state.lifeDecisions.ready(scope, batch.id(), now, false);
            if (effective.spacePost() && !privatePath && !protectedPrivate) {
                if (!archive.alreadyProjectedSpaceMaterial(scope, batch)) {
                    SpaceStore space = store(server, state);
                    var photo = lifeSpacePhoto(space, SpaceSubject.maid(scope.maidId()), scope.owner(), batch);
                    archive.projectSpaceMaterial(scope, batch, photo, now);
                }
                boolean hasPhoto = archive.alreadyProjectedSpaceMaterial(scope, batch)
                        && archive.spaceMaterial(scope, now).map(material -> material.photo() != null
                                && batch.photos().contains(material.photo())).orElse(false);
                if (MaidLifeStore.purelyPublic(batch) && (MaidLifeDecision.shareable(batch, hasPhoto)
                        || !batch.photos().isEmpty() && !hasPhoto)) {
                    archive.discard(scope, batch);
                    return;
                }
            }
            if (!privateChat || !privateFacts || !state.lifeDecisions.ready(scope, batch.id(), now, false)) return;
            java.util.function.BooleanSupplier current = () -> STATES.get(server) == state && isOnline(server, owner)
                    && state.maids.get(scope.maidId()) == tracked
                    && activityScope(server, maid, scope.owner(), scope.maidId()) != null
                    && MaidSpacePublishing.hasPhone(maid);
            var options = new MaidLifeDecision.Options(true, false, false,
                    situation.terrain() == MaidLifeProfile.Terrain.FARMLAND_NEARBY
                            && owner.level() == maid.level()
                            && owner.distanceToSqr(maid) <= MaidSelfieFraming.GROUP_MAX_DISTANCE * MaidSelfieFraming.GROUP_MAX_DISTANCE
                            && MaidSpacePublishing.supportsGroupCapture(owner));

            String setting = MaidSocialModel.roleTemplate(maid).filter(value -> value.length() <= 32_767).orElse(null);
            var persona = setting == null ? null : policy.persona(scope, SocialPersona.fingerprint(setting)).orElse(null);
            if (setting != null && persona == null && maid.level() instanceof ServerLevel personaLevel) {
                String fingerprint = SocialPersona.fingerprint(setting);
                state.personas.consider(scope, setting, now, () -> state.traceLifeModel(MaidSocialModel.available(maid)),
                        server, () -> server.isSameThread() && !server.isStopped() && STATES.get(server) == state
                                && state.socialPolicy == policy,
                        () -> current.getAsBoolean() && maid.level() == personaLevel
                                && server.getLevel(personaLevel.dimension()) == personaLevel
                                && policy.effective(scope).social()
                                && MaidSocialModel.roleTemplate(maid).map(SocialPersona::fingerprint)
                                        .filter(fingerprint::equals).isPresent(), state.lifeClock);
                return;
            }
            if (setting == null || persona == null) return;
            var selected = MaidSocialModel.directDecision(maid);
            if (selected.isEmpty()) return;
            var fresh = MaidSpacePublishing.observeLife(maid, owner);
            archive.observe(scope.owner(), scope.maidId(), server.overworld().getGameTime(), fresh,
                    MaidSourceActivity.POLL_TICKS, MaidSpacePublishing.hasWorkTask(fresh), null,
                    Math.floorDiv(maid.level().getDayTime(), 24_000L), fresh.observedHome(), policy.preferences(scope), false);
            options = new MaidLifeDecision.Options(privateChat, false, false,
                    privateChat && fresh.situation().terrain() == MaidLifeProfile.Terrain.FARMLAND_NEARBY
                            && owner.level() == maid.level()
                            && owner.distanceToSqr(maid) <= MaidSelfieFraming.GROUP_MAX_DISTANCE * MaidSelfieFraming.GROUP_MAX_DISTANCE
                            && MaidSpacePublishing.supportsGroupCapture(owner));
            String language = MaidSocialModel.chatLanguage(maid);
            var direct = selected.orElseThrow();
            var traced = state.traceLifeModel(Optional.of(direct.model()));
            if (traced.isEmpty() || !(traced.get() instanceof SocialModel.Tracked trackedModel)) return;
            var preferences = policy.preferences(scope);
            var offeredOptions = options;
            String topic = "unknown";
            if (MaidLifeStore.purelyPublic(batch) && batch.photos().isEmpty()) {
                var hint = LifePostHint.from(batch, new MaidLifeDecision.Decision(MaidLifeDecision.Outlet.SPACE, null, null, null));
                if (hint != null && hint.topic().contains("|")) topic = hint.topic();
            }
            var valid = (java.util.function.BooleanSupplier) () -> server.isSameThread() && !server.isStopped()
                    && current.getAsBoolean() && state.socialPolicy == policy && !state.worldEvents.busy(scope.owner())
                    && lifePrivateReady(owner, maid, scope.maidId()) && policy.effective(scope).privateChat()
                    && policy.preferences(scope).equals(preferences)
                    && archive.pending(scope).filter(batch::equals).isPresent()
                    && policy.lifeFactsReceipt(scope, batch.id()).isEmpty()
                    && MaidSocialModel.roleTemplate(maid).filter(setting::equals).isPresent()
                    && language.equals(MaidSocialModel.chatLanguage(maid))
                    && policy.persona(scope, SocialPersona.fingerprint(setting)).filter(persona::equals).isPresent()
                    && currentLifeSource(maid, selected)
                    && java.util.Objects.equals(MaidSpacePublishing.observeLife(maid, owner), fresh);
            state.privateDirector.offer(new PrivateDirector.Candidate(scope, batch.id(), direct.provider(), direct.modelName(),
                    trackedModel, topic, valid, () -> state.lifeDecisions.considerPrivate(direct.provider(), direct.modelName(), archive, scope, batch, offeredOptions, setting, persona, language,
                    () -> state.traceLifeModel(selected.map(MaidSocialModel.DirectDecision::model)), server,
                    () -> server.isSameThread() && !server.isStopped() && STATES.get(server) == state
                            && state.socialPolicy == policy, state.lifeClock,
                    decision -> current.getAsBoolean() && MaidSocialModel.roleTemplate(maid).filter(setting::equals).isPresent()
                            && language.equals(MaidSocialModel.chatLanguage(maid))
                            && policy.persona(scope, SocialPersona.fingerprint(setting)).filter(persona::equals).isPresent()
                            && currentLifeSource(maid, selected)
                            && (decision.outlet() != MaidLifeDecision.Outlet.PRIVATE
                                    || (lifePrivateReady(owner, maid, scope.maidId())
                                        && (decision.body() != null || decision.photo() == null
                                            || (owner.level() == maid.level()
                                                && owner.distanceToSqr(maid) <= MaidSelfieFraming.GROUP_MAX_DISTANCE
                                                        * MaidSelfieFraming.GROUP_MAX_DISTANCE
                                                && MaidSpacePublishing.supportsGroupCapture(owner))))),
                    (id, decision) -> {
                        if (!MaidSocialModel.archiveLifeMessage(owner, maid, scope.maidId(), id, decision.body())) {
                            return new MaidLifeDecision.Delivery(null, "duplicate_private_message");
                        }
                        PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(scope.maidId(), id, decision.body()));
                        String result = "private_message";
                        if (decision.photo() != null) {
                            result = MaidSpacePublishing.requestFarmGroupCapture(owner, maid, scope.maidId())
                                    ? "private_message_capture_requested" : "private_message_capture_unavailable";
                        }
                        return new MaidLifeDecision.Delivery(id, result);
                    }, List.of())), now);
        } catch (IOException | RuntimeException error) {
            HuhuTalk.LOGGER.warn("Could not advance life decision for maid {}", scope.maidId(), error);
        }
    }

    private static boolean considerStorageNotice(MinecraftServer server, State state, TrackedMaid tracked,
                                                 ServerPlayer owner, SocialPolicyStore.Scope scope,
                                                 SocialPolicyStore policy, MaidLifeStore archive, long now)
            throws IOException {
        Entity maid = tracked.entity();
        if (!policy.effective(scope).privateChat() || !lifePrivateReady(owner, maid, scope.maidId())) return false;
        for (var todo : archive.storageTodos(scope, server.overworld().getGameTime())) {
            if (MaidSocialModel.hasArchivedLifeMessage(owner, maid, scope.maidId(), todo.id())) {
                archive.acknowledgeStorage(scope, todo);
                continue;
            }
            if (!state.lifeDecisions.storageReady(scope, todo.id(), now)) continue;
            var setting = MaidSocialModel.roleTemplate(maid).filter(value -> value.length() <= 32_767);
            var selected = MaidSocialModel.directDecision(maid);
            var model = state.traceLifeModel(selected.map(MaidSocialModel.DirectDecision::model));
            if (setting.isEmpty() || model.isEmpty()) return false;
            String language = MaidSocialModel.chatLanguage(maid);
            state.lifeDecisions.considerStorage(archive, scope, todo, setting.get(), language, model.get(),
                    server, () -> server.isSameThread() && !server.isStopped() && STATES.get(server) == state
                            && state.socialPolicy == policy, state.lifeClock,
                    () -> isOnline(server, owner) && state.maids.get(scope.maidId()) == tracked
                            && activityScope(server, maid, scope.owner(), scope.maidId()) != null
                            && lifePrivateReady(owner, maid, scope.maidId())
                            && MaidSocialModel.roleTemplate(maid).equals(setting)
                            && language.equals(MaidSocialModel.chatLanguage(maid))
                            && currentLifeSource(maid, selected)
                            && MaidSpacePublishing.hasPhone(maid)
                            && !MaidSocialModel.hasArchivedLifeMessage(owner, maid, scope.maidId(), todo.id())
                            && archive.storageTodos(scope, server.overworld().getGameTime()).contains(todo),
                    (id, decision) -> {
                        if (!MaidSocialModel.archiveLifeMessage(owner, maid, scope.maidId(), id, decision.body())) {
                            return new MaidLifeDecision.Delivery(null, "archive_not_written");
                        }
                        PacketDistributor.sendToPlayer(owner, new S2CMaidOutingPacket(scope.maidId(), id, decision.body()));
                        return new MaidLifeDecision.Delivery(id, "owner_storage_notice");
                    });
            return true;
        }
        return false;
    }

    private static final class SpaceActor {
        private final MinecraftServer server;
        private final State state;
        private final ServerPlayer owner;
        private final TrackedMaid tracked;
        private final ServerLevel level;
        private final SocialPolicyStore policy;
        private final SocialPolicyStore.Scope scope;
        private final SpaceStore space;
        private final SpaceSubject subject;
        private final String setting, language;
        private final Optional<MaidSocialModel.DirectDecision> selected;
        private final Optional<MaidVisibility> visibility;
        private final MaidLifeStore.SpaceMaterial projection;
        private final SpaceRound.Candidate candidate;
        private SpaceStore.LifeHistory history;
        private boolean materialRead, photoOffered, freeCreation;

        private SpaceActor(MinecraftServer server, State state, ServerPlayer owner, TrackedMaid tracked,
                           ServerLevel level, SocialPolicyStore policy, SocialPolicyStore.Scope scope,
                           SpaceStore space, String setting, String language,
                           Optional<MaidSocialModel.DirectDecision> selected, SocialModel.Tracked model,
                           Optional<MaidVisibility> visibility, MaidLifeStore.SpaceMaterial projection, long age,
                           boolean commentAllowed) {
            this.server = server; this.state = state; this.owner = owner; this.tracked = tracked;
            this.level = level; this.policy = policy; this.scope = scope; this.space = space;
            this.subject = SpaceSubject.maid(scope.maidId()); this.setting = setting; this.language = language;
            this.selected = selected; this.visibility = visibility; this.projection = projection;
            var source = selected.orElseThrow();
            this.candidate = new SpaceRound.Candidate(scope,
                    new SpaceDirector.Candidate(projection == null || projection.hint() == null || projection.hint().photo()
                            ? null : projection.hint(), age, commentAllowed),
                    source.provider(), source.modelName(), model, this::material, this::valid);
        }

        static SpaceActor prepare(MinecraftServer server, State state, ServerPlayer owner, String id,
                                  SocialPolicyStore policy, long age,
                                  Map<SpaceSubject, Optional<MaidVisibility>> visibilities) throws IOException {
            if (!server.isSameThread() || server.isStopped() || STATES.get(server) != state
                    || state.socialPolicy != policy || owner == null || !isOnline(server, owner) || age < 0) return null;
            TrackedMaid tracked = state.maids.get(id);
            if (tracked == null || !owner.getUUID().equals(tracked.owner())) return null;
            var maid = tracked.entity();
            if (!(maid.level() instanceof ServerLevel level)
                    || activityScope(server, maid, owner.getUUID(), id) == null || !MaidSpacePublishing.hasPhone(maid)) return null;
            var scope = new SocialPolicyStore.Scope(owner.getUUID(), id);
            var effective = policy.effective(scope);
            if (!effective.spacePost()) return null;
            String setting = MaidSocialModel.roleTemplate(maid).filter(value -> !value.isBlank() && value.length() <= 32_767).orElse(null);
            if (setting == null) return null;
            String language = MaidSocialModel.chatLanguage(maid);
            var selected = MaidSocialModel.directDecision(maid);
            var model = state.traceLifeModel(selected.map(MaidSocialModel.DirectDecision::model));
            if (selected.isEmpty() || model.isEmpty() || !(model.get() instanceof SocialModel.Tracked trackedModel)) return null;
            SpaceStore space = store(server, state);
            var subject = SpaceSubject.maid(id);
            if (!visibilities.containsKey(subject)) return null;
            var visibility = visibilities.get(subject);
            var projection = life(server, state).spaceMaterial(scope, state.lifeClock.getAsLong()).orElse(null);
            return new SpaceActor(server, state, owner, tracked, level, policy, scope, space, setting, language,
                    selected, trackedModel, visibility, projection, age, effective.spaceComment());
        }

        SpaceRound.Candidate candidate() { return candidate; }

        private SpaceRound.Material material() {
            try {
                if (!valid()) throw new IllegalStateException("Space actor no longer valid");
                if (!visibility.equals(space.explicitMaidVisibility(SpaceSubject.player(scope.owner()), subject)))
                    throw new IllegalStateException("Space visibility changed");
                history = space.lifeHistory(subject, scope.owner(), state.lifeClock.getAsLong());
                photoOffered = projection != null && projection.photo() != null
                        && lifePhotoBytes(space, subject, scope.owner(), projection.photo()).isPresent();
                materialRead = true;
                var hint = projection == null ? null : projection.hint();
                if (hint != null && hint.photo() && !photoOffered) {
                    hint = new LifePostHint("unknown", hint.angle(), false);
                }
                freeCreation = !photoOffered && SpaceRound.freeThought(history.recent(), hint);
                return new SpaceRound.Material(setting, language, history.recent(),
                        hint == null ? List.of() : List.of(hint), photoOffered);
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }

        private boolean valid() {
            if (!server.isSameThread() || server.isStopped() || STATES.get(server) != state
                    || state.socialPolicy != policy || !isOnline(server, owner)
                    || state.maids.get(scope.maidId()) != tracked || !scope.owner().equals(tracked.owner())
                    || tracked.entity().level() != level
                    || server.getLevel(level.dimension()) != level
                    || activityScope(server, tracked.entity(), scope.owner(), scope.maidId()) == null
                    || !MaidSpacePublishing.hasPhone(tracked.entity()) || !policy.effective(scope).spacePost()
                    || !currentLifeSource(tracked.entity(), selected)
                    || !MaidSocialModel.roleTemplate(tracked.entity()).filter(setting::equals).isPresent()
                    || !language.equals(MaidSocialModel.chatLanguage(tracked.entity()))) return false;
            try {
                return !materialRead || (space.lifeHistoryCurrent(subject, scope.owner(), visibility, history,
                        state.lifeClock.getAsLong()) && (!photoOffered || lifePhotoBytes(space, subject, scope.owner(),
                        projection.photo()).isPresent()));
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }

        boolean deliver(List<String> suggestions, UUID event, MaidLifeDecision.Decision decision) throws IOException {
            if (!valid() || !materialRead || decision.outlet() != MaidLifeDecision.Outlet.SPACE
                    || decision.body() == null) return false;
            long now = state.lifeClock.getAsLong();
            if (space.repeatedLifeText(subject, scope.owner(), decision.body(), now)) return false;
            boolean photo = "space_photo".equals(decision.photo());
            byte[] bytes = null;
            if (photo) {
                if (freeCreation || !photoOffered) return false;
                var available = lifePhotoBytes(space, subject, scope.owner(), projection.photo());
                if (available.isEmpty()) return false;
                bytes = available.get();
            } else if (decision.photo() != null) return false;
            String topic = freeCreation || projection == null || projection.hint() == null ? "unknown" : projection.hint().topic();
            var post = space.publishLifeDecision(subject, scope.owner(), event, decision.body(), bytes,
                    new LifePostHint(topic, decision.angle(), photo), now);
            state.spaceSuggestions.entrySet().removeIf(entry -> now < entry.getValue().time()
                    || now - entry.getValue().time() >= 120_000L);
            while (state.spaceSuggestions.size() >= 128) {
                var oldest = state.spaceSuggestions.entrySet().stream()
                        .min(Comparator.comparingLong(entry -> entry.getValue().time())).orElseThrow();
                state.spaceSuggestions.remove(oldest.getKey());
            }
            state.spaceSuggestions.put(post.id(), new SpaceSuggestion(scope.owner(), List.copyOf(suggestions), now));
            notifyChange(server, false);
            return true;
        }
    }

    private record SpaceSuggestion(UUID owner, List<String> ids, long time) {}

    private static boolean currentLifeSource(Entity maid, Optional<MaidSocialModel.DirectDecision> selected) {
        return MaidSocialModel.directDecision(maid).filter(current -> selected.filter(original ->
                original.provider().equals(current.provider()) && original.modelName().equals(current.modelName()))
                .isPresent()).isPresent();
    }

    private static boolean lifePrivateReady(ServerPlayer owner, Entity maid, String maidId) {
        return NetworkRegistry.hasChannel(owner.connection, S2CMaidOutingPacket.TYPE.id())
                && MaidSocialModel.phoneGate(owner, maid, maidId) == Why.CHOSEN;
    }

    private static MaidLifeFacts.Photo lifeSpacePhoto(SpaceStore space, SpaceSubject maid, UUID owner,
                                                     MaidLifeFacts.Batch batch) throws IOException {
        for (var photo : batch.photos().reversed()) {
            if (photo.source() == MaidLifeProfile.Source.SPACE && photo.audience() == Audience.SPACE_POLICY
                    && lifePhotoBytes(space, maid, owner, photo).isPresent()) return photo;
        }
        return null;
    }

    private static Optional<byte[]> lifePhotoBytes(SpaceStore space, SpaceSubject maid, UUID owner,
                                                   MaidLifeFacts.Photo photo) throws IOException {
        return space.reusableLifeImage(maid, owner, UUID.fromString(photo.parentReference()), photo.sha256());
    }

    private static void tickMaidNews(MinecraftServer server, State state) {
        if (state.maidNews == null) {
            try {
                state.maidNews = new MaidNewsSchedule(server.getWorldPath(LevelResource.ROOT));
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not open maid news schedule", failure);
                return;
            }
        }
        long now = System.currentTimeMillis();
        boolean gazetteAvailable = PublicGazetteIssues.isAvailable();
        for (var entry : state.maids.entrySet()) {
            if (!gazetteAvailable && !state.maidNews.hasPending(entry.getKey())) continue;
            TamableAnimal entity = entry.getValue().entity();
            if (!MaidSpacePublishing.isEligible(entity)) continue;
            try {
                String maidId = maidOperator(server, entity).id();
                if (!maidId.equals(entry.getKey())) continue;
                var scope = new SocialPolicyStore.Scope(entity.getOwnerUUID(), maidId);
                if (!socialPolicy(server).effective(scope).spacePost()) continue;
                state.maidNews.tick(maidId, now, () -> PublicGazetteIssues.read(server),
                        (request, body) -> publishMaid(server, entity, request, MaidSource.WORLD_NEWS, body, null));
            } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
                HuhuTalk.LOGGER.warn("Could not advance maid news schedule", failure);
            }
        }
    }

    public static void clearPlayer(ServerPlayer player) {
        State state = STATES.get(player.getServer());
        if (state != null) {
            state.uploads.remove(player);
            state.rates.remove(player);
            if (state.maidLife != null) state.maidLife.forgetOwner(player.getUUID());
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        State state = STATES.remove(server);
        if (state == null) return;
        try {
            if (state.maidLife != null) state.maidLife.flush();
            if (state.maidActivity != null) state.maidActivity.close();
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not save maid life state on stop", failure);
        }
    }

    public static void onEntityJoin(MinecraftServer server, Entity entity) {
        if (!(entity instanceof TamableAnimal maid) || !(entity instanceof StableIdProvider identity)) return;
        State state = state(server);
        String id = identity.getStableId();
        if (id == null) {
            state.unidentified.put(maid, identity);
        } else if (track(state, id, maid)) {
            // Entity joins can occur before the rest of that level's entities are registered.
            state.invalidateOwners = true;
        }
    }

    private static boolean track(State state, String id, TamableAnimal maid) {
        UUID owner = maid.getOwnerUUID();
        TrackedMaid previous = state.maids.put(id, new TrackedMaid(maid, owner));
        if (previous == null) state.lifeSchedule.add(id);
        if (previous != null && previous.entity() != maid) forgetMaidObservation(state, id);
        boolean remembered = state.lastOwners.containsKey(id);
        UUID lastOwner = state.lastOwners.remove(id);
        return (previous != null && !Objects.equals(previous.owner(), owner))
                || (remembered && !Objects.equals(lastOwner, owner));
    }

    public static void onEntityLeave(MinecraftServer server, Entity entity) {
        if (!(entity instanceof StableIdProvider identity) || !(entity instanceof TamableAnimal maid)) return;
        State state = STATES.get(server);
        if (state == null) return;
        state.unidentified.remove(maid);
        String id = identity.getStableId();
        TrackedMaid previous = state.maids.get(id);
        if (previous == null || previous.entity() != maid) return;
        state.maids.remove(id);
        state.lifeSchedule.remove(id);
        forgetMaidObservation(state, id);
        UUID owner = maid.getOwnerUUID();
        state.lastOwners.put(id, owner);
        if (!Objects.equals(owner, previous.owner())) notifyChange(server, true);
    }

    private static void forgetMaidObservation(State state, String id) {
        state.lifeSampling.remove(id);
        state.lifeEnvironment.remove(id);
        if (state.maidActivity != null) state.maidActivity.forgetObservation(id);
        if (state.maidLife != null) state.maidLife.forget(id);
        if (state.personas != null) state.personas.forget(id);
    }

    private static State state(MinecraftServer server) {
        return STATES.computeIfAbsent(server, ignored -> new State());
    }

    private static final class Upload {
        final UUID exchange;
        final ResourceLocation dimension;
        final Operation draft;
        final MediaKind kind;
        final List<UploadPart> parts;
        final int byteSize;
        final long started = System.nanoTime();
        final List<byte[]> completed = new ArrayList<>();
        SpaceImageTransfer transfer;

        Upload(UUID exchange, ResourceLocation dimension, Operation draft, MediaKind kind,
               List<UploadPart> parts, int byteSize) {
            this.exchange = exchange;
            this.dimension = dimension;
            this.draft = draft;
            this.kind = kind;
            this.parts = parts;
            this.byteSize = byteSize;
            startPart();
        }

        void startPart() {
            var next = parts.get(completed.size());
            transfer = new SpaceImageTransfer(next.size(), next.hash());
        }
    }

    private record TrackedMaid(TamableAnimal entity, UUID owner) {}
    private record ReminderTask(UUID postId, String maidId) {}
    private record SmartOpportunity(long openedAt, boolean continuation) {}

    private record AutomaticInteraction(UUID postId, UUID replyId, SpaceSubject recipient, SmartOpportunity smart) {
        AutomaticInteraction(UUID postId, UUID replyId, SpaceSubject recipient) {
            this(postId, replyId, recipient, null);
        }
        boolean sameTrigger(AutomaticInteraction other) {
            return other != null && postId.equals(other.postId) && Objects.equals(replyId, other.replyId)
                    && Objects.equals(recipient, other.recipient);
        }

        boolean replying() { return replyId != null; }
        Stage stage() { return replying() ? Stage.SPACE_REPLY : Stage.SPACE_COMMENT; }
        UUID reference() { return replying() ? replyId : postId; }
    }

    private record QueuedInteraction(UUID ownerId, ServerPlayer publisher,
                                     Map<String, SocialPolicyStore.OutingPermission> permissions, long queuedAt,
                                     long dueAt, int intervalSeconds) {
        QueuedInteraction afterAttempt(long now) {
            return new QueuedInteraction(ownerId, publisher, permissions, queuedAt,
                    now + 1_000L * intervalSeconds, intervalSeconds);
        }
    }

    private record AutomaticCommentCandidate(TrackedMaid tracked, ServerLevel level,
                                             MaidSpacePublishing.AutomaticCommentModel model,
                                             SocialPolicyStore.OutingPermission permission) {}

    private record LifeEnvironment(net.minecraft.core.BlockPos position, MaidLifeProfile.Situation situation) {}

    private static final class State {
        final Map<ServerPlayer, Upload> uploads = new IdentityHashMap<>();
        final Map<ServerPlayer, Map<Class<?>, Long>> rates = new IdentityHashMap<>();
        final Map<String, TrackedMaid> maids = new HashMap<>();
        final Map<UUID, SpaceFeed> feeds = new HashMap<>();
        final Map<UUID, SpaceSuggestion> spaceSuggestions = new HashMap<>();
        final MaidLifeSchedule lifeSchedule = new MaidLifeSchedule();
        final Map<String, LifeSampling> lifeSampling = new HashMap<>();
        final Map<String, LifeEnvironment> lifeEnvironment = new HashMap<>();
        final Map<String, UUID> lastOwners = new HashMap<>();
        final Map<TamableAnimal, StableIdProvider> unidentified = new IdentityHashMap<>();
        final LinkedHashMap<AutomaticInteraction, QueuedInteraction> autoComments = new LinkedHashMap<>();
        PriorityQueue<SpaceStore.ScheduledReminder> scheduledReminders;
        PriorityQueue<PendingLike> scheduledLikes;
        long retryLikesAt = Long.MIN_VALUE;
        final Set<ReminderTask> activeReminders = new HashSet<>();
        AutomaticInteraction activeAutoComment;
        MaidNewsSchedule maidNews;
        MaidSourceActivity maidActivity;
        MaidLifeStore maidLife;
        private MaidAgreements agreements;

        MaidAgreements agreements() {
            if (agreements == null) agreements = new MaidAgreements();
            return agreements;
        }
        SocialPolicyStore socialPolicy;
        GroupActivityService groupActivities;
        SocialPersonaService personas;
        long lastLifePoll = Long.MIN_VALUE;
        MaidLifeDecision lifeDecisions;
        PrivateDirector privateDirector;
        final WorldEventDecision worldEvents = new WorldEventDecision();
        boolean invalidateOwners;

        // The isolated debug driver can control this world's time and capture the two outgoing model messages.
        private LongSupplier lifeClock = System::currentTimeMillis;
        private BiConsumer<String, String> lifeModelTrace;
        private BiConsumer<SocialPolicyStore.Request, String> spaceRequestTrace;
        private BiConsumer<SocialPolicyStore.Request, SocialModel.Reply> spaceResponseTrace;

        private Optional<SocialModel> traceLifeModel(Optional<SocialModel> available) {
            var trace = lifeModelTrace;
            if (trace == null) return available;
            return available.map(model -> {
                if (model instanceof SocialModel.Tracked tracked) {
                    SocialModel.Tracked wrapped = (instruction, input, observer) -> {
                        trace.accept(instruction, input);
                        return tracked.request(instruction, input, observer);
                    };
                    return wrapped;
                }
                return (instruction, input) -> {
                    trace.accept(instruction, input);
                    return model.request(instruction, input);
                };
            });
        }

        boolean acquire(ServerPlayer player, Class<?> operation) {
            var operations = rates.computeIfAbsent(player, ignored -> new HashMap<>());
            long now = System.nanoTime();
            Long previous = operations.get(operation);
            if (previous != null && now - previous < RATE_INTERVAL) return false;
            operations.put(operation, now);
            return true;
        }

        UUID owner(MinecraftServer server, String id) {
            if (!MaidModPresence.isLoaded()) return null;
            TrackedMaid loaded = maids.get(id);
            if (loaded != null) return loaded.entity().getOwnerUUID();
            for (var candidate : unidentified.entrySet()) {
                if (id.equals(candidate.getValue().getStableId())) return candidate.getKey().getOwnerUUID();
            }
            if (lastOwners.containsKey(id)) return lastOwners.get(id);
            // Same offline ownership source as archive access.
            var entry = MaidContactBook.get(server).getEntry(id);
            if (entry == null || entry.getOwnerUuid().isEmpty()) return null;
            try {
                UUID owner = UUID.fromString(entry.getOwnerUuid());
                if (!owner.toString().equals(entry.getOwnerUuid())) return null;
                lastOwners.put(id, owner);
                return owner;
            } catch (IllegalArgumentException invalidOwner) {
                HuhuTalk.LOGGER.warn("Invalid stored owner for maid space {}", id);
                return null;
            }
        }
    }
}
