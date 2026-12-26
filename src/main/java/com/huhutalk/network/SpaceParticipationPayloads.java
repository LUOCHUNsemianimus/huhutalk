package com.huhutalk.network;

import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class SpaceParticipationPayloads {
    private SpaceParticipationPayloads() {}

    public enum Status { OK, INVALID, FAILED, UNAVAILABLE, TOO_MANY_CONTACTS }

    public record Request(UUID exchange, UUID owner, ResourceLocation dimension, boolean save,
                          ParticipationMode mode, List<String> selected) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_participation_request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeResourceLocation(value.dimension());
            buf.writeBoolean(value.save());
            buf.writeEnum(value.mode());
            buf.writeCollection(value.selected(), (out, id) -> out.writeUtf(id, 128));
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readResourceLocation(), buf.readBoolean(),
                buf.readEnum(ParticipationMode.class), readSelection(buf)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, Status status, Participation settings,
                         List<ParticipationContact> contacts) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(new ResourceLocation("huhutalk", "space_participation_result"));
        public static final StreamCodec<FriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.exchange());
            buf.writeUUID(value.owner());
            buf.writeEnum(value.status());
            buf.writeOptional(java.util.Optional.ofNullable(value.settings()), (out, settings) -> {
                out.writeEnum(settings.mode());
                out.writeCollection(settings.selected(), (b, id) -> b.writeUtf(id, 128));
            });
            buf.writeCollection(value.contacts(), (out, contact) -> {
                out.writeUtf(contact.id(), 128);
                out.writeUtf(contact.name(), 128);
            });
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readOptional(in -> new Participation(in.readEnum(ParticipationMode.class), readSelection(in)))
                        .orElse(null),
                buf.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, Participation.MAX_CONTACTS),
                        in -> new ParticipationContact(in.readUtf(128), in.readUtf(128)))));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static List<String> readSelection(FriendlyByteBuf buf) {
        return buf.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, Participation.MAX_CONTACTS),
                in -> in.readUtf(128));
    }
}
