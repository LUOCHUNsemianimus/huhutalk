package com.huhutalk.core.social;

import com.huhutalk.integration.maid.MaidAgreements;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MaidAgreementRuntimeTest {
    @Test
    public void privatePacketBoundaryKeepsACompleteCodePointPrefix() throws Exception {
        var wireText = MaidAgreements.class.getDeclaredMethod("wireText", String.class);
        wireText.setAccessible(true);
        String prefix = "a".repeat(279);
        String supplementary = new String(Character.toChars(0x1F33E));
        assertEquals(prefix, wireText.invoke(null, prefix + supplementary + "tail"));
        String exact = "a".repeat(278) + supplementary;
        assertEquals(exact, wireText.invoke(null, exact));
        assertEquals(exact, wireText.invoke(null, exact + "tail"));
        assertEquals("a".repeat(280), wireText.invoke(null, "a".repeat(512)));
    }
}
