package com.huhutalk.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkRegistry;
import org.junit.Test;

import static org.junit.Assert.*;

public class PhonePosePayloadsTest {
    @Test
    public void codeRange() {
        assertFalse(PhonePosePayloads.valid(-1));
        for (int i = 0; i <= 4; i++) assertTrue(PhonePosePayloads.valid(i));
        assertFalse(PhonePosePayloads.valid(5));
        assertFalse(PhonePosePayloads.valid(Integer.MAX_VALUE));
    }

    @Test
    public void expiryAndClockReset() {
        assertFalse(PhonePosePayloads.expired(119, 0, 120));
        assertTrue(PhonePosePayloads.expired(120, 0, 120));
        assertTrue(PhonePosePayloads.expired(1, 2, 120));
    }

    @Test
    public void rateLimitWindow() {
        assertFalse(new PhonePosePayloads.Pending(1, 10).due(11));
        assertTrue(new PhonePosePayloads.Pending(1, 10).due(12));
    }

    @Test
    public void coalescesLatestClose() {
        var pending = new PhonePosePayloads.Pending(1, 10).latest(3).latest(0);
        assertFalse(pending.due(10));
        assertFalse(pending.due(11));
        assertTrue(pending.due(12));
        assertEquals(0, pending.code());
    }

    @Test
    public void optionalHandshakeAndExactSendVersion() {
        assertTrue(PhonePosePayloads.accepts("1"));
        assertTrue(PhonePosePayloads.matches("1"));
        for (String absent : new String[]{NetworkRegistry.ABSENT.version(), NetworkRegistry.ACCEPTVANILLA}) {
            assertTrue(PhonePosePayloads.accepts(absent));
            assertFalse(PhonePosePayloads.matches(absent));
        }
        assertFalse(PhonePosePayloads.accepts("2"));
        assertFalse(PhonePosePayloads.matches("2"));
        assertFalse(PhonePosePayloads.matches(null));
    }

    @Test
    public void bothDirectionsRoundTrip() {
        UUID player = UUID.randomUUID();
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int code = 0; code <= 4; code++) {
                var request = new PhonePosePayloads.Request(code);
                request.encode(buffer);
                assertEquals(request, PhonePosePayloads.Request.decode(buffer));
                var update = new PhonePosePayloads.Update(player, code);
                update.encode(buffer);
                assertEquals(update, PhonePosePayloads.Update.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    public void rejectsInvalidCodesAndLengths() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            rejectsRequest(buffer);
            buffer.writeByte(5);
            rejectsRequest(buffer);
            buffer.clear();
            buffer.writeByte(255);
            rejectsRequest(buffer);
            buffer.clear();
            buffer.writeByte(1).writeByte(0);
            rejectsRequest(buffer);

            buffer.clear();
            buffer.writeUUID(UUID.randomUUID());
            rejectsUpdate(buffer);
            buffer.clear();
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeByte(5);
            rejectsUpdate(buffer);
            buffer.clear();
            buffer.writeUUID(UUID.randomUUID());
            buffer.writeByte(1).writeByte(0);
            rejectsUpdate(buffer);
        } finally {
            buffer.release();
        }
    }

    private static void rejectsRequest(FriendlyByteBuf buffer) {
        try {
            PhonePosePayloads.Request.decode(buffer);
            fail("Invalid request accepted");
        } catch (DecoderException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    private static void rejectsUpdate(FriendlyByteBuf buffer) {
        try {
            PhonePosePayloads.Update.decode(buffer);
            fail("Invalid update accepted");
        } catch (DecoderException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
