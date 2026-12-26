package com.huhutalk.phone.pages;

import org.junit.Test;

import java.util.AbstractList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SettingsGuideLayoutTest {
    @Test
    public void clippedClicksDoNotInspectRows() {
        List<SpaceSettingsLayout.Row> rows = new AbstractList<>() {
            @Override public int size() { return 1; }
            @Override public SpaceSettingsLayout.Row get(int index) {
                throw new AssertionError("A clipped click must not reach the rows");
            }
        };
        assertFalse(SettingsGuidePage.activate(rows, 10, -0.5, 40));
        assertFalse(SettingsGuidePage.activate(rows, 10, 40, 40));
    }

    @Test
    public void disabledRowsCannotBeHit() {
        var row = SpaceSettingsLayout.nav("Unavailable", () -> {
            throw new AssertionError("A disabled row must not run");
        }).enabled(false);
        assertFalse(row.enabled());
        assertFalse(row.hit(row.x(), row.y()));
    }

    @Test
    public void sosShortLabelFitsAtDoubleScale() {
        int available = 81 - 8 - 8;
        int labelWidth = 42;
        float scale = SettingsLabelLayout.fitScale(labelWidth, available - 1, 2f);
        assertTrue(scale > 0);
        assertTrue(labelWidth * scale < available);
    }
}
