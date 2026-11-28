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
    private static PlayerTextMessageStore store(ServerPlayer player) {
        return new PlayerTextMessageStore(player.getServer().getWorldPath(LevelResource.ROOT));
    }
    private static void reply(ServerPlayer player, S2CPlayerTextPacket packet) {
        if (NetworkRegistry.hasChannel(player.connection, S2CPlayerTextPacket.TYPE.id())) PacketDistributor.sendToPlayer(player, packet);
    }
    public static void send(ServerPlayer player, C2SPlayerTextSendPacket p) {
        var kind = S2CPlayerTextPacket.Kind.SEND;
        var status = S2CPlayerTextPacket.Status.OK;
        try {
            if (p.peer().equals(player.getUUID()) || p.text().isBlank() || p.text().length() > 2048) status = S2CPlayerTextPacket.Status.INVALID_REQUEST;
            else if (!known(player, p.peer())) status = S2CPlayerTextPacket.Status.UNKNOWN_PLAYER;
            else {
                var message = store(player).send(player.getUUID(), p.peer(), p.requestId(), p.text());
                reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of(message)));
                var target = player.getServer().getPlayerList().getPlayer(p.peer());
                if (target != null) reply(target, new S2CPlayerTextPacket(S2CPlayerTextPacket.Kind.DELIVERY, status, p.requestId(), player.getUUID(), List.of(message)));
                return;
            }
        } catch (IllegalStateException e) { status = S2CPlayerTextPacket.Status.CONFLICT; }
        catch (IOException | RuntimeException e) { status = S2CPlayerTextPacket.Status.ERROR; }
        reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of()));
    }
    public static void history(ServerPlayer player, C2SPlayerTextHistoryPacket p) {
        var kind = S2CPlayerTextPacket.Kind.HISTORY;
        var status = S2CPlayerTextPacket.Status.OK;
        try {
            if (p.peer().equals(player.getUUID()) || p.afterSequence() < 0 || p.limit() < 1 || p.limit() > 100) status = S2CPlayerTextPacket.Status.INVALID_REQUEST;
            else if (!known(player, p.peer())) status = S2CPlayerTextPacket.Status.UNKNOWN_PLAYER;
            else {
                var messages = store(player).history(player.getUUID(), p.peer(), p.afterSequence(), p.limit());
                reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), messages)); return;
            }
        } catch (IOException | RuntimeException e) { status = S2CPlayerTextPacket.Status.ERROR; }
        reply(player, new S2CPlayerTextPacket(kind, status, p.requestId(), p.peer(), List.of()));
    }
}
