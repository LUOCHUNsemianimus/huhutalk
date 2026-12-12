package com.huhutalk.common.voice;

import com.huhutalk.common.contact.PlayerConversationKey;
import com.huhutalk.common.contact.PlayerIdentity;
import java.util.Objects;
import java.util.UUID;

/** Immutable server-issued snapshot; versions are monotonic within one callId. */
public record PlayerCallState(UUID callId, long version, PlayerIdentity caller,
                              PlayerIdentity recipient, Kind kind, Phase phase, EndReason endReason) {
    public enum Kind { VOICE, VIDEO }
    public enum Phase { RINGING, CONNECTED, ENDED }
    public enum EndReason { REJECTED, CANCELED, HUNG_UP, TIMEOUT, DISCONNECTED, SERVER_STOPPED }
    public enum View { DIALING, RINGING, CONNECTED, REJECTED, CANCELED, HUNG_UP, TIMEOUT, DISCONNECTED, SERVER_STOPPED }

    public PlayerCallState {
        Objects.requireNonNull(callId); Objects.requireNonNull(caller); Objects.requireNonNull(recipient);
        Objects.requireNonNull(kind); Objects.requireNonNull(phase);
        new PlayerConversationKey(caller, recipient);
        if (version < 1 || (phase == Phase.ENDED) != (endReason != null))
            throw new IllegalArgumentException("invalid call state");
    }

    public boolean contains(PlayerIdentity player) {
        return caller.equals(player) || recipient.equals(player);
    }

    public View viewFor(PlayerIdentity player) {
        if (!contains(player)) throw new IllegalArgumentException("not a participant");
        return switch (phase) {
            case RINGING -> caller.equals(player) ? View.DIALING : View.RINGING;
            case CONNECTED -> View.CONNECTED;
            case ENDED -> View.valueOf(endReason.name());
        };
    }

    public boolean newerThan(PlayerCallState previous) {
        return previous == null || (callId.equals(previous.callId) && version > previous.version);
    }
}
