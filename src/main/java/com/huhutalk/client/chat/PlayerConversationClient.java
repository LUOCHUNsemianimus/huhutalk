package com.huhutalk.client.chat;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.util.*;
import java.util.function.Consumer;

/** Client-thread, connection-scoped player conversations. Open a page with
 * new PlayerChatPage(peerUuid, displayName). Use conversations(), activePeer(),
 * and addDeliveryListener/removeDeliveryListener for the message list and notifications.
 * Player UUIDs are kept separate from maid conversation keys. */
public final class PlayerConversationClient {
    public record Conversation(UUID peer, String name, PlayerTextMessage latest) {}
    /** Exactly one message is non-null; sequence is shared by both message types. */
    public record TimelineRow(long sequence, PlayerTextMessage text, PlayerVoiceMessage voice) {}
    public enum SendState { IDLE, SENDING, FAILED }
    private static final class State {
        String name = "", draft = "", error = "", historyError = "";
        long generation;
        final Map<UUID, Send> sends = new LinkedHashMap<>();
        UUID request, historyRequest;
        long cursor, historyAt;
        boolean more = true;
        long voiceCursor;
        boolean voiceMore = true, voicePending;
        SendState sendState = SendState.IDLE;
    }
    private record Send(String text, long generation, long sentAt) {}
    private static final Map<UUID, State> states = new LinkedHashMap<>();
    private static final List<Consumer<PlayerTextMessageClient.Event>> listeners = new ArrayList<>();
    private static final List<Consumer<PlayerVoiceMessageClient.NewVoice>> voiceListeners = new ArrayList<>();
    private static final LinkedHashSet<UUID> voiceQueue = new LinkedHashSet<>();
    private static long voiceNext;
    private static UUID active, discoveryRequest;
    private static String discoveryCursor = "";
    private static long discoveryAt, discoveryNext;
    private static boolean discoveryMore = true;
    private static final long TIMEOUT = 10000;
    private PlayerConversationClient() {}
    private static State state(UUID peer) { return states.computeIfAbsent(peer, k -> new State()); }
    public static void open(UUID peer, String name) { active = peer; State s = state(peer); if (name != null && !name.isEmpty()) s.name = name; requestHistory(peer, s); queueVoice(peer, s); }
    public static void close(UUID peer) { if (peer.equals(active)) active = null; }
    public static UUID activePeer() { return com.huhutalk.phone.PhoneOverlay.isVisible() && com.huhutalk.phone.PhoneOverlay.getCurrentPage() instanceof com.huhutalk.phone.pages.PlayerChatPage ? active : null; }
    public static void addDeliveryListener(Consumer<PlayerTextMessageClient.Event> listener) { if (!listeners.contains(listener)) listeners.add(listener); }
    public static void removeDeliveryListener(Consumer<PlayerTextMessageClient.Event> listener) { listeners.remove(listener); }
    public static void addVoiceDeliveryListener(Consumer<PlayerVoiceMessageClient.NewVoice> listener) { if (!voiceListeners.contains(listener)) voiceListeners.add(listener); }
    public static void removeVoiceDeliveryListener(Consumer<PlayerVoiceMessageClient.NewVoice> listener) { voiceListeners.remove(listener); }
    public static List<Conversation> conversations() { return states.entrySet().stream().map(e -> { var m = messages(e.getKey()); return new Conversation(e.getKey(), e.getValue().name, m.isEmpty() ? null : m.get(m.size()-1)); }).toList(); }
    public static List<PlayerTextMessage> messages(UUID peer) { return PlayerTextMessageClient.messages(peer); }
    public static List<PlayerVoiceMessage> voiceMessages(UUID peer) { return PlayerVoiceMessageClient.messages(peer); }
    public static List<TimelineRow> timeline(UUID peer) {
        List<TimelineRow> rows = new ArrayList<>();
        for (var m : messages(peer)) rows.add(new TimelineRow(m.sequence(), m, null));
        for (var m : voiceMessages(peer)) rows.add(new TimelineRow(m.sequence(), null, m));
        rows.sort(Comparator.comparingLong(TimelineRow::sequence));
        return List.copyOf(rows);
    }
    public static TimelineRow latest(UUID peer) { var rows = timeline(peer); return rows.isEmpty() ? null : rows.get(rows.size() - 1); }
    private static void queueVoice(UUID peer, State s) { if (s.voiceMore && !s.voicePending) voiceQueue.add(peer); }
    private static void pumpVoice() {
        long now = System.nanoTime();
        if (voiceQueue.isEmpty() || now < voiceNext || states.values().stream().anyMatch(s -> s.voicePending)) return;
        UUID peer = voiceQueue.iterator().next(); voiceQueue.remove(peer);
        State s = states.get(peer);
        if (s == null || !s.voiceMore || s.voicePending) return;
        s.voicePending = true; voiceNext = now + 300_000_000L;
        PlayerVoiceMessageClient.history(peer, s.voiceCursor, PlayerVoiceMessageProtocol.MAX_HISTORY).whenComplete((page, error) -> {
            if (states.get(peer) != s) return;
            s.voicePending = false;
            if (error != null) { s.voiceMore = false; return; }
            s.voiceCursor = page.nextCursor(); s.voiceMore = !page.end();
            queueVoice(peer, s);
        });
    }
    public static String draft(UUID peer) { return state(peer).draft; }
    public static void draft(UUID peer, String value) { State s = state(peer); s.draft = value; s.generation++; }
    public static SendState sendState(UUID peer) { return state(peer).sendState; }
    public static String error(UUID peer) { State s = state(peer); return s.error.isEmpty() ? s.historyError : s.error; }
    public static void send(UUID peer) {
        State s = state(peer); String text = s.draft;
        if (text.isBlank()) return;
        Send previous = s.request == null ? null : s.sends.get(s.request);
        if (previous != null && previous.generation() == s.generation && s.sendState == SendState.SENDING) return;
        UUID id = previous != null && previous.generation() == s.generation && previous.text().equals(text) ? s.request : UUID.randomUUID();
        s.request = id;
        s.sends.put(id, new Send(text, s.generation, System.currentTimeMillis()));
        s.sendState = PlayerTextMessageClient.send(id, peer, text) ? SendState.SENDING : SendState.FAILED;
        s.error = s.sendState == SendState.FAILED ? "gui.huhutalk.player_chat.send_failed" : "";
    }

