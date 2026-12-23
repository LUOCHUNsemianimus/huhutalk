package com.huhutalk.client.chat;

import com.huhutalk.common.chat.ConversationArchive.Quote;

import com.huhutalk.common.chat.PlayerTextMessage;
import com.huhutalk.common.chat.PlayerItemMessage;
import com.huhutalk.network.S2CPlayerItemTransferPacket;
import com.huhutalk.common.chat.PlayerImageMessage;
import net.minecraft.client.Minecraft;
import com.huhutalk.client.NotificationManager;
import com.huhutalk.common.chat.PlayerVoiceMessage;
import com.huhutalk.client.voice.PlayerVoiceMessageClient;
import com.huhutalk.client.voice.PlayerVoiceRecorder;
import com.huhutalk.client.voice.VoiceAudioFocus;
import com.huhutalk.common.voice.PlayerVoiceMessageProtocol;
import com.huhutalk.network.S2CPlayerTextPacket;
import java.util.*;
import java.util.function.Consumer;

/** Client-thread, connection-scoped player conversations. Open a page with
 * new ChatPage(peerUuid, displayName). Use conversations(), activePeer(),
 * and addDeliveryListener/removeDeliveryListener for the message list and notifications.
 * Player UUIDs are kept separate from maid conversation keys. */
public final class PlayerConversationClient {
    public record Conversation(UUID peer, String name, PlayerTextMessage latest) {}
    /** Exactly one message is non-null. All message types share the sequence. */
    public record TimelineRow(long sequence, PlayerTextMessage text, PlayerVoiceMessage voice, PlayerImageMessage image, PlayerItemMessage item) {}
    public enum SendState { IDLE, SENDING, FAILED }
    private static final class State {
        Quote quote;
        String name = "", draft = "", error = "", historyError = "";
        long generation;
        final Map<UUID, Send> sends = new LinkedHashMap<>();
        UUID request, historyRequest;
        long cursor, historyAt;
        boolean more = true;
        boolean discovered;
        List<PlayerTextMessage> timelineText;
        List<PlayerVoiceMessage> timelineVoice;
        List<PlayerImageMessage> timelineImages;
        List<TimelineRow> timeline;
        final Map<UUID, PlayerItemMessage> items = new LinkedHashMap<>();
        final Map<UUID, ItemClaim> itemClaims = new HashMap<>();
        long itemCursor, itemHistoryAt, itemSendAt;
        boolean itemMore = true;
        UUID itemHistoryRequest, itemSendRequest;
        List<Integer> itemSlots;
        long itemGeneration;
        String itemText;
        SendState itemState = SendState.IDLE;
        long itemAck;

