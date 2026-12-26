package com.huhutalk.phone.pages;

import org.junit.Test;
import static org.junit.Assert.*;

public class ChatNavLayoutTest {
    @Test public void narrowArchiveKeepsTitleAndDistinctHits() {
        ChatNavLayout nav = new ChatNavLayout(101, 54, 24, true, true, 0);
        assertTrue(nav.titleWidth() >= 40);
        assertTrue(nav.backAt(nav.back - 1));
        assertFalse(nav.backAt(nav.titleLeft));
        assertTrue(nav.archiveAt(nav.titleRight));
        assertTrue(nav.actionAt(100));
        assertFalse(nav.archiveAt(100));
    }
    @Test public void regionsRemainBoundedAcrossWidthsAndPortraits() {
        for (int width = 0; width < 200; width++) {
            for (boolean archive : new boolean[]{false, true}) {
                ChatNavLayout nav = new ChatNavLayout(width, 80, 24, true, archive, 100);
                assertTrue(nav.back <= nav.titleLeft);
                assertTrue(nav.titleLeft <= nav.titleRight);
                assertTrue(nav.titleRight <= width - nav.action);
                assertEquals(width - nav.action - nav.archive, nav.titleRight);
            }
        }
    }
    @Test public void groupTitleDoesNotTriggerNavigationAtRegularScales() {
        for (int preferredBack : new int[]{27, 34, 41}) {
            ChatNavLayout nav = new ChatNavLayout(101, preferredBack, 30, true, false, 30);
            assertEquals(20, nav.back);
            assertEquals(20, nav.action);
            assertEquals(61, nav.titleWidth());
            assertFalse(nav.backAt(nav.titleLeft));
            assertFalse(nav.actionAt(nav.titleRight - 1));
            assertTrue(nav.actionAt(nav.titleRight));
        }
        ChatNavLayout wide = new ChatNavLayout(220, 27, 30, true, false, 30);
        assertEquals(wide.back + 30, wide.titleLeft);
    }

    @Test public void privatePortraitRequiresThresholdAndLayoutBudget() {
        assertEquals(0, ChatNavLayout.portraitSpace(115, 20, 96, 7));
        int portrait = ChatNavLayout.portraitSpace(116, 20, 96, 7);
        assertEquals(27, portrait);
        assertEquals(0, new ChatNavLayout(116, 27, 24, true, true, portrait).portraitWidth());
        ChatNavLayout wide = new ChatNavLayout(180, 27, 24, true, true, portrait);
        assertEquals(27, wide.portraitWidth());
        assertFalse(wide.backAt(wide.back));
        assertFalse(wide.archiveAt(wide.titleRight - 1));
    }

    @Test public void narrowTitleFitsShortNameWhileLongTitleRetainsReadableScale() {
        for (float preferred : new float[]{1.12f, 1.4f, 1.68f}) {
            ChatNavLayout narrow = new ChatNavLayout(101, 41, 24, true, true, 0);
            assertEquals(narrow.textWidth() / 44f, narrow.titleScale(44, preferred), .001f);
            assertEquals(.8f, narrow.titleScale(100, preferred), .001f);
            assertEquals(preferred, narrow.titleScale(16, preferred), .001f);
        }
    }

    @Test public void genericPageWithoutActionsRetainsTitleSpace() {
        ChatNavLayout nav = new ChatNavLayout(101, 27, 0, false, false, 0);
        assertEquals(101, nav.titleRight);
        assertFalse(nav.actionAt(100));
        assertFalse(nav.archiveAt(100));
    }
}
