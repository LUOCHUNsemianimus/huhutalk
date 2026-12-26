package com.huhutalk.client.theme;
import org.junit.Test;
import static org.junit.Assert.*;
public class ModernPaletteTest {
    @Test public void contrastForExtremes() {
        for (int rgb : new int[]{0, 0xFFFFFF, 0x808080, 0xFF0000, 0x00FF00, 0x0000FF, 0xD48A3C}) {
            ModernPalette p = new ModernPalette(rgb);
            assertTrue(ModernPalette.contrast(p.accent(), 0xFFFFFFFF) >= 4.5);
            assertTrue(ModernPalette.contrast(p.scheme("custom").textPrimary(), p.scheme("custom").pageBg()) >= 4.5);
        }
    }
    @Test public void mappingKeepsAlphaAndUnrelatedColors() {
        ModernPalette p = new ModernPalette(0x4D8EBA);
        assertEquals  (0x55000000, p.map(0x55000000));
        assertEquals(0xFF00FF00, p.map(0xFF00FF00));
        assertEquals(0x77, p.map(0x77DE7E7E) >>> 24);
        assertNotEquals(0x77DE7E7E, p.map(0x77DE7E7E));
    }
    @Test public void mapsAccentAndLightBackground() {
        ModernPalette p = new ModernPalette(0x4D8EBA);
        assertEquals(p.accent(), p.map(0xFFA63058));
        assertEquals(p.accent(), p.map(0xFFAE395F));
        assertTrue(ModernPalette.contrast(p.map(0xFFAE395F), 0xFFFFFFFF) >= 4.5);
        assertNotEquals(0xFFF7F2F5, p.map(0xFFF7F2F5));
        assertNotEquals(0xFFFFFCFD, p.map(0xFFFFFCFD));
    }
    @Test public void defaultAndInvalidIdsAreSafe() {
        assertSame(ColorScheme.PEARL_PINK, new ModernPalette(0).scheme("pearl_pink"));
        assertFalse(ModernPalette.validId(null));
        assertEquals(0xDE7E7E, ModernPalette.color("invalid", 0));
    }
    @Test public void surfacesFollowPresetsAndCustomWithReadableLayers() {
        for (String id : ModernPalette.IDS) {
            if (id.equals("pearl_pink")) continue;
            ModernPalette p = new ModernPalette(ModernPalette.color(id, 0x35A4C0));
            ColorScheme scheme = p.scheme(id);
            assertEquals(p.map(0xFFF2E8EF), scheme.pageBg());
            assertEquals(p.map(0xFFEDE1E7), scheme.pageBgList());
            assertEquals(p.map(0xFFFCF2F5), scheme.cardBg());
            assertEquals(p.map(0xFFF7F2F5), p.map(0xFFF7F3F6));
            assertNotEquals(scheme.pageBg(), scheme.cardBg());
            assertTrue(ModernPalette.contrast(scheme.textPrimary(), scheme.pageBg()) >= 4.5);
            assertEquals(0x42, p.map(0x42F7F2F5) >>> 24);
        }
    }
    @Test public void grayAndBrightExtremesStayNeutralAndLayered() {
        for (int rgb : new int[]{0, 0x808080, 0xFFFFFF, 0xFFFF00}) {
            ModernPalette p = new ModernPalette(rgb);
            int page = p.map(0xFFF7F2F5), card = p.map(0xFFFFFCFD);
            assertNotEquals(page, card);
            assertTrue(ModernPalette.contrast(0xFF292929, page) >= 4.5);
            if (rgb != 0xFFFF00) {
                assertEquals(page >> 16 & 255, page >> 8 & 255);
                assertEquals(page >> 8 & 255, page & 255);
            }
        }
    }
}
