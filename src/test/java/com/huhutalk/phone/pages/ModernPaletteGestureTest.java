package com.huhutalk.phone.pages;

import com.huhutalk.api.phone.ui.PhoneSlider;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ModernPaletteGestureTest {
    private final List<Double> changes = new ArrayList<>();
    private final PhoneSlider red = new PhoneSlider().onChange(changes::add);
    private final PhoneSlider green = new PhoneSlider().onChange(changes::add);
    private final ModernPalettePage.SliderGesture gesture =
            new ModernPalettePage.SliderGesture(new PhoneSlider[]{red, green});

    private boolean start(double x, double y, boolean custom) {
        return gesture.start(x, y, 140, 40, custom, () -> layout(60));
    }

    private void layout(int scroll) {
        red.bounds(20, 55 - scroll, 100, 12);
        green.bounds(20, 70 - scroll, 100, 12);
    }

    @Test
    public void rejectsClippedCoordinatesAndLeavesOtherPressesForScrolling() {
        layout(60);
        assertFalse(start(45, -1, true)); // Inside the slider bounds, above the viewport.
        assertFalse(start(45, 40, true));
        assertFalse(start(-1, 0, true));
        assertFalse(start(140, 0, true));
        assertFalse(start(45, 8, true));
        assertFalse(start(45, 0, false));
        assertFalse(gesture.end(70, 0));
        assertFalse(red.dragging());
        assertFalse(green.dragging());
        assertTrue(changes.isEmpty());
    }

    @Test
    public void capturesVisibleSliderAfterLayoutAndClampsDragAndRelease() {
        layout(0);
        assertTrue(start(45, 0, true));
        assertTrue(red.dragging());
        assertFalse(green.dragging());

        gesture.move(70, 12); // Still updates red when the pointer crosses green.
        gesture.move(-10, -4);
        gesture.move(-10, -4);
        assertTrue(gesture.end(160, 50));

        assertFalse(red.dragging());
        assertEquals(1.0, red.value(), 0.0);
        assertEquals(0.0, green.value(), 0.0);
        gesture.move(70, 0);
        assertFalse(gesture.end(20, 0));
        assertEquals(List.of(0.25, 0.5, 0.0, 1.0), changes);
    }

    @Test
    public void cancelKeepsDraftAndClearsCaptureBeforeNextPress() {
        assertTrue(start(45, 12, true));
        gesture.move(70, 12);
        gesture.cancel();
        gesture.cancel();
        assertFalse(green.dragging());
        gesture.move(110, 12);
        assertFalse(gesture.end(110, 12));
        assertEquals(0.5, green.value(), 0.0);
        assertEquals(List.of(0.25, 0.5), changes);

        assertTrue(start(45, 0, true));
        assertTrue(gesture.end(45, 0));
        assertFalse(red.dragging());
        assertEquals(List.of(0.25, 0.5, 0.25), changes);
    }
}
