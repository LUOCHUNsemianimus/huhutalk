package com.huhutalk.network;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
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
    public void transcriptVersionsKeepSeparateIdsAndQuoteFields() {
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
        var player = com.huhutalk.common.chat.GroupChat.Actor.player(UUID.randomUUID());
        var maid = com.huhutalk.common.chat.GroupChat.Actor.maid(UUID.randomUUID());
        var participant = new com.huhutalk.common.chat.GroupChat.Member(player, "Player", null);
        var cameraOwner = new com.huhutalk.common.chat.GroupChat.Member(maid, "Maid", player.id());
        var camera = new GroupVideoPayloads.MaidCamera(maid.id(), 42, UUID.randomUUID());
        roundTrip(GroupVideoPayloads.Snapshot.CODEC, new GroupVideoPayloads.Snapshot(
                group, "group", call, player.id(), GroupVideoPayloads.Status.INVITED,
                java.util.List.of(participant, cameraOwner), java.util.List.of(cameraOwner), java.util.List.of(camera)));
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

    private static <T> void roundTrip(StreamCodec<FriendlyByteBuf, T> codec, T packet) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buffer, packet);
            assertEquals(packet, codec.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
