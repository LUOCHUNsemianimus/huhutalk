package com.huhutalk.client.space;

import com.huhutalk.HuhuTalk;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.chat.PlayerImageMessageProtocol.ErrorCode;
import com.huhutalk.common.space.SpaceImageTransfer;
import com.huhutalk.common.space.ProfileAlbum;
import com.huhutalk.common.space.SpaceModels.Image;
import com.huhutalk.common.space.SpaceModels.MediaKind;
import com.huhutalk.common.space.SpaceModels.Voice;
import com.huhutalk.common.space.SpaceModels;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.space.SpaceModels.MaidVisibilityChange;
import com.huhutalk.common.space.SpaceModels.PlayerVisibility;
import com.huhutalk.common.space.SpaceSubject;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.C2SSpacePacket;
import com.huhutalk.network.SpaceLikeSettingsPayloads;
import com.huhutalk.network.SpaceLikersPayloads;
import com.huhutalk.network.SpaceInteractionTimingPayloads;
import com.huhutalk.network.SpaceParticipationPayloads;
import com.huhutalk.network.SpaceRestorePayloads;
import com.huhutalk.network.S2CSpacePacket;
import com.huhutalk.network.SpaceParticipationOutcomePayloads;
import com.huhutalk.network.transport.PacketTransport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import com.huhutalk.network.transport.PacketDistributor;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.huhutalk.network.S2CSpacePacket.*;

/** Client-thread API. The page owns presentation state and can subscribe while open. */
@EventBusSubscriber(modid = HuhuTalk.MOD_ID, value = Dist.CLIENT)
public final class SpaceClient {
    private static final long REQUEST_TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private static final int MAX_REQUESTS = 8;
    private static final Map<UUID, Pending> PENDING = new HashMap<>();
    private static final List<Consumer<Update>> OBSERVERS = new ArrayList<>();
    private static Session session;
    private static ClientPacketListener loggingOut;
    private static ClientLevel unloading;

    private SpaceClient() {}

    public enum Update {
        /** A new read can replace displayed records. */
        CHANGED,
        /** Drop displayed records and images before requesting fresh data. */
        INVALIDATED,
        /** Drop all display state and drafts. Query again once available. */
        SESSION_CHANGED
    }

    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /** Reuse this handle to retry the same draft. Create a new handle when starting another draft. */
    public static final class Draft {
        private final UUID id = UUID.randomUUID();
        private final Session session;

        private Draft(Session session) {
            this.session = session;
        }
    }

    public static Subscription observe(Consumer<Update> observer) {
        syncSession();
        OBSERVERS.add(Objects.requireNonNull(observer));
        return () -> OBSERVERS.remove(observer);
    }

    public static boolean available() {
        syncSession();
        return supports(session);
    }

    public static Draft newDraft() {
        syncSession();
        return new Draft(session);
    }

    public static CompletableFuture<Result> feed(long cursor, int limit) {
        return request(new C2SSpacePacket.Feed(cursor, limit));
    }

    public static CompletableFuture<Result> author(SpaceSubject author, long cursor, int limit) {
        return request(new C2SSpacePacket.Author(author, cursor, limit));
    }

    public static CompletableFuture<Result> detail(UUID postId) {
        return request(new C2SSpacePacket.Detail(postId));
    }

    public static CompletableFuture<Result> forward(UUID postId, SpaceSubject recipient) {
        return forward(UUID.randomUUID(), postId, recipient);
    }

    public static CompletableFuture<Result> forward(UUID requestId, UUID postId, SpaceSubject recipient) {
        return request(requestId, new C2SSpacePacket.Forward(postId, recipient), null, null);
    }

    public static CompletableFuture<Result> comments(UUID postId, long cursor, int limit) {
        return request(new C2SSpacePacket.Comments(postId, cursor, limit));
    }

    public static CompletableFuture<Result> like(UUID postId, boolean liked) {
        return request(new C2SSpacePacket.Like(postId, liked));
    }

