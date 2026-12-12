package com.huhutalk.core.social;

import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.voice.GroupVideoLayout;
import com.huhutalk.common.voice.PlayerCallMediaFrame.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.*;

public class GroupVideoLayoutTest {
    @Test public void fillsFourLayoutsWithEqualRectanglesAndNoOverlap() {
        for (int count = 1; count <= 9; count++) {
            int columns = count <= 2 ? 1 : count <= 4 ? 2 : 3;
            int rows = count <= 2 ? count : columns;
            assertEquals(columns, GroupVideoLayout.columns(count));
            assertEquals(rows, GroupVideoLayout.rows(count));
            var first = GroupVideoLayout.tile(0, count, 240, 360, 4);
            for (int i = 0; i < count; i++) {
                var tile = GroupVideoLayout.tile(i, count, 240, 360, 4);
                assertEquals(first.width(), tile.width());
                assertEquals(first.height(), tile.height());
                assertTrue(tile.x() >= 0 && tile.y() >= 0);
                assertTrue(tile.x() + tile.width() <= 240 && tile.y() + tile.height() <= 360);
                if (i > 0) {
                    var previous = GroupVideoLayout.tile(i - 1, count, 240, 360, 4);
                    assertTrue(tile.x() >= previous.x() + previous.width() + 4
                            || tile.y() >= previous.y() + previous.height() + 4);
                }
            }
        }
    }

    @Test public void keepsRosterOrderAndClampsLastPageAfterLeave() {
        var roster = new ArrayList<>(IntStream.range(0, 10).boxed().toList());
        assertEquals(List.of(9), GroupVideoLayout.page(roster, 1));
        roster.remove(0);
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9), GroupVideoLayout.page(roster, 1));
        roster.add(10);
        assertEquals(List.of(10), GroupVideoLayout.page(roster, 1));
    }

    @Test public void isolatesMaidAndPlayerIdentitiesAndLimitsOnlyVideoToVisiblePage() {
        List<Member> roster = new ArrayList<>(IntStream.range(0, 9)
                .mapToObj(i -> new Member(Actor.player(new UUID(0, i)), "Player " + i, null)).toList());
        var owner = roster.get(0).actor();
        var reader = roster.get(1).actor();
        var maid = Actor.maid(owner.id());
        roster.add(new Member(maid, "Maid", owner.id()));
        assertTrue(GroupVideoLayout.permitsMedia(roster, reader, owner, Kind.VIDEO, 0));
        assertFalse(GroupVideoLayout.permitsMedia(roster, reader, maid, Kind.VIDEO, 0));
        assertTrue(GroupVideoLayout.permitsMedia(roster, reader, maid, Kind.VIDEO, 1));
        assertFalse(GroupVideoLayout.permitsMedia(roster, reader, maid, Kind.VIDEO, -1));
        assertTrue(GroupVideoLayout.permitsMedia(roster, reader, maid, Kind.AUDIO, -1));
        assertFalse(GroupVideoLayout.permitsMedia(roster, Actor.player(new UUID(0, 99)), maid, Kind.AUDIO, -1));
        roster.remove(roster.size() - 1);
        assertFalse(GroupVideoLayout.permitsMedia(roster, reader, maid, Kind.AUDIO, -1));
    }
}
