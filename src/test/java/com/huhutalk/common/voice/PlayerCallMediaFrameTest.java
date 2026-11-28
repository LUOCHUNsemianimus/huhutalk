package com.huhutalk.common.voice;

import com.huhutalk.network.C2SPlayerCallMediaPacket;
import com.huhutalk.network.S2CPlayerCallMediaPacket;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlayerCallMediaFrameTest {
    private static final UUID CALL = UUID.randomUUID(), PEER = UUID.randomUUID();
    private static PlayerCallMediaFrame frame(PlayerCallMediaFrame.Kind kind, long seq, int index, int count, int size) {
        return new PlayerCallMediaFrame(CALL, PEER, kind, seq, index, count, new byte[size]);
    }
    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }
    private static void sameFrame(PlayerCallMediaFrame a, PlayerCallMediaFrame b) {
        assertEquals(a.callId(), b.callId()); assertEquals(a.peer(), b.peer()); assertEquals(a.kind(), b.kind());
        assertEquals(a.sequence(), b.sequence()); assertEquals(a.fragmentIndex(), b.fragmentIndex());
        assertEquals(a.fragmentCount(), b.fragmentCount()); assertArrayEquals(a.data(), b.data());
    }
    @Test public void boundariesAndCopies() {
        byte[] bytes = new byte[640]; bytes[0] = 7;
        var audio = new PlayerCallMediaFrame(CALL, PEER, PlayerCallMediaFrame.Kind.AUDIO, 0, 0, 1, bytes);
        bytes[0] = 3; assertEquals  (7, audio.data()[0]);
        byte[] copy = audio.data(); copy[0] = 2; assertEquals(7, audio.data()[0]);
        frame(PlayerCallMediaFrame.Kind.VIDEO, Long.MAX_VALUE, 3, 4, 24 * 1024);
        frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 0, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.AUDIO, -1, 0, 1, 640));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.AUDIO, 0, 0, 1, 639));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.AUDIO, 0, 1, 2, 640));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 0, 5, 1));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 4, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> frame(PlayerCallMediaFrame.Kind.VIDEO, 0, 0, 1, 24 * 1024 + 1));
        assertThrows(NullPointerException.class, () -> new PlayerCallMediaFrame(CALL, PEER, null, 0, 0, 1, bytes));
    }
    @Test public void bothDirectionsRoundTrip() {
        for (var f : new PlayerCallMediaFrame[] { frame(PlayerCallMediaFrame.Kind.AUDIO, 12, 0, 1, 640),
                frame(PlayerCallMediaFrame.Kind.VIDEO, 42, 3, 4, 24 * 1024) }) {
            var c = buffer(); C2SPlayerCallMediaPacket.STREAM_CODEC.encode(c, new C2SPlayerCallMediaPacket(f));
            sameFrame(f, C2SPlayerCallMediaPacket.STREAM_CODEC.decode(c).frame()); c.release();
            var s = buffer(); S2CPlayerCallMediaPacket.STREAM_CODEC.encode(s, new S2CPlayerCallMediaPacket(f));
            sameFrame(f, S2CPlayerCallMediaPacket.STREAM_CODEC.decode(s).frame()); s.release();
        }
    }
    @Test public void decodeRejectsMalformedWireData() {
        var b = buffer(); b.writeUUID(CALL); b.writeUUID(PEER); b.writeVarInt(9);
        assertThrows(RuntimeException.class, () -> C2SPlayerCallMediaPacket.STREAM_CODEC.decode(b)); b.release();
        var c = buffer(); c.writeUUID(CALL); c.writeUUID(PEER); c.writeEnum(PlayerCallMediaFrame.Kind.VIDEO);
        c.writeLong(0); c.writeInt(0); c.writeInt(1); c.writeByteArray(new byte[24 * 1024 + 1]);
        assertThrows(RuntimeException.class, () -> S2CPlayerCallMediaPacket.STREAM_CODEC.decode(c)); c.release();
    }
}
