package com.huhutalk.network;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

public class GroupVideoPayloadsTest {
    @Test
    public void legacyAndJoinedTranscriptsKeepSeparateWireFormats() {
        UUID call = UUID.randomUUID();
        roundTrip(GroupVideoPayloads.Transcript.CODEC, new GroupVideoPayloads.Transcript(call, "旧转写"));
        roundTrip(GroupVideoPayloads.JoinedTranscript.CODEC,
                new GroupVideoPayloads.JoinedTranscript(call, UUID.randomUUID(), 7, 12345, "新转写"));
    }

    @Test
    public void negotiatedTranscriptUsesHighestAvailableVersion() {
        assertEquals(0, com.huhutalk.client.voice.GroupVideoClient.transcriptVersion(false, false));
        assertEquals(1, com.huhutalk.client.voice.GroupVideoClient.transcriptVersion(true, false));
        assertEquals(2, com.huhutalk.client.voice.GroupVideoClient.transcriptVersion(false, true));
        assertEquals(2, com.huhutalk.client.voice.GroupVideoClient.transcriptVersion(true, true));
        UUID call = UUID.randomUUID();
        assertEquals("group_video_joined_transcript", GroupVideoPayloads.JoinedTranscript.TYPE.id().getPath());
        assertEquals("group_video_joined_transcript_v2", GroupVideoPayloads.JoinedTranscriptV2.TYPE.id().getPath());
        roundTrip(GroupVideoPayloads.JoinedTranscriptV2.CODEC,
                new GroupVideoPayloads.JoinedTranscriptV2(call, UUID.randomUUID(), 7, 12345, "转写", 4));
    }

    @Test
    public void voiceModeUsesSeparateChannelAndKeepsLegacyMessagesDecodable() {
        UUID group = UUID.randomUUID();
        UUID call = UUID.randomUUID();
        assertEquals("group_voice_mode", GroupVideoPayloads.VoiceMode.TYPE.id().getPath());
        roundTrip(GroupVideoPayloads.VoiceMode.CODEC, new GroupVideoPayloads.VoiceMode(group, null));
        roundTrip(GroupVideoPayloads.VoiceMode.CODEC, new GroupVideoPayloads.VoiceMode(group, call));
        roundTrip(GroupVideoPayloads.Request.CODEC,
                new GroupVideoPayloads.Request(GroupVideoPayloads.Action.OPEN, group, null, -1));
        roundTrip(GroupVideoPayloads.Snapshot.CODEC, new GroupVideoPayloads.Snapshot(
                group, "group", call, UUID.randomUUID(), GroupVideoPayloads.Status.INVITED, java.util.List.of()));
    }

    @Test
    public void selectionKeepsOrderedMembersAndModeOnItsOwnChannel() {
        UUID group = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        for (boolean voice : new boolean[] {true, false}) {
            roundTrip(GroupVideoPayloads.Selection.CODEC, new GroupVideoPayloads.Selection(
                    group, voice, java.util.List.of(second, first, second)));
        }
    }

    private static <T> void roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T packet) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            codec.encode(buffer, packet);
            assertEquals(packet, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
