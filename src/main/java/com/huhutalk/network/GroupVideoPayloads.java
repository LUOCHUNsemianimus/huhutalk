package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.common.voice.PlayerCallMediaFrame;
import com.huhutalk.common.voice.VoiceMessageRef;
import com.huhutalk.common.voice.VoiceProtocol;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public final class GroupVideoPayloads {
    private GroupVideoPayloads() {}

    public enum Action { OPEN, JOIN, DECLINE, LEAVE, HANGUP, SUBSCRIBE, JOIN_MAID, LEAVE_MAID }
    public enum Status { INVITED, JOINED, ENDED, UNAVAILABLE, BUSY }

    public record MaidCamera(UUID maid, int entity, UUID entityId) {}

    /** Optional voice channel. A null call requests OPEN, otherwise JOIN on the server. */
    public record Selection(UUID group, boolean voice, List<UUID> members) implements CustomPacketPayload {
        public static final Type<Selection> TYPE = typeId("group_call_selection");
        public Selection {
            members = List.copyOf(members);
        }
        public static final StreamCodec<FriendlyByteBuf, Selection> CODEC = StreamCodec.of(
                (buffer, packet) -> {
                    buffer.writeUUID(packet.group());
                    buffer.writeBoolean(packet.voice());
                    buffer.writeCollection(packet.members(), (out, id) -> out.writeUUID(id));
                },
                buffer -> new Selection(buffer.readUUID(), buffer.readBoolean(),
                        buffer.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, 16),
                                in -> in.readUUID())));
        @Override public Type<Selection> type() { return TYPE; }
    }

    public record VoiceMode(UUID group, UUID call) implements CustomPacketPayload {
        public static final Type<VoiceMode> TYPE = typeId("group_voice_mode");
        public static final StreamCodec<FriendlyByteBuf, VoiceMode> CODEC = StreamCodec.of(
                (buffer, packet) -> {
                    buffer.writeUUID(packet.group());
                    writeId(buffer, packet.call());
                },
                buffer -> new VoiceMode(buffer.readUUID(), readId(buffer)));
        @Override public Type<VoiceMode> type() { return TYPE; }
    }

    public record Request(Action action, UUID group, UUID call, int page, UUID maid) implements CustomPacketPayload {
        public static final Type<Request> TYPE = typeId("group_video_request");
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeEnum(p.action());
                    b.writeUUID(p.group());
                    writeId(b, p.call());
                    b.writeVarInt(p.page());
                    writeId(b, p.maid());
                },
                b -> new Request(b.readEnum(Action.class), b.readUUID(), readId(b), b.readVarInt(), readId(b)));

        public Request(Action action, UUID group, UUID call, int page) {
            this(action, group, call, page, null);
        }

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Snapshot(UUID group, String name, UUID call, UUID host, Status status, List<Member> members,
                           List<Member> ownedMaids, List<MaidCamera> cameras)
            implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE = typeId("group_video_snapshot");
        public static final StreamCodec<FriendlyByteBuf, Snapshot> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.group());
                    b.writeUtf(p.name(), GroupChat.MAX_NAME);
                    writeId(b, p.call());
                    writeId(b, p.host());
                    b.writeEnum(p.status());
                    writeMembers(b, p.members());
                    writeMembers(b, p.ownedMaids());
                    b.writeVarInt(p.cameras().size());
                    for (MaidCamera camera : p.cameras()) {
                        b.writeUUID(camera.maid());
                        b.writeVarInt(camera.entity());
                        b.writeUUID(camera.entityId());
                    }
                },
                b -> new Snapshot(b.readUUID(), b.readUtf(GroupChat.MAX_NAME), readId(b), readId(b),
                        b.readEnum(Status.class), readMembers(b), readMembers(b), readCameras(b)));

        public Snapshot {
            members = List.copyOf(members);
            ownedMaids = List.copyOf(ownedMaids);
            cameras = List.copyOf(cameras);
        }

        public Snapshot(UUID group, String name, UUID call, UUID host, Status status, List<Member> members) {
            this(group, name, call, host, status, members, List.of(), List.of());
        }
        @Override public Type<Snapshot> type() { return TYPE; }
    }

    // Forge maps each custom payload ID to exactly one network direction.
    public record MaidFrameResult(PlayerCallMediaFrame frame) implements CustomPacketPayload {
        public static final Type<MaidFrameResult> TYPE = typeId("group_video_maid_frame_result");
        public static final StreamCodec<FriendlyByteBuf, MaidFrameResult> CODEC = StreamCodec.of(
                (b, p) -> C2SPlayerCallMediaPacket.writeFrame(b, p.frame()),
                b -> new MaidFrameResult(C2SPlayerCallMediaPacket.readFrame(b)));
        @Override public Type<MaidFrameResult> type() { return TYPE; }
    }

    public record MaidFrame(PlayerCallMediaFrame frame) implements CustomPacketPayload {
        public static final Type<MaidFrame> TYPE = typeId("group_video_maid_frame");
        public static final StreamCodec<FriendlyByteBuf, MaidFrame> CODEC = StreamCodec.of(
                (b, p) -> C2SPlayerCallMediaPacket.writeFrame(b, p.frame()), b -> new MaidFrame(C2SPlayerCallMediaPacket.readFrame(b)));
        @Override public Type<MaidFrame> type() { return TYPE; }
    }

    public record Transcript(UUID call, String text) implements CustomPacketPayload {
        public static final int MAX_TEXT = 500;
        public static final Type<Transcript> TYPE = typeId("group_video_transcript");
        public static final StreamCodec<FriendlyByteBuf, Transcript> CODEC = StreamCodec.of(
                (b, p) -> { b.writeUUID(p.call()); b.writeUtf(p.text(), MAX_TEXT); },
                b -> new Transcript(b.readUUID(), b.readUtf(MAX_TEXT)));
        @Override public Type<Transcript> type() { return TYPE; }
    }

    public record Speech(UUID call, UUID maid, int turn, VoiceMessageRef ref, int index, byte[] data)
            implements CustomPacketPayload {
        public static final Type<Speech> TYPE = typeId("group_video_speech");
        public static final StreamCodec<FriendlyByteBuf, Speech> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call()); b.writeUUID(p.maid()); b.writeVarInt(p.turn());
                    b.writeUtf(p.ref().messageId(), VoiceMessageRef.MAX_MESSAGE_ID_CHARS);
                    b.writeUtf(p.ref().contentHash(), 64); b.writeVarInt(p.ref().byteSize());
                    b.writeVarLong(p.ref().durationMillis());
                    b.writeUtf(p.ref().serverWorldId(), VoiceMessageRef.MAX_WORLD_ID_CHARS);
                    b.writeVarInt(p.index()); b.writeByteArray(p.data());
                }, b -> new Speech(b.readUUID(), b.readUUID(), b.readVarInt(),
                        new VoiceMessageRef(b.readUtf(VoiceMessageRef.MAX_MESSAGE_ID_CHARS), b.readUtf(64), b.readVarInt(),
                                b.readVarLong(), b.readUtf(VoiceMessageRef.MAX_WORLD_ID_CHARS)),
                        b.readVarInt(), b.readByteArray(VoiceProtocol.MAX_CHUNK_BYTES)));
        @Override public Type<Speech> type() { return TYPE; }
    }

    public record TrackedSpeech(UUID join, long generation, Speech speech) implements CustomPacketPayload {
        public static final Type<TrackedSpeech> TYPE = typeId("group_video_tracked_speech");
        public static final StreamCodec<FriendlyByteBuf, TrackedSpeech> CODEC = StreamCodec.of(
                (b, p) -> { b.writeUUID(p.join()); b.writeVarLong(p.generation()); Speech.CODEC.encode(b, p.speech()); },
                b -> new TrackedSpeech(b.readUUID(), b.readVarLong(), Speech.CODEC.decode(b)));
        @Override public Type<TrackedSpeech> type() { return TYPE; }
    }

    public record TrackedCaption(long generation, VisibleLine line, int turn) implements CustomPacketPayload {
        public static final Type<TrackedCaption> TYPE = typeId("group_video_tracked_caption");
        public static final StreamCodec<FriendlyByteBuf, TrackedCaption> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeVarLong(p.generation());
                    VisibleLine.CODEC.encode(b, p.line());
                    b.writeVarInt(p.turn());
                }, b -> new TrackedCaption(b.readVarLong(), VisibleLine.CODEC.decode(b), b.readVarInt()));
        @Override public Type<TrackedCaption> type() { return TYPE; }
    }

    public record JoinedTranscript(UUID call, UUID join, long generation, long sequence, String text)
            implements CustomPacketPayload {
        public static final Type<JoinedTranscript> TYPE = typeId("group_video_joined_transcript");
        public static final StreamCodec<FriendlyByteBuf, JoinedTranscript> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call());
                    b.writeUUID(p.join());
                    b.writeVarLong(p.generation());
                    b.writeVarLong(p.sequence());
                    b.writeUtf(p.text(), Transcript.MAX_TEXT);
                }, b -> new JoinedTranscript(b.readUUID(), b.readUUID(), b.readVarLong(), b.readVarLong(),
                        b.readUtf(Transcript.MAX_TEXT)));
        @Override public Type<JoinedTranscript> type() { return TYPE; }
    }

    public record JoinedTranscriptV2(UUID call, UUID join, long generation, long sequence, String text, long quote)
            implements CustomPacketPayload {
        public static final Type<JoinedTranscriptV2> TYPE = typeId("group_video_joined_transcript_v2");
        public static final StreamCodec<FriendlyByteBuf, JoinedTranscriptV2> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call());
                    b.writeUUID(p.join());
                    b.writeVarLong(p.generation());
                    b.writeVarLong(p.sequence());
                    b.writeUtf(p.text(), Transcript.MAX_TEXT);
                    b.writeVarLong(p.quote());
                }, b -> new JoinedTranscriptV2(b.readUUID(), b.readUUID(), b.readVarLong(), b.readVarLong(),
                        b.readUtf(Transcript.MAX_TEXT), b.readVarLong()));
        @Override public Type<JoinedTranscriptV2> type() { return TYPE; }
    }

    public record LocalTranscript(JoinedTranscriptV2 transcript) implements CustomPacketPayload {
        public static final Type<LocalTranscript> TYPE = typeId("group_video_local_transcript");
        public static final StreamCodec<FriendlyByteBuf, LocalTranscript> CODEC = StreamCodec.of(
                (buf, packet) -> JoinedTranscriptV2.CODEC.encode(buf, packet.transcript()),
                buf -> new LocalTranscript(JoinedTranscriptV2.CODEC.decode(buf)));
        @Override public Type<LocalTranscript> type() { return TYPE; }
    }

    public record TranscriptReceipt(UUID call, UUID join, long sequence, boolean accepted) implements CustomPacketPayload {
        public static final Type<TranscriptReceipt> TYPE = typeId("group_video_transcript_receipt");
        public static final StreamCodec<FriendlyByteBuf, TranscriptReceipt> CODEC = StreamCodec.of(
                (b, p) -> { b.writeUUID(p.call()); b.writeUUID(p.join()); b.writeVarLong(p.sequence()); b.writeBoolean(p.accepted()); },
                b -> new TranscriptReceipt(b.readUUID(), b.readUUID(), b.readVarLong(), b.readBoolean()));
        @Override public Type<TranscriptReceipt> type() { return TYPE; }
    }

    public enum ReplyPhase { IDLE, DIRECTING, THINKING, SYNTHESIZING, PLAYING }

    public record Progress(UUID call, UUID join, long generation, long sequence, ReplyPhase phase) implements CustomPacketPayload {
        public static final Type<Progress> TYPE = typeId("group_video_reply_progress");
        public static final StreamCodec<FriendlyByteBuf, Progress> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call());
                    b.writeUUID(p.join());
                    b.writeVarLong(p.generation());
                    b.writeVarLong(p.sequence());
                    b.writeEnum(p.phase());
                },
                b -> new Progress(b.readUUID(), b.readUUID(), b.readVarLong(), b.readVarLong(), b.readEnum(ReplyPhase.class)));
        @Override public Type<Progress> type() { return TYPE; }
    }

    public record VisibleLine(UUID call, UUID join, long sequence, String text) implements CustomPacketPayload {
        public static final Type<VisibleLine> TYPE = typeId("group_video_visible_line");
        public static final StreamCodec<FriendlyByteBuf, VisibleLine> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call());
                    b.writeUUID(p.join());
                    b.writeVarLong(p.sequence());
                    b.writeUtf(p.text(), Transcript.MAX_TEXT);
                }, b -> new VisibleLine(b.readUUID(), b.readUUID(), b.readVarLong(), b.readUtf(Transcript.MAX_TEXT)));
        @Override public Type<VisibleLine> type() { return TYPE; }
    }

    public record FloorState(UUID call, UUID join, long generation, int cutoff, boolean enabled,
                             int frequency, boolean manage, int interrupt) implements CustomPacketPayload {
        public static final Type<FloorState> TYPE = typeId("group_video_floor_state");
        public static final StreamCodec<FriendlyByteBuf, FloorState> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call()); b.writeUUID(p.join()); b.writeVarLong(p.generation());
                    b.writeVarInt(p.cutoff()); b.writeBoolean(p.enabled()); b.writeVarInt(p.frequency());
                    b.writeBoolean(p.manage()); b.writeVarInt(p.interrupt());
                }, b -> new FloorState(b.readUUID(), b.readUUID(), b.readVarLong(), b.readVarInt(),
                        b.readBoolean(), b.readVarInt(), b.readBoolean(), b.readVarInt()));
        @Override public Type<FloorState> type() { return TYPE; }
    }

    // Value 1 marks a fresh microphone sample for QUIET, or idle-only activity for ACTIVITY.
    // QUIET value 0 clears activity without asserting that a microphone is available.
    public enum FloorAction { PLAYED, FAILED, INTERRUPT, SETTINGS, ACTIVITY, QUIET }

    public record FloorInput(UUID call, UUID join, long generation, FloorAction action, int value)
            implements CustomPacketPayload {
        public static final Type<FloorInput> TYPE = typeId("group_video_floor_input");
        public static final StreamCodec<FriendlyByteBuf, FloorInput> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.call()); b.writeUUID(p.join()); b.writeVarLong(p.generation());
                    b.writeEnum(p.action()); b.writeVarInt(p.value());
                }, b -> new FloorInput(b.readUUID(), b.readUUID(), b.readVarLong(),
                        b.readEnum(FloorAction.class), b.readVarInt()));
        @Override public Type<FloorInput> type() { return TYPE; }
    }

    private static void writeMembers(FriendlyByteBuf b, List<Member> members) {
        b.writeVarInt(members.size());
        for (Member member : members) GroupChatPayloads.writeMember(b, member);
    }

    private static List<MaidCamera> readCameras(FriendlyByteBuf b) {
        int count = b.readVarInt();
        if (count < 0 || count > GroupChat.MAX_MEMBERS) throw new IllegalArgumentException("Invalid maid camera count");
        var cameras = new ArrayList<MaidCamera>(count);
        for (int i = 0; i < count; i++) cameras.add(new MaidCamera(b.readUUID(), b.readVarInt(), b.readUUID()));
        return cameras;
    }

    private static List<Member> readMembers(FriendlyByteBuf b) {
        int count = b.readVarInt();
        if (count < 0 || count > GroupChat.MAX_MEMBERS) throw new IllegalArgumentException("Invalid video member count");
        var members = new ArrayList<Member>(count);
        for (int i = 0; i < count; i++) members.add(GroupChatPayloads.readMember(b));
        return members;
    }

    private static void writeId(FriendlyByteBuf b, UUID id) {
        b.writeBoolean(id != null);
        if (id != null) b.writeUUID(id);
    }

    private static UUID readId(FriendlyByteBuf b) {
        return b.readBoolean() ? b.readUUID() : null;
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeId(String path) {
        return new CustomPacketPayload.Type<>(new ResourceLocation("huhutalk", path));
    }
}
