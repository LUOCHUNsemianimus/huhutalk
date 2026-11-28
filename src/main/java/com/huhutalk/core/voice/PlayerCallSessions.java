package com.huhutalk.core.voice;

import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallState.*;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** One instance per logical server. All methods must run on its server thread.
 * Actor identities must be derived by the adapter from the current connection; the online
 * predicate must check the same server's current player list, without a dimension restriction.
 * The adapter delivers returned snapshots to both participants and calls tick/logout/stop.
 */
public final class PlayerCallSessions {
    public enum Code { OK, BUSY, OFFLINE, INVALID, NOT_FOUND, FORBIDDEN, WRONG_PHASE, RATE_LIMITED, UNSUPPORTED }
    public record Result(Code code, PlayerCallState state) { }
    private record Entry(PlayerCallState state, long started) { }
    private final Map<UUID, Entry> calls = new HashMap<>();
    private final Map<PlayerIdentity, UUID> players = new HashMap<>();
    private final Predicate<PlayerIdentity> online;
    private final LongSupplier clock;
    private final long timeoutNanos;
    private final Thread owner = Thread.currentThread();
    private boolean stopped;

    public PlayerCallSessions(Predicate<PlayerIdentity> online, LongSupplier clock, long timeoutNanos) {
        this.online = Objects.requireNonNull(online);
        this.clock = Objects.requireNonNull(clock);
        if (timeoutNanos <= 0) throw new IllegalArgumentException("timeout must be positive");
        this.timeoutNanos = timeoutNanos;
    }
    private void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("server thread required");
    }
    /** Repeating the same active outgoing invite returns its existing call; crossing invites are busy. */
    public Result invite(PlayerIdentity actor, PlayerIdentity target, Kind kind) {
        checkThread(); Objects.requireNonNull(actor); Objects.requireNonNull(target); Objects.requireNonNull(kind);
        if (stopped || actor.equals(target)) return new Result(Code.INVALID, null);
        if (!online.test(actor) || !online.test(target)) return new Result(Code.OFFLINE, null);
        UUID existing = players.get(actor);
        if (existing != null) {
            PlayerCallState s = calls.get(existing).state();
            if (s.caller().equals(actor) && s.recipient().equals(target) && s.kind() == kind && s.phase() == Phase.RINGING)
                return new Result(Code.OK, s);
            return new Result(Code.BUSY, null);
        }
        if (players.containsKey(target)) return new Result(Code.BUSY, null);
        UUID id;
        do { id = UUID.randomUUID(); } while (calls.containsKey(id));
        PlayerCallState s = new PlayerCallState(id, 1, actor, target, kind, Phase.RINGING, null);
        calls.put(id, new Entry(s, clock.getAsLong()));
        players.put(actor, id); players.put(target, id);
        return new Result(Code.OK, s);
    }
    public Result accept(PlayerIdentity actor, UUID id) { return change(actor, id, true, null); }
    public Result reject(PlayerIdentity actor, UUID id) { return change(actor, id, false, EndReason.REJECTED); }
    public Result cancel(PlayerIdentity actor, UUID id) { return change(actor, id, false, EndReason.CANCELED); }
    public Result hangup(PlayerIdentity actor, UUID id) { return change(actor, id, false, EndReason.HUNG_UP); }
    private Result change(PlayerIdentity actor, UUID id, boolean accept, EndReason reason) {
        checkThread(); Objects.requireNonNull(actor); Objects.requireNonNull(id);
        Entry entry = calls.get(id);
        if (entry == null) return new Result(Code.NOT_FOUND, null);
        PlayerCallState s = entry.state();
        if (!s.contains(actor)) return new Result(Code.FORBIDDEN, null);
        if (accept && s.phase() == Phase.CONNECTED && s.recipient().equals(actor)) return new Result(Code.OK, s);
        if ((accept || reason == EndReason.REJECTED) && !s.recipient().equals(actor)) return new Result(Code.FORBIDDEN, null);
        if (reason == EndReason.CANCELED && s.phase() == Phase.CONNECTED && !s.caller().equals(actor)) return new Result(Code.FORBIDDEN, null);
        if ((accept || reason == EndReason.REJECTED) && s.phase() != Phase.RINGING
                || reason == EndReason.HUNG_UP && s.phase() != Phase.CONNECTED) return new Result(Code.WRONG_PHASE, null);
        if (accept) {
            PlayerCallState next = snapshot(s, Phase.CONNECTED, null);
            calls.put(id, new Entry(next, entry.started()));
            return new Result(Code.OK, next);
        }
        return new Result(Code.OK, end(s, reason));
    }
    private PlayerCallState snapshot(PlayerCallState s, Phase phase, EndReason reason) {
        return new PlayerCallState(s.callId(), Math.incrementExact(s.version()), s.caller(), s.recipient(), s.kind(), phase, reason);
    }
    private PlayerCallState end(PlayerCallState s, EndReason reason) {
        PlayerCallState ended = snapshot(s, Phase.ENDED, reason);
        calls.remove(s.callId()); players.remove(s.caller()); players.remove(s.recipient());
        return ended;
    }
    public boolean hasCall(PlayerIdentity player) {
        checkThread();
        return players.containsKey(Objects.requireNonNull(player));
    }
    /** Only an active connected pair and its actual kind authorizes later media. */
    public boolean permitsMedia(UUID id, PlayerIdentity sender, PlayerIdentity receiver, Kind media) {
        checkThread(); Objects.requireNonNull(id); Objects.requireNonNull(sender); Objects.requireNonNull(receiver); Objects.requireNonNull(media);
        Entry e = calls.get(id);
        if (e == null) return false;
        PlayerCallState s = e.state();
        return s.phase() == Phase.CONNECTED && s.contains(sender) && s.contains(receiver) && !sender.equals(receiver)
                && (media == Kind.VOICE || s.kind() == Kind.VIDEO);
    }
    public List<PlayerCallState> tick() {
        checkThread(); long now = clock.getAsLong(); List<PlayerCallState> ended = new ArrayList<>();
        for (Entry e : new ArrayList<>(calls.values())) {
            PlayerCallState s = e.state();
            if (!online.test(s.caller()) || !online.test(s.recipient())) ended.add(end(s, EndReason.DISCONNECTED));
            else if (s.phase() == Phase.RINGING && now - e.started() >= timeoutNanos) ended.add(end(s, EndReason.TIMEOUT));
        }
        return List.copyOf(ended);
    }
    public Optional<PlayerCallState> logout(PlayerIdentity player) {
        checkThread(); Objects.requireNonNull(player); UUID id = players.get(player);
        return id == null ? Optional.empty() : Optional.of(end(calls.get(id).state(), EndReason.DISCONNECTED));
    }
    public List<PlayerCallState> stop() {
        checkThread(); stopped = true; List<PlayerCallState> ended = new ArrayList<>();
        for (Entry e : new ArrayList<>(calls.values())) ended.add(end(e.state(), EndReason.SERVER_STOPPED));
        return List.copyOf(ended);
    }
}
