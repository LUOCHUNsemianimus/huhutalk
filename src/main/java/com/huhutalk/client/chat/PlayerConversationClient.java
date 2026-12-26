package com.huhutalk.client.chat;

import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.network.S2CPlayerConversationListPacket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Client-thread discovery state shared by the phone's list pages for one connection. */
public final class PlayerConversationClient {
    public record Conversation(UUID peer, String name) {}
    private static final int PAGE_SIZE = 20;
    private static final long TIMEOUT = 10_000_000_000L;
    private static final long MIN_DELAY = 300_000_000L;
    private static final long MAX_BACKOFF = 5_000_000_000L;
    private static final Map<UUID, String> discovered = new LinkedHashMap<>();
    private static UUID request;
    private static Object owner;
    private static String cursor = "";
    private static long sentAt, nextAt;
    private static int failures;
    private static boolean complete;
    private PlayerConversationClient() {}

    /** Called while a page is open; only the page that sent a request owns it. */
    public static void advance(Object page) {
        long now = System.nanoTime();
        if (request != null) {
            S2CPlayerConversationListPacket response = PlayerTextMessageClient.takeConversationEvent(request);
            if (response != null) {
                request = null;
                owner = null;
                if (response.success()) {
                    failures = 0;
                    for (var entry : response.entries()) discovered.put(entry.peer(), entry.name());
                    complete = response.entries().size() < PAGE_SIZE;
                    if (!response.entries().isEmpty()) cursor = response.entries().get(response.entries().size() - 1).peer().toString();
                    nextAt = Math.max(nextAt, now + MIN_DELAY);
                } else backoff(now);
            } else if (now - sentAt >= TIMEOUT) {
                PlayerTextMessageClient.cancelDiscovery(request);
                request = null;
                owner = null;
                backoff(now);
            }
        }
        if (complete || request != null || now < nextAt) return;
        UUID id = UUID.randomUUID();
        if (PlayerTextMessageClient.discover(id, cursor, PAGE_SIZE)) {
            request = id;
            owner = page;
            sentAt = now;
            nextAt = now + MIN_DELAY;
        } else nextAt = now + MIN_DELAY;
    }

    private static void backoff(long now) {
        failures = Math.min(failures + 1, 5);
        nextAt = now + Math.min(MAX_BACKOFF, MIN_DELAY << failures);
    }

    public static void close(Object page) {
        if (owner == page && request != null) {
            PlayerTextMessageClient.cancelDiscovery(request);
            request = null;
            owner = null;
        }
    }

    public static List<Conversation> conversations() {
        Map<UUID, String> peers = new LinkedHashMap<>(discovered);
        for (UUID peer : PlayerTextMessageClient.knownPeers()) peers.putIfAbsent(peer, PlayerTextMessageClient.knownPlayerName(peer));
        for (UUID peer : PlayerVoiceMessageClient.knownPeers()) peers.putIfAbsent(peer, "");
        for (UUID peer : PlayerImageMessageClient.knownPeers()) peers.putIfAbsent(peer, "");
        for (UUID peer : PlayerItemTransferClient.knownPeers()) peers.putIfAbsent(peer, "");
        List<Conversation> result = new ArrayList<>();
        peers.forEach((peer, name) -> result.add(new Conversation(peer, name)));
        return List.copyOf(result);
    }
    public static boolean discoveryComplete() { return complete; }
    public static boolean hasInteraction(UUID peer) {
        return discovered.containsKey(peer) || !PlayerTextMessageClient.messages(peer).isEmpty()
                || !PlayerVoiceMessageClient.messages(peer).isEmpty() || !PlayerImageMessageClient.messages(peer).isEmpty()
                || PlayerItemTransferClient.knownPeers().contains(peer);
    }
    public static void incoming(UUID peer, int count) {
        if (peer != null && !peer.equals(com.huhutalk.phone.pages.ChatPage.visiblePlayerPeer()))
            com.huhutalk.client.NotificationManager.addPlayerUnread(peer, count);
    }
    static void reset() {
        discovered.clear(); request = null; owner = null; cursor = "";
        sentAt = nextAt = 0; failures = 0; complete = false;
    }
}
