package com.huhutalk.client.voice;

import com.huhutalk.client.chat.PlayerConversationClient;
import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.core.voice.PlayerCallSessions.Code;
import com.huhutalk.network.C2SPlayerCallPacket;
import com.huhutalk.network.C2SPlayerCallPacket.Operation;
import com.huhutalk.network.S2CPlayerCallPacket;
import com.huhutalk.phone.PhoneOverlay;
import java.util.*;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Client-thread signaling API. Snapshots are authoritative; pending requests are local. */
public final class PlayerCallClient {
    private static final long REQUEST_TIMEOUT = TimeUnit.SECONDS.toNanos(15);
    private static final long CANCELED_RETENTION = TimeUnit.MINUTES.toNanos(2);
    public record Pending(UUID requestId, Operation operation, UUID subject, PlayerCallState.Kind kind, long deadline) {}
    private record Canceled(UUID target, PlayerCallState.Kind kind, long expires) {}
    private static final int HISTORY_LIMIT = 256;
    private static final Map<UUID, Canceled> canceled = new LinkedHashMap<>();
    private static final Set<UUID> retired = new LinkedHashSet<>();
    private static PlayerCallState state;
    private static Pending pending;
    private static Code lastCode;
    private static boolean timedOut;
    private static long connectedAt;
    private PlayerCallClient() {}

