package com.huhutalk.client.chat;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.network.C2SPlayerTextHistoryPacket;
import com.huhutalk.network.C2SPlayerTextSendPacket;
import com.huhutalk.network.S2CPlayerTextPacket;
import com.huhutalk.network.C2SPlayerConversationListPacket;
import com.huhutalk.network.S2CPlayerConversationListPacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Connection-scoped state; callers and payload handlers must use the client thread. */
public final class PlayerTextMessageClient {
    public record Event(S2CPlayerTextPacket.Kind kind, S2CPlayerTextPacket.Status status, UUID requestId, UUID peer, List<PlayerTextMessage> messages, long nextCursor, boolean mayHaveMore) {}
    /** Minimum delay before retrying a failed discovery request. */
    public static final long DISCOVERY_RETRY_DELAY_MILLIS = 250;
    private record Pending(S2CPlayerTextPacket.Kind kind, UUID peer, long cursor, int limit) {}
    private static final Map<UUID, Pending> pending = new HashMap<>();
    private static final Map<UUID, List<PlayerTextMessage>> sortedMessages = new HashMap<>();
    private static final Map<UUID, LinkedHashMap<UUID, PlayerTextMessage>> messages = new HashMap<>();
    private static final List<Event> events = new ArrayList<>();
    private static final Map<UUID, String> listPending = new HashMap<>();
    private static final List<S2CPlayerConversationListPacket> listEvents = new ArrayList<>();
    private PlayerTextMessageClient() {}
    public static boolean discover(UUID requestId, String after, int limit) {
        if (requestId == null || after == null || limit < 1 || limit > 20) return false;
        try { if (!after.isEmpty() && !UUID.fromString(after).toString().equals(after)) return false; }
        catch (IllegalArgumentException e) { return false; }
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !NetworkRegistry.hasChannel(connection, C2SPlayerConversationListPacket.TYPE.id())
                || !NetworkRegistry.hasChannel(connection, S2CPlayerConversationListPacket.TYPE.id())) return false;
        if (listPending.putIfAbsent(requestId, after) != null) return false;
        PacketDistributor.sendToServer(new C2SPlayerConversationListPacket(requestId, after, limit));
        return true;
    }
    public static void receive(S2CPlayerConversationListPacket packet) {
        if (listPending.remove(packet.requestId()) != null) listEvents.add(packet);
    }
    public static List<S2CPlayerConversationListPacket> drainConversationEvents() {
        var result = List.copyOf(listEvents); listEvents.clear(); return result;
    }
    static void cancelHistory(UUID id, UUID peer) {
        Pending request = pending.get(id);
        if (request != null && request.kind() == S2CPlayerTextPacket.Kind.HISTORY && request.peer().equals(peer)) pending.remove(id);
    }
    static void cancelDiscovery(UUID id) { listPending.remove(id); }
    public static void onConnectionReset() { pending.clear(); messages.clear(); sortedMessages.clear(); events.clear(); listPending.clear(); listEvents.clear(); }
    private static boolean available(CustomPacketPayload.Type<?> type) {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && NetworkRegistry.hasChannel(connection, type.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerTextPacket.TYPE.id());
    }
    public static boolean send(UUID requestId, UUID peer, String text) {
        return send(requestId, peer, text, null);
    }
    public static boolean send(UUID requestId, UUID peer, String text, UUID quote) {
        if (requestId == null || peer == null || text == null || text.isBlank() || text.length() > 2048 || !available(C2SPlayerTextSendPacket.TYPE)) return false;
        Pending next = new Pending(S2CPlayerTextPacket.Kind.SEND, peer, 0, 0);
        Pending previous = pending.putIfAbsent(requestId, next);
        if (previous != null && !previous.equals(next)) return false;
        PacketDistributor.sendToServer(new C2SPlayerTextSendPacket(requestId, peer, text, quote)); return true;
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
        if (player == null) return;
        receiveForPlayer(packet, player.getUUID());
    }
    static void receiveForPlayer(S2CPlayerTextPacket packet, UUID playerId) {
        if (packet.peer().equals(playerId)) return;
        Pending request = pending.get(packet.requestId());
        boolean solicited = packet.kind() == S2CPlayerTextPacket.Kind.HISTORY || packet.kind() == S2CPlayerTextPacket.Kind.SEND;
        if (solicited && (request == null || request.kind() != packet.kind() || !request.peer().equals(packet.peer()))) return;
        long sequence = packet.kind() == S2CPlayerTextPacket.Kind.HISTORY ? request.cursor() : 0;
        if (packet.kind() == S2CPlayerTextPacket.Kind.HISTORY && packet.messages().size() > request.limit()) return;
        for (var message : packet.messages()) {
            if (!message.sender().equals(playerId) && !message.sender().equals(packet.peer())) return;
            if ((packet.kind() == S2CPlayerTextPacket.Kind.SEND || packet.kind() == S2CPlayerTextPacket.Kind.FORWARDED)
                    && !message.sender().equals(playerId)) return;
            if (packet.kind() == S2CPlayerTextPacket.Kind.DELIVERY && !message.sender().equals(packet.peer())) return;
            if (message.sequence() <= sequence) return;
            sequence = message.sequence();
        }
        if (solicited) pending.remove(packet.requestId());
        var conversation = messages.computeIfAbsent(packet.peer(), ignored -> new LinkedHashMap<>());
        List<PlayerTextMessage> added = new ArrayList<>();
        for (var message : packet.messages()) if (conversation.putIfAbsent(message.messageId(), message) == null) added.add(message);
        if (!added.isEmpty()) sortedMessages.remove(packet.peer());
        if (solicited || !added.isEmpty())
            events.add(new Event(packet.kind(), packet.status(), packet.requestId(), packet.peer(), List.copyOf(added),
                    packet.kind() == S2CPlayerTextPacket.Kind.HISTORY && packet.status() == S2CPlayerTextPacket.Status.OK ? sequence : 0,
                    packet.kind() == S2CPlayerTextPacket.Kind.HISTORY && packet.status() == S2CPlayerTextPacket.Status.OK && packet.messages().size() == request.limit()));
    }
    public static List<PlayerTextMessage> messages(UUID peer) {
        var list = messages.get(peer);
        if (list == null || list.isEmpty()) return List.of();
        return sortedMessages.computeIfAbsent(peer, ignored ->
                list.values().stream().sorted(Comparator.comparingLong(PlayerTextMessage::sequence)).toList());
    }

    public static String displayText(PlayerTextMessage message) {
        return message.postId() == null ? message.text()
                : com.huhutalk.api.phone.ui.PhoneText.tr("gui.huhutalk.space.forwarded_post");
    }
    public static List<Event> drainEvents() { var result = List.copyOf(events); events.clear(); return result; }
}
