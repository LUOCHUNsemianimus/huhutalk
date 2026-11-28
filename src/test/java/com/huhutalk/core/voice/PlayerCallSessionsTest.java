package com.huhutalk.core.voice;

import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallState.*;
import org.junit.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;
import static com.huhutalk.core.voice.PlayerCallSessions.Code.*;

public class PlayerCallSessionsTest {
    private final PlayerIdentity a = new PlayerIdentity(UUID.randomUUID());
    private final PlayerIdentity b = new PlayerIdentity(UUID.randomUUID());
    private final PlayerIdentity c = new PlayerIdentity(UUID.randomUUID());
    private final Set<PlayerIdentity> online = new HashSet<>(List.of(a, b, c));
    private final AtomicLong now = new AtomicLong();
    private final PlayerCallSessions sessions = new PlayerCallSessions(online::contains, now::get, 10);

    @Test public void permissionsCrossDialAndMedia() {
        PlayerCallState s = sessions.invite(a, b, Kind.VIDEO).state();
        assertEquals(View.DIALING, s.viewFor(a)); assertEquals(View.RINGING, s.viewFor(b));
        assertEquals(s, sessions.invite(a, b, Kind.VIDEO).state());
        assertEquals(BUSY, sessions.invite(b, a, Kind.VIDEO).code());
        assertEquals(BUSY, sessions.invite(c, b, Kind.VOICE).code());
        assertEquals(FORBIDDEN, sessions.accept(a, s.callId()).code());
        assertEquals(FORBIDDEN, sessions.reject(c, s.callId()).code());
        assertEquals(FORBIDDEN, sessions.cancel(c, s.callId()).code());
        assertEquals(FORBIDDEN, sessions.hangup(c, s.callId()).code());
        assertFalse(sessions.permitsMedia(s.callId(), a, b, Kind.VOICE));
        PlayerCallState connected = sessions.accept(b, s.callId()).state();
        assertTrue(connected.newerThan(s));
        assertEquals(connected, sessions.accept(b, s.callId()).state());
        assertTrue(sessions.permitsMedia(s.callId(), a, b, Kind.VOICE));
        assertTrue(sessions.permitsMedia(s.callId(), b, a, Kind.VIDEO));
        assertFalse(sessions.permitsMedia(s.callId(), a, c, Kind.VIDEO));
        assertEquals(FORBIDDEN, sessions.cancel(b, s.callId()).code());
        PlayerCallState ended = sessions.hangup(a, s.callId()).state();
        assertEquals(EndReason.HUNG_UP, ended.endReason()); assertTrue(ended.newerThan(connected));
        assertFalse(sessions.permitsMedia(s.callId(), a, b, Kind.VOICE));
        assertEquals(NOT_FOUND, sessions.accept(b, s.callId()).code());
    }
    @Test public void rejectionCancellationAndVoice() {
        PlayerCallState s = sessions.invite(a, b, Kind.VOICE).state();
        assertEquals(FORBIDDEN, sessions.reject(a, s.callId()).code());
        assertEquals(EndReason.REJECTED, sessions.reject(b, s.callId()).state().endReason());
        s = sessions.invite(a, b, Kind.VOICE).state();
        assertEquals(EndReason.CANCELED, sessions.cancel(b, s.callId()).state().endReason());
        s = sessions.invite(a, b, Kind.VOICE).state(); sessions.accept(b, s.callId());
        assertTrue(sessions.permitsMedia(s.callId(), a, b, Kind.VOICE));
        assertFalse(sessions.permitsMedia(s.callId(), a, b, Kind.VIDEO));
    }
    @Test public void timeoutDisconnectAndStopReleaseBoth() {
        PlayerCallState s = sessions.invite(a, b, Kind.VOICE).state();
        now.set(9); assertTrue(sessions.tick().isEmpty());
        now.set(10); PlayerCallState ended = sessions.tick().get(0);
        assertEquals(EndReason.TIMEOUT, ended.endReason()); assertTrue(ended.newerThan(s));
        s = sessions.invite(a, b, Kind.VOICE).state(); sessions.accept(b, s.callId());
        assertEquals(EndReason.DISCONNECTED, sessions.logout(a).orElseThrow().endReason());
        assertTrue(sessions.logout(b).isEmpty());
        s = sessions.invite(a, b, Kind.VOICE).state(); online.remove(b);
        assertEquals(EndReason.DISCONNECTED, sessions.tick().get(0).endReason());
        assertEquals(OFFLINE, sessions.invite(a, b, Kind.VOICE).code());
        online.add(b); sessions.invite(a, b, Kind.VIDEO);
        assertEquals(EndReason.SERVER_STOPPED, sessions.stop().get(0).endReason());
        assertEquals(INVALID, sessions.invite(a, b, Kind.VOICE).code());
    }
    @Test public void callerCancelAfterAcceptEndsRace() {
        PlayerCallState ringing = sessions.invite(a, b, Kind.VOICE).state();
        PlayerCallState connected = sessions.accept(b, ringing.callId()).state();
        PlayerCallState ended = sessions.cancel(a, ringing.callId()).state();
        assertEquals(EndReason.CANCELED, ended.endReason());
        assertTrue(ended.newerThan(connected));
        assertFalse(sessions.hasCall(a));
        assertFalse(sessions.hasCall(b));
    }
    @Test public void independentServersAndStaleSnapshots() {
        PlayerCallSessions other = new PlayerCallSessions(online::contains, now::get, 10);
        PlayerCallState first = sessions.invite(a, b, Kind.VOICE).state();
        PlayerCallState second = other.invite(a, b, Kind.VOICE).state();
        assertFalse(second.newerThan(first));
        assertFalse(first.newerThan(first));
        assertFalse(other.permitsMedia(first.callId(), a, b, Kind.VOICE));
    }
}
