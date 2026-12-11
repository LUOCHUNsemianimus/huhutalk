package com.huhutalk.phone;

import net.minecraft.world.InteractionHand;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PhoneOverlayCursorTest {
    @Test
    public void offhandCursorWorksFromLookingStraightUpToStraightDown() {
        for (float pitch : new float[] {-90f, -45f, 0f, 40f, 90f}) {
            assertTrue(PhoneOverlay.allowsModelCursor(InteractionHand.OFF_HAND, pitch));
        }
    }

    @Test
    public void mainHandStillRequiresLookingDownAndAnEmptyHandCannotDriveTheCursor() {
        assertFalse(PhoneOverlay.allowsModelCursor(InteractionHand.MAIN_HAND, 0f));
        assertFalse(PhoneOverlay.allowsModelCursor(InteractionHand.MAIN_HAND, 39.9f));
        assertTrue(PhoneOverlay.allowsModelCursor(InteractionHand.MAIN_HAND, 40f));
        assertFalse(PhoneOverlay.allowsModelCursor(null, 90f));
    }
}
