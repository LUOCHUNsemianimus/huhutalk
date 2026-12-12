package com.huhutalk.client.assist;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Group;
import com.huhutalk.common.chat.GroupChat.Member;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class AskAiGroupDirectoryTest {
    private final Member owner = new Member(Actor.player(UUID.randomUUID()), "Owner", null);

    private Group group(String name) {
        return new Group(UUID.randomUUID(), name, List.of(owner));
    }

    @Test
    public void normalizedNameMatchesOnlyVisibleGroupsAndKeepsDuplicateNames() {
        var first = group("North");
        var second = group("ＮＯＲＴＨ");
        var visible = List.of(first, second, group("South"));
        assertEquals(List.of(first, second), AskAiGroupDirectory.resolve("group “north” settings", visible).groups());
        assertTrue(AskAiGroupDirectory.resolve("group Hidden settings", visible).groups().isEmpty());
        assertTrue(AskAiGroupDirectory.resolve("group Hidden settings", visible).unknownReference());
        assertFalse(AskAiGroupDirectory.resolve("how do group text settings work?", visible).unknownReference());
    }

    @Test
    public void knownAndUnknownNamesDoNotAuthorizeAnAutomaticChoice() {
        var known = group("North");
        var selection = AskAiGroupDirectory.resolve("group \"North\" and group \"Hidden\"", List.of(known));
        assertEquals(List.of(known), selection.groups());
        assertTrue(selection.unknownReference());
    }
}
