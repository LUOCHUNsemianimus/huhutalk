package com.huhutalk.network;

import com.huhutalk.common.voice.VoiceChunkAssembler;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import com.huhutalk.common.voice.VoiceUploadProtocol;
import com.huhutalk.network.transport.StreamCodec;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.Test;

import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.*;

public class GroupVideoPlaybackWireTest {
    @Test
    public void trackedPiecesKeepTheirIdentityAndAssembleOnlyWhenComplete() {
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        var maid = UUID.randomUUID();
        byte[] audio = new byte[VoiceProtocol.MAX_CHUNK_BYTES + 1];
        audio[audio.length - 1] = 21;
        var ref = new VoiceMessageRef("piece", VoiceUploadProtocol.sha256Hex(audio), audio.length, 1, "world");
        var assembler = new VoiceChunkAssembler(ref);
        for (int index : new int[] {0, 0, 1}) {
            int start = index * VoiceProtocol.MAX_CHUNK_BYTES;
            byte[] chunk = Arrays.copyOfRange(audio, start, Math.min(audio.length, start + VoiceProtocol.MAX_CHUNK_BYTES));
            var decoded = roundTrip(GroupVideoPayloads.TrackedSpeech.CODEC,
                    new GroupVideoPayloads.TrackedSpeech(join, 4,
                            new GroupVideoPayloads.Speech(call, maid, 2, ref, index, chunk)));
            assertEquals(join, decoded.join());
            assertEquals(4, decoded.generation());
            assertEquals(call, decoded.speech().call());
            assertEquals(2, decoded.speech().turn());
            assertEquals(index, decoded.speech().index());
            assembler.accept(decoded.speech().index(), 2, decoded.speech().ref(), decoded.speech().data());
            assertEquals(index == 1, assembler.isComplete());
        }
        assertArrayEquals(audio, assembler.audio());
        var caption = new GroupVideoPayloads.TrackedCaption(4, new GroupVideoPayloads.VisibleLine(call, join, 5, "字幕"), 2);
        assertEquals(caption, roundTrip(GroupVideoPayloads.TrackedCaption.CODEC, caption));
        var terminal = new GroupVideoPayloads.FloorInput(call, join, 4, GroupVideoPayloads.FloorAction.PLAYED, 2);
        assertEquals(terminal, roundTrip(GroupVideoPayloads.FloorInput.CODEC, terminal));
    }

    @Test
    public void replyPhasesAndTranscriptReceiptsRoundTrip() {
        var call = UUID.randomUUID();
        var join = UUID.randomUUID();
        for (var phase : GroupVideoPayloads.ReplyPhase.values()) {
            var progress = new GroupVideoPayloads.Progress(call, join, 4, 7, phase);
            assertEquals(progress, roundTrip(GroupVideoPayloads.Progress.CODEC, progress));
        }
        for (boolean accepted : new boolean[] {false, true}) {
            var receipt = new GroupVideoPayloads.TranscriptReceipt(call, join, 3, accepted);
            assertEquals(receipt, roundTrip(GroupVideoPayloads.TranscriptReceipt.CODEC, receipt));
        }
    }

    private static <T> T roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T packet) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, packet);
            T decoded = codec.decode(buffer);
            assertFalse(buffer.isReadable());
            return decoded;
        } finally {
            buffer.release();
        }
    }
}