        long voiceCursor;
        boolean voiceMore = true, voicePending;
        long imageCursor; boolean imageMore = true, imagePending;
        UUID imageRequest; byte[] imageBytes; String imageCaption; long imageGeneration; SendState imageState = SendState.IDLE;
        PlayerImageMessage.Kind imageKind;
        SendState sendState = SendState.IDLE;
    }
    private record Send(String text, long generation, long sentAt) {}
    private record ItemClaim(UUID request, long sentAt) {}
    private static final Map<UUID, State> states = new LinkedHashMap<>();
    private static final List<Consumer<PlayerTextMessageClient.Event>> listeners = new ArrayList<>();
    private static final List<Consumer<PlayerVoiceMessageClient.NewVoice>> voiceListeners = new ArrayList<>();
    private static final LinkedHashSet<UUID> voiceQueue = new LinkedHashSet<>();
    private static long voiceNext;
    private static final LinkedHashSet<UUID> imageQueue = new LinkedHashSet<>();
    private static long imageNext;
    public enum VoiceState { IDLE, RECORDING, PROCESSING, SENDING, FAILED }
    private static final PlayerVoiceRecorder recorder = new PlayerVoiceRecorder();
    private static VoiceState voiceState = VoiceState.IDLE;
    private static UUID voicePeer, voiceRequest;
    private static byte[] voiceAudio;
    public static VoiceState voiceState(UUID peer) { return peer.equals(voicePeer) ? voiceState : VoiceState.IDLE; }
    public static void record(UUID peer) {
        if (voiceState != VoiceState.IDLE && voiceState != VoiceState.FAILED) return;
        voicePeer = peer; voiceRequest = null; voiceAudio = null;
        if (!PlayerVoiceMessageClient.available(peer)) { voiceState = VoiceState.FAILED; return; }
        voiceState = VoiceState.RECORDING;
        if (!recorder.start(new PlayerVoiceRecorder.Listener() {
            public void onAudio(byte[] wav) { voiceAudio = wav; voiceRequest = UUID.randomUUID(); uploadVoice(peer); }
            public void onFailure(PlayerVoiceRecorder.Failure failure) { voiceState = VoiceState.FAILED; }
        })) voiceState = VoiceState.FAILED;
    }
    public static void finishRecording(UUID peer) { if (peer.equals(voicePeer) && voiceState == VoiceState.RECORDING) { voiceState = VoiceState.PROCESSING; recorder.finish(); } }
    public static void uploadVoice(UUID peer) {
        if (!peer.equals(voicePeer) || voiceAudio == null || voiceRequest == null) return;
        voiceState = PlayerVoiceMessageClient.upload(voiceRequest, peer, voiceAudio) ? VoiceState.SENDING : VoiceState.FAILED;
    }
    public static void cancelVoice(UUID peer) {
        if (!peer.equals(voicePeer)) return;
        recorder.cancel();
        if (voiceState == VoiceState.SENDING && voiceRequest != null) PlayerVoiceMessageClient.cancel(voiceRequest);
        voiceState = VoiceState.IDLE; voicePeer = voiceRequest = null; voiceAudio = null;
    }
    public static void cancelVoiceCapture() {
        if (voicePeer != null && voiceState == VoiceState.RECORDING) cancelVoice(voicePeer);
    }
    public static boolean voiceRetryable(UUID peer) { return peer.equals(voicePeer) && voiceAudio != null; }
    private static UUID active, visiblePeer, discoveryRequest;
    private static String discoveryCursor = "";
    private static long discoveryAt, discoveryNext;
    private static boolean discoveryMore = true;
    private static final long TIMEOUT = 10000;
    private PlayerConversationClient() {}
    private static State state(UUID peer) { return states.computeIfAbsent(peer, k -> new State()); }
    public static void open(UUID peer, String name) {
        openWindow(peer, name);
        State s = state(peer);
        requestHistory(peer, s);
        queueVoice(peer, s);
        queueImage(peer, s);
        requestItemHistory(peer, s);
    }

    public static void openWindow(UUID peer, String name) {
        active = peer;
        NotificationManager.clearPlayerUnread(peer);
        State s = state(peer);
        if (name != null && !name.isEmpty()) s.name = name;
    }

