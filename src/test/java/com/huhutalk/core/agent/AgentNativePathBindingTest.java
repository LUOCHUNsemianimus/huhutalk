package com.huhutalk.core.agent;

import org.junit.Test;
import static org.junit.Assert.*;

public class AgentNativePathBindingTest {
    @Test public void legacyCleanupRespectsHeldRouteAndGoalGeneration() {
        var held = AgentCaveRoute.Phase.RETURN_UNVERIFIED;
        assertFalse(AgentNativePathBinding.allowLegacyCaveClear(true, held));
        assertFalse(AgentNativePathBinding.allowWalkTargetFallback(true, held));
        assertFalse(AgentNativePathBinding.allowLegacyCaveClear(false, held));
        assertFalse(AgentNativePathBinding.allowLegacyCaveClear(false, AgentCaveRoute.Phase.values()[0]));
        assertFalse(AgentNativePathBinding.allowLegacyCaveClear(true, null));
        assertTrue(AgentNativePathBinding.allowWalkTargetFallback(true, null));
        for (var phase : AgentCaveRoute.Phase.values()) {
            if (phase != held) {
                assertTrue(AgentNativePathBinding.allowLegacyCaveClear(true, phase));
                assertTrue(AgentNativePathBinding.allowWalkTargetFallback(true, phase));
            }
        }
        assertTrue(AgentNativePathBinding.allowWalkTargetFallback(false, held));
    }
    @Test public void identityAndEmptyResultRequireEvidence() {
        Object maid = new Object(), level = new Object(), nav = new Object(), path = new Object();
        var evidence = new NativePathObservation.Evidence<>(path, null, 10, 2,
                NativePathObservation.Source.NODE_TIMEOUT, 4);
        assertTrue(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, null, 4, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, new Object(), level, level, nav, nav, path, path, null, 4, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, new Object(), nav, nav, path, path, null, 4, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, new Object(), path, path, null, 4, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, new Object(), null, 4, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, null, 5, evidence, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, null, 4, null, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, null, 4, evidence, false, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, null, 4, evidence, true, false));
    }
    @Test public void synchronousInstallationNeedsWriteAndClearIdentity() {
        Object candidate = new Object(), external = new Object();
        assertEquals(AgentNativePathBinding.Installation.FAILED, AgentNativePathBinding.classifyInstallation(null, 4, candidate, null, 5, false, true));
        assertEquals(AgentNativePathBinding.Installation.FAILED, AgentNativePathBinding.classifyInstallation(null, 4, candidate, null, 4, false, true));
        assertEquals(AgentNativePathBinding.Installation.EXTERNAL, AgentNativePathBinding.classifyInstallation(null, 4, candidate, candidate, 4, true, true));
        assertEquals(AgentNativePathBinding.Installation.EXTERNAL, AgentNativePathBinding.classifyInstallation(null, 4, candidate, external, 5, true, true));
        assertEquals(AgentNativePathBinding.Installation.EXTERNAL, AgentNativePathBinding.classifyInstallation(null, 4, candidate, candidate, 6, true, true));
        assertEquals(AgentNativePathBinding.Installation.EXTERNAL, AgentNativePathBinding.classifyInstallation(null, 4, candidate, candidate, 5, true, false));
        assertEquals(AgentNativePathBinding.Installation.OWNED, AgentNativePathBinding.classifyInstallation(null, 4, candidate, candidate, 5, true, true));
        assertTrue(AgentNativePathBinding.canClearInstallation(candidate, candidate, 5, 5, true));
        assertFalse(AgentNativePathBinding.canClearInstallation(candidate, external, 5, 5, true));
        assertFalse(AgentNativePathBinding.canClearInstallation(candidate, candidate, 5, 6, true));
        assertFalse(AgentNativePathBinding.canClearInstallation(candidate, candidate, 5, 5, false));
        assertFalse(AgentNativePathBinding.canClearInstallation(null, null, 5, 5, true));
    }
    @Test public void handoffBindingRecognizesOnlyItsOwnNativeGeneration() {
        Object maid = new Object(), level = new Object(), nav = new Object(), path = new Object(), replacement = new Object();
        var nativeChange = new NativePathObservation.Evidence<>(path, replacement, 20, 3,
                NativePathObservation.Source.RECOMPUTE, 12);
        assertTrue(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, replacement, 12, nativeChange, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, replacement, 13, nativeChange, true, true));
        assertFalse(AgentNativePathBinding.matches(maid, maid, level, level, nav, nav, path, path, new Object(), 12, nativeChange, true, true));
    }

}
