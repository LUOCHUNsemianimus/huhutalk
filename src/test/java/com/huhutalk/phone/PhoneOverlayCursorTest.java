package com.huhutalk.phone;

import net.minecraft.world.InteractionHand;
import org.junit.Test;

import static net.minecraft.world.InteractionHand.MAIN_HAND;
import static net.minecraft.world.InteractionHand.OFF_HAND;
import static org.junit.Assert.assertEquals;

public class PhoneOverlayCursorTest {
    @Test
    public void mainHandUsesInclusivePitchThresholdAndTopBarReleasesTurn() {
        check(false, true, MAIN_HAND, 39.9F, false, false, false);
        check(false, true, MAIN_HAND, 40.0F, false, true, true);
        check(false, true, MAIN_HAND, 60.0F, true, true, false);
    }

    @Test
    public void offhandUsesCursorAtBothPitchExtremesWithoutSlowingTurn() {
        check(false, true, OFF_HAND, -90.0F, false, true, false);
        check(false, true, OFF_HAND, 90.0F, false, true, false);
    }

    @Test
    public void cursorAndTurnRespectVisibilityAndActualHand() {
        check(false, true, null, 90.0F, false, false, false);
        check(false, false, OFF_HAND, 90.0F, false, false, false);
        check(true, false, null, -90.0F, true, true, false);
        check(true, false, MAIN_HAND, 90.0F, false, true, false);
        check(false, true, MAIN_HAND, 0.0F, false, false, false);
        check(false, true, OFF_HAND, 0.0F, false, true, false);
    }

    private static void check(boolean floating, boolean model, InteractionHand hand, float pitch,
                              boolean topBar, boolean cursor, boolean slowTurn) {
        assertEquals(cursor, PhoneOverlay.allowsCursor(floating, model, hand, pitch));
        assertEquals(slowTurn, PhoneOverlay.shouldSlowCameraTurn(model, hand, pitch, topBar));
    }
}
