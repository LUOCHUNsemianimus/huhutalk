package com.huhutalk.client.chat;

import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.C2SPlayerItemTransferPacket;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import com.huhutalk.network.transport.PacketDistributor;

/** Client-thread request and event queues scoped to the authenticated play session. */
public final class PlayerItemTransferClient {
    public record Event(S2CPlayerItemTransferPacket.Operation operation, S2CPlayerItemTransferPacket.Result result, UUID requestId, UUID peer, List<PlayerItemMessage> messages, long nextCursor, boolean mayHaveMore) {}
    private static final Map<UUID, C2SPlayerItemTransferPacket> pending = new HashMap<>();
    private static final Map<UUID, PlayerItemMessage> latest = new HashMap<>();
    private static final Set<UUID> seenMessages = new HashSet<>();
    private static final List<Event> events = new ArrayList<>();
    private static Object connection;
    private static UUID owner;
    private PlayerItemTransferClient() {}
    public static void onConnectionReset() { pending.clear(); events.clear(); latest.clear(); seenMessages.clear(); connection = null; owner = null; }
    public static void cancel(UUID request) { pending.remove(request); }
    private static boolean available(UUID peer) {
        var mc = Minecraft.getInstance(); var current = mc.getConnection(); var player = mc.player;
        UUID id = player == null ? null : player.getUUID();
        if (connection != current || !Objects.equals(owner, id)) { onConnectionReset(); connection = current; owner = id; }
        return current != null && id != null && peer != null && !peer.equals(id);
    }
    public static boolean send(UUID requestId, UUID peer, List<Integer> slots) { return request(requestId, peer, C2SPlayerItemTransferPacket.Operation.SEND, slots, null, 0); }
    public static boolean claim(UUID requestId, UUID peer, UUID messageId) { return request(requestId, peer, C2SPlayerItemTransferPacket.Operation.CLAIM, List.of(), messageId, 0); }
    public static boolean history(UUID requestId, UUID peer, long afterSequence) { return request(requestId, peer, C2SPlayerItemTransferPacket.Operation.HISTORY, List.of(), null, afterSequence); }
    private static boolean request(UUID id, UUID peer, C2SPlayerItemTransferPacket.Operation op, List<Integer> slots, UUID message, long cursor) {
        if (id == null || !available(peer)) return false;
        final C2SPlayerItemTransferPacket packet;
        try { packet = new C2SPlayerItemTransferPacket(id, peer, op, slots, message, cursor); }
        catch (IllegalArgumentException | NullPointerException e) { return false; }
        var previous = pending.putIfAbsent(id, packet);
        if (previous != null && !previous.equals(packet)) return false;
        PacketDistributor.sendToServer(packet); return true;
    }
    public static void receive(S2CPlayerItemTransferPacket packet, Player contextPlayer) {
        var mc = Minecraft.getInstance();
        if (contextPlayer == null || contextPlayer != mc.player || !available(packet.peer())) return;
        var request = packet.requestId() == null ? null : pending.get(packet.requestId());
        boolean delivery = packet.operation() == S2CPlayerItemTransferPacket.Operation.DELIVERY;
        boolean update = packet.operation() == S2CPlayerItemTransferPacket.Operation.UPDATE;
        if (!delivery && !update && (request == null || !request.peer().equals(packet.peer()) || !request.operation().name().equals(packet.operation().name()))) return;
        long cursor = request != null && request.operation() == C2SPlayerItemTransferPacket.Operation.HISTORY ? request.afterSequence() : 0;
        for (var message : packet.messages()) {
            if (!(message.sender().equals(owner) && message.recipient().equals(packet.peer()) || message.sender().equals(packet.peer()) && message.recipient().equals(owner))
                    || message.sequence() <= cursor || (delivery && !message.sender().equals(packet.peer()))
                    || (update && (!message.sender().equals(owner) || message.pending()))) return;
            cursor = message.sequence();
        }
        if (request != null) pending.remove(packet.requestId());
        for (var message : packet.messages()) {
            boolean fresh = seenMessages.add(message.messageId());
            if (delivery && fresh) PlayerConversationClient.incoming(packet.peer(), 1);
            latest.merge(packet.peer(), message, (old, next) -> next.sequence() > old.sequence() ? next : old);
        }
        events.add(new Event(packet.operation(), packet.result(), packet.requestId(), packet.peer(), packet.messages(),
                packet.operation() == S2CPlayerItemTransferPacket.Operation.HISTORY ? cursor : 0,
                packet.operation() == S2CPlayerItemTransferPacket.Operation.HISTORY && packet.result() == S2CPlayerItemTransferPacket.Result.OK && packet.messages().size() == S2CPlayerItemTransferPacket.MAX_HISTORY));
    }
    public static PlayerItemMessage latest(UUID peer) { return latest.get(peer); }
    public static Set<UUID> knownPeers() { return Set.copyOf(latest.keySet()); }
    public static List<Event> drainEvents() { var copy = List.copyOf(events); events.clear(); return copy; }
}