    private static void requestHistory(UUID peer, State s) {
        if (!s.more || s.historyRequest != null) return;
        UUID id = UUID.randomUUID();
        if (PlayerTextMessageClient.history(id, peer, s.cursor, 100)) { s.historyRequest = id; s.historyAt = System.currentTimeMillis(); }
        else s.historyError = "gui.huhutalk.player_chat.history_failed";
    }
    /** Called once per client tick, including while no phone page is open. */
    public static void tick() {
        long now = System.currentTimeMillis();
        for (var event : PlayerVoiceMessageClient.drainEvents()) {
            State s = state(event.peer()); queueVoice(event.peer(), s);
            for (var listener : List.copyOf(voiceListeners)) listener.accept(event);
        }
        for (var event : PlayerTextMessageClient.drainEvents()) {
            State s = state(event.peer());
            if (event.kind() == S2CPlayerTextPacket.Kind.HISTORY && event.requestId().equals(s.historyRequest)) {
                s.historyRequest = null;
                if (event.status() == S2CPlayerTextPacket.Status.OK) { s.cursor = event.nextCursor(); s.more = event.mayHaveMore(); s.historyError = ""; if (s.more) requestHistory(event.peer(), s); }
                else s.historyError = "gui.huhutalk.player_chat.history_failed";
            } else if (event.kind() == S2CPlayerTextPacket.Kind.SEND) {
                handleSendEvent(event.peer(), event.requestId(), event.status());
            } else if (event.kind() == S2CPlayerTextPacket.Kind.DELIVERY) {
                for (var listener : List.copyOf(listeners)) listener.accept(event);
            }
        }
        for (var packet : PlayerTextMessageClient.drainConversationEvents()) {
            if (!packet.requestId().equals(discoveryRequest)) continue;
            discoveryRequest = null; discoveryNext = now + PlayerTextMessageClient.DISCOVERY_RETRY_DELAY_MILLIS;
            if (packet.success()) { for (var entry : packet.entries()) { State s = state(entry.peer()); if (!entry.name().isEmpty()) s.name = entry.name(); requestHistory(entry.peer(), s); queueVoice(entry.peer(), s); } discoveryMore = packet.entries().size() == 20; if (discoveryMore) discoveryCursor = packet.entries().get(packet.entries().size()-1).peer().toString(); }
        }
        if (discoveryRequest != null && now - discoveryAt >= TIMEOUT) { PlayerTextMessageClient.cancelDiscovery(discoveryRequest); discoveryRequest = null; discoveryNext = now + 1000; }
        if (discoveryMore && discoveryRequest == null && now >= discoveryNext) { UUID id = UUID.randomUUID(); if (PlayerMessageDiscover(id)) { discoveryRequest = id; discoveryAt = now; } else discoveryNext = now + 1000; }
        for (var e : states.entrySet()) {
            State s = e.getValue(); Send current = s.sends.get(s.request);
            if (s.sendState == SendState.SENDING && current != null && now - current.sentAt() >= TIMEOUT) { s.sendState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_timeout"; }
            if (s.historyRequest != null && now - s.historyAt >= TIMEOUT) { PlayerTextMessageClient.cancelHistory(s.historyRequest, e.getKey()); s.historyRequest = null; s.historyError = "gui.huhutalk.player_chat.history_failed"; }
        }
        pumpVoice();
    }
    static void handleSendEvent(UUID peer, UUID id, S2CPlayerTextPacket.Status status) {
        State s = state(peer); Send sent = s.sends.get(id);
        if (sent == null) return;
        if (status == S2CPlayerTextPacket.Status.OK) {
            if (s.generation == sent.generation() && s.draft.equals(sent.text())) { s.draft = ""; s.generation++; }
            s.sends.remove(id);
            if (id.equals(s.request)) { s.request = null; s.sendState = SendState.IDLE; s.error = ""; }
        } else if (id.equals(s.request)) { s.sendState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_failed"; }
        else s.sends.remove(id);
    }
    private static boolean PlayerMessageDiscover(UUID id) { return PlayerTextMessageClient.discover(id, discoveryCursor, 20); }
    public static void reset() { states.clear(); listeners.clear(); voiceListeners.clear(); voiceQueue.clear(); voiceNext = 0; active = null; discoveryRequest = null; discoveryCursor = ""; discoveryMore = true; discoveryAt = discoveryNext = 0; }
}
