package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.*;

public class ProfileLayoutTest {
    @Test
    public void settingsButtonGrowsForItsLabelAndUsesItsPaintedBoundsForClicks() {
        var button = ProfileLayout.settingsButton(120, 180, 5, 20, 70);
        assertEquals(80, button.width());
        assertTrue(button.contains(5, 155));
        assertTrue(button.contains(84, 174));
        assertFalse(button.contains(85, 174));
        assertFalse(button.contains(5, 175));
        assertFalse(button.contains(5, 154));
    }

    @Test
    public void settingsButtonStaysInsideThePageWhenTheLabelIsTooWide() {
        var button = ProfileLayout.settingsButton(60, 180, 5, 20, 70);
        assertEquals(50, button.width());
        assertTrue(button.contains(54, 164));
        assertFalse(button.contains(55, 164));
    }
}