    public static CompletableFuture<Result> comment(UUID postId, Draft draft, String text) {
        return comment(postId, draft, text, null);
    }

    public static CompletableFuture<Result> comment(UUID postId, Draft draft, String text, UUID targetId) {
        if (!current(draft)) return failure(ErrorCode.INVALID_REQUEST);
        return request(new C2SSpacePacket.Comment(postId, draft.id, text, targetId));
    }

    public static CompletableFuture<Result> publish(Draft draft, String text, byte[] png) {
        return publish(draft, PlayerVisibility.PUBLIC, text, png);
    }

    public static CompletableFuture<Result> publish(Draft draft, PlayerVisibility visibility, String text, byte[] png) {
        return publish(draft, visibility, text, MediaKind.IMAGE, png);
    }

    public static CompletableFuture<Result> publish(Draft draft, PlayerVisibility visibility, String text,
                                                    MediaKind kind, byte[] media) {
        return publishMedia(draft, visibility, text, kind, media == null ? List.of() : List.of(media), List.of());
    }

    public static CompletableFuture<Result> publishGallery(Draft draft, PlayerVisibility visibility, String text,
                                                           List<byte[]> images) {
        return publishMedia(draft, visibility, text, MediaKind.IMAGE, images, List.of());
    }

    public static CompletableFuture<Result> reminders(UUID postId) {
        return request(new C2SSpacePacket.ReminderQuery(postId));
    }

    public static CompletableFuture<Result> publishMedia(Draft draft, PlayerVisibility visibility, String text,
                                                          MediaKind kind, List<byte[]> media, List<String> reminders) {
        if (!current(draft) || media.size() > SpaceModels.MAX_POST_IMAGES) return failure(ErrorCode.INVALID_REQUEST);
        var post = new C2SSpacePacket.Publish(draft.id, visibility, text, reminders);
        if (media.isEmpty()) return request(post);
        int limit = kind == MediaKind.VOICE ? SpaceModels.MAX_VOICE_BYTES : PlayerImageMessageProtocol.MAX_IMAGE_BYTES;
        for (byte[] part : media) {
            if (part == null || part.length == 0) return failure(ErrorCode.IMAGE_INVALID);
            if (part.length > limit) return failure(ErrorCode.IMAGE_TOO_LARGE);
        }
        if (PENDING.values().stream().anyMatch(pending -> pending.upload != null)) return failure(ErrorCode.BUSY);
        var upload = media.stream().map(byte[]::clone).toList();
        var parts = upload.stream().map(bytes ->
                new C2SSpacePacket.UploadPart(bytes.length, VoiceUploadProtocol.sha256Hex(bytes))).toList();
        if (parts.size() == 1) {
            var first = parts.get(0);
            return request(new C2SSpacePacket.Begin(post, first.size(), first.hash(), kind), upload, null);
        }
        return request(new C2SSpacePacket.BeginGallery(post, parts), upload, null);
    }

    public static CompletableFuture<Result> image(UUID postId, Image image) {
        return request(new C2SSpacePacket.ReadImage(postId, image.sha256()), null,
                new Download(image.sha256(), image.byteSize(), false));
    }

    public static VoiceMessageRef voiceRef(UUID postId, Voice voice) {
        return new VoiceMessageRef(postId.toString(), voice.sha256(), voice.byteSize(), voice.durationMillis(), "space");
    }

    public static CompletableFuture<byte[]> voice(VoiceMessageRef ref) {
        var read = request(new C2SSpacePacket.ReadVoice(UUID.fromString(ref.messageId()), ref.contentHash()), null,
                new Download(ref.contentHash(), ref.byteSize(), true));
        var audio = read.thenApply(result -> {
            if (result instanceof VoiceData data) return data.wav();
            throw new IllegalStateException("Space voice is unavailable");
        });
        audio.whenComplete((value, error) -> {
            if (audio.isCancelled()) read.cancel(false);
        });
        return audio;
    }

