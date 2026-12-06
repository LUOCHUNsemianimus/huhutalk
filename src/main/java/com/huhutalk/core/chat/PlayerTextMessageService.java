package com.huhutalk.core.chat;

import com.huhutalk.network.*;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** All operations run on the server thread. */
public final class PlayerTextMessageService {
    private PlayerTextMessageService() {}
    private static boolean known(ServerPlayer player, UUID peer) {
        var server = player.getServer();
        return server.getPlayerList().getPlayer(peer) != null || server.getProfileCache().get(peer).isPresent();
    }
    private static boolean related(ServerPlayer player, UUID peer) throws IOException {
        var contacts = com.huhutalk.core.contact.PlayerContactBook.get(player.getServer())
                .list(new com.huhutalk.common.contact.PlayerIdentity(player.getUUID()));
        return contacts.containsKey(new com.huhutalk.common.contact.PlayerIdentity(peer))
                || store(player).hasConversation(player.getUUID(), peer);
    }
    private static final java.util.Map<ServerPlayer, Long> listRequests = new java.util.WeakHashMap<>();
    public static void conversations(ServerPlayer player, C2SPlayerConversationListPacket p) {
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerConversationListPacket.TYPE.id())) return;
        long now = System.nanoTime();
        Long last = listRequests.get(player);
        if (last != null && now - last < 250_000_000L) {
            PacketDistributor.sendToPlayer(player, new S2CPlayerConversationListPacket(p.requestId(), false, List.of()));
            return;
        }
        listRequests.put(player, now);
        try {
            var peers = store(player).conversations(player.getUUID(), p.after(), p.limit());
            var contacts = com.huhutalk.core.contact.PlayerContactBook.get(player.getServer())
                    .list(new com.huhutalk.common.contact.PlayerIdentity(player.getUUID()));
            var entries = new java.util.ArrayList<S2CPlayerConversationListPacket.Entry>();
            for (UUID peer : peers) {
                var online = player.getServer().getPlayerList().getPlayer(peer);
                var profile = online != null ? online.getGameProfile() : player.getServer().getProfileCache().get(peer).orElse(null);
                String name = profile != null ? profile.getName() : contacts.get(new com.huhutalk.common.contact.PlayerIdentity(peer));
                if (name == null || name.length() > 16) name = "";
                entries.add(new S2CPlayerConversationListPacket.Entry(peer, name));
            }
            PacketDistributor.sendToPlayer(player, new S2CPlayerConversationListPacket(p.requestId(), true, entries));
        } catch (IOException | RuntimeException e) {
            PacketDistributor.sendToPlayer(player, new S2CPlayerConversationListPacket(p.requestId(), false, List.of()));
        }
    }
    private static PlayerTextMessageStore store(ServerPlayer player) {
        return new PlayerTextMessageStore(player.getServer().getWorldPath(LevelResource.ROOT));
    }
    private static void reply(ServerPlayer player, S2CPlayerTextPacket packet) {
        if (!NetworkRegistry.hasChannel(player.connection, S2CPlayerTextPacket.TYPE.id())) return;
        if (!NetworkRegistry.hasChannel(player.connection,
                com.huhutalk.network.ConversationArchivePayloads.Result.TYPE.id())
                && packet.messages().stream().anyMatch(message -> message.quote() != null)) {
            packet = new S2CPlayerTextPacket(packet.kind(), packet.status(), packet.requestId(), packet.peer(),
                    packet.messages().stream().map(message -> message.withQuote(null)).toList());
        }
        PacketDistributor.sendToPlayer(player, packet);
    }

    public static com.huhutalk.common.chat.ConversationArchive.Window<com.huhutalk.common.chat.PlayerTimelineEntry>
            timeline(ServerPlayer player, UUID peer, com.huhutalk.common.chat.ConversationArchive.Direction direction,
                     long sequence, String target) throws IOException {
        requireConversation(player, peer);
        return store(player).timeline(player.getUUID(), peer, direction, sequence, target);
    }

    public static List<com.huhutalk.common.chat.ConversationArchive.Row> archive(ServerPlayer player, UUID peer)
            throws IOException {
        requireConversation(player, peer);
        String own = player.getGameProfile().getName();
        String their = authorName(player, peer);
        return store(player).archive(player.getUUID(), peer, sender -> sender.equals(peer) ? their : own);
    }

    private static void requireConversation(ServerPlayer player, UUID peer) throws IOException {
        if (peer.equals(player.getUUID()) || (!known(player, peer) && !related(player, peer))) {
            throw new SecurityException("Player conversation unavailable");
        }
    }

    private static String authorName(ServerPlayer player, UUID peer) {
        var server = player.getServer();
        var online = server.getPlayerList().getPlayer(peer);
        if (online != null) return online.getGameProfile().getName();
        return server.getProfileCache().get(peer).map(com.mojang.authlib.GameProfile::getName)
                .orElseGet(() -> com.huhutalk.core.contact.PlayerContactBook.get(server)
                        .list(new com.huhutalk.common.contact.PlayerIdentity(player.getUUID()))
                        .getOrDefault(new com.huhutalk.common.contact.PlayerIdentity(peer), peer.toString()));
    }

    /** SpaceService has already checked current read access for both participants. */
    public static boolean forwardPost(ServerPlayer player, UUID peer, UUID requestId, UUID postId) throws IOException {
        if (player.getUUID().equals(peer) || (!known(player, peer) && !related(player, peer))) return false;
        var message = store(player).sendForwardedPost(player.getUUID(), peer, requestId, postId);
        reply(player, new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.FORWARDED,
                S2CPlayerTextPacket.Status.OK, requestId, peer, List.of(message)));
        var target = player.getServer().getPlayerList().getPlayer(peer);
        if (target != null) reply(target, new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.DELIVERY,
                S2CPlayerTextPacket.Status.OK, requestId, player.getUUID(), List.of(message)));
        return true;
    }
    public static void send(ServerPlayer player, C2SPlayerTextSendPacket p) {
        var kind = S2CPlayerTextPacket.Kind.SEND;
        var status = S2CPlayerTextPacket.Status.OK;
        try {
            if (p.peer().equals(player.getUUID()) || p.text().isBlank() || p.text().length() > 2048) status = S2CPlayerTextPacket.Status.INVALID_REQUEST;
            else if (!known(player, p.peer()) && !related(player, p.peer())) status = S2CPlayerTextPacket.Status.UNKNOWN_PLAYER;
            else {
                var message = store(player).send(player.getUUID(), p.peer(), p.requestId(), p.text(), p.quoteId(),
                        sender -> sender.equals(p.peer()) ? authorName(player, sender) : player.getGameProfile().getName());
                reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of(message)));
                var target = player.getServer().getPlayerList().getPlayer(p.peer());
                if (target != null) reply(target, new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.DELIVERY, status, p.requestId(), player.getUUID(), List.of(message)));
                return;
            }
        } catch (SecurityException e) { status = S2CPlayerTextPacket.Status.INVALID_REQUEST; }
        catch (IllegalStateException e) { status = S2CPlayerTextPacket.Status.CONFLICT; }
        catch (IOException | RuntimeException e) { status = S2CPlayerTextPacket.Status.ERROR; }
        reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of()));
    }
    public static void history(ServerPlayer player, C2SPlayerTextHistoryPacket p) {
        var kind = S2CPlayerTextPacket.Kind.HISTORY;
        var status = S2CPlayerTextPacket.Status.OK;
        try {
            if (p.peer().equals(player.getUUID()) || p.afterSequence() < 0 || p.limit() < 1 || p.limit() > 100) status = S2CPlayerTextPacket.Status.INVALID_REQUEST;
            else if (!known(player, p.peer()) && !related(player, p.peer())) status = S2CPlayerTextPacket.Status.UNKNOWN_PLAYER;
            else {
                var messages = store(player).history(player.getUUID(), p.peer(), p.afterSequence(), p.limit());
                reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), messages)); return;
            }
        } catch (IOException | RuntimeException e) { status = S2CPlayerTextPacket.Status.ERROR; }
        reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of()));
    }
}