    public static void rememberWindowItem(UUID peer, PlayerItemMessage item) {
        State s = state(peer);
        if (s.items.putIfAbsent(item.messageId(), item) == null) s.timeline = null;
    }
    public static void close(UUID peer) { if (peer.equals(active)) active = null; if (peer.equals(voicePeer) && voiceState == VoiceState.RECORDING) cancelVoice(peer); }
    public static UUID activePeer() {
        return com.huhutalk.phone.PhoneOverlay.isVisible()
                && com.huhutalk.phone.PhoneOverlay.getCurrentPage() instanceof com.huhutalk.phone.pages.ChatPage page
                && page.matchesPlayer(active) ? active : null;
    }
    public static void addDeliveryListener(Consumer<PlayerTextMessageClient.Event> listener) { if (!listeners.contains(listener)) listeners.add(listener); }
    public static void removeDeliveryListener(Consumer<PlayerTextMessageClient.Event> listener) { listeners.remove(listener); }
    public static void addVoiceDeliveryListener(Consumer<PlayerVoiceMessageClient.NewVoice> listener) { if (!voiceListeners.contains(listener)) voiceListeners.add(listener); }
    public static void removeVoiceDeliveryListener(Consumer<PlayerVoiceMessageClient.NewVoice> listener) { voiceListeners.remove(listener); }
    public static List<Conversation> conversations() { return states.entrySet().stream().map(e -> { var m = messages(e.getKey()); return new Conversation(e.getKey(), e.getValue().name, m.isEmpty() ? null : m.get(m.size()-1)); }).toList(); }
    public static boolean discoveryComplete() { return !discoveryMore; }
    public static boolean hasInteraction(UUID peer) {
        State s = states.get(peer);
        return s != null && (s.discovered || !s.items.isEmpty() || !messages(peer).isEmpty()
                || !voiceMessages(peer).isEmpty() || !PlayerImageMessageClient.messages(peer).isEmpty());
    }
    public static void recordInteraction(UUID peer, String name) {
        State s = state(peer);
        s.discovered = true;
        if ((name == null || name.isBlank()) && s.name.isBlank()) {
            var connection = Minecraft.getInstance().getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(peer);
            if (info != null) name = info.getProfile().getName();
        }
        if (name != null && !name.isBlank()) s.name = name;
    }
    public static List<PlayerTextMessage> messages(UUID peer) { return PlayerTextMessageClient.messages(peer); }
    public static List<PlayerVoiceMessage> voiceMessages(UUID peer) { return PlayerVoiceMessageClient.messages(peer); }
    public static List<TimelineRow> timeline(UUID peer) {
        // 各消息源仅在新增或重置时替换不可变列表，图片查询还负责检查连接。
        var texts = messages(peer);
        var voices = voiceMessages(peer);
        var images = PlayerImageMessageClient.messages(peer);
        State existing = states.get(peer);
        if (existing != null && existing.timeline != null && existing.timelineText == texts
                && existing.timelineVoice == voices && existing.timelineImages == images) return existing.timeline;
        List<TimelineRow> rows = new ArrayList<>();
        for (var m : texts) rows.add(new TimelineRow(m.sequence(), m, null, null, null));
        for (var m : voices) rows.add(new TimelineRow(m.sequence(), null, m, null, null));
        for (var m : images) rows.add(new TimelineRow(m.sequence(), null, null, m, null));
        if (existing != null) {
            for (var m : existing.items.values()) rows.add(new TimelineRow(m.sequence(), null, null, null, m));
        }
        rows.sort(Comparator.comparingLong(TimelineRow::sequence));
        var snapshot = List.copyOf(rows);
        if (existing != null) {
            existing.timelineText = texts;
            existing.timelineVoice = voices;
            existing.timelineImages = images;
            existing.timeline = snapshot;
        }
        return snapshot;
    }
    public static TimelineRow latest(UUID peer) { var rows = timeline(peer); return rows.isEmpty() ? null : rows.get(rows.size() - 1); }
    public static boolean itemLocked(UUID peer) { return state(peer).itemSendRequest != null; }
    public static List<Integer> pendingItemSlots(UUID peer) {
        var slots = state(peer).itemSlots;
        return slots == null ? List.of() : slots;
    }
    public static long itemAck(UUID peer) { return state(peer).itemAck; }
    public static void sendItems(UUID peer, List<Integer> slots) {
        State s = state(peer);
        if (s.itemState == SendState.SENDING) return;
        boolean fresh = s.itemSendRequest == null;
        if (fresh) {
            if (slots.isEmpty()) return;
            s.itemSendRequest = UUID.randomUUID(); s.itemSlots = List.copyOf(slots);
            s.itemGeneration = s.generation; s.itemText = s.draft;
        }
        s.itemSendAt = System.currentTimeMillis();
        s.itemState = PlayerItemTransferClient.send(s.itemSendRequest, peer, s.itemSlots) ? SendState.SENDING : SendState.FAILED;
        s.error = s.itemState == SendState.FAILED ? "gui.huhutalk.player_chat.send_failed" : "";
        if (fresh && s.itemState == SendState.FAILED) {
            s.itemSendRequest = null;
            s.itemSlots = null;
        }
    }
    public static void claimItem(UUID peer, UUID id) {
        State s = state(peer); var item = s.items.get(id); var player = Minecraft.getInstance().player;
        if (item == null || player == null || !item.recipient().equals(player.getUUID())
                || !item.pending() || s.itemClaims.containsKey(id)) return;
        UUID request = UUID.randomUUID();
        if (PlayerItemTransferClient.claim(request, peer, id)) {
            s.itemClaims.put(id, new ItemClaim(request, System.currentTimeMillis()));
            s.error = "";
        } else s.error = "gui.huhutalk.player_chat.send_failed";
    }
    private static void requestItemHistory(UUID peer, State s) {
        if (!s.itemMore || s.itemHistoryRequest != null) return;
        UUID id = UUID.randomUUID();
        if (PlayerItemTransferClient.history(id, peer, s.itemCursor)) { s.itemHistoryRequest = id; s.itemHistoryAt = System.currentTimeMillis(); }
    }
    private static void mergeItem(State s, PlayerItemMessage message) {
        s.timeline = null;
        s.items.merge(message.messageId(), message, (old, incoming) -> !old.pending() && incoming.pending() ? old : incoming);
    }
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
            if (error != null) { return; }
            s.voiceCursor = page.nextCursor(); s.voiceMore = !page.end();
            queueVoice(peer, s);
        });
    }
    private static void queueImage(UUID peer, State s) {
        if (s.imageMore && !s.imagePending) imageQueue.add(peer);
    }
    private static void pumpImage() {
        long now = System.nanoTime();
        if (imageQueue.isEmpty() || now < imageNext || states.values().stream().anyMatch(s -> s.imagePending)) return;
        UUID peer = imageQueue.iterator().next(); imageQueue.remove(peer);
        State s = states.get(peer);
        if (s == null || !s.imageMore || s.imagePending) return;
        imageNext = now + 300_000_000L;
        if (!PlayerImageMessageClient.available(peer)) { queueImage(peer, s); return; }
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        s.imagePending = true;
        PlayerImageMessageClient.history(peer, s.imageCursor, com.huhutalk.common.chat.PlayerImageMessageProtocol.MAX_HISTORY)
            .whenComplete((page, error) -> mc.execute(() -> {
                if (Minecraft.getInstance() != mc || mc.getConnection() != connection || states.get(peer) != s) return;
                s.imagePending = false;
                if (error == null) { s.imageCursor = page.nextCursor(); s.imageMore = !page.end(); }
                queueImage(peer, s);
            }));
    }
    public static SendState imageState(UUID peer) { return state(peer).imageState; }
    public static void sendImage(UUID peer, String caption, byte[] bytes) {
        sendAttachment(peer, caption, bytes, PlayerImageMessage.Kind.IMAGE);
    }
    public static void sendSticker(UUID peer, byte[] bytes) {
        sendAttachment(peer, "", bytes, PlayerImageMessage.Kind.STICKER);
    }
    private static void sendAttachment(UUID peer, String caption, byte[] bytes, PlayerImageMessage.Kind kind) {
        State s = state(peer);
        if (s.imageState == SendState.SENDING) return;
        if (s.imageRequest == null || s.imageGeneration != s.generation || s.imageKind != kind
                || !Objects.equals(s.imageCaption, caption) || !Arrays.equals(s.imageBytes, bytes)) {
            s.imageRequest = UUID.randomUUID(); s.imageCaption = caption; s.imageBytes = bytes; s.imageGeneration = s.generation;
            s.imageKind = kind;
        }
        s.imageState = PlayerImageMessageClient.upload(s.imageRequest, peer, caption, bytes, kind)
                ? SendState.SENDING : SendState.FAILED;
        s.error = s.imageState == SendState.FAILED ? "gui.huhutalk.player_chat.send_failed" : "";
    }
    public static String draft(UUID peer) { return state(peer).draft; }
    public static void draft(UUID peer, String value) { State s = state(peer); s.draft = value; s.generation++; }
    public static Quote quote(UUID peer) { return state(peer).quote; }
    public static void quote(UUID peer, Quote quote) {
        State state = state(peer);
        state.quote = quote;
        state.generation++;
    }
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
        UUID quotedId = s.quote == null ? null : UUID.fromString(s.quote.id());
        s.sendState = PlayerTextMessageClient.send(id, peer, text, quotedId) ? SendState.SENDING : SendState.FAILED;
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
        for (var result : PlayerImageMessageClient.drainResults()) {
            State s = states.get(result.peer());
            if (s == null || !result.requestId().equals(s.imageRequest)) continue;
            if (result.status() == PlayerImageMessageClient.Status.SUCCESS) {
                if (s.generation == s.imageGeneration && s.draft.equals(s.imageCaption)) { s.draft = ""; s.generation++; }
                s.imageState = SendState.IDLE; s.imageRequest = null; s.imageBytes = null; s.error = "";
            } else { s.imageState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_failed"; }
        }
        for (var event : PlayerImageMessageClient.drainEvents()) {
            recordInteraction(event.peer(), null);
            State s = state(event.peer()); queueImage(event.peer(), s);
            if (!event.peer().equals(activePeer())) NotificationManager.addPlayerUnread(event.peer(), 1);
        }
        long now = System.currentTimeMillis();
        UUID displayed = activePeer();
        for (var event : PlayerItemTransferClient.drainEvents()) {
            State s = state(event.peer());
            for (var message : event.messages()) {
                boolean first = !s.items.containsKey(message.messageId());
                mergeItem(s, message);
                if (first && event.operation() == S2CPlayerItemTransferPacket.Operation.DELIVERY && !event.peer().equals(displayed))
                    NotificationManager.addPlayerUnread(event.peer(), 1);
                recordInteraction(event.peer(), null);
            }
            if (event.operation() == S2CPlayerItemTransferPacket.Operation.HISTORY && Objects.equals(event.requestId(), s.itemHistoryRequest)) {
                s.itemHistoryRequest = null;
                if (event.result() == S2CPlayerItemTransferPacket.Result.OK) { s.itemCursor = event.nextCursor(); s.itemMore = event.mayHaveMore(); }
            } else if (event.operation() == S2CPlayerItemTransferPacket.Operation.SEND && Objects.equals(event.requestId(), s.itemSendRequest)) {
                if (event.result() == S2CPlayerItemTransferPacket.Result.OK) {
                    s.itemState = SendState.IDLE; s.itemSendRequest = null; s.itemSlots = null; s.itemAck++; s.error = "";
                    if (s.generation == s.itemGeneration && s.draft.equals(s.itemText) && !s.draft.isBlank()) send(event.peer());
                } else {
                    if (event.result() == S2CPlayerItemTransferPacket.Result.INVALID_REQUEST
                            || event.result() == S2CPlayerItemTransferPacket.Result.UNAVAILABLE) {
                        s.itemSendRequest = null;
                        s.itemSlots = null;
                    }
                    s.itemState = SendState.FAILED;
                    s.error = "gui.huhutalk.player_chat.send_failed";
                }
            } else if (event.operation() == S2CPlayerItemTransferPacket.Operation.CLAIM) {
                s.itemClaims.values().removeIf(claim -> claim.request().equals(event.requestId()));
                s.error = switch (event.result()) {
                    case OK -> "";
                    case INVENTORY_FULL -> "gui.huhutalk.player_chat.inventory_full";
                    default -> "gui.huhutalk.player_chat.send_failed";
                };
            }
        }
        if (displayed != null && !displayed.equals(visiblePeer)) NotificationManager.clearPlayerUnread(displayed);
        visiblePeer = displayed;
        if (voicePeer != null && voiceState == VoiceState.RECORDING
                && (activePeer() == null || !voicePeer.equals(activePeer()) || VoiceAudioFocus.isCallActive()
                || org.lwjgl.glfw.GLFW.glfwGetWindowAttrib(net.minecraft.client.Minecraft.getInstance().getWindow().getWindow(), org.lwjgl.glfw.GLFW.GLFW_FOCUSED) == 0)) cancelVoice(voicePeer);
        for (var result : PlayerVoiceMessageClient.drainResults()) {
            if (result.requestId().equals(voiceRequest) && result.peer().equals(voicePeer)) {
                if (result.status() == PlayerVoiceMessageClient.Status.SUCCESS) { voiceState = VoiceState.IDLE; voicePeer = voiceRequest = null; voiceAudio = null; }
                else voiceState = VoiceState.FAILED;
            }
        }
        for (var event : PlayerVoiceMessageClient.drainEvents()) {
            recordInteraction(event.peer(), null);
            State s = state(event.peer()); queueVoice(event.peer(), s);
            if (!event.peer().equals(displayed)) NotificationManager.addPlayerUnread(event.peer(), 1);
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
            } else if (event.kind() == S2CPlayerTextPacket.Kind.DELIVERY || event.kind() == S2CPlayerTextPacket.Kind.FORWARDED) {
                if (event.status() == S2CPlayerTextPacket.Status.OK && !event.messages().isEmpty()) recordInteraction(event.peer(), null);
                if (event.kind() == S2CPlayerTextPacket.Kind.DELIVERY && !event.peer().equals(displayed) && !event.messages().isEmpty())
                    NotificationManager.addPlayerUnread(event.peer(), event.messages().size(), PlayerTextMessageClient.displayText(event.messages().getLast()));
                for (var listener : List.copyOf(listeners)) listener.accept(event);
            }
        }
        for (var packet : PlayerTextMessageClient.drainConversationEvents()) {
            if (!packet.requestId().equals(discoveryRequest)) continue;
            discoveryRequest = null; discoveryNext = now + PlayerTextMessageClient.DISCOVERY_RETRY_DELAY_MILLIS;
            if (packet.success()) { for (var entry : packet.entries()) { State s = state(entry.peer()); s.discovered = true; if (!entry.name().isEmpty()) s.name = entry.name(); requestHistory(entry.peer(), s); queueVoice(entry.peer(), s); queueImage(entry.peer(), s); requestItemHistory(entry.peer(), s); } discoveryMore = packet.entries().size() == 20; if (discoveryMore) discoveryCursor = packet.entries().get(packet.entries().size()-1).peer().toString(); }
        }
        if (discoveryRequest != null && now - discoveryAt >= TIMEOUT) { PlayerTextMessageClient.cancelDiscovery(discoveryRequest); discoveryRequest = null; discoveryNext = now + 1000; }
        if (discoveryMore && discoveryRequest == null && now >= discoveryNext) { UUID id = UUID.randomUUID(); if (PlayerMessageDiscover(id)) { discoveryRequest = id; discoveryAt = now; } else discoveryNext = now + 1000; }
        for (var e : states.entrySet()) {
            State s = e.getValue();
            if (s.itemHistoryRequest != null && now - s.itemHistoryAt >= TIMEOUT) {
                PlayerItemTransferClient.cancel(s.itemHistoryRequest);
                s.itemHistoryRequest = null;
            }
            if (s.itemHistoryRequest == null && s.itemMore && now - s.itemHistoryAt >= 1000) { s.itemHistoryAt = now; requestItemHistory(e.getKey(), s); }
            s.itemClaims.values().removeIf(claim -> {
                if (now - claim.sentAt() < TIMEOUT) return false;
                PlayerItemTransferClient.cancel(claim.request());
                s.error = "gui.huhutalk.player_chat.send_timeout";
                return true;
            });
            if (s.itemState == SendState.SENDING && now - s.itemSendAt >= TIMEOUT) { s.itemState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_timeout"; }
            Send current = s.sends.get(s.request);
            if (s.sendState == SendState.SENDING && current != null && now - current.sentAt() >= TIMEOUT) { s.sendState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_timeout"; }
            if (s.historyRequest != null && now - s.historyAt >= TIMEOUT) { PlayerTextMessageClient.cancelHistory(s.historyRequest, e.getKey()); s.historyRequest = null; s.historyError = "gui.huhutalk.player_chat.history_failed"; }
        }
        pumpVoice();
        pumpImage();
    }
    static void handleSendEvent(UUID peer, UUID id, S2CPlayerTextPacket.Status status) {
        State s = state(peer); Send sent = s.sends.get(id);
        if (sent == null) return;
        if (status == S2CPlayerTextPacket.Status.OK) {
            if (s.generation == sent.generation() && s.draft.equals(sent.text())) {
                s.draft = "";
                s.quote = null;
                s.generation++;
            }
            s.sends.remove(id);
            if (id.equals(s.request)) { s.request = null; s.sendState = SendState.IDLE; s.error = ""; }
        } else if (id.equals(s.request)) { s.sendState = SendState.FAILED; s.error = "gui.huhutalk.player_chat.send_failed"; }
        else s.sends.remove(id);
    }
    private static boolean PlayerMessageDiscover(UUID id) { return PlayerTextMessageClient.discover(id, discoveryCursor, 20); }
    public static void reset() { if (voicePeer != null) cancelVoice(voicePeer); states.clear(); listeners.clear(); voiceListeners.clear(); voiceQueue.clear(); voiceNext = 0; imageQueue.clear(); imageNext = 0; active = visiblePeer = null; discoveryRequest = null; discoveryCursor = ""; discoveryMore = true; discoveryAt = discoveryNext = 0; }
}
