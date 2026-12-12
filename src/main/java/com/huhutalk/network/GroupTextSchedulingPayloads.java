package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.network.GroupChatPayloads.Status;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

public final class GroupTextSchedulingPayloads {
    private GroupTextSchedulingPayloads() {}

    // No expected snapshot means read. A snapshot with no replacement means restore.
    public record Request(UUID id, UUID group, TextProfileSnapshot expected, TextProfile next)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "group_text_scheduling_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.id());
            buf.writeUUID(request.group());
            buf.writeNullable(request.expected(), GroupTextSchedulingPayloads::writeSnapshot);
            buf.writeNullable(request.next(), GroupTextSchedulingPayloads::writeProfile);
        }, buf -> new Request(buf.readUUID(), buf.readUUID(),
                buf.readNullable(GroupTextSchedulingPayloads::readSnapshot),
                buf.readNullable(GroupTextSchedulingPayloads::readProfile)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, UUID group, Status status, TextProfileSnapshot snapshot, boolean canEdit)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "group_text_scheduling_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeUUID(result.group());
            buf.writeEnum(result.status());
            buf.writeNullable(result.snapshot(), GroupTextSchedulingPayloads::writeSnapshot);
            buf.writeBoolean(result.canEdit());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupTextSchedulingPayloads::readSnapshot), buf.readBoolean()));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static void writeProfile(FriendlyByteBuf buf, TextProfile profile) {
        buf.writeVarInt(profile.participants());
        buf.writeVarInt(profile.repliesPerParticipant());
    }

    private static TextProfile readProfile(FriendlyByteBuf buf) {
        return new TextProfile(buf.readVarInt(), buf.readVarInt());
    }

    private static void writeSnapshot(FriendlyByteBuf buf, TextProfileSnapshot snapshot) {
        writeProfile(buf, snapshot.profile());
        buf.writeEnum(snapshot.source());
        buf.writeBoolean(snapshot.disabled());
    }

    private static TextProfileSnapshot readSnapshot(FriendlyByteBuf buf) {
        return new TextProfileSnapshot(readProfile(buf), buf.readEnum(TextProfileSource.class), buf.readBoolean());
    }
}
