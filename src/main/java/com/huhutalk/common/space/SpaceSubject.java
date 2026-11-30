package com.huhutalk.common.space;

import java.util.Objects;
import java.util.UUID;

/** Stable identity in a world. The two kinds have separate identity namespaces. */
public record SpaceSubject(Kind kind, String id) {
    public enum Kind { PLAYER, MAID }

    public SpaceSubject {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
        if (kind == Kind.PLAYER && !UUID.fromString(id).toString().equals(id)) {
            throw new IllegalArgumentException("Player identity must be a canonical UUID");
        }
        if (kind == Kind.MAID && (id.isBlank() || id.length() > 128)) {
            throw new IllegalArgumentException("Invalid maid stable ID");
        }
    }

    public static SpaceSubject player(UUID uuid) {
        return new SpaceSubject(Kind.PLAYER, uuid.toString());
    }

    public static SpaceSubject maid(String stableId) {
        return new SpaceSubject(Kind.MAID, stableId);
    }
}