    /** Profile/album UI methods share the space session and its invalidation notifications. */
    public static boolean profileAlbumAvailable() {
        return available() && supports(session);
    }

    public static CompletableFuture<Result> profile(SpaceSubject subject) {
        return request(new C2SSpacePacket.ReadProfile(subject));
    }

    public static CompletableFuture<Result> saveProfile(SpaceSubject subject, ProfileAlbum.Details details) {
        return request(new C2SSpacePacket.EditProfile(subject, details));
    }

    public static CompletableFuture<Result> setMaidAlbumPublishing(SpaceSubject maid, boolean enabled) {
        return request(new C2SSpacePacket.SetMaidAlbumPublishing(maid, enabled));
    }

    public static CompletableFuture<Result> publishAlbumPhoto(SpaceSubject subject, Draft draft, byte[] png) {
        return uploadProfilePhoto(draft, png, part -> new C2SSpacePacket.BeginAlbumPhoto(subject, draft.id, part));
    }

    /** An explicit owner action. Leave alsoInAlbum false unless the user selects it. */
    public static CompletableFuture<Result> publishMaidPhotoPost(SpaceSubject maid, Draft draft, String text,
                                                                 byte[] png, boolean alsoInAlbum) {
        return uploadProfilePhoto(draft, png, part ->
                new C2SSpacePacket.BeginMaidPhotoPost(maid, draft.id, text, alsoInAlbum, part));
    }

    private static CompletableFuture<Result> uploadProfilePhoto(Draft draft, byte[] png,
            java.util.function.Function<C2SSpacePacket.UploadPart, C2SSpacePacket.ProfileOperation> begin) {
        if (!current(draft)) return failure(ErrorCode.INVALID_REQUEST);
        if (png == null || png.length == 0) return failure(ErrorCode.IMAGE_INVALID);
        if (png.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) return failure(ErrorCode.IMAGE_TOO_LARGE);
        if (PENDING.values().stream().anyMatch(pending -> pending.upload != null)) return failure(ErrorCode.BUSY);
        byte[] upload = png.clone();
        var part = new C2SSpacePacket.UploadPart(upload.length, VoiceUploadProtocol.sha256Hex(upload));
        return request(begin.apply(part), List.of(upload), null);
    }

    public static CompletableFuture<Result> linkAlbumPhoto(SpaceSubject subject, Draft draft,
                                                           ProfileAlbum.PostPhoto source) {
        if (!current(draft)) return failure(ErrorCode.INVALID_REQUEST);
        return request(new C2SSpacePacket.LinkAlbumPhoto(subject, draft.id, source));
    }

    public static CompletableFuture<Result> removeAlbumPhoto(SpaceSubject subject, UUID id) {
        return request(new C2SSpacePacket.RemoveAlbumPhoto(subject, id));
    }

    public static CompletableFuture<Result> albumPhoto(SpaceSubject subject, ProfileAlbum.Photo photo) {
        var image = photo.image();
        return request(new C2SSpacePacket.ReadAlbumPhoto(subject, photo.id(), image.sha256()), null,
                new Download(image.sha256(), image.byteSize(), false));
    }

    public static CompletableFuture<Result> maidVisibility(SpaceSubject maid) {
        return request(new C2SSpacePacket.ReadPolicy(maid));
    }

    public static CompletableFuture<Result> maidPolicyState(SpaceSubject maid) {
        return privacyAvailable() ? request(new C2SSpacePacket.ReadPolicyState(maid)) : maidVisibility(maid);
    }

    private static boolean privacyAvailable() {
        return available() && supports(session);
    }

    public static CompletableFuture<Result> privacySettings() {
        return request(new C2SSpacePacket.ReadPrivacy());
    }

    public static CompletableFuture<Result> groupSharing(C2SSpacePacket.PrivacyOperation operation) {
        return request(operation);
    }

    public static CompletableFuture<Result> contactPrivacy(UUID contact) {
        return request(new C2SSpacePacket.ReadContactPrivacy(contact));
    }

