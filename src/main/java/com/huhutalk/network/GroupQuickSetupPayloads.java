package com.huhutalk.network;

import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.phone.pages.AskAiPage;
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
import java.util.WeakHashMap;

public final class GroupQuickSetupPayloads {
    private static final WeakHashMap<ServerPlayer, Long> LAST_REQUEST = new WeakHashMap<>();

    private GroupQuickSetupPayloads() {}

    public record Request(UUID request, UUID group) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_quick_setup"));
        static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, value) -> { buf.writeUUID(value.request()); buf.writeUUID(value.group()); },
                buf -> new Request(buf.readUUID(), buf.readUUID()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Reply(UUID request, UUID group, GroupChatService.QuickSetup result) implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_quick_setup_reply"));
        static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of(
                (buf, value) -> {
                    buf.writeUUID(value.request());
                    buf.writeUUID(value.group());
                    buf.writeEnum(value.result());
                }, buf -> new Reply(buf.readUUID(), buf.readUUID(), buf.readEnum(GroupChatService.QuickSetup.class)));

        @Override public Type<Reply> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)
                    || !NetworkRegistry.hasChannel(player.connection, Reply.TYPE.id())) return;
            long now = System.nanoTime();
            Long previous = LAST_REQUEST.get(player);
            if (previous != null && now - previous < 1_000_000_000L) {
                PacketDistributor.sendToPlayer(player, new Reply(request.request(), request.group(),
                        GroupChatService.QuickSetup.UNAVAILABLE));
                return;
            }
            LAST_REQUEST.put(player, now);
            var result = GroupChatService.quickSetup(player, request.group());
            PacketDistributor.sendToPlayer(player, new Reply(request.request(), request.group(), result));
        }));
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (reply, context) -> context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) AskAiPage.receiveQuickSetup(reply);
        }));
    }
}
