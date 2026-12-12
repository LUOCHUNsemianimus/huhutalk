package com.huhutalk.network;

import com.huhutalk.common.voice.MaidSelfieFraming;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;
import static org.junit.Assert.*;

public class MaidFramedSelfiePayloadTest {
    @Test
    public void preservesRecipientAndSubjectAcrossEveryPreset() {
        var owner = UUID.randomUUID();
        var subject = UUID.randomUUID();
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var framing : MaidSelfieFraming.values()) {
                var packet = new S2CMaidFramedSelfiePacket("maid", 42, subject, owner, framing.id(), -7,
                        framing == MaidSelfieFraming.GROUP);
                S2CMaidFramedSelfiePacket.CODEC.encode(buffer, packet);
                assertEquals(packet, S2CMaidFramedSelfiePacket.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                buffer.clear();
            }
        } finally {
            buffer.release();
        }
    }
}
