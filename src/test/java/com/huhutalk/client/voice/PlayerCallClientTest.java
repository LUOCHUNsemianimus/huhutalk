package com.huhutalk.client.voice;

import com.huhutalk.common.contact.PlayerIdentity;
import com.huhutalk.common.voice.PlayerCallState;
import com.huhutalk.common.voice.PlayerCallState.*;
import com.huhutalk.core.voice.PlayerCallSessions.Code;
import com.huhutalk.network.C2SPlayerCallPacket;
import com.huhutalk.network.C2SPlayerCallPacket.Operation;
import com.huhutalk.network.S2CPlayerCallPacket;
import org.junit.Before;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class PlayerCallClientTest {
    private final UUID self = UUID.randomUUID(), peer = UUID.randomUUID(), call = UUID.randomUUID();
    private final List<C2SPlayerCallPacket> sent = new ArrayList<>();
    @Before public void reset() { PlayerCallClient.resetForTest(); }
    private PlayerCallState state(UUID id, long version, Phase phase, EndReason reason) {
        return new PlayerCallState(id, version, new PlayerIdentity(peer), new PlayerIdentity(self), Kind.VOICE, phase, reason);
    }
    private void receive(UUID request, Code code, PlayerCallState state) {
        PlayerCallClient.apply(new S2CPlayerCallPacket(request, code, state), self, sent::add, false);
    }
    @Test public void lateAcceptAndHangupApplyOnlyNewCurrentState() {
        PlayerCallState ringing = state(call, 1, Phase.RINGING, null);
        receive(null, Code.OK, ringing);
        UUID accept = UUID.randomUUID();
        PlayerCallClient.setPendingForTest(new PlayerCallClient.Pending(accept, Operation.ACCEPT, call, Kind.VOICE, 1));
        PlayerCallClient.tick(2);
        assertTrue(PlayerCallClient.timedOut());
        receive(accept, Code.OK, state(UUID.randomUUID(), 2, Phase.CONNECTED, null));
        receive(accept, Code.OK, state(call, 1, Phase.CONNECTED, null));
        assertEquals(ringing, PlayerCallClient.snapshot());
        PlayerCallState connected = state(call, 2, Phase.CONNECTED, null);
        receive(accept, Code.OK, connected);
        assertEquals(connected, PlayerCallClient.snapshot());
        assertFalse(PlayerCallClient.timedOut());
        UUID hangup = UUID.randomUUID();
        PlayerCallClient.setPendingForTest(new PlayerCallClient.Pending(hangup, Operation.HANGUP, call, Kind.VOICE, 1));
        PlayerCallClient.tick(2);
        receive(hangup, Code.OK, ringing);
        receive(hangup, Code.BUSY, state(call, 3, Phase.ENDED, EndReason.HUNG_UP));
        assertEquals(connected, PlayerCallClient.snapshot());
        PlayerCallState ended = state(call, 3, Phase.ENDED, EndReason.HUNG_UP);
        receive(hangup, Code.OK, ended);
        assertEquals(ended, PlayerCallClient.snapshot());
        assertFalse(PlayerCallClient.timedOut());
        receive(null, Code.OK, connected);
        assertEquals(ended, PlayerCallClient.snapshot());
    }
    @Test public void lateCanceledDialSendsOneCancelEvenIfConnected() {
        UUID request = UUID.randomUUID();
        PlayerCallClient.setPendingForTest(new PlayerCallClient.Pending(request, Operation.DIAL, peer, Kind.VOICE, 1));
        PlayerCallClient.tick(2);
        PlayerCallState connected = new PlayerCallState(call, 2, new PlayerIdentity(self), new PlayerIdentity(peer), Kind.VOICE, Phase.CONNECTED, null);
        receive(request, Code.OK, connected);
        receive(request, Code.OK, connected);
        assertEquals(1, sent.size());
        assertEquals(Operation.CANCEL, sent.get(0).operation());
        assertEquals(call, sent.get(0).subject());
        assertNull(PlayerCallClient.snapshot());
    }
}
