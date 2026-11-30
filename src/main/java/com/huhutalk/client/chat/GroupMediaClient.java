package com.huhutalk.client.chat;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Message;
import com.huhutalk.common.chat.GroupChat.MessageType;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceImageTransfer;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.GroupMediaPayloads.Operation;
import com.huhutalk.network.GroupMediaPayloads.Packet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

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

    private GroupMediaClient() {}

    public static boolean available() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, Packet.TYPE.id());
    }

    public static void tick() {
        var connection = Minecraft.getInstance().getConnection();
        boolean changed = session != connection;
        session = connection;
        if (changed) retry = null;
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
        tick();
        if (!available() || upload != null || bytes == null || caption.length() > GroupChat.MAX_TEXT
                || bytes.length < 1 || bytes.length > PlayerImageMessageProtocol.MAX_IMAGE_BYTES) {
            return CompletableFuture.failedFuture(new IllegalStateException("Group media upload unavailable"));
        }
        String hash = VoiceUploadProtocol.sha256Hex(bytes);
        if (retry == null || !retry.matches(group, type, caption, hash)) {
            retry = new Draft(UUID.randomUUID(), group, type, caption, hash);
        }
        var pending = new Pending<Void>(retry.request(), group, type);
        upload = pending;
        PacketDistributor.sendToServer(Packet.begin(pending.request, group, type, caption, bytes.length, hash));
        int chunks = PlayerImageMessageProtocol.chunkCount(bytes.length);
        for (int i = 0; i < chunks; i++) {
            PacketDistributor.sendToServer(Packet.chunk(pending.request, group, i, SpaceImageTransfer.fragment(bytes, i)));
        }
        PacketDistributor.sendToServer(Packet.signal(Operation.COMMIT, pending.request, group));
        return pending.result;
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
                    byte[] bytes = pending.requireTransfer().finish();
                    read = null;
                    pending.result.complete(bytes);
                }
                case ERROR -> throw new IllegalArgumentException("Group media read rejected");
                case COMMIT, READ -> throw new IllegalArgumentException("Unexpected group media operation");
            }
        } catch (IllegalArgumentException invalid) {
            read = null;
            pending.result.completeExceptionally(invalid);
        }
    }

    private record Draft(UUID request, UUID group, MessageType type, String caption, String hash) {
        boolean matches(UUID group, MessageType type, String caption, String hash) {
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
