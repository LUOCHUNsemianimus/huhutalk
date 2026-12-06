package com.huhutalk.network;

import com.huhutalk.common.chat.GroupChat;
import com.huhutalk.core.social.GroupChatService;
import com.huhutalk.core.social.GroupChatService.OutingPolicy;
import com.huhutalk.network.GroupChatPayloads.Status;
import com.huhutalk.phone.pages.GroupOutingPage;
import java.util.HashSet;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class GroupOutingPayloads {
    private GroupOutingPayloads() {}

    public enum Action { READ, SAVE, APPROVE, RECALL, CANCEL }
    public enum Phase { WAITING_APPROVAL, DEPARTING, ACTIVE, RETURNING }

    public record Plan(UUID id, long proposedAt, Phase phase, int seconds, boolean mayApprove,
                       boolean mayRecall, boolean mayCancel) {}

    public record Request(UUID id, UUID group, Action action, long version, OutingPolicy policy,
                          UUID plan, long proposedAt) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("huhutalk", "group_outing"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeEnum(value.action());
            buf.writeVarLong(value.version());
            buf.writeNullable(value.policy(), GroupOutingPayloads::writePolicy);
            buf.writeNullable(value.plan(), (output, plan) -> output.writeUUID(plan));
            buf.writeVarLong(value.proposedAt());
        }, buf -> new Request(buf.readUUID(), buf.readUUID(), buf.readEnum(Action.class), buf.readVarLong(),
                buf.readNullable(GroupOutingPayloads::readPolicy), buf.readNullable(input -> input.readUUID()),
                buf.readVarLong()));

        @Override public Type<Request> type() { return TYPE; }
    }

    public record Result(UUID id, UUID group, Status status, long version, OutingPolicy policy, Plan plan)
            implements CustomPacketPayload {
        public static final Type<Result> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath("huhutalk", "group_outing_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Result> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeUUID(value.id());
            buf.writeUUID(value.group());
            buf.writeEnum(value.status());
            buf.writeVarLong(value.version());
            buf.writeNullable(value.policy(), GroupOutingPayloads::writePolicy);
            buf.writeNullable(value.plan(), GroupOutingPayloads::writePlan);
        }, buf -> new Result(buf.readUUID(), buf.readUUID(), buf.readEnum(Status.class), buf.readVarLong(),
                buf.readNullable(GroupOutingPayloads::readPolicy), buf.readNullable(GroupOutingPayloads::readPlan)));

        @Override public Type<Result> type() { return TYPE; }
    }

    private static void writePolicy(FriendlyByteBuf buf, OutingPolicy policy) {
        buf.writeBoolean(policy.enabled());
        buf.writeVarInt(policy.maids().size());
        policy.maids().forEach(buf::writeUUID);
        buf.writeVarInt(policy.maxParticipants());
        buf.writeVarInt(policy.maxDistance());
        buf.writeVarInt(policy.maxSeconds());
        buf.writeVarInt(policy.intervalSeconds());
        buf.writeBoolean(policy.pauseWork());
    }

    private static OutingPolicy readPolicy(FriendlyByteBuf buf) {
        boolean enabled = buf.readBoolean();
        int length = buf.readVarInt();
        if (length < 0 || length >= GroupChat.MAX_MEMBERS) throw new IllegalArgumentException("Invalid outing roster size");
        var maids = new HashSet<UUID>();
        for (int i = 0; i < length; i++) {
            if (!maids.add(buf.readUUID())) throw new IllegalArgumentException("Duplicate outing member");
        }
        return new OutingPolicy(enabled, maids, buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readBoolean());
    }

    private static void writePlan(FriendlyByteBuf buf, Plan plan) {
        buf.writeUUID(plan.id());
        buf.writeVarLong(plan.proposedAt());
        buf.writeEnum(plan.phase());
        buf.writeVarInt(plan.seconds());
        buf.writeBoolean(plan.mayApprove());
        buf.writeBoolean(plan.mayRecall());
        buf.writeBoolean(plan.mayCancel());
    }

    private static Plan readPlan(FriendlyByteBuf buf) {
        return new Plan(buf.readUUID(), buf.readVarLong(), buf.readEnum(Phase.class), buf.readVarInt(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean());
    }

    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE, Request.CODEC, (packet, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player
                    && NetworkRegistry.hasChannel(player.connection, Request.TYPE.id())
                    && NetworkRegistry.hasChannel(player.connection, Result.TYPE.id())) {
                PacketDistributor.sendToPlayer(player, GroupChatService.outingControl(player, packet));
            }
        }));
        registrar.playToClient(Result.TYPE, Result.CODEC, (packet, context) -> {
            var player = context.player();
            context.enqueueWork(() -> GroupOutingPage.receive(packet, player));
        });
    }
}
