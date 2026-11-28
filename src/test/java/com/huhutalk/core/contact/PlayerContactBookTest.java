package com.huhutalk.core.contact;

import com.huhutalk.common.contact.PlayerIdentity;
import com.mojang.authlib.GameProfile;
import net.minecraft.nbt.CompoundTag;
import org.junit.Test;
import java.util.UUID;
import static org.junit.Assert.*;

public class PlayerContactBookTest {
    @Test public void persistenceChangesAndOwnerIsolation() {
        PlayerIdentity owner = new PlayerIdentity(UUID.randomUUID());
        PlayerIdentity otherOwner = new PlayerIdentity(UUID.randomUUID());
        UUID target = UUID.randomUUID();
        PlayerIdentity contact = new PlayerIdentity(target);
        PlayerContactBook book = new PlayerContactBook();
        assertTrue(book.putKnownProfile(owner, new GameProfile(target, "OldName")));
        assertTrue(book.isDirty());
        book.setDirty(false);
        assertFalse(book.putKnownProfile(owner, new GameProfile(target, "OldName")));
        assertFalse(book.isDirty());
        assertTrue(book.putKnownProfile(owner, new GameProfile(target, "NewName")));
        assertTrue(book.isDirty());
        assertTrue(book.putKnownProfile(otherOwner, new GameProfile(target, "OtherName")));
        PlayerContactBook loaded = PlayerContactBook.load(book.save(new CompoundTag(), null), null);
        assertFalse(loaded.isDirty());
        assertEquals("NewName", loaded.list(owner).get(contact));
        assertEquals("OtherName", loaded.list(otherOwner).get(contact));
        assertEquals(1, loaded.list(owner).size());
        assertTrue(loaded.remove(owner, contact));
        assertEquals("OtherName", loaded.list(otherOwner).get(contact));
        loaded.setDirty(false);
        assertFalse(loaded.remove(owner, contact));
        assertFalse(loaded.isDirty());
        assertThrows(IllegalArgumentException.class, () -> loaded.putKnownProfile(owner, new GameProfile(owner.uuid(), "Self")));
    }
}
