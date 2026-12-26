package com.huhutalk.client;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MaidAvatarCaptureScopeTest {
    @Test
    public void matchesOnlyTheCapturedInstance() {
        String subject = new String("maid");
        String equalSubject = new String("maid");

        assertFalse(MaidAvatarCaptureScope.contains(subject));
        MaidAvatarCaptureScope.render(subject, () -> {
            assertTrue(MaidAvatarCaptureScope.contains(subject));
            assertFalse(MaidAvatarCaptureScope.contains(equalSubject));
            assertFalse(MaidAvatarCaptureScope.contains(null));
        });
        assertFalse(MaidAvatarCaptureScope.contains(subject));
    }

    @Test
    public void nestedCaptureRestoresOuterSubject() {
        Object outer = new Object();
        Object inner = new Object();

        MaidAvatarCaptureScope.render(outer, () -> {
            MaidAvatarCaptureScope.render(inner, () -> {
                assertFalse(MaidAvatarCaptureScope.contains(outer));
                assertTrue(MaidAvatarCaptureScope.contains(inner));
            });
            assertTrue(MaidAvatarCaptureScope.contains(outer));
            assertFalse(MaidAvatarCaptureScope.contains(inner));
        });
        assertFalse(MaidAvatarCaptureScope.contains(outer));
    }

    @Test
    public void restoresOuterSubjectAndClearsScopeAfterExceptions() {
        Object outer = new Object();
        Object inner = new Object();
        IllegalStateException failure = new IllegalStateException("render failed");

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> MaidAvatarCaptureScope.render(outer, () -> {
                    assertSame(failure, assertThrows(IllegalStateException.class,
                            () -> MaidAvatarCaptureScope.render(inner, () -> {
                                throw failure;
                            })));
                    assertTrue(MaidAvatarCaptureScope.contains(outer));
                    assertFalse(MaidAvatarCaptureScope.contains(inner));
                    throw failure;
                })));
        assertFalse(MaidAvatarCaptureScope.contains(outer));
    }
}
