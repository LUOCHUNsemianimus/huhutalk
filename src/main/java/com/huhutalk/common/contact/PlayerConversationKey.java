package com.huhutalk.common.contact;

import java.util.Objects;

/** Canonical, unordered pair of distinct players. */
public record PlayerConversationKey(PlayerIdentity first, PlayerIdentity second) {
    public PlayerConversationKey {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        int order = first.uuid().compareTo(second.uuid());
        if (order == 0) throw new IllegalArgumentException("A conversation requires two distinct players");
        if (order > 0) {
            PlayerIdentity swap = first;
            first = second;
            second = swap;
        }
    }

    public PlayerIdentity other(PlayerIdentity participant) {
        Objects.requireNonNull(participant, "participant");
        if (first.equals(participant)) return second;
        if (second.equals(participant)) return first;
        throw new IllegalArgumentException("Not a conversation participant");
    }
}