    public static CompletableFuture<Result> saveContactPrivacy(UUID contact, SpaceModels.ContactPrivacy rules) {
        return request(new C2SSpacePacket.SetContactPrivacy(contact, rules));
    }

    public static CompletableFuture<Result> savePrivacy(C2SSpacePacket.WritePrivacy change) {
        return request(change);
    }

    public static CompletableFuture<Result> setMaidVisibility(SpaceSubject maid, MaidVisibilityChange change) {
        return request(new C2SSpacePacket.WritePolicy(maid, change));
    }

    private static boolean current(Draft draft) {
        syncSession();
        return session != null && draft != null && draft.session == session;
    }

    private static CompletableFuture<Result> request(C2SSpacePacket.Operation operation) {
        return request(operation, null, null);
    }

    private static CompletableFuture<Result> request(C2SSpacePacket.Operation operation, List<byte[]> upload, Download media) {
        return request(UUID.randomUUID(), operation, upload, media);
    }

    private static CompletableFuture<Result> request(UUID requestId, C2SSpacePacket.Operation operation,
                                                     List<byte[]> upload, Download media) {
        if (!available()) return failure(ErrorCode.NO_PERMISSION);
        if (operation instanceof C2SSpacePacket.PrivacyOperation && !supports(session)) {
            return failure(ErrorCode.NO_PERMISSION);
        }
        if (operation instanceof C2SSpacePacket.ProfileOperation && !supports(session)) {
            return failure(ErrorCode.NO_PERMISSION);
        }
        if (PENDING.size() >= MAX_REQUESTS || PENDING.containsKey(requestId)) return failure(ErrorCode.BUSY);
        boolean keepOnInvalidation = operation instanceof C2SSpacePacket.ReadPrivacy
                || operation instanceof C2SSpacePacket.WritePrivacy
                || operation instanceof C2SSpacePacket.ReadContactPrivacy
                || operation instanceof C2SSpacePacket.SetContactPrivacy || operation instanceof C2SSpacePacket.Forward;
        var pending = new Pending(requestId, session, upload, media, keepOnInvalidation);
        PENDING.put(pending.exchange, pending);
        pending.future.whenComplete((value, error) -> {
            if (pending.future.isCancelled()) Minecraft.getInstance().execute(() -> cancel(pending));
        });
        try {
            send(pending, operation);
        } catch (RuntimeException error) {
            HuhuTalk.LOGGER.warn("Could not send space request", error);
            finish(pending, new Failure(ErrorCode.INTERNAL));
        }
        return pending.future;
    }

    private static CompletableFuture<Result> failure(ErrorCode code) {
        return CompletableFuture.completedFuture(new Failure(code));
    }

    public static void receive(S2CSpacePacket packet, Player recipient) {
        syncSession();
        if (!supports(session) || recipient != Minecraft.getInstance().player) return;
        Result result = packet.result();
        if (packet.exchange().equals(NOTICE) && result instanceof Change change) {
            if (change.discard()) invalidate(Update.INVALIDATED);
            else notifyObservers(Update.CHANGED);
            return;
        }
        Pending pending = PENDING.get(packet.exchange());
        if (pending == null || pending.session != session) return;
        try {
            if (result instanceof UploadReady) {
                sendUpload(pending);
            } else if (result instanceof ImageStart start) {
                if (pending.media == null || start.size() != pending.media.size() || pending.download != null) {
                    throw new IllegalArgumentException("Unexpected space media start");
                }
                pending.download = new SpaceImageTransfer(start.size(), pending.media.hash());
            } else if (result instanceof ImageChunk chunk) {
                download(pending).add(chunk.index(), chunk.bytes());
            } else if (result instanceof ImageEnd) {
                byte[] bytes = download(pending).finish();
                finish(pending, pending.media.voice() ? new VoiceData(bytes) : new ImageData(bytes));
            } else if (result instanceof Change) {
                finish(pending, new Failure(ErrorCode.INVALID_REQUEST));
            } else {
                finish(pending, result);
            }
        } catch (IllegalArgumentException e) {
            finish(pending, new Failure(ErrorCode.IMAGE_INVALID));
        } catch (RuntimeException e) {
            HuhuTalk.LOGGER.warn("Space transfer failed", e);
            cancelUpload(pending);
            finish(pending, new Failure(ErrorCode.INTERNAL));
        }
    }

