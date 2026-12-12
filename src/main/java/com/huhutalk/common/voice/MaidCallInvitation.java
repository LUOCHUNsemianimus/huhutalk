package com.huhutalk.common.voice;

import java.util.Objects;
import java.util.UUID;

/** Server-authored incoming call from a maid identified by her stable ID. */
public record MaidCallInvitation(UUID id, String maidId, String displayName, Mode mode) {
    public static final int MAX_NAME_CHARS = 128;

    public MaidCallInvitation(UUID id, String maidId, String displayName) {
        this(id, maidId, displayName, Mode.VIDEO);
    }

    public MaidCallInvitation {
        Objects.requireNonNull(id);
        Objects.requireNonNull(maidId);
        Objects.requireNonNull(displayName);
        Objects.requireNonNull(mode);
        if (maidId.isBlank() || maidId.length() > VoiceCallProtocol.MAX_MAID_ID_CHARS
                || displayName.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("invalid maid call invitation");
        }
    }

    /** The responding player is always derived from the current connection. */
    public record Answer(UUID invitationId, Decision decision) {
        public Answer {
            Objects.requireNonNull(invitationId);
            Objects.requireNonNull(decision);
        }
    }

    public enum Decision { ACCEPT, REJECT }
    public enum Mode { VOICE, VIDEO }
}

