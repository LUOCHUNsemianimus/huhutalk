package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class SpaceForwardContactsTest {
    @Test
    public void mergesAllSourcesWithOnlineNamesAndExcludesSelf() {
        var self = new SpaceForwardContacts.Row(UUID.randomUUID(), "Self");
        var saved = new SpaceForwardContacts.Row(UUID.randomUUID(), "Old");
        var secondPage = new SpaceForwardContacts.Row(UUID.randomUUID(), "Delta");
        var recent = new SpaceForwardContacts.Row(UUID.randomUUID(), "Bravo");
        var online = new SpaceForwardContacts.Row(saved.id(), "Alpha");
        assertEquals(List.of(online, recent, secondPage), SpaceForwardContacts.merge(self.id(),
                List.of(self, saved, secondPage), List.of(recent, saved), List.of(online, self)));
    }
}