    private static SpaceImageTransfer download(Pending pending) {
        if (pending.download == null) throw new IllegalArgumentException("Space image start is missing");
        return pending.download;
    }

    private static void sendUpload(Pending pending) {
        if (pending.upload == null || pending.sent >= pending.upload.size()) {
            throw new IllegalArgumentException("Unexpected space upload receipt");
        }
        byte[] png = pending.upload.get(pending.sent++);
        int count = PlayerImageMessageProtocol.chunkCount(png.length);
        for (int index = 0; index < count; index++) {
            send(pending, new C2SSpacePacket.Chunk(index, SpaceImageTransfer.fragment(png, index)));
        }
        send(pending, new C2SSpacePacket.Commit());
    }

    private static void send(Pending pending, C2SSpacePacket.Operation operation) {
        var request = new C2SSpacePacket(pending.exchange, pending.session.level().dimension().location(), operation);
        if (operation instanceof C2SSpacePacket.PrivacyOperation) {
            PacketDistributor.sendToServer(new C2SSpacePacket.PrivacyPacket(request));
        } else if (operation instanceof C2SSpacePacket.ProfileOperation) {
            PacketDistributor.sendToServer(new C2SSpacePacket.ProfilePacket(request));
        } else {
            PacketDistributor.sendToServer(request);
        }
    }

    private static void finish(Pending pending, Result result) {
        if (PENDING.remove(pending.exchange, pending)) pending.future.complete(result);
    }

    private static void cancel(Pending pending) {
        if (PENDING.remove(pending.exchange, pending)) {
            if (pending.download != null) pending.download.cancel();
            cancelUpload(pending);
        }
    }

    private static void cancelUpload(Pending pending) {
        if (pending.upload == null || pending.session != session || !supports(session)) return;
        try {
            send(pending, new C2SSpacePacket.Cancel());
        } catch (RuntimeException error) {
            HuhuTalk.LOGGER.debug("Space upload cancellation could not be sent", error);
        }
    }

    private static boolean supports(Session current) {
        return current != null && current.connection().getConnection().isConnected();
    }

