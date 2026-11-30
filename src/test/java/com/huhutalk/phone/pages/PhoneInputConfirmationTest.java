package com.huhutalk.phone.pages;

import com.huhutalk.phone.PhoneInputConfirmation;
import org.junit.Test;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PhoneInputConfirmationTest {
    @Test public void eitherEnterKeyConfirmsOnlyOncePerEditor() {
        var calls = new AtomicInteger();
        for (int enter : new int[] {GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER}) {
            var confirmation = new PhoneInputConfirmation();
            assertFalse(confirmation.keyPressed(GLFW.GLFW_KEY_ESCAPE, calls::incrementAndGet));
            assertTrue(confirmation.keyPressed(enter, () -> {
                calls.incrementAndGet();
                confirmation.confirm(calls::incrementAndGet);
            }));
            assertTrue(confirmation.keyPressed(enter, calls::incrementAndGet));
            confirmation.confirm(calls::incrementAndGet);
        }
        assertEquals(2, calls.get());
    }
}
