package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.common.chat.GroupChat.Actor;
import com.huhutalk.common.chat.GroupChat.Member;
import com.huhutalk.core.social.GroupItemService;
import com.huhutalk.phone.pages.GroupItemPage;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.List;
import java.util.UUID;

import static com.huhutalk.network.GroupChatPayloads.*;

public final class GroupItemPayloads {
    public static final int MAX_STACKS = 10;

    private GroupItemPayloads() {}

    public enum Operation { SEND, INSPECT, CLAIM }
    public enum Result { OK, DENIED, INVALID, BUSY, FULL, UNAVAILABLE, ERROR }
    public enum State { OPEN, RESERVED, CLAIMED, RETURN_PENDING, RETURNED }
    public record Preview(String item, int count) {}

    public record TransferRequest(UUID request, UUID group, Operation operation, UUID attachment, String text,
                                  List<Integer> slots, List<Actor> targets, Actor claimant)
            implements CustomPacketPayload {
        public static final Type<TransferRequest> TYPE = new Type<>(id("group_item_request"));
        public static final StreamCodec<RegistryFriendlyByteBuf, TransferRequest> CODEC =
                StreamCodec.of(TransferRequest::write, TransferRequest::read);

        @Override public Type<TransferRequest> type() { return TYPE; }

        private static void write(RegistryFriendlyByteBuf buf, TransferRequest p) {
            buf.writeUUID(p.request);
            buf.writeUUID(p.group);
            buf.writeEnum(p.operation);
            if (p.operation == Operation.SEND) {
                buf.writeUtf(p.text, GroupChat.MAX_TEXT);
                writeList(buf, p.slots, MAX_STACKS, (b, slot) -> b.writeVarInt(slot));
                writeList(buf, p.targets, GroupChat.MAX_MEMBERS, GroupChatPayloads::writeActor);
            } else {
                buf.writeUUID(p.attachment);
                if (p.operation == Operation.CLAIM) writeActor(buf, p.claimant);
            }
        }

        private static TransferRequest read(RegistryFriendlyByteBuf buf) {
            var request = buf.readUUID();
            var group = buf.readUUID();
            var operation = buf.readEnum(Operation.class);
            if (operation == Operation.SEND) {
                return new TransferRequest(request, group, operation, null, buf.readUtf(GroupChat.MAX_TEXT),
                        readList(buf, MAX_STACKS, RegistryFriendlyByteBuf::readVarInt),
                        readList(buf, GroupChat.MAX_MEMBERS, GroupChatPayloads::readActor), null);
            }
            return new TransferRequest(request, group, operation, buf.readUUID(), "", List.of(), List.of(),
                    operation == Operation.CLAIM ? readActor(buf) : null);
        }
    }

    public record TransferResult(UUID request, UUID group, Result result, State state, List<Preview> previews,
                                 List<Member> claimants) implements CustomPacketPayload {
        public static final Type<TransferResult> TYPE = new Type<>(id("group_item_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, TransferResult> CODEC = StreamCodec.of(
                (b, p) -> {
                    b.writeUUID(p.request);
                    b.writeUUID(p.group);
                    b.writeEnum(p.result);
                    b.writeBoolean(p.state != null);
                    if (p.state != null) b.writeEnum(p.state);
                    writeList(b, p.previews, MAX_STACKS, (buf, preview) -> {
                        buf.writeUtf(preview.item, S2CPlayerItemTransferPacket.MAX_ID);
                        buf.writeVarInt(preview.count);
                    });
                    writeList(b, p.claimants, GroupChat.MAX_MEMBERS, GroupChatPayloads::writeMember);
                }, b -> new TransferResult(b.readUUID(), b.readUUID(), b.readEnum(Result.class),
                        b.readBoolean() ? b.readEnum(State.class) : null,
                        readList(b, MAX_STACKS, buf ->
                                new Preview(buf.readUtf(S2CPlayerItemTransferPacket.MAX_ID), buf.readVarInt())),
                        readList(b, GroupChat.MAX_MEMBERS, GroupChatPayloads::readMember)));

        @Override public Type<TransferResult> type() { return TYPE; }
    }

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(TransferRequest.TYPE, TransferRequest.CODEC, (packet, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer player) GroupItemService.handle(player, packet);
                }));
        registrar.playToClient(TransferResult.TYPE, TransferResult.CODEC, (packet, context) -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                var player = context.player();
                context.enqueueWork(() -> GroupItemPage.receive(packet, player));
            }
        });
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("huhutalk", path);
    }
}
