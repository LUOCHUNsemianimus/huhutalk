package com.huhutalk.common.contact;

import java.util.Objects;
import java.util.UUID;

/** A player identifier, distinct from maid stable IDs. */
public record PlayerIdentity(UUID uuid) {
    public PlayerIdentity { Objects.requireNonNull(uuid, "uuid"); }
}
