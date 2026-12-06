package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat.TextProfile;
import com.huhutalk.common.chat.GroupChat.TextProfileSnapshot;
import com.huhutalk.common.chat.GroupChat.TextProfileSource;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.phone.pages.GroupChatPage;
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

import java.util.UUID;

public final class GroupTextSchedulingPayloads {
    private GroupTextSchedulingPayloads() {}

    // No expected snapshot means read. A snapshot with no replacement means restore.
    public record Request(UUID id, UUID group, TextProfileSnapshot expected, TextProfile next)
            implements CustomPacketPayload {
        public static final Type<Request> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_text_scheduling_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, request) -> {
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
                new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_text_scheduling_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, result) -> {
            buf.writeUUID(result.id());
            buf.writeUUID(result.group());
            buf.writeEnum(result.status());
            buf.writeNullable(result.snapshot(), GroupTextSchedulingPayloads::writeSnapshot);
            buf.writeBoolean(result.canEdit());
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class),
                buf.readNullable(GroupTextSchedulingPayloads::readSnapshot), buf.readBoolean()));

        @Override public Type<Result> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        var optional = registrar.versioned("huhutalk-group-text-scheduling-v1").optional();
        optional.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.textScheduling(player, packet));
            }
        }));
        optional.playToClient(Result.TYPE, Result.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupChatPage.receiveTextScheduling(packet, player));
            }
        });
    }

    private static void writeProfile(net.minecraft.network.FriendlyByteBuf buf, TextProfile profile) {
        buf.writeVarInt(profile.participants());
        buf.writeVarInt(profile.repliesPerParticipant());
    }

    private static TextProfile readProfile(net.minecraft.network.FriendlyByteBuf buf) {
        return new TextProfile(buf.readVarInt(), buf.readVarInt());
    }

    private static void writeSnapshot(net.minecraft.network.FriendlyByteBuf buf, TextProfileSnapshot snapshot) {
        writeProfile(buf, snapshot.profile());
        buf.writeEnum(snapshot.source());
        buf.writeBoolean(snapshot.disabled());
    }

    private static TextProfileSnapshot readSnapshot(net.minecraft.network.FriendlyByteBuf buf) {
        return new TextProfileSnapshot(readProfile(buf), buf.readEnum(TextProfileSource.class), buf.readBoolean());
    }
}
