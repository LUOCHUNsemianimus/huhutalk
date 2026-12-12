package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.network.GroupChatPayloads.Status;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import com.huhutalk.network.transport.StreamCodec;
import com.huhutalk.network.transport.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class GroupOrdinaryParticipationPayloads {
    private GroupOrdinaryParticipationPayloads() {}

    public record Change(long expectedVersion, OrdinaryMode mode, List<UUID> selected) {
        public Change {
            selected = List.copyOf(selected);
            if (expectedVersion < 0 || mode == null || selected.size() > GroupChat.MAX_MEMBERS
                    || (mode != OrdinaryMode.SELECTED && !selected.isEmpty())
                    || selected.stream().distinct().count() != selected.size()) {
                throw new IllegalArgumentException("Invalid ordinary participation change");
            }
        }
    }

    public record Request(UUID id, UUID group, Change change) implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "group_ordinary_participation_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.id());
            buf.writeUUID(request.group());
            buf.writeNullable(request.change(), (out, change) -> {
                out.writeVarLong(change.expectedVersion());
                out.writeEnum(change.mode());
                writeIds(out, change.selected());
            });
        }, buf -> new Request(buf.readUUID(), buf.readUUID(),
                buf.readNullable(in -> new Change(in.readVarLong(), in.readEnum(OrdinaryMode.class), readIds(in)))));

        @Override public Type<Request> type() { return TYPE; }
    }

    public enum OrdinaryMode { SMART, SELECTED, ALL }

    public enum Reason {
        DISABLED("disabled"),
        NO_ELIGIBLE("no_eligible_members"),
        MISSING_CREDENTIAL("huhutalk.group.dialogue.source.missing_credential"),
        SPONSOR_DISABLED("huhutalk.group.dialogue.source.sponsor_disabled"),
        SPONSOR_REVOKED("huhutalk.group.dialogue.source.sponsor_revoked"),
        DAILY_LIMIT("huhutalk.group.dialogue.source.daily_limit"),
        UNAVAILABLE("");

        private final String serviceKey;

        Reason(String serviceKey) { this.serviceKey = serviceKey; }

        static Reason fromService(String key) {
            if (key == null) return null;
            for (var reason : values()) {
                if (reason.serviceKey.equals(key)) return reason;
            }
            return UNAVAILABLE;
        }
    }

    public record Snapshot(long version, OrdinaryMode mode, List<UUID> selected, List<UUID> eligible,
            int participants, int replies, int capacity, boolean canEdit, boolean highBudget, Reason reason) {
        public Snapshot {
            selected = List.copyOf(selected);
            eligible = List.copyOf(eligible);
        }
    }

    public record Result(UUID id, UUID group, Status status, Snapshot snapshot) implements CustomPacketPayload {
        public static final Type<Result> TYPE =
                new Type<>(new ResourceLocation("huhutalk", "group_ordinary_participation_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeUUID(result.group());
            buf.writeEnum(result.status());
            buf.writeNullable(result.snapshot(), GroupOrdinaryParticipationPayloads::writeSnapshot);
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupOrdinaryParticipationPayloads::readSnapshot)));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static void writeIds(FriendlyByteBuf buf, List<UUID> ids) {
        if (ids.size() > GroupChat.MAX_MEMBERS) throw new IllegalArgumentException("Group roster exceeds limit");
        buf.writeVarInt(ids.size());
        ids.forEach(buf::writeUUID);
    }

    private static List<UUID> readIds(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > GroupChat.MAX_MEMBERS) throw new DecoderException("Invalid group roster size");
        var ids = new ArrayList<UUID>(count);
        for (int i = 0; i < count; i++) ids.add(buf.readUUID());
        return ids;
    }

    private static void writeSnapshot(FriendlyByteBuf buf, Snapshot state) {
        buf.writeVarLong(state.version());
        buf.writeEnum(state.mode());
        writeIds(buf, state.selected());
        writeIds(buf, state.eligible());
        buf.writeVarInt(state.participants());
        buf.writeVarInt(state.replies());
        buf.writeVarInt(state.capacity());
        buf.writeBoolean(state.canEdit());
        buf.writeBoolean(state.highBudget());
        buf.writeNullable(state.reason(), FriendlyByteBuf::writeEnum);
    }

    private static Snapshot readSnapshot(FriendlyByteBuf buf) {
        return new Snapshot(buf.readVarLong(), buf.readEnum(OrdinaryMode.class), readIds(buf), readIds(buf),
                buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readBoolean(), buf.readBoolean(),
                buf.readNullable(in -> in.readEnum(Reason.class)));
    }
}
