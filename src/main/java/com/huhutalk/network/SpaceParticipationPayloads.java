package com.huhutalk.network;

import com.huhutalk.client.space.SpaceClient;
import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationContact;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;
import com.huhutalk.core.space.SpaceService;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class SpaceParticipationPayloads {
    private SpaceParticipationPayloads() {}

    public enum Action { READ, SAVE, RESTORE }
    public enum Status { OK, INVALID_SETTING, INVALID_SELECTION, FAILED, TOO_MANY_CONTACTS, UNAVAILABLE }

    public record Request(UUID exchange, UUID owner, Action action, ParticipationMode mode, List<String> selected)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_participation_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeUUID(request.exchange());
            buf.writeUUID(request.owner());
            buf.writeEnum(request.action());
            buf.writeEnum(request.mode());
            buf.writeCollection(request.selected(), (b, id) -> b.writeUtf(id, 128));
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readEnum(Action.class),
                buf.readEnum(ParticipationMode.class), readSelection(buf)));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID exchange, UUID owner, Status status, Participation settings,
                         List<ParticipationContact> contacts) implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "space_participation_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.exchange());
            buf.writeUUID(result.owner());
            buf.writeEnum(result.status());
            buf.writeNullable(result.settings(), (b, setting) -> {
                b.writeEnum(setting.mode());
                b.writeCollection(setting.selected(), (out, id) -> out.writeUtf(id, 128));
            });
            buf.writeCollection(result.contacts(), (b, contact) -> {
                b.writeUtf(contact.id(), 128);
                b.writeUtf(contact.name(), 128);
            });
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(b -> new Participation(b.readEnum(ParticipationMode.class), readSelection(b))),
                buf.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(ArrayList::new, Participation.MAX_CONTACTS),
                        b -> new ParticipationContact(b.readUtf(128), b.readUtf(128)))));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static List<String> readSelection(net.minecraft.network.FriendlyByteBuf buf) {
        return buf.readCollection(net.minecraft.network.FriendlyByteBuf.limitValue(ArrayList::new, Participation.MAX_CONTACTS),
                b -> b.readUtf(128));
    }

    static void register(PayloadRegistrar registrar) {
        var version = registrar.versioned("huhutalk-space-participation-v1").optional();
        version.playToServer(Request.TYPE, Request.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) {
                var receipt = SpaceService.participation(player, request);
                if (receipt != null) PacketDistributor.sendToPlayer(player, receipt);
            }
        }));
        version.playToClient(Result.TYPE, Result.CODEC, (result, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> SpaceClient.receiveParticipation(result, player));
            }
        });
    }
}
