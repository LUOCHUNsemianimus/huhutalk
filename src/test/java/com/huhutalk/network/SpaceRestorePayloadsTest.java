package com.huhutalk.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

public class SpaceRestorePayloadsTest {
    @Test public void restoreHasAnIndependentIdAndCarriesOnlyTheRequestContext() {
        var request = new SpaceRestorePayloads.Request(UUID.randomUUID(), UUID.randomUUID(),
                new ResourceLocation("minecraft", "the_nether"));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SpaceRestorePayloads.Request.CODEC.encode(buffer, request);
            assertEquals(request, SpaceRestorePayloads.Request.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
            assertNotEquals(SpaceParticipationPayloads.Request.TYPE, request.type());
        } finally {
            buffer.release();
        }
    }
}
