package com.huhutalk.client.voice;

import java.util.UUID;

/** Client-accepted terminal state, timestamped on the UI's monotonic clock. */
public record CallEndSnapshot(Session session, String callId, long endedAtNanos, String messageKey) {
    public enum Kind { PLAYER, MAID, GROUP }

    public record Session(Kind kind, UUID group, String maid, String id, long connectionEpoch) {
        public static Session player(UUID call) {
            return new Session(Kind.PLAYER, null, null, call.toString(), 0);
        }

        public static Session group(UUID group, UUID call) {
            return new Session(Kind.GROUP, group, null, call.toString(), 0);
        }

        public static Session maid(String maid, String nonce, long epoch) {
            return new Session(Kind.MAID, null, maid, nonce, epoch);
        }
    }
}
