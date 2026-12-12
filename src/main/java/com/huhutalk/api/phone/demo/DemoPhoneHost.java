package com.huhutalk.api.phone.demo;

import com.huhutalk.HuhuTalk;
import com.huhutalk.client.render.PhoneScreenTarget;
import com.huhutalk.client.space.DemoGroupSource;
import com.huhutalk.client.space.DemoConversationSource;
import com.huhutalk.client.space.DemoSpaceSource;
import com.huhutalk.client.voice.DemoCallSource;
import com.huhutalk.phone.PhoneOverlay;
import com.huhutalk.phone.IPhonePage;
import com.huhutalk.phone.pages.ChatPage;
import com.huhutalk.phone.pages.DemoCallPages;
import com.huhutalk.phone.pages.DemoGroupPages;
import com.huhutalk.phone.pages.DemoSpacePages;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Client-thread entry point for a local phone demonstration. */
public final class DemoPhoneHost {
    private static Session active;

    private DemoPhoneHost() {}

    public enum ActorKind { PLAYER, MAID }

    public record Actor(UUID id, ActorKind kind, String displayName, byte[] skinPng) {
        public Actor {
            skinPng = DemoSpaceSource.validSkinHeader(skinPng) ? skinPng.clone() : null;
        }

        @Override public byte[] skinPng() {
            return skinPng == null ? null : skinPng.clone();
        }
    }

    public record Media(byte[] png, boolean sticker) {
        public Media { png = Objects.requireNonNull(png, "png").clone(); }
        @Override public byte[] png() { return png.clone(); }
        @Override public boolean equals(Object other) {
            return other instanceof Media media && sticker == media.sticker && Arrays.equals(png, media.png);
        }
        @Override public int hashCode() { return 31 * Arrays.hashCode(png) + Boolean.hashCode(sticker); }
    }

    public record Post(UUID id, UUID authorId, long createdAtMillis, String text, List<Media> media) {
        public Post(UUID id, UUID authorId, long createdAtMillis, String text) {
            this(id, authorId, createdAtMillis, text, List.of());
        }
        public Post { media = List.copyOf(media); }
    }

    public record Comment(UUID id, UUID postId, UUID authorId, long createdAtMillis, String text,
                          UUID replyToCommentId, Media media) {
        public Comment(UUID id, UUID postId, UUID authorId, long createdAtMillis, String text, UUID replyToCommentId) {
            this(id, postId, authorId, createdAtMillis, text, replyToCommentId, null);
        }
    }

    public record Group(UUID id, String title, List<UUID> memberIds) {
        public Group {
            memberIds = List.copyOf(memberIds);
        }
    }

    public enum MessageType { TEXT, EMOTE, IMAGE, FILE }

    /** IMAGE uses a local PhotoLibrary key; FILE carries an independent item snapshot. */
    public record ConversationMessage(UUID id, UUID authorId, MessageType type, String content, long createdAtMillis,
                                      com.huhutalk.phone.ItemTransfer.Payload item) {
        private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
        public ConversationMessage(UUID id, UUID authorId, MessageType type, String content, long createdAtMillis) {
            this(id, authorId, type, content, createdAtMillis, null);
        }
        public ConversationMessage { item = copyItem(item); }
        @Override public com.huhutalk.phone.ItemTransfer.Payload item() { return copyItem(item); }
        private static com.huhutalk.phone.ItemTransfer.Payload copyItem(com.huhutalk.phone.ItemTransfer.Payload value) {
            return value == null ? null : GSON.fromJson(GSON.toJson(value), com.huhutalk.phone.ItemTransfer.Payload.class);
        }
    }
    public record Conversation(UUID id, UUID localActorId, UUID peerActorId, List<ConversationMessage> messages) {
        public Conversation { messages = List.copyOf(messages); }
    }

    public enum CallDisplay { OVERLAY, PHONE_FULLSCREEN }

    public record IncomingCall(UUID id, UUID callerId, CallDisplay display, UUID groupId) {}

    public record GroupMessage(UUID id, UUID groupId, UUID authorId, long createdAtMillis, String text, Media media) {
        public GroupMessage(UUID id, UUID groupId, UUID authorId, long createdAtMillis, String text) {
            this(id, groupId, authorId, createdAtMillis, text, null);
        }
    }

    public static Session open() {
        Minecraft mc = client();
        checkContext();
        if (active != null) throw new IllegalStateException("Close the active demo phone session first");
        active = new Session(mc.level, mc.getConnection());
        return active;
    }

    /** Internal lifecycle hook for the phone client. */
    public static void checkContext() {
        Minecraft mc = client();
        if (active != null && (active.level != mc.level || active.connection != mc.getConnection())) {
            active.close();
        }
    }

