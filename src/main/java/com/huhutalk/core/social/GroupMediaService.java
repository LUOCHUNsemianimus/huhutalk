package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.PlayerImageMessageProtocol;
import com.huhutalk.common.space.SpaceImageTransfer;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.core.archive.ArchiveException;
import com.huhutalk.core.voice.VoiceException;
import com.huhutalk.network.GroupMediaPayloads.Operation;
import com.huhutalk.network.GroupMediaPayloads.Packet;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;

/** Access and upload state are bound to the authenticated connection, on the server thread. */
public final class GroupMediaService {
    private static final long UPLOAD_TICKS = 200;
    private static final Map<ServerPlayer, State> STATES = new WeakHashMap<>();

    private GroupMediaService() {}

    public static boolean supported(ServerPlayer player) {
        return NetworkRegistry.hasChannel(player.connection, Packet.TYPE.id());
    }

    public static void tick(MinecraftServer server) {
        long now = server.overworld().getGameTime();
        for (var entry : STATES.entrySet()) {
            var state = entry.getValue();
            if (entry.getKey().getServer() == server && state.upload != null && now >= state.upload.expires()) {
                state.upload = null;
            }
        }
    }

    public static void onPlayerGone(ServerPlayer player) {
        STATES.remove(player);
    }

    public static void handle(ServerPlayer player, Packet packet) {
        if (!supported(player)) return;
        var server = player.getServer();
        long now = server.overworld().getGameTime();
        var state = STATES.computeIfAbsent(player, ignored -> new State());
        if (state.upload != null && now >= state.upload.expires()) state.upload = null;
        var store = GroupChatService.store(server);
        var actor = Actor.player(player.getUUID());
        try {
            switch (packet.operation()) {
                case BEGIN -> {
                    if (state.upload != null || now < state.nextUpload) {
                        reply(player, packet, Operation.ERROR);
                        return;
                    }
                    state.nextUpload = now + 10;
                    store.playerGroup(packet.group(), actor);
                    state.upload = new Upload(packet, new SpaceImageTransfer(packet.size(), packet.hash()),
                            now + UPLOAD_TICKS);
                }
                case CHUNK -> requireUpload(state, packet).transfer().add(packet.index(), packet.bytes());
                case COMMIT -> {
                    var upload = requireUpload(state, packet);
                    state.upload = null;
                    var sent = store.sendMedia(packet.group(), actor, packet.request(), upload.begin().mediaType(),
                            upload.begin().text(), upload.transfer().finish());
                    if (sent.appended()) GroupChatService.broadcastAttachment(server, sent);
                    reply(player, packet, Operation.OK);
                }
                case READ -> {
                    if (now < state.nextRead) {
                        reply(player, packet, Operation.ERROR);
                        return;
                    }
                    state.nextRead = now + 5;
                    var media = store.readMedia(packet.group(), actor, packet.sequence(), packet.attachment());
                    var bytes = media.bytes();
                    var request = packet.request();
                    var group = packet.group();
                    PacketDistributor.sendToPlayer(player, Packet.begin(request, group, media.message().type(), "",
                            bytes.length, VoiceUploadProtocol.sha256Hex(bytes)));
                    int chunks = PlayerImageMessageProtocol.chunkCount(bytes.length);
                    for (int i = 0; i < chunks; i++) {
                        PacketDistributor.sendToPlayer(player, Packet.chunk(request, group, i,
                                SpaceImageTransfer.fragment(bytes, i)));
                    }
                    reply(player, packet, Operation.OK);
                }
                case OK, ERROR -> { }
            }
        } catch (IllegalArgumentException | IllegalStateException | SecurityException | ArchiveException | VoiceException e) {
            fail(player, packet, state);
        } catch (IOException e) {
            LogUtils.getLogger().warn("Could not access group media", e);
            fail(player, packet, state);
        }
    }

    private static void reply(ServerPlayer player, Packet packet, Operation op) {
        PacketDistributor.sendToPlayer(player, Packet.signal(op, packet.request(), packet.group()));
    }

    private static void fail(ServerPlayer player, Packet packet, State state) {
        if (matches(state.upload, packet)) state.upload = null;
        reply(player, packet, Operation.ERROR);
    }

    private static boolean matches(Upload upload, Packet packet) {
        return upload != null && upload.begin().request().equals(packet.request())
                && upload.begin().group().equals(packet.group());
    }

    private static Upload requireUpload(State state, Packet packet) {
        if (!matches(state.upload, packet)) throw new IllegalArgumentException("Group media upload unavailable");
        return state.upload;
    }

    private record Upload(Packet begin, SpaceImageTransfer transfer, long expires) {}

    private static final class State {
        Upload upload;
        long nextUpload;
        long nextRead;
    }
}
