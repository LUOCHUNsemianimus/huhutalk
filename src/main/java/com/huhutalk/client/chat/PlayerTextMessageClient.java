package com.huhutalk.client.chat;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.network.C2SPlayerTextHistoryPacket;
import com.huhutalk.network.C2SPlayerTextSendPacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Connection-scoped state; callers and payload handlers must use the client thread. */
public final class PlayerTextMessageClient {
    public record Event(S2CPlayerTextPacket.Kind kind, S2CPlayerTextPacket.Status status, UUID requestId, UUID peer, List<PlayerTextMessage> messages) {}
    private record Pending(S2CPlayerTextPacket.Kind kind, UUID peer, long cursor, int limit) {}
    private static final Map<UUID, Pending> pending = new HashMap<>();
    private static final Map<UUID, LinkedHashMap<UUID, PlayerTextMessage>> messages = new HashMap<>();
    private static final List<Event> events = new ArrayList<>();
    private PlayerTextMessageClient() {}
    public static void onConnectionReset() { pending.clear(); messages.clear(); events.clear(); }
    private static boolean available(CustomPacketPayload.Type<?> type) {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, type.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerTextPacket.TYPE.id());
    }
    public static boolean send(UUID requestId, UUID peer, String text) {
        if (requestId == null || peer == null || text == null || text.isBlank() || text.length() > 2048 || !available(C2SPlayerTextSendPacket.TYPE)) return false;
        Pending next = new Pending(S2CPlayerTextPacket.Kind.SEND, peer, 0, 0);
        Pending previous = pending.putIfAbsent(requestId, next);
        if (previous != null && !previous.equals(next)) return false;
        PacketDistributor.sendToServer(new C2SPlayerTextSendPacket(requestId, peer, text)); return true;
    }
    public static boolean history(UUID requestId, UUID peer, long afterSequence, int limit) {
        if (requestId == null || peer == null || afterSequence < 0 || limit < 1 || limit > 100 || !available(C2SPlayerTextHistoryPacket.TYPE)) return false;
        Pending next = new Pending(S2CPlayerTextPacket.Kind.HISTORY, peer, afterSequence, limit);
        Pending previous = pending.putIfAbsent(requestId, next);
        if (previous != null && !previous.equals(next)) return false;
        PacketDistributor.sendToServer(new C2SPlayerTextHistoryPacket(requestId, peer, afterSequence, limit)); return true;
    }
    public static void receive(S2CPlayerTextPacket packet) {
        var player = Minecraft.getInstance().player;
        if (player == null || packet.peer().equals(player.getUUID())) return;
        Pending request = pending.get(packet.requestId());
        if (packet.kind() != S2CPlayerTextPacket.Kind.DELIVERY && (request == null || request.kind() != packet.kind() || !request.peer().equals(packet.peer()))) return;
        long sequence = packet.kind() == S2CPlayerTextPacket.Kind.HISTORY ? request.cursor() : 0;
        if (packet.kind() == S2CPlayerTextPacket.Kind.HISTORY && packet.messages().size() > request.limit()) return;
        for (var message : packet.messages()) {
            if (!message.sender().equals(player.getUUID()) && !message.sender().equals(packet.peer())) return;
            if (packet.kind() == S2CPlayerTextPacket.Kind.SEND && !message.sender().equals(player.getUUID())) return;
            if (packet.kind() == S2CPlayerTextPacket.Kind.DELIVERY && !message.sender().equals(packet.peer())) return;
            if (message.sequence() <= sequence) return;
            sequence = message.sequence();
        }
        if (packet.kind() != S2CPlayerTextPacket.Kind.DELIVERY) pending.remove(packet.requestId());
        var conversation = messages.computeIfAbsent(packet.peer(), ignored -> new LinkedHashMap<>());
        List<PlayerTextMessage> added = new ArrayList<>();
        for (var message : packet.messages()) if (conversation.putIfAbsent(message.messageId(), message) == null) added.add(message);
        if (packet.kind() == S2CPlayerTextPacket.Kind.HISTORY || packet.status() != S2CPlayerTextPacket.Status.OK || !added.isEmpty())
            events.add(new Event(packet.kind(), packet.status(), packet.requestId(), packet.peer(), List.copyOf(added)));
    }
    public static List<PlayerTextMessage> messages(UUID peer) {
        var conversation = messages.get(peer); return conversation == null ? List.of() : List.copyOf(conversation.values());
    }
    public static List<Event> drainEvents() { var result = List.copyOf(events); events.clear(); return result; }
}
