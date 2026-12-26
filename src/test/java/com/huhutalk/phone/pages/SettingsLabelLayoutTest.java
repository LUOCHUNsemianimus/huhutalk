package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SettingsLabelLayoutTest {
    @Test
    public void preservesRequestedScaleWhenTitleFits() {
        assertEquals(1.0f, SettingsLabelLayout.fitScale(42, 81, 1.0f), 0f);
    }

    @Test
    public void fitsFullTitleBesideBackButtonAtDoubleScale() {
        int availableWidth = new ChatNavLayout(101, 54, 0, false, false, 0).titleWidth() - 2;
        float scale = SettingsLabelLayout.fitScale(42, availableWidth, 2.24f);
        assertTrue(scale > 0);
        assertTrue(42 * scale <= availableWidth + 0.001f);
    }

    @Test
    public void fitsFullCapsuleLabelInNarrowControl() {
        assertEquals(0.875f, SettingsLabelLayout.fitScale(32, 28, 1.4f), 0f);
    }
}
