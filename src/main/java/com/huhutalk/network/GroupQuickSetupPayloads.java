package com.huhutalk.network;

import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.QuickSetup;
import com.huhutalk.network.transport.CustomPacketPayload;
import com.huhutalk.network.transport.PayloadRegistrar;
import com.huhutalk.network.transport.StreamCodec;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.WeakHashMap;

public final class GroupQuickSetupPayloads {
    private static final WeakHashMap<ServerPlayer, Long> LAST_REQUEST = new WeakHashMap<>();

    private GroupQuickSetupPayloads() {}

    public record Request(UUID request, UUID group) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_quick_setup"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.request());
            buf.writeUUID(packet.group());
        }, buf -> new Request(buf.readUUID(), buf.readUUID()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Reply(UUID request, UUID group, QuickSetup result) implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(new ResourceLocation("huhutalk", "group_quick_setup_reply"));
        public static final StreamCodec<FriendlyByteBuf, Reply> CODEC = StreamCodec.of((buf, packet) -> {
            buf.writeUUID(packet.request());
            buf.writeUUID(packet.group());
            buf.writeEnum(packet.result());
        }, buf -> new Reply(buf.readUUID(), buf.readUUID(), buf.readEnum(QuickSetup.class)));

        @Override public Type<Reply> type() { return TYPE; }
    }

    public static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (request, context) -> context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            context.reply(new Reply(request.request(), request.group(), apply(player, request.group())));
        }));
        registrar.playToClient(Reply.TYPE, Reply.CODEC);
    }

    private static QuickSetup apply(ServerPlayer player, UUID group) {
        long now = System.nanoTime();
        synchronized (LAST_REQUEST) {
            Long previous = LAST_REQUEST.get(player);
            if (previous != null && now - previous < 1_000_000_000L) return QuickSetup.UNAVAILABLE;
            LAST_REQUEST.put(player, now);
        }
        return GroupChatService.quickSetup(player, group);
    }
}
