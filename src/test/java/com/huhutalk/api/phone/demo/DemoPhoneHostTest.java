package com.huhutalk.api.phone.demo;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.UUID;

import static org.junit.Assert.*;

public class DemoPhoneHostTest {
    private static final UUID PLAYER = new UUID(0, 1);

    @Test public void copiesSkinAtInputAndOutput() {
        byte[] png = pngHeader(64, 64);
        var actor = actor(png);
        png[0] = 0;
        var copy = actor.skinPng();
        assertEquals((byte) 0x89, copy[0]);
        copy[0] = 0;
        assertEquals((byte) 0x89, actor.skinPng()[0]);
    }

    @Test public void rejectsMissingOversizedAndUnexpectedSkinHeaders() {
        assertNull(actor(null).skinPng());
        assertNull(actor(new byte[33]).skinPng());
        assertNull(actor(pngHeader(128, 64)).skinPng());
        assertNull(actor(pngHeader(64, 32)).skinPng());
        assertNull(actor(java.util.Arrays.copyOf(pngHeader(64, 64), 65_537)).skinPng());
    }

    private static DemoPhoneHost.Actor actor(byte[] png) {
        return new DemoPhoneHost.Actor(PLAYER, DemoPhoneHost.ActorKind.PLAYER, "Player", png);
    }

    private static byte[] pngHeader(int width, int height) {
        return ByteBuffer.allocate(33).putLong(0x89504e470d0a1a0aL).putInt(13)
                .putInt(0x49484452).putInt(width).putInt(height).array();
    }
}
