package com.huhutalk.phone.pages;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class AskAiComposerLayoutTest {
    @Test
    public void narrowPhoneKeepsInputAndButtonVisibleAtEachFontScale() {
        for (float scale : new float[]{.5f, 1f, 2f}) {
            var layout = AskAiComposerLayout.fit(101, Math.round(7 * scale),
                    Math.round(4 * scale), Math.round(36 * scale));
            assertTrue(layout.fieldX() >= 0);
            assertTrue(layout.fieldWidth() >= 40);
            assertTrue(layout.sendWidth() >= 18);
            assertTrue(layout.fieldX() + layout.fieldWidth() < layout.sendX());
            assertTrue(layout.sendX() + layout.sendWidth() <= 101);
        }
    }
}
