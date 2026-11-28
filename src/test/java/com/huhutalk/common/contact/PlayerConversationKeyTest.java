package com.huhutalk.common.contact;

import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;

public class PlayerConversationKeyTest {
    @Test public void canonicalAndMembership() {
        PlayerIdentity a = new PlayerIdentity(UUID.randomUUID());
        PlayerIdentity b = new PlayerIdentity(UUID.randomUUID());
        PlayerConversationKey key = new PlayerConversationKey(a, b);
        assertEquals(key, new PlayerConversationKey(b, a));
        assertEquals(b, key.other(a));
        assertEquals(a, key.other(b));
        assertThrows(IllegalArgumentException.class, () -> key.other(new PlayerIdentity(UUID.randomUUID())));
        assertThrows(IllegalArgumentException.class, () -> new PlayerConversationKey(a, a));
        assertThrows(NullPointerException.class, () -> new PlayerConversationKey(a, null));
        assertThrows(NullPointerException.class, () -> new PlayerIdentity(null));
    }
}
