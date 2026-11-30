package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class NearbyGroupRooms {
    static final long LIFETIME = TimeUnit.SECONDS.toNanos(60);
    private final Map<UUID, Room> rooms = new HashMap<>();

    record Position(String dimension, Vec3 point) {
        boolean near(Position other, double radius) {
            return dimension.equals(other.dimension) && point.distanceToSqr(other.point) <= radius * radius;
        }
    }

    static final class Room {
        final UUID host;
        final UUID request;
        final String code;
        final Position anchor;
        final long expires;
        final LinkedHashSet<UUID> guests = new LinkedHashSet<>();
        GroupChat.Group created;

        Room(UUID host, UUID request, String code, Position anchor, long now) {
            this.host = host;
            this.request = request;
            this.code = code;
            this.anchor = anchor;
            this.expires = now + LIFETIME;
        }

        boolean includes(Position hostPosition, Position guestPosition) {
            return hostPosition != null && guestPosition != null && anchor.near(hostPosition, 5)
                    && anchor.near(guestPosition, 5) && hostPosition.near(guestPosition, 5);
        }

        List<UUID> activeGuests(Position hostPosition, Function<UUID, Position> positions) {
            return guests.stream().filter(id -> includes(hostPosition, positions.apply(id))).toList();
        }
    }

    private void expire(long now) {
        rooms.values().removeIf(room -> now - room.expires >= 0);
    }

    Room owned(UUID host, long now) {
        expire(now);
        return rooms.get(host);
    }

    void open(UUID host, UUID request, String code, Position position, long now) {
        validateCode(code);
        Room previous = owned(host, now);
        if (previous != null) {
            if (previous.request.equals(request) && previous.code.equals(code) && previous.created == null) return;
            throw new IllegalStateException("A room is already open");
        }
        if (rooms.values().stream().anyMatch(room -> room.created == null && room.code.equals(code)
                && room.anchor.near(position, 10))) {
            throw new IllegalStateException("Nearby code already in use");
        }
        rooms.put(host, new Room(host, request, code, position, now));
    }

    void join(UUID guest, String code, Position position, long now,
              Function<UUID, Position> positions) {
        validateCode(code);
        expire(now);
        Room found = null;
        for (Room room : rooms.values()) {
            if (room.created != null || !room.code.equals(code) || room.host.equals(guest)
                    || !room.includes(positions.apply(room.host), position)) continue;
            if (found != null) throw new IllegalStateException("Ambiguous nearby code");
            found = room;
        }
        if (found == null) throw new SecurityException("No eligible nearby room");
        if (found.guests.contains(guest)) return;
        if (found.guests.size() >= GroupChat.MAX_MEMBERS - 1) {
            Room room = found;
            Position hostPosition = positions.apply(room.host);
            room.guests.removeIf(id -> !room.includes(hostPosition, positions.apply(id)));
            if (room.guests.size() >= GroupChat.MAX_MEMBERS - 1) throw new IllegalStateException("Nearby room is full");
        }
        found.guests.add(guest);
    }

    static void validateCode(String code) {
        if (!code.matches("[0-9]{4}")) throw new IllegalArgumentException("Expected four digits");
    }
}