    public static boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        return mc.player != null && connection != null
                && NetworkRegistry.hasChannel(connection, C2SPlayerCallPacket.TYPE.id())
                && NetworkRegistry.hasChannel(connection, S2CPlayerCallPacket.TYPE.id());
    }
    private static CallEndSnapshot lastEnd;

    public static CallEndSnapshot lastEnd() { return lastEnd; }

    public static PlayerCallState snapshot() { return state; }
    public static Pending pending() { return pending; }
    public static Code lastCode() { return lastCode; }
    public static boolean timedOut() { return timedOut; }
    public static long elapsedMillis() {
        return state != null && state.phase() == PlayerCallState.Phase.CONNECTED
                ? TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectedAt) : 0L;
    }
    private static UUID self() { return Minecraft.getInstance().player.getUUID(); }
    private static boolean active() { return state != null && state.phase() != PlayerCallState.Phase.ENDED; }
    public static boolean dial(UUID target, PlayerCallState.Kind kind) {
        if (!available() || target == null || kind == null || target.equals(self()) || pending != null || active()) return false;
        return request(Operation.DIAL, target, kind);
    }
    public static boolean accept() { return action(Operation.ACCEPT); }
    public static boolean reject() { return action(Operation.REJECT); }
    public static boolean cancel() {
        if (pending != null && pending.operation() == Operation.DIAL && !active()) {
            rememberCanceled(pending); pending = null; return true;
        }
        return action(Operation.CANCEL);
    }
    public static boolean hangup() { return action(Operation.HANGUP); }
    private static boolean action(Operation op) {
        if (!available() || pending != null || !active()) return false;
        boolean caller = state.caller().uuid().equals(self());
        if (op == Operation.ACCEPT || op == Operation.REJECT) {
            if (caller || state.phase() != PlayerCallState.Phase.RINGING) return false;
        } else if (op == Operation.CANCEL) {
            if (!caller || state.phase() != PlayerCallState.Phase.RINGING) return false;
        } else if (state.phase() != PlayerCallState.Phase.CONNECTED) return false;
        return request(op, state.callId(), state.kind());
    }
    private static boolean request(Operation op, UUID subject, PlayerCallState.Kind kind) {
        UUID id = UUID.randomUUID();
        pending = new Pending(id, op, subject, kind, System.nanoTime() + REQUEST_TIMEOUT);
        if (kind == PlayerCallState.Kind.VIDEO) PhoneOverlay.requestRedraw();
        lastCode = null; timedOut = false;
        PacketDistributor.sendToServer(new C2SPlayerCallPacket(id, op, subject, kind));
        return true;
    }
    private static void rememberCanceled(Pending p) {
        canceled.put(p.requestId(), new Canceled(p.subject(), p.kind(), System.nanoTime() + CANCELED_RETENTION));
        while (canceled.size() > HISTORY_LIMIT) canceled.remove(canceled.keySet().iterator().next());
    }
    public static void tick() {
        Pending before = pending;
        tick(System.nanoTime());
        if (before != null && before.kind() == PlayerCallState.Kind.VIDEO && pending == null) {
            PhoneOverlay.requestRedraw();
        }
    }
    static void tick(long now) {
        canceled.values().removeIf(c -> now - c.expires() >= 0);
        if (pending != null && now - pending.deadline() >= 0) {
            if (pending.operation() == Operation.DIAL) rememberCanceled(pending);
            pending = null; timedOut = true;
        }
    }
    public static void onConnectionReset() {
        lastEnd = null;
        canceled.clear(); retired.clear(); state = null; pending = null; lastCode = null; timedOut = false;
        connectedAt = 0L;
        VoiceAudioFocus.releasePlayer();
        PlayerCallMediaClient.reset();
        GroupVideoClient.reset();
    }
    private static void retire(UUID id) {
        retired.add(id);
        while (retired.size() > HISTORY_LIMIT) retired.remove(retired.iterator().next());
    }
    public static void receive(S2CPlayerCallPacket packet) {
        if (!available()) return;
        apply(packet, self(), p -> PacketDistributor.sendToServer(p), true);
    }
    // The network adapter verifies the current connection before entering this state application path.
    static void apply(S2CPlayerCallPacket packet, UUID self, java.util.function.Consumer<C2SPlayerCallPacket> send, boolean audio) {
        PlayerCallState incoming = packet.state();
        UUID id = packet.requestId();
        Canceled old = id == null ? null : canceled.get(id);
        if (old != null) {
            if (packet.code() == Code.OK && incoming != null
                    && (incoming.phase() == PlayerCallState.Phase.RINGING || incoming.phase() == PlayerCallState.Phase.CONNECTED)
                    && incoming.caller().uuid().equals(self) && incoming.recipient().uuid().equals(old.target())
                    && incoming.kind() == old.kind()) {
                canceled.remove(id);
                retire(incoming.callId());
                send.accept(new C2SPlayerCallPacket(UUID.randomUUID(), Operation.CANCEL, incoming.callId(), incoming.kind()));
            } else if (packet.code() != Code.OK && incoming == null) canceled.remove(id);
            return;
        }
        Pending request = id != null && pending != null && id.equals(pending.requestId()) ? pending : null;
        if (packet.code() != Code.OK) {
            if (request != null && incoming == null) {
                pending = null; lastCode = packet.code(); timedOut = false;
                if (audio && request.kind() == PlayerCallState.Kind.VIDEO) PhoneOverlay.requestRedraw();
            }
            return;
        }
        if (incoming == null || !incoming.contains(new PlayerIdentity(self)) || retired.contains(incoming.callId())) return;
        if (request != null) {
            if (request.operation() == Operation.DIAL) {
                if (incoming.phase() != PlayerCallState.Phase.RINGING || !incoming.caller().uuid().equals(self)
                        || !incoming.recipient().uuid().equals(request.subject()) || incoming.kind() != request.kind()) return;
            } else if (!incoming.callId().equals(request.subject()) || !validResponse(request.operation(), incoming)) return;
        }
        if (state != null && state.callId().equals(incoming.callId())) {
            if (request != null && state.equals(incoming)) {
                pending = null; lastCode = Code.OK; timedOut = false; return;
            }
            if (!state.caller().equals(incoming.caller()) || !state.recipient().equals(incoming.recipient())
                    || state.kind() != incoming.kind() || incoming.version() <= state.version()
                    || state.phase() == PlayerCallState.Phase.ENDED
                    || !validTransition(state, incoming)) return;
        } else {
            if (active() || incoming.phase() != PlayerCallState.Phase.RINGING) return;
            if (request == null && incoming.caller().uuid().equals(self)) return;
            if (state != null) retire(state.callId());
        }
        connectedAt = incoming.phase() == PlayerCallState.Phase.CONNECTED ? System.nanoTime() : 0L;
        state = incoming;
        lastEnd = incoming.phase() == PlayerCallState.Phase.ENDED
                ? new CallEndSnapshot(CallEndSnapshot.Session.player(incoming.callId()),
                        incoming.callId().toString(), System.nanoTime(),
                        "gui.huhutalk.player_call." + incoming.endReason().name().toLowerCase(java.util.Locale.ROOT))
                : null;
        if (audio) PlayerIncomingCallUi.onPlayerSnapshot();
        if (incoming.phase() == PlayerCallState.Phase.CONNECTED && audio) {
            UUID peer = incoming.caller().uuid().equals(self) ? incoming.recipient().uuid() : incoming.caller().uuid();
            var info = Minecraft.getInstance().getConnection().getPlayerInfo(peer);
            PlayerConversationClient.recordInteraction(peer, info == null ? null : info.getProfile().getName());
            VoiceAudioFocus.acquirePlayer();
            PhoneVoicePlayer.resetAll();
        } else if (incoming.phase() == PlayerCallState.Phase.ENDED) {
            retire(incoming.callId());
            if (audio) VoiceAudioFocus.releasePlayer();
        }
        if (audio) PlayerCallMediaClient.reconcile();
        timedOut = false; lastCode = null;
        if (request != null) { pending = null; lastCode = packet.code(); }
    }
    private static boolean validTransition(PlayerCallState before, PlayerCallState after) {
        if (before.phase() == PlayerCallState.Phase.RINGING) {
            return after.phase() == PlayerCallState.Phase.CONNECTED
                    || after.phase() == PlayerCallState.Phase.ENDED && after.endReason() != PlayerCallState.EndReason.HUNG_UP;
        }
        return before.phase() == PlayerCallState.Phase.CONNECTED && after.phase() == PlayerCallState.Phase.ENDED
                && after.endReason() != PlayerCallState.EndReason.REJECTED && after.endReason() != PlayerCallState.EndReason.TIMEOUT;
    }
    private static boolean validResponse(Operation op, PlayerCallState s) {
        return switch (op) {
            case ACCEPT -> s.phase() == PlayerCallState.Phase.CONNECTED;
            case REJECT -> s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == PlayerCallState.EndReason.REJECTED;
            case CANCEL -> s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == PlayerCallState.EndReason.CANCELED;
            case HANGUP -> s.phase() == PlayerCallState.Phase.ENDED && s.endReason() == PlayerCallState.EndReason.HUNG_UP;
            case DIAL -> false;
        };
    }
    static void setPendingForTest(Pending value) { pending = value; }
    static void resetForTest() { lastEnd = null; canceled.clear(); retired.clear(); state = null; pending = null; lastCode = null; timedOut = false; connectedAt = 0L; }
}
