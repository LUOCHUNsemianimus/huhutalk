package com.huhutalk.core.space;

import com.huhutalk.integration.maid.MaidAgreements;
import com.huhutalk.HuhuTalk;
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
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.MaidVisibility;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.PlayerFeedPreference;
import com.huhutalk.common.space.SpaceModels.Post;
import com.huhutalk.common.space.SpaceModels.PostView;
import com.huhutalk.common.space.SpaceModels.PrivacySettings;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.MaidCallInvitation;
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
import com.huhutalk.core.social.HomeOuting;
import com.huhutalk.core.social.MaidLifeDecision;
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
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
                    if (current.parts.size() == 1) {
                        yield savePlayer(server, state, player, current.draft, current.kind, current.completed.getFirst());
                    }
                    Post post = store(server, state).publishPlayerGallery(player.getUUID(), current.draft.draftId(),
                            current.draft.visibility(), current.draft.text(), current.completed, MaidModPresence.isLoaded());
                    yield new S2CSpacePacket.Published(post);
                }
                case Publish draft -> savePlayer(server, state, player, draft, MediaKind.IMAGE, null);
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
                case ReadPrivacy ignored -> new S2CSpacePacket.Preferences(privacySettings(player));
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
            } else if (operation instanceof WritePolicy policy && result instanceof S2CSpacePacket.Policy) {
                notifyChange(server, policy.change() != MaidVisibilityChange.PUBLIC_INCLUDE_HISTORY);
            }
            if (MaidModPresence.isLoaded()) {
                if (result instanceof S2CSpacePacket.Published published && SpaceStore.isAutomaticCommentPost(published.post())) {
                    queueAutomaticInteraction(server, state, player.getUUID(), player,
                            new AutomaticInteraction(published.post().id(), null, null));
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
    public static Optional<Post> postForMaidForward(ServerPlayer sender, TamableAnimal maid, UUID postId) throws IOException {
        var server = authenticatedServer(sender);
        if (!maid.isOwnedBy(sender)) return Optional.empty();
        return store(server, state(server)).forwardablePost(SpaceSubject.player(sender.getUUID()),
                maidOperator(server, maid), postId);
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
        var likers = view.likers().stream().map(liker -> {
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
        return new PostView(view.post(), view.likeCount(), view.likedByViewer(), view.commentCount(),
                likers, view.recentComments());
    }

    private static S2CSpacePacket.Result begin(State state, ServerPlayer player, C2SSpacePacket packet,
                                               Publish draft, MediaKind kind, List<UploadPart> parts) {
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

    private static S2CSpacePacket.Published savePlayer(MinecraftServer server, State state, ServerPlayer player,
                                                        Publish draft, MediaKind kind, byte[] media) throws IOException {
        SpaceStore store = store(server, state);
        Post post = MaidModPresence.isLoaded()
                ? store.publishPhonePost(player.getUUID(), draft.draftId(), draft.visibility(), draft.text(), kind, media)
                : store.publishPlayer(player.getUUID(), draft.draftId(), draft.visibility(), draft.text(), kind, media);
        return new S2CSpacePacket.Published(post);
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

    /** A picnic recap follows the same owner-bound visibility rules as other life posts. */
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
            life(server, state(server)).record(scope.owner(), scope.maidId(),
                    new MaidLifeProfile.Event(kind, audience, reference, tick), outputs,
                    photos.stream().map(hash -> new MaidLifeFacts.Photo(kind.source(), audience, reference, hash, tick))
                            .toList());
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
        return new SpaceStore(server.getWorldPath(LevelResource.ROOT), maid -> state.owner(server, maid));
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
            } catch (IOException error) {
                HuhuTalk.LOGGER.warn("Could not advance group activities", error);
            }
        }
        State state = STATES.get(server);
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
            var recipient = store(server, state).automaticReplyRecipient(postId, comment).orElse(null);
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

    private static void queueAutomaticInteraction(MinecraftServer server, State state, UUID ownerId,
                                                  ServerPlayer publisher, AutomaticInteraction event) {
        if (event.equals(state.activeAutoComment) || state.autoComments.containsKey(event)
                || state.autoComments.size() >= MAX_PENDING_AUTO_COMMENTS) return;
        try {
            var policy = socialPolicy(server);
            var allowed = policy.effectiveOwner(ownerId);
            long now = state.lifeClock.getAsLong();
            if (!allowed.spaceComment() || (event.replying() && !allowed.spaceReply())
                    || policy.usedToday(now) >= policy.world().dailyLimit()) return;
            var permissions = new LinkedHashMap<String, SocialPolicyStore.OutingPermission>();
            var candidates = event.replying() ? List.of(event.recipient().id())
                    : state.maids.keySet().stream().sorted().toList();
            for (String id : candidates) {
                var maid = state.maids.get(id).entity();
                var scope = new SocialPolicyStore.Scope(ownerId, id);
                var effective = policy.effective(scope);
                if (!ownerId.equals(maid.getOwnerUUID()) || !MaidSpacePublishing.hasPhone(maid)
                        || !effective.spaceComment() || (event.replying() && !effective.spaceReply())) continue;
                permissions.put(id, policy.channelPermission(scope, Channel.SPACE_INTERACTION));
            }
            if (!permissions.isEmpty()) state.autoComments.put(event, new QueuedInteraction(ownerId, publisher, permissions, now));
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not queue automatic space interaction for {}", event.reference(), failure);
        }
    }

    private static void tickAutomaticComments(MinecraftServer server, State state) {
        if (state.activeAutoComment != null || state.autoComments.isEmpty()) return;
        var queued = state.autoComments.pollFirstEntry();
        var event = queued.getKey();
        var publisher = queued.getValue().publisher();
        if (!event.replying() && !isOnline(server, publisher)) return;
        try {
            var policy = socialPolicy(server);
            var ownerId = queued.getValue().ownerId();
            long now = state.lifeClock.getAsLong();
            if (policy.usedToday(now) >= policy.world().dailyLimit()
                    || now - queued.getValue().queuedAt() >= TimeUnit.MINUTES.toMillis(2)) return;
            Map<SpaceSubject, AutomaticCommentCandidate> candidates = new LinkedHashMap<>();
            for (var saved : queued.getValue().permissions().entrySet()) {
                String id = saved.getKey();
                var scope = new SocialPolicyStore.Scope(ownerId, id);
                var tracked = state.maids.get(id);
                if (tracked == null || !policy.canDeliver(scope, Channel.SPACE_INTERACTION, saved.getValue())) continue;
                var maid = tracked.entity();
                if (!(maid.level() instanceof ServerLevel level)) continue;
                if (event.replying() && (policy.spaceReplyCoolingDown(scope, now)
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
            if (candidates.isEmpty()) return;
            var space = store(server, state);
            SpaceStore.AutomaticCommentClaim claim = null;
            SpaceSubject maid;
            String input;
            int attempt;
            if (event.replying()) {
                maid = candidates.keySet().iterator().next();
                var target = space.automaticReplyTarget(ownerId, event.postId(), event.replyId(), maid).orElse(null);
                if (target == null) return;
                input = MaidSpacePublishing.replyContext(candidates.get(maid).tracked().entity(), target);
                attempt = 1;
            } else {
                claim = space.claimAutomaticComment(ownerId, event.postId(), List.copyOf(candidates.keySet()),
                        next -> policy.spaceInteractionReady(new SocialPolicyStore.Scope(ownerId, next.maid().id()),
                                event.stage(), event.reference(), next.attempt(), now)).orElse(null);
                if (claim == null) return;
                maid = claim.maid();
                input = claim.text();
                attempt = claim.attempt();
            }
            var scope = new SocialPolicyStore.Scope(ownerId, maid.id());
            var reservation = policy.reserveSpaceInteraction(scope, event.stage(), event.reference(), attempt, now);
            if (reservation.request() == null) return;
            dispatchAutomaticInteraction(server, state, policy, publisher, event, candidates.get(maid),
                    reservation.request(), claim, input);
        } catch (IOException | RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not start automatic space interaction for {}", event.reference(), failure);
        }
    }

    private static void dispatchAutomaticInteraction(MinecraftServer server, State state, SocialPolicyStore policy,
                                                      ServerPlayer publisher, AutomaticInteraction event,
                                                      AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                                      SpaceStore.AutomaticCommentClaim claim, String input) throws IOException {
        state.activeAutoComment = event;
        try {
            if (state.spaceRequestTrace != null) state.spaceRequestTrace.accept(request, input);
            candidate.model().request(input, event.replying()).whenCompleteAsync((reply, failure) -> {
                if (STATES.get(server) != state) return;
                try {
                    if (state.spaceResponseTrace != null) state.spaceResponseTrace.accept(request, reply);
                    if (failure != null || reply == null) {
                        policy.settle(request.id(), Status.UNKNOWN, "no_callback", null, null);
                    } else if (reply.status() != Status.SUCCEEDED) {
                        policy.settle(request.id(), reply.status(), reply.result(), reply.usage(), null);
                    } else {
                        String outcome = finishAutomaticInteraction(server, state, policy, publisher, event, candidate,
                                request, claim, reply.text());
                        var status = switch (outcome) {
                            case "space_comment", "space_reply", "silent" -> Status.SUCCEEDED;
                            default -> Status.FAILED;
                        };
                        policy.settle(request.id(), status, outcome, reply.usage(), null);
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

    private static String finishAutomaticInteraction(MinecraftServer server, State state, SocialPolicyStore policy,
                                                      ServerPlayer publisher, AutomaticInteraction event,
                                                      AutomaticCommentCandidate candidate, SocialPolicyStore.Request request,
                                                      SpaceStore.AutomaticCommentClaim claim, String text) throws IOException {
        var scope = request.scope();
        var maid = candidate.tracked().entity();
        var level = candidate.level();
        var identity = SpaceSubject.maid(scope.maidId());
        if (!policy.canDeliverRequest(request, state.lifeClock.getAsLong())
                || !policy.canDeliver(scope, Channel.SPACE_INTERACTION, candidate.permission())
                || (!event.replying() && !isOnline(server, publisher))
                || state.maids.get(scope.maidId()) != candidate.tracked()
                || maid.level() != level || server.getLevel(level.dimension()) != level
                || MaidSpacePublishing.automaticCommentModel(server, scope.owner(), maid).isEmpty()
                || !maidOperator(server, maid).equals(identity)) return "eligibility_changed";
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
        return owner.isAlive() && owner.getServer() == server
                && server.getPlayerList().getPlayer(owner.getUUID()) == owner;
    }

    /** Called from the normal server tick; the same game tick is sampled at most once. */
    public static void tickMaidLife(MinecraftServer server) {
        if (!server.isSameThread() || !MaidModPresence.isLoaded()) return;
        State state = STATES.get(server);
        if (state == null) return;
        long now = server.overworld().getGameTime();
        if (now % MaidSourceActivity.POLL_TICKS != 0 || now == state.lastLifePoll) return;
        state.lastLifePoll = now;
        long wallTime = state.lifeClock.getAsLong();
        SocialPolicyStore social = null;
        try {
            social = socialPolicy(server);
            if (state.personas == null) state.personas = new SocialPersonaService(social);
            if (state.lifeDecisions == null) state.lifeDecisions = new MaidLifeDecision(social);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not open autonomous social state", failure);
        }
        for (var entry : state.maids.entrySet()) {
            TamableAnimal entity = entry.getValue().entity();
            var scope = activityScope(server, entity, entity.getOwnerUUID(), entry.getKey());
            if (scope == null) {
                forgetMaidObservation(state, entry.getKey());
                continue;
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(scope.owner());
            var sample = MaidSpacePublishing.observeLife(entity, owner);
            MaidWorldFactEvents.sampleHome(server, entity, scope.owner(), owner, sample.observedHome(),
                    now, MaidSourceActivity.POLL_TICKS);
            try {
                var preferences = social == null ? SocialPolicyStore.Preferences.DEFAULT
                        : social.preferences(new SocialPolicyStore.Scope(scope.owner(), scope.maidId()));
                life(server, state).observe(scope.owner(), scope.maidId(), now, sample, MaidSourceActivity.POLL_TICKS,
                        MaidSpacePublishing.hasWorkTask(sample), MaidSpacePublishing.observeInventory(entity, now),
                        Math.floorDiv(entity.level().getDayTime(), 24_000L), sample.observedHome(), preferences,
                        !entity.isOrderedToSit() && !sample.followingOwner());
            } catch (IOException failure) {
                HuhuTalk.LOGGER.warn("Could not open maid life archive", failure);
            }
            updateLegacyOuting(server, state, scope, entity, now);
            if (social != null && owner != null && isOnline(server, owner)) {
                if (state.worldEvents.busy(scope.owner())) continue;
                if (state.agreements().consider(owner, entity, scope.maidId(), social, state.lifeClock,
                        state::traceLifeModel, () -> STATES.get(server) == state
                                && activityScope(server, entity, scope.owner(), scope.maidId()) != null)) continue;
                if (considerWorldEvent(state, owner, entity, new SocialPolicyStore.Scope(scope.owner(), scope.maidId()),
                        social)) continue;
                considerLifeDecision(server, state, entry.getValue(), owner, scope, social, wallTime);
            }
        }
        try {
            if (state.maidLife != null) state.maidLife.checkpoint(now);
            if (state.maidActivity != null) state.maidActivity.checkpoint(now);
        } catch (IOException failure) {
            HuhuTalk.LOGGER.warn("Could not checkpoint maid life state", failure);
        }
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
                    model.provider(), model.modelName(), model.model(), server, state.lifeClock, (id, outlet, body) -> {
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
                                             SocialPolicyStore policy, long now) {
        Entity maid = tracked.entity();
        var scope = new SocialPolicyStore.Scope(activityScope.owner(), activityScope.maidId());
        try {
            var archive = life(server, state);
            if (considerStorageNotice(server, state, tracked, owner, scope, policy, archive, now)) return;
            var batch = archive.pending(scope).orElse(null);
            if (batch == null || !state.lifeDecisions.ready(scope, batch.id(), now)
                    || !MaidSpacePublishing.hasPhone(maid)) return;
            if (policy.lifeFactsReceipt(scope, batch.id()).isPresent()) {
                archive.claim(scope, batch.id(), now, policy);
                return;
            }

            java.util.function.BooleanSupplier current = () -> STATES.get(server) == state && isOnline(server, owner)
                    && state.maids.get(scope.maidId()) == tracked
                    && activityScope(server, maid, scope.owner(), scope.maidId()) != null
                    && MaidSpacePublishing.hasPhone(maid);
            SpaceSubject maidSubject = SpaceSubject.maid(scope.maidId());
            SpaceSubject ownerSubject = SpaceSubject.player(scope.owner());
            SpaceStore space = store(server, state);
            var effective = policy.effective(scope);
            var photo = effective.spacePost() ? lifeSpacePhoto(space, maidSubject, scope.owner(), batch) : null;
            boolean shareable = effective.spacePost() && MaidLifeDecision.shareable(batch, photo != null);
            boolean privateAllowed = effective.privateChat();
            boolean privateChat = privateAllowed && lifePrivateReady(owner, maid, scope.maidId());
            boolean privateFacts = MaidLifeDecision.privateFacts(batch) || MaidLifeDecision.shareable(batch, false);
            if (!shareable && (!privateChat || !privateFacts)) return;
            var options = new MaidLifeDecision.Options(privateChat, shareable, photo != null,
                    privateChat && MaidSpacePublishing.supportsGroupCapture(owner));
            var visibility = shareable ? space.explicitMaidVisibility(ownerSubject, maidSubject) : Optional.empty();

            String setting = MaidSocialModel.roleTemplate(maid).filter(value -> value.length() <= 32_767).orElse(null);
            var persona = setting == null ? null : policy.persona(scope, SocialPersona.fingerprint(setting)).orElse(null);
            if (setting != null && persona == null) {
                state.personas.consider(scope, setting, now, () -> state.traceLifeModel(MaidSocialModel.available(maid)),
                        server, () -> STATES.get(server) == state,
                        () -> current.getAsBoolean() && policy.effective(scope).social()
                                && MaidSocialModel.roleTemplate(maid).filter(setting::equals).isPresent());
                return;
            }
            String language = MaidSocialModel.chatLanguage(maid);
            state.lifeDecisions.consider(archive, scope, batch, options, setting, persona, language,
                    () -> state.traceLifeModel(MaidSocialModel.lifeDecision(maid)), server, () -> STATES.get(server) == state,
                    state.lifeClock,
                    decision -> current.getAsBoolean() && MaidSocialModel.roleTemplate(maid).filter(setting::equals).isPresent()
                            && language.equals(MaidSocialModel.chatLanguage(maid))
                            && MaidSocialModel.lifeDecision(maid).isPresent()
                            && (decision.outlet() != MaidLifeDecision.Outlet.SPACE
                                    || (visibility.equals(space.explicitMaidVisibility(ownerSubject, maidSubject))
                                            && (decision.photo() == null
                                                    || lifePhotoBytes(space, maidSubject, scope.owner(), photo).isPresent())))
                            && (decision.outlet() != MaidLifeDecision.Outlet.PRIVATE
                                    || lifePrivateReady(owner, maid, scope.maidId())),
                    (id, decision) -> {
                        if (decision.outlet() == MaidLifeDecision.Outlet.SPACE) {
                            byte[] image = decision.photo() == null ? null
                                    : lifePhotoBytes(space, maidSubject, scope.owner(), photo).orElseThrow();
                            Post post = space.publishLifeDecision(maidSubject, scope.owner(), id, decision.body(), image);
                            notifyChange(server, false);
                            return new MaidLifeDecision.Delivery(post.id(), "space_post");
                        }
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
                    });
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
            var model = state.traceLifeModel(MaidSocialModel.lifeDecision(maid));
            if (setting.isEmpty() || model.isEmpty()) return false;
            String language = MaidSocialModel.chatLanguage(maid);
            state.lifeDecisions.considerStorage(archive, scope, todo, setting.get(), language, model.get(),
                    server, () -> STATES.get(server) == state, state.lifeClock,
                    () -> isOnline(server, owner) && state.maids.get(scope.maidId()) == tracked
                            && activityScope(server, maid, scope.owner(), scope.maidId()) != null
                            && lifePrivateReady(owner, maid, scope.maidId())
                            && MaidSocialModel.roleTemplate(maid).equals(setting)
                            && language.equals(MaidSocialModel.chatLanguage(maid))
                            && MaidSocialModel.lifeDecision(maid).isPresent()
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
        forgetMaidObservation(state, id);
        UUID owner = maid.getOwnerUUID();
        state.lastOwners.put(id, owner);
        if (!Objects.equals(owner, previous.owner())) notifyChange(server, true);
    }

    private static void forgetMaidObservation(State state, String id) {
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
        final Publish draft;
        final MediaKind kind;
        final List<UploadPart> parts;
        final int byteSize;
        final long started = System.nanoTime();
        final List<byte[]> completed = new ArrayList<>();
        SpaceImageTransfer transfer;

        Upload(UUID exchange, ResourceLocation dimension, Publish draft, MediaKind kind,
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
    private record AutomaticInteraction(UUID postId, UUID replyId, SpaceSubject recipient) {
        boolean replying() { return replyId != null; }
        Stage stage() { return replying() ? Stage.SPACE_REPLY : Stage.SPACE_COMMENT; }
        UUID reference() { return replying() ? replyId : postId; }
    }

    private record QueuedInteraction(UUID ownerId, ServerPlayer publisher,
                                     Map<String, SocialPolicyStore.OutingPermission> permissions, long queuedAt) {}

    private record AutomaticCommentCandidate(TrackedMaid tracked, ServerLevel level,
                                             MaidSpacePublishing.AutomaticCommentModel model,
                                             SocialPolicyStore.OutingPermission permission) {}

    private static final class State {
        final Map<ServerPlayer, Upload> uploads = new IdentityHashMap<>();
        final Map<ServerPlayer, Map<Class<?>, Long>> rates = new IdentityHashMap<>();
        final Map<String, TrackedMaid> maids = new HashMap<>();
        final Map<String, UUID> lastOwners = new HashMap<>();
        final Map<TamableAnimal, StableIdProvider> unidentified = new IdentityHashMap<>();
        final LinkedHashMap<AutomaticInteraction, QueuedInteraction> autoComments = new LinkedHashMap<>();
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
            return available.map(model -> (instruction, input) -> {
                trace.accept(instruction, input);
                return model.request(instruction, input);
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
