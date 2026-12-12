package com.huhutalk.client.chat;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceImageTransfer;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.GroupMediaPayloads.Capture;
import com.huhutalk.network.GroupMediaPayloads.Operation;
import com.huhutalk.network.GroupMediaPayloads.Packet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import com.huhutalk.network.transport.PacketDistributor;
import com.huhutalk.network.transport.PacketTransport;
import com.huhutalk.phone.pages.GroupAvatar;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** One bounded upload and one bounded read per client connection. */
public final class GroupMediaClient {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(12);
    private static ClientPacketListener session;
    private static Pending<Void> upload;
    private static Pending<byte[]> read;
    private static Draft retry;
    private static long avatarRevision;
    private static long nextAvatarRead;


    private GroupMediaClient() {}

    public static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.getConnection().isConnected();
    }

    public static boolean avatarsAvailable() {
        var connection = Minecraft.getInstance().getConnection();
        return available() && PacketTransport.supports(connection.getConnection());
    }

    public static void avatarChanged(UUID group) {
        if (group != null) {
            avatarRevision++;
            GroupAvatar.invalidate(group);
        }
    }



    public static long avatarRevision() { return avatarRevision; }

    public static boolean avatarReadReady() {
        tick();
        return avatarsAvailable() && read == null && System.nanoTime() - nextAvatarRead >= 0;
    }

    public static CompletableFuture<Void> setAvatar(UUID group, byte[] png) {
        tick();
        if (!avatarsAvailable() || upload != null || png == null || png.length == 0
                || png.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group avatar upload unavailable"));
        }
        var pending = new Pending<Void>(UUID.randomUUID(), group, MessageType.IMAGE);
        upload = pending;
        PacketDistributor.sendToServer(Packet.avatarBegin(pending.request, group, png.length, VoiceUploadProtocol.sha256Hex(png)));
        sendChunks(pending.request, group, png);
        return pending.result;
    }

    public static CompletableFuture<byte[]> readAvatar(UUID group) {
        if (!avatarReadReady()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group avatar read unavailable"));
        }
        var pending = new Pending<byte[]>(UUID.randomUUID(), group, MessageType.IMAGE);
        pending.avatar = true;
        read = pending;
        PacketDistributor.sendToServer(Packet.signal(Operation.AVATAR_READ, pending.request, group));
        return pending.result;
    }

    public static void tick() {
        var connection = Minecraft.getInstance().getConnection();
        boolean changed = session != connection;
        session = connection;
        if (changed) {
            retry = null;
            nextAvatarRead = System.nanoTime();
            GroupAvatar.clear();
        }
        long now = System.nanoTime();
        if (upload != null && (changed || now >= upload.deadline || upload.result.isDone())) {
            var expired = upload;
            upload = null;
            expired.result.completeExceptionally(new IllegalStateException("Group media upload expired"));
        }
        if (read != null && (changed || now >= read.deadline || read.result.isDone())) {
            var expired = read;
            read = null;
            expired.result.completeExceptionally(new IllegalStateException("Group media read expired"));
        }
    }

    public static CompletableFuture<Void> send(UUID group, MessageType type, String caption, byte[] bytes) {
        return send(group, type, caption, bytes, false);
    }

    public static CompletableFuture<Void> send(UUID group, MessageType type, String caption, byte[] bytes,
                                               boolean vision) {
        tick();
        if (vision && (type != MessageType.IMAGE || !com.huhutalk.client.network.ServerFeatureClient.imageVision())
                || !available() || upload != null || bytes == null || caption.length() > GroupChat.MAX_TEXT
                || bytes.length < 1 || bytes.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group media upload unavailable"));
        }
        String hash = VoiceUploadProtocol.sha256Hex(bytes);
        if (retry == null || !retry.matches(group, type, caption, hash, vision)) {
            retry = new Draft(UUID.randomUUID(), group, type, caption, hash, vision);
        }
        var pending = new Pending<Void>(retry.request(), group, type);
        upload = pending;
        var begin = Packet.begin(pending.request, group, type, caption, bytes.length, hash);
        PacketDistributor.sendToServer(vision ? new com.huhutalk.network.GroupMediaPayloads.VisionBegin(begin) : begin);
        sendChunks(pending.request, group, bytes);
        return pending.result;
    }

    public static void sendCapture(Capture capture, byte[] bytes) {
        if (!available()) return;
        UUID request = capture.request();
        UUID group = capture.group();
        if (bytes == null || bytes.length < 1 || bytes.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            PacketDistributor.sendToServer(Packet.signal(Operation.ERROR, request, group));
            return;
        }
        PacketDistributor.sendToServer(Packet.captureBegin(request, group, bytes.length, VoiceUploadProtocol.sha256Hex(bytes)));
        sendChunks(request, group, bytes);
    }

    private static void sendChunks(UUID request, UUID group, byte[] bytes) {
        int chunks = PlayerImageMessageProtocol.chunkCount(bytes.length);
        for (int i = 0; i < chunks; i++) {
            PacketDistributor.sendToServer(Packet.chunk(request, group, i, SpaceImageTransfer.fragment(bytes, i)));
        }
        PacketDistributor.sendToServer(Packet.signal(Operation.COMMIT, request, group));
    }

    public static CompletableFuture<byte[]> read(UUID group, Message message) {
        tick();
        if (!available() || read != null || !message.type().media()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group media read unavailable"));
        }
        var pending = new Pending<byte[]>(UUID.randomUUID(), group, message.type());
        read = pending;
        PacketDistributor.sendToServer(Packet.readRequest(pending.request, group, message.sequence(), message.attachment()));
        return pending.result;
    }

    public static void receive(Player player, Packet packet) {
        tick();
        if (player != Minecraft.getInstance().player) return;
        if (upload != null && upload.matches(packet)) {
            if (packet.operation() != Operation.OK && packet.operation() != Operation.ERROR) return;
            var pending = upload;
            upload = null;
            if (packet.operation() == Operation.OK) {
                retry = null;
                pending.result.complete(null);
            } else {
                pending.result.completeExceptionally(new IllegalStateException("Group media upload rejected"));
            }
            return;
        }
        if (read == null || !read.matches(packet)) return;
        var pending = read;
        // Avatar and attachment reads share the server's five-tick read interval.
        if (packet.operation() == Operation.OK || packet.operation() == Operation.ERROR) {
            nextAvatarRead = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(350);
        }
        try {
            switch (packet.operation()) {
                case BEGIN -> {
                    if (pending.transfer != null || pending.type != packet.mediaType()) {
                        throw new IllegalArgumentException("Unexpected group media metadata");
                    }
                    pending.transfer = new SpaceImageTransfer(packet.size(), packet.hash());
                }
                case CHUNK -> pending.requireTransfer().add(packet.index(), packet.bytes());
                case OK -> {
                    byte[] bytes = pending.avatar && pending.transfer == null ? null : pending.requireTransfer().finish();
                    read = null;
                    pending.result.complete(bytes);
                }
                case ERROR -> throw new IllegalArgumentException("Group media read rejected");
                case COMMIT, READ, CAPTURE_BEGIN, AVATAR_BEGIN, AVATAR_READ -> throw new IllegalArgumentException("Unexpected group media operation");
            }
        } catch (IllegalArgumentException invalid) {
            read = null;
            pending.result.completeExceptionally(invalid);
        }
    }

    private record Draft(UUID request, UUID group, MessageType type, String caption, String hash, boolean vision) {
        boolean matches(UUID group, MessageType type, String caption, String hash, boolean vision) {
            if (this.vision != vision) return false;
            return this.group.equals(group) && this.type == type && this.caption.equals(caption) && this.hash.equals(hash);
        }
    }

    private static final class Pending<T> {
        final UUID request;
        final UUID group;
        final MessageType type;
        final long deadline = System.nanoTime() + TIMEOUT;
        final CompletableFuture<T> result = new CompletableFuture<>();
        SpaceImageTransfer transfer;
        boolean avatar;

        Pending(UUID request, UUID group, MessageType type) {
            this.request = request;
            this.group = group;
            this.type = type;
        }

        boolean matches(Packet packet) {
            return request.equals(packet.request()) && group.equals(packet.group());
        }

        SpaceImageTransfer requireTransfer() {
            if (transfer == null) throw new IllegalArgumentException("Missing group media metadata");
            return transfer;
        }
    }
}