    private static void syncSession() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        var level = mc.level;
        if (connection != loggingOut) loggingOut = null;
        if (level != unloading) unloading = null;
        Session active = connection == null || level == null || mc.player == null
                || connection == loggingOut || level == unloading ? null : new Session(connection, level, mc.player.getUUID());
        if (Objects.equals(active, session)) return;
        session = active;
        var oldLikers = List.copyOf(LIKERS.values());
        LIKERS.clear();
        oldLikers.forEach(pending -> pending.request().future().cancel(false));
        var oldSettings = List.copyOf(SETTINGS.values());
        SETTINGS.clear();
        oldSettings.forEach(pending -> pending.future().cancel(false));
        invalidate(Update.SESSION_CHANGED);
    }

    private static void invalidate(Update reason) {
        // A save can invalidate timeline data before its own preference receipt arrives.
        var stale = PENDING.values().stream()
                .filter(pending -> reason == Update.SESSION_CHANGED || !pending.keepOnInvalidation).toList();
        stale.forEach(pending -> PENDING.remove(pending.exchange));
        notifyObservers(reason);
        for (Pending pending : stale) {
            if (pending.download != null) pending.download.cancel();
            cancelUpload(pending);
            pending.future.cancel(false);
        }
    }

    private static void notifyObservers(Update update) {
        for (Consumer<Update> observer : List.copyOf(OBSERVERS)) {
            try {
                observer.accept(update);
            } catch (RuntimeException error) {
                HuhuTalk.LOGGER.warn("Space page update failed", error);
            }
        }
    }

    public static void onLogout() {
        loggingOut = Minecraft.getInstance().getConnection();
        syncSession();
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level && Minecraft.getInstance().level == level) {
            unloading = level;
            syncSession();
        }
    }

    public static void tick() {
        syncSession();
        long now = System.nanoTime();
        for (var entry : List.copyOf(LIKERS.entrySet())) {
            var pending = entry.getValue().request();
            if (now - pending.started() >= REQUEST_TIMEOUT) {
                LIKERS.remove(entry.getKey(), entry.getValue());
                pending.future().completeExceptionally(new java.util.concurrent.TimeoutException("Space likers"));
            }
        }
        for (var entry : List.copyOf(SETTINGS.entrySet())) {
            var pending = entry.getValue();
            if (pending.future().isDone() || now - pending.started() >= REQUEST_TIMEOUT) {
                SETTINGS.remove(entry.getKey());
                pending.future().completeExceptionally(new java.util.concurrent.TimeoutException("Space settings"));
            }
        }
        for (Pending pending : List.copyOf(PENDING.values())) {
            if (now - pending.started >= REQUEST_TIMEOUT) {
                cancelUpload(pending);
                finish(pending, new Failure(ErrorCode.INTERNAL));
            }
        }
    }

    private static final Map<UUID, LikersRequest> LIKERS = new HashMap<>();

    public static boolean likersAvailable() {
        return available() && com.huhutalk.network.transport.PacketTransport.supports(session.connection().getConnection());
    }

    /** Call on the client thread. Start at zero and continue only with a nonzero nextCursor. */
    public static CompletableFuture<SpaceLikersPayloads.Result> likers(UUID postId, int cursor) {
        if (postId == null || cursor < 0 || cursor % SpaceModels.LIKER_PAGE_SIZE != 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid space likers request"));
        }
        if (!likersAvailable() || LIKERS.size() >= MAX_REQUESTS) {
            return CompletableFuture.failedFuture(new IllegalStateException("Space likers request unavailable"));
        }
        UUID exchange = UUID.randomUUID();
        var future = new CompletableFuture<SpaceLikersPayloads.Result>();
        var pending = new LikersRequest(postId, cursor, new LikersPending<>(session, System.nanoTime(), future));
        LIKERS.put(exchange, pending);
        future.whenComplete((result, error) -> Minecraft.getInstance().execute(() -> LIKERS.remove(exchange, pending)));
        try {
            PacketDistributor.sendToServer(new SpaceLikersPayloads.Request(exchange, postId, cursor));
        } catch (RuntimeException failure) {
            HuhuTalk.LOGGER.warn("Could not request space likers", failure);
            future.completeExceptionally(failure);
        }
        return future;
    }

    public static void receiveLikers(SpaceLikersPayloads.Result result, Player recipient) {
        syncSession();
        var pending = LIKERS.get(result.exchange());
        if (pending != null && pending.postId().equals(result.postId()) && pending.cursor() == result.cursor()
                && supports(session) && pending.request().session() == session
                && recipient == Minecraft.getInstance().player
                && System.nanoTime() - pending.request().started() < REQUEST_TIMEOUT) {
            pending.request().future().complete(result);
        }
    }

    private record LikersRequest(UUID postId, int cursor, LikersPending<SpaceLikersPayloads.Result> request) {}

    private record LikersPending<T>(Session session, long started, CompletableFuture<T> future) {}

    private static final Map<UUID, SettingsPending<?>> SETTINGS = new HashMap<>();

    public static CompletableFuture<SpaceLikeSettingsPayloads.Result> likeSettings(
            boolean save, boolean enabled, int probability, int delay, int scope) {
        return settings(SpaceLikeSettingsPayloads.Result.class, (exchange, current) ->
                new SpaceLikeSettingsPayloads.Request(exchange, current.player(),
                        current.level().dimension().location(), save, enabled, probability, delay, scope));
    }

    public static CompletableFuture<SpaceInteractionTimingPayloads.Result> interactionTiming(
            boolean save, int first, int interval) {
        return settings(SpaceInteractionTimingPayloads.Result.class, (exchange, current) ->
                new SpaceInteractionTimingPayloads.Request(exchange, current.player(),
                        current.level().dimension().location(), save, first, interval));
    }

    public static CompletableFuture<SpaceParticipationPayloads.Result> participation(
            boolean save, SpaceModels.Participation value) {
        return settings(SpaceParticipationPayloads.Result.class, (exchange, current) ->
                new SpaceParticipationPayloads.Request(exchange, current.player(),
                        current.level().dimension().location(), save, value.mode(), value.selected()));
    }

    public static CompletableFuture<SpaceParticipationPayloads.Result> restoreParticipation() {
        return settings(SpaceParticipationPayloads.Result.class, (exchange, current) ->
                new SpaceRestorePayloads.Request(exchange, current.player(), current.level().dimension().location()));
    }

    public static boolean participationOutcomesAvailable() {
        if (!available() || !PacketTransport.supports(session.connection().getConnection())) return false;
        var registered = PacketTransport.registeredOrder();
        return registered.contains(SpaceParticipationOutcomePayloads.Request.TYPE.id())
                && registered.contains(SpaceParticipationOutcomePayloads.Result.TYPE.id());
    }

    public static CompletableFuture<SpaceParticipationOutcomePayloads.Result> participationOutcomes(
            UUID postId, int cursor) {
        return settings(SpaceParticipationOutcomePayloads.Result.class, (exchange, current) ->
                new SpaceParticipationOutcomePayloads.Request(exchange, current.player(),
                        current.level().dimension().location(), postId, cursor));
    }

    private static <T> CompletableFuture<T> settings(Class<T> expected,
            java.util.function.BiFunction<UUID, Session, com.huhutalk.network.transport.CustomPacketPayload> packet) {
        if (!available() || SETTINGS.size() >= MAX_REQUESTS) {
            return CompletableFuture.failedFuture(new IllegalStateException("Space settings unavailable"));
        }
        UUID exchange = UUID.randomUUID();
        var pending = new SettingsPending<>(session, expected, new CompletableFuture<T>(), System.nanoTime());
        SETTINGS.put(exchange, pending);
        try {
            PacketDistributor.sendToServer(packet.apply(exchange, pending.session()));
        } catch (RuntimeException failure) {
            SETTINGS.remove(exchange);
            HuhuTalk.LOGGER.warn("Could not send space settings request", failure);
            pending.future().completeExceptionally(failure);
        }
        return pending.future();
    }

    public static void receiveSettings(Object result, UUID exchange, UUID owner, Player recipient) {
        syncSession();
        var pending = SETTINGS.get(exchange);
        if (!supports(session) || recipient != Minecraft.getInstance().player || pending == null
                || pending.session() != session || !owner.equals(session.player())
                || !pending.expected().isInstance(result)) return;
        SETTINGS.remove(exchange);
        pending.complete(result);
    }

    private record SettingsPending<T>(Session session, Class<T> expected,
                                      CompletableFuture<T> future, long started) {
        void complete(Object result) {
            future.complete(expected.cast(result));
        }
    }

    private record Session(ClientPacketListener connection, ClientLevel level, UUID player) {}
    private record Download(String hash, int size, boolean voice) {}

    private static final class Pending {
        final UUID exchange;
        final Session session;
        final List<byte[]> upload;
        final Download media;
        final boolean keepOnInvalidation;
        final long started = System.nanoTime();
        final CompletableFuture<Result> future = new CompletableFuture<>();
        SpaceImageTransfer download;
        int sent;

        Pending(UUID exchange, Session session, List<byte[]> upload, Download media, boolean keepOnInvalidation) {
            this.exchange = exchange;
            this.session = session;
            this.upload = upload;
            this.media = media;
            this.keepOnInvalidation = keepOnInvalidation;
        }
    }
}
