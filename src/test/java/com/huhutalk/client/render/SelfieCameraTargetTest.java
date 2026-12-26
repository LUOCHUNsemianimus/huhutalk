package com.huhutalk.client.render;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SelfieCameraTargetTest {
    @Test
    public void deferredReleaseRequiresTheOriginalRegistration() {
        Object retired = new Object();
        Object reopened = new Object();
        Object foreign = new Object();

        assertTrue(SelfieCameraTarget.ownsTextureRegistration(retired, retired));
        assertFalse(SelfieCameraTarget.ownsTextureRegistration(retired, reopened));
        assertFalse(SelfieCameraTarget.ownsTextureRegistration(retired, foreign));
        assertFalse(SelfieCameraTarget.ownsTextureRegistration(retired, null));
        assertFalse(SelfieCameraTarget.ownsTextureRegistration(null, null));
    }
}
