package com.huhutalk.core.social;

import com.huhutalk.core.social.NearbyGroupRooms.Position;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.*;

public class NearbyGroupRoomsTest {
    private final NearbyGroupRooms rooms = new NearbyGroupRooms();
    private final UUID host = UUID.randomUUID();
    private final UUID guest = UUID.randomUUID();
    private final Position origin = position("overworld", 0);

    @Test public void checksCodeDimensionAndInclusiveFiveBlockBoundary() {
        rooms.open(host, UUID.randomUUID(), "0192", origin, 0);
        var positions = Map.of(host, origin);
        assertThrows(SecurityException.class, () -> rooms.join(guest, "0193", origin, 1, positions::get));
        assertThrows(SecurityException.class,
                () -> rooms.join(guest, "0192", position("overworld", 5.001), 1, positions::get));
        assertThrows(SecurityException.class,
                () -> rooms.join(guest, "0192", position("the_nether", 0), 1, positions::get));
        assertThrows(SecurityException.class, () -> rooms.join(host, "0192", origin, 1, positions::get));
        rooms.join(guest, "0192", position("overworld", 5), 1, positions::get);
        assertEquals(List.of(guest), List.copyOf(rooms.owned(host, 1).guests));
    }

    @Test public void identicalDistantCodesRemainIndependentAndCannotOverlapLocally() {
        UUID distantHost = UUID.randomUUID();
        UUID otherGuest = UUID.randomUUID();
        var distant = position("overworld", 12);
        rooms.open(host, UUID.randomUUID(), "0192", origin, 0);
        rooms.open(distantHost, UUID.randomUUID(), "0192", distant, 0);
        assertThrows(IllegalStateException.class, () -> rooms.open(UUID.randomUUID(), UUID.randomUUID(),
                "0192", position("overworld", 5), 0));
        var positions = Map.of(host, origin, distantHost, distant);
        rooms.join(guest, "0192", position("overworld", 5), 1, positions::get);
        rooms.join(otherGuest, "0192", position("overworld", 7), 1, positions::get);
        assertEquals(List.of(guest), List.copyOf(rooms.owned(host, 1).guests));
        assertEquals(List.of(otherGuest), List.copyOf(rooms.owned(distantHost, 1).guests));
    }

    @Test public void repeatsDoNotAddMembersOrExtendExpiryAndFinishRechecksPositions() {
        UUID request = UUID.randomUUID();
        rooms.open(host, request, "0192", origin, 0);
        rooms.open(host, request, "0192", origin, 20);
        var positions = new HashMap<>(Map.of(host, origin, guest, origin));
        rooms.join(guest, "0192", origin, 30, positions::get);
        rooms.join(guest, "0192", origin, 40, positions::get);
        var room = rooms.owned(host, 40);
        assertEquals(List.of(guest), room.activeGuests(origin, positions::get));
        positions.put(guest, position("overworld", 6));
        assertTrue(room.activeGuests(origin, positions::get).isEmpty());
        positions.put(guest, position("the_nether", 0));
        assertTrue(room.activeGuests(origin, positions::get).isEmpty());
        positions.remove(guest);
        assertTrue(room.activeGuests(origin, positions::get).isEmpty());
        assertSame(room, rooms.owned(host, NearbyGroupRooms.LIFETIME - 1));
        assertNull(rooms.owned(host, NearbyGroupRooms.LIFETIME));
        assertThrows(SecurityException.class,
                () -> rooms.join(guest, "0192", origin, NearbyGroupRooms.LIFETIME, positions::get));
    }

    private static Position position(String dimension, double x) {
        return new Position(dimension, new Vec3(x, 0, 0));
    }
}
