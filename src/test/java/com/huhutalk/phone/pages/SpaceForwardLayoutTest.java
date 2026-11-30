package com.huhutalk.phone.pages;

import com.huhutalk.common.space.SpaceModels.Comment;
import com.huhutalk.common.space.SpaceSubject;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class SpaceForwardLayoutTest {
    @Test public void actionsKeepSeparateHitAreasAtNarrowAndScaledWidths() {
        for (int width : new int[]{83, 120, 147, 241}) {
            int padding = 6;
            int previousRight = -1;
            for (var action : SpacePostCards.Action.values()) {
                var bounds = SpacePostCards.actionBounds(action, width, padding);
                if (previousRight < 0) assertTrue(bounds.left() - padding >= width / 3);
                else assertEquals(previousRight, bounds.left());
                assertTrue(bounds.width() > 0);
                assertTrue(bounds.contains(bounds.left()));
                assertFalse(bounds.contains(bounds.left() - 1));
                previousRight = bounds.left() + bounds.width();
                assertTrue(bounds.contains(previousRight - 1));
                assertFalse(bounds.contains(previousRight));
            }
            assertEquals(width - padding, previousRight);
        }
    }

    @Test public void selectsTheMeasuredCommentWithCardAndContentOffsets() {
        var author = SpaceSubject.player(UUID.randomUUID());
        var first = new Comment(UUID.randomUUID(), 1, author, 42, "First");
        var second = new Comment(UUID.randomUUID(), 2, author, 43, "Second");
        var rows = List.of(new SpacePostCards.CommentRow(first, List.of(), 40, 22),
                new SpacePostCards.CommentRow(second, List.of(), 62, 34));
        assertNull(SpacePostCards.commentAt(rows, 12, 120, 80, 11, 161));
        assertEquals(first, SpacePostCards.commentAt(rows, 12, 120, 80, 12, 181));
        assertEquals(second, SpacePostCards.commentAt(rows, 12, 120, 80, 12, 182));
        assertNull(SpacePostCards.commentAt(rows, 12, 120, 80, 40, 216));
        assertEquals(second, SpacePostCards.commentAt(rows, 12, 0, 80, 40, 62));
    }
}
