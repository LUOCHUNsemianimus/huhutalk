package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class GroupChatLayoutTest {
    @Test public void dockReservesHistoryAndSharesHitGeometry() {
        for (int height : new int[]{80, 106, 200}) for (boolean expanded : new boolean[]{false, true}) {
            int row = Math.min(13, height / 5);
            int goal = 2 * Math.max(1, (height / 5 - 4) / 2) + 4;
            var dock = GroupChatLayout.dock(height, row, goal, expanded, row);
            assertTrue(dock.goalY() > row);
            assertEquals(dock.inputY() + row, dock.panelY());
            assertEquals(dock.panelY() + dock.panelHeight(), dock.iconsY());
            assertEquals(height, dock.iconsY() + row);
            for (int i = 0; i < 5; i++) assertEquals(i, dock.iconAt((i * 101 / 5 + (i + 1) * 101 / 5) / 2.0, 101));
            for (int i = 0; i < 3; i++) assertEquals(i, dock.panelAt((i * 101 / 3 + (i + 1) * 101 / 3) / 2.0, 101));
        }
    }

    @Test public void reservesMessageSpaceForEveryOptionalRow() {
        for (int height : new int[]{80, 120, 200, 400}) {
            for (boolean vision : new boolean[]{false, true}) {
                for (boolean goal : new boolean[]{false, true}) {
                    int bar = GroupChatLayout.bar(height, 26, 8, vision, goal);
                    int rows = 3 + (vision ? 1 : 0) + (goal ? 2 : 0);
                    assertTrue(bar > 0 && bar <= 26);
                    assertTrue(height - rows * bar - (goal ? 8 : 0) >= height / 4);
                }
            }
        }
    }

    @Test public void labelsFitTheirOwnCellsAtLargeScale() {
        for (int cell : new int[]{25, 33, 50, 101}) for (int raw : new int[]{20, 65, 150}) {
            float scale = GroupChatLayout.textScale(raw, 9, cell - 4, 22, 1.7f);
            assertTrue(raw * scale <= cell - 4 + 0.001f);
            assertTrue(9 * scale <= 22.001f);
        }
        assertEquals(1f, GroupChatLayout.textScale(20, 9, 50, 20, 1f), 0f);
    }

    @Test public void usesPreferredHeightWhenSpaceAllows() {
        assertEquals(13, GroupChatLayout.bar(200, 13, 4, true, true));
    }
    @Test public void clippedAvatarTracksTheViewportAndStaysInItsRow() {
        assertEquals(46, GroupChatLayout.clampAvatarTop(46, 20, 61));
        assertEquals(20, GroupChatLayout.clampAvatarTop(10, 20, 25));
        assertEquals(17, GroupChatLayout.clampAvatarTop(10, 20, 17));
    }
}
