package com.huhutalk.network;

import com.huhutalk.common.space.SpaceModels.Liker;
import com.huhutalk.common.space.SpaceSubject;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static com.huhutalk.common.space.SpaceModels.LIKER_PAGE_SIZE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class SpaceLikersPayloadsTest {
    @Test public void requestAndResultsRoundTrip() {
        var request = new SpaceLikersPayloads.Request(UUID.randomUUID(), UUID.randomUUID(), LIKER_PAGE_SIZE);
        var liker = new Liker(SpaceSubject.player(UUID.randomUUID()), "玩家");
        roundTrip(SpaceLikersPayloads.Request.CODEC, request);
        roundTrip(SpaceLikersPayloads.Result.CODEC, SpaceLikersPayloads.Result.denied(request));
        roundTrip(SpaceLikersPayloads.Result.CODEC, new SpaceLikersPayloads.Result(
                request.exchange(), request.postId(), request.cursor(), true, 0, List.of(liker)));
    }

    @Test public void rejectsOversizedCountBeforeReadingRows() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var request = new SpaceLikersPayloads.Request(UUID.randomUUID(), UUID.randomUUID(), 0);
            SpaceLikersPayloads.Request.CODEC.encode(buf, request);
            buf.writeBoolean(true);
            buf.writeVarInt(0);
            buf.writeVarInt(LIKER_PAGE_SIZE + 1);
            assertThrows(IllegalArgumentException.class, () -> SpaceLikersPayloads.Result.CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T packet) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buf, packet);
            assertEquals(packet, codec.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }
}
