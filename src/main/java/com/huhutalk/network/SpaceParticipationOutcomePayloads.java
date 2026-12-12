package com.huhutalk.network;

import com.huhutalk.network.S2CSpacePacket.ReminderOutcome;
import com.huhutalk.network.S2CSpacePacket.ReminderRow;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class SpaceParticipationOutcomePayloads {
    private SpaceParticipationOutcomePayloads() {}

    public static final int PAGE_SIZE = 128;

    public enum Status { OK, FAILED, UNAVAILABLE }

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension, UUID postId, int cursor)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk",
                "space_participation_outcomes_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeResourceLocation(value.dimension());
            buf.writeUUID(value.postId());
            buf.writeVarInt(value.cursor());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation(),
                buf.readUUID(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, UUID postId, int cursor, Status status,
                         int nextCursor, List<ReminderRow> rows) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk",
                "space_participation_outcomes_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeUUID(value.postId());
            buf.writeVarInt(value.cursor());
            buf.writeEnum(value.status());
            buf.writeVarInt(value.nextCursor());
            buf.writeCollection(value.rows(), (out, row) -> {
                out.writeUtf(row.maid(), 128);
                out.writeUtf(row.name(), 128);
                out.writeEnum(row.outcome());
            });
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readUUID(), buf.readVarInt(),
                buf.readEnum(Status.class), buf.readVarInt(),
                buf.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, PAGE_SIZE),
                        in -> new ReminderRow(in.readUtf(128), in.readUtf(128), in.readEnum(ReminderOutcome.class)))));

        @Override public Type<Result> type() { return TYPE; }
    }
}
