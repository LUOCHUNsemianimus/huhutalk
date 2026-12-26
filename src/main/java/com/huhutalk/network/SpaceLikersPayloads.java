package com.huhutalk.network;

import com.huhutalk.common.space.SpaceModels.Liker;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.huhutalk.common.space.SpaceModels.LIKER_PAGE_SIZE;

public final class SpaceLikersPayloads {
    private SpaceLikersPayloads() {}

    public record Request(UUID exchange, UUID postId, int cursor) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(
                new ResourceLocation("huhutalk", "space_likers_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.exchange());
            buf.writeUUID(request.postId());
            buf.writeVarInt(request.cursor());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readVarInt()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID postId, int cursor, boolean allowed, int nextCursor,
                         List<Liker> entries) implements CustomPacketPayload {
        public Result {
            entries = List.copyOf(entries);
            if (entries.size() > LIKER_PAGE_SIZE
                    || (!allowed && (nextCursor != 0 || !entries.isEmpty()))
                    || (allowed && (cursor < 0 || cursor % LIKER_PAGE_SIZE != 0))
                    || (nextCursor != 0 && (entries.size() != LIKER_PAGE_SIZE
                        || nextCursor != (long) cursor + LIKER_PAGE_SIZE))) {
                throw new IllegalArgumentException("Invalid space likers page");
            }
        }

        public static Result denied(Request request) {
            return new Result(request.exchange(), request.postId(), request.cursor(), false, 0, List.of());
        }

        public static final Type<Result> TYPE = new Type<>(
                new ResourceLocation("huhutalk", "space_likers_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.exchange());
            buf.writeUUID(result.postId());
            buf.writeVarInt(result.cursor());
            buf.writeBoolean(result.allowed());
            if (!result.allowed()) return;
            buf.writeVarInt(result.nextCursor());
            buf.writeVarInt(result.entries().size());
            for (Liker liker : result.entries()) {
                SpaceWire.writeSubject(buf, liker.subject());
                buf.writeUtf(liker.name(), 64);
            }
        }, buf -> {
            var request = new Request(buf.readUUID(), buf.readUUID(), buf.readVarInt());
            if (!buf.readBoolean()) return denied(request);
            int nextCursor = buf.readVarInt();
            int count = buf.readVarInt();
            if (count < 0 || count > LIKER_PAGE_SIZE) throw new IllegalArgumentException("Invalid liker count");
            var entries = new ArrayList<Liker>(count);
            for (int i = 0; i < count; i++) entries.add(new Liker(SpaceWire.readSubject(buf), buf.readUtf(64)));
            return new Result(request.exchange(), request.postId(), request.cursor(), true, nextCursor, entries);
        });

        @Override public Type<Result> type() { return TYPE; }
    }
}