    /** Internal lifecycle hook for the phone world reset. */
    public static void reset() {
        if (active != null) active.close();
    }

    /** Internal hook for synchronous player phone entry. */
    public static boolean enterPreparedPhone() {
        checkContext();
        if (active == null || active.onPhoneOpen == null) return false;
        try {
            active.runPreparedPhone();
            return true;
        } catch (RuntimeException failure) {
            HuhuTalk.LOGGER.error("Prepared demo phone entry failed", failure);
            return false;
        }
    }

    /** Internal hook to explicitly discard the pending callback. */
    public static void cancelPreparedPhone() {
        if (active != null) active.onPhoneOpen = null;
    }

    /** The active local demo feed, if the script has opened one. */
    public static IPhonePage spaceFeedPage() {
        return active == null ? null : active.pages.spaceFeedPage();
    }

    private static Minecraft client() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) throw new IllegalStateException("Demo phone requires the client thread");
        return mc;
    }

    public static final class Session implements AutoCloseable {
        private Runnable onPhoneOpen;
        private ClientLevel level;
        private ClientPacketListener connection;
        private final DemoSpaceSource source = new DemoSpaceSource();
        private final DemoConversationSource conversations = new DemoConversationSource(source);
        private final DemoGroupSource groups = new DemoGroupSource(source);
        private final DemoSpacePages pages = new DemoSpacePages(source);

        private final DemoCallSource calls = new DemoCallSource(source, groups);

        private Session(ClientLevel level, ClientPacketListener connection) {
            this.level = level;
            this.connection = connection;
        }

        /** Arm the next player entry without opening the phone. Close to cancel. */
        public void preparePhone(Runnable onOpen) {
            requireActive();
            Objects.requireNonNull(onOpen, "onOpen");
            if (onPhoneOpen != null) throw new IllegalStateException("Demo phone entry is already prepared");
            onPhoneOpen = onOpen;
        }

        /** Consume the prepared callback now, using a local opening when necessary. */
        public void openPreparedPhone() {
            requireActive();
            runPreparedPhone();
        }

        private void runPreparedPhone() {
            Runnable callback = onPhoneOpen;
            if (callback == null) return;
            onPhoneOpen = null;
            try {
                PhoneOverlay.beginPreparedDemo(pages);
                callback.run();
            } catch (RuntimeException | Error failure) {
                try {
                    close();
                } catch (RuntimeException cleanupFailure) {
                    if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
                }
                throw failure;
            }
        }

        /** Display and own an existing isolated private chat. */
        public void openPrivateChat(ChatPage page) {
            requireActive();
            if (!Objects.requireNonNull(page, "page").isDemoIsolated()) {
                throw new IllegalArgumentException("Private demo chat must be isolated");
            }
            pages.openPrivateChat(page);
        }

        /** Atomically replace the local inbox after validating every conversation. */
        public void loadConversations(List<Conversation> entries) {
            requireActive();
            conversations.load(entries);
        }

        public void openConversationList() {
            requireActive();
            pages.openConversationList(conversations);
        }

        public void putActor(Actor actor) {
            requireActive();
            if (source.putActor(actor)) pages.replaceAvatar(actor);
        }

        public void putPost(Post post) {
            requireActive();
            source.putPost(post);
        }

        public void putComment(Comment comment) {
            requireActive();
            source.putComment(comment);
        }

        public void like(UUID postId, UUID actorId) {
            requireActive();
            source.like(postId, actorId);
        }

        public void openSpace(UUID ownerId) {
            requireActive();
            pages.open(source.subject(ownerId));
        }

        public void openSpaceFeed(UUID viewerId) {
            requireActive();
            pages.openFeed(source.subject(viewerId));
        }

        public void setSpaceViewer(UUID viewerId) {
            requireActive();
            pages.setFeedViewer(source.subject(viewerId));
        }

        public void defineGroup(Group group) {
            requireActive();
            groups.define(group);
        }

        public void openGroup(UUID groupId) {
            requireActive();
            DemoGroupPages.open(pages, groups.view(groupId));
        }

        public void addGroupMessage(GroupMessage message) {
            requireActive();
            if (groups.add(message)) PhoneScreenTarget.markDirty();
        }

        public void showIncomingCall(IncomingCall call) {
            requireActive();
            if (calls.show(call)) {
                DemoCallPages.show(pages, calls, call, call.groupId() == null ? null : groups.view(call.groupId()).definition());
            }
        }

        @Override public void close() {
            client();
            if (active != this) return;
            active = null;
            onPhoneOpen = null;
            calls.close();
            pages.close();
            groups.close();
            conversations.close();
            source.close();
            level = null;
            connection = null;
        }

        private void requireActive() {
            checkContext();
            if (active != this) throw new IllegalStateException("Demo phone session is closed");
        }
    }
}
