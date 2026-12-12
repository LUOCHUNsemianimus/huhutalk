package com.huhutalk.core.voice;

import com.google.gson.JsonObject;
import com.huhutalk.common.voice.VideoCameraAngles;
import com.huhutalk.network.C2SVideoCameraModePacket;
import com.huhutalk.network.S2CMaidVideoCameraFacingPacket;
import com.huhutalk.network.S2CVideoCameraAnglesPacket;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class AdjustVideoCameraToolTest {
    @Test
    public void decodesAnEmptyAdjustmentWithZeroOffsets() {
        var codec = new AdjustVideoCameraTool().codec();
        var request = codec.parse(JsonOps.INSTANCE, new JsonObject()).result().orElseThrow();
        assertEquals(new AdjustVideoCameraTool.Request(0, 0, 0, false, Optional.empty()), request);
    }

    @Test
    public void preservesSignedIncrementsResetAndFacingInToolArguments() {
        var codec = new AdjustVideoCameraTool().codec();
        var request = new AdjustVideoCameraTool.Request(-8, 10, -4, true, Optional.of("rear"));
        var json = codec.encodeStart(JsonOps.INSTANCE, request).result().orElseThrow();
        assertEquals(request, codec.parse(JsonOps.INSTANCE, json).result().orElseThrow());
    }

    @Test
    public void roundTripsCameraModeAndIndependentReceipts() {
        var callId = UUID.randomUUID();
        var mode = new C2SVideoCameraModePacket(callId, 3, true);
        var angles = new S2CVideoCameraAnglesPacket(callId, 3, new VideoCameraAngles(-30, 10, -4));
        var facing = new S2CMaidVideoCameraFacingPacket(callId, 3, true);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            C2SVideoCameraModePacket.STREAM_CODEC.encode(buffer, mode);
            S2CVideoCameraAnglesPacket.STREAM_CODEC.encode(buffer, angles);
            S2CMaidVideoCameraFacingPacket.STREAM_CODEC.encode(buffer, facing);
            assertEquals(mode, C2SVideoCameraModePacket.STREAM_CODEC.decode(buffer));
            assertEquals(angles, S2CVideoCameraAnglesPacket.STREAM_CODEC.decode(buffer));
            assertEquals(facing, S2CMaidVideoCameraFacingPacket.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
