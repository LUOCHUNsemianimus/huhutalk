package com.huhutalk.phone.pages;

import com.huhutalk.client.theme.ColorScheme;
import com.huhutalk.client.theme.ModernPalette;
import org.junit.Test;

import static org.junit.Assert.*;

public class ModernTopActionTest {
    @Test
    public void narrowLabelsStayInsideBarAndOutsideBackHitArea() {
        for (int scale = 1; scale <= 3; scale++) {
            int barWidth = 60 + 44 * scale;
            for (int labelWidth : new int[]{24, 72}) {
                var rect = ModernTopAction.layout(barWidth, 24 * scale, 60, 4 * scale,
                        (labelWidth + 10) * scale, 18 * scale, 16 * scale, 9 * scale);
                assertTrue(rect.visible());
                assertTrue(rect.x() > 60);
                assertEquals(4 * scale, barWidth - rect.x() - rect.width());
                assertEquals(rect.width() + 4 * scale, rect.reservedWidth(barWidth));
                assertTrue(rect.contains(rect.x(), rect.y()));
                assertFalse(rect.contains(rect.x() - .1, rect.y()));
                assertFalse(rect.contains(rect.x() + rect.width(), rect.y()));
                assertFalse(rect.contains(rect.x(), rect.y() - .1));
                assertFalse(rect.contains(rect.x(), rect.y() + rect.height()));
                assertFalse(rect.contains(rect.x(), -1));
            }
        }
    }

    @Test
    public void controlWithInsufficientSpaceHasNoHitAreaOrReservation() {
        for (var rect : new ModernTopAction.Rect[]{
                ModernTopAction.layout(65, 24, 60, 4, 48, 18, 16, 9),
                ModernTopAction.layout(120, 8, 60, 4, 48, 18, 16, 9)}) {
            assertFalse(rect.visible());
            assertFalse(rect.contains(0, 0));
            assertEquals(0, rect.reservedWidth(120));
        }
    }

    @Test
    public void actionInkMeetsContrastAcrossPalettes() {
        assertContrast(ModernTopAction.ACCENT);
        assertContrast(ModernTopAction.DISABLED);
        for (String id : ModernPalette.IDS) {
            for (int custom : new int[]{0, 0xFFFFFF, 0xFFFF00, 0x0000FF, 0x00FF00}) {
                var palette = new ModernPalette(ModernPalette.color(id, custom));
                assertContrast(palette.map(ModernTopAction.ACCENT));
                assertContrast(palette.scheme(id).dangerBg());
            }
        }
        assertContrast(ColorScheme.PEARL_PINK.dangerBg());
    }

    private static void assertContrast(int background) {
        assertTrue(ModernPalette.contrast(background, ModernTopAction.INK) >= 4.5);
    }
}
